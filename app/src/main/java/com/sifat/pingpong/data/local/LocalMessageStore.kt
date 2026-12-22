package com.sifat.pingpong.data.local

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.sifat.pingpong.data.chat.ChatMessage
import com.sifat.pingpong.data.chat.ConversationMeta
import com.sifat.pingpong.data.chat.MessageEventType
import com.sifat.pingpong.data.chat.MessageReactionSummary
import com.sifat.pingpong.data.chat.NotificationMessageLine
import com.sifat.pingpong.data.chat.RecipientDevice
import com.sifat.pingpong.ui.model.MessageStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Reads/writes messages, reactions, delivery watermarks, and device lookup queries in SQLite.
 * Uses the existing v1 schema (messages, message_reactions, v_message_status, user_devices).
 * Every function runs on Dispatchers.IO and synchronizes on [LocalDatabase].
 */
object LocalMessageStore {

    private const val TAG = "PingPongMsgStore"

    private val _changes = MutableSharedFlow<Int>(extraBufferCapacity = 32)
    /** Emits the conversation_id whenever messages/reactions/receipts in it changed. */
    val changes: SharedFlow<Int> = _changes.asSharedFlow()

    // ---------------------------------------------------------------------------------------
    // Device key lookup (encryption + sender authentication)
    // ---------------------------------------------------------------------------------------

    /** Active devices of active members of [conversationId], excluding [excludeDeviceId]. */
    suspend fun recipientDevicesFor(conversationId: Int, excludeDeviceId: Int): List<RecipientDevice> =
        withContext(Dispatchers.IO) {
            try {
                synchronized(LocalDatabase) {
                    val list = mutableListOf<RecipientDevice>()
                    LocalDatabase.database().rawQuery(
                        """
                        SELECT d.device_id, d.user_id, d.public_key
                          FROM user_devices d
                          JOIN conversation_members cm ON cm.user_id = d.user_id
                         WHERE cm.conversation_id = ?
                           AND cm.left_at IS NULL
                           AND d.is_revoked = 0
                           AND d.device_id <> ?
                        """.trimIndent(),
                        arrayOf(conversationId.toString(), excludeDeviceId.toString())
                    ).use { c ->
                        while (c.moveToNext()) {
                            list.add(
                                RecipientDevice(
                                    deviceId = c.getInt(0),
                                    userId = c.getInt(1),
                                    publicKey = c.getString(2),
                                )
                            )
                        }
                    }
                    list
                }
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't load recipient devices", e)
                emptyList()
            }
        }

    /** Public key for [deviceId] verified to belong to [expectedUserId], or null if unknown. */
    suspend fun devicePublicKey(deviceId: Int, expectedUserId: Int): String? =
        withContext(Dispatchers.IO) {
            try {
                synchronized(LocalDatabase) {
                    LocalDatabase.database().rawQuery(
                        "SELECT public_key FROM user_devices WHERE device_id = ? AND user_id = ?",
                        arrayOf(deviceId.toString(), expectedUserId.toString())
                    ).use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't read sender public key", e)
                null
            }
        }

    // ---------------------------------------------------------------------------------------
    // Reading messages
    // ---------------------------------------------------------------------------------------

    /** Visible (non-hidden) messages for [conversationId], ordered chronologically. */
    suspend fun loadMessages(conversationId: Int, myUserId: Int): List<ChatMessage> =
        withContext(Dispatchers.IO) {
            try {
                synchronized(LocalDatabase) {
                    val db = LocalDatabase.database()
                    val reactionsByMsg = loadReactionsMap(db, conversationId, myUserId)
                    val attachmentsByMsg = LocalMediaStore.forConversation(db, conversationId)
                    val list = mutableListOf<ChatMessage>()
                    db.rawQuery(
                        """
                        SELECT m.message_id,          -- 0
                               m.event_id,            -- 1
                               m.conversation_id,     -- 2
                               m.conversation_seq,    -- 3
                               m.sender_id,           -- 4
                               u.name,                -- 5
                               u.profile_pic,         -- 6
                               m.is_outgoing,         -- 7
                               m.body,                -- 8
                               m.reply_to_event_id,   -- 9
                               m.is_forwarded,        -- 10
                               m.send_state,          -- 11
                               COALESCE(m.sent_at, m.received_at), -- 12
                               m.edited_at,           -- 13
                               m.deleted_at,          -- 14
                               m.extra,               -- 15
                               v.status,              -- 16
                               rt.body,               -- 17 (reply target body)
                               rt.deleted_at,         -- 18 (reply target deleted)
                               ru.name,               -- 19 (reply target sender name)
                               rt.sender_id           -- 20 (reply target sender id)
                          FROM messages m
                          LEFT JOIN users u ON u.user_id = m.sender_id
                          LEFT JOIN v_message_status v ON v.message_id = m.message_id
                          LEFT JOIN messages rt
                                 ON rt.conversation_id = m.conversation_id
                                AND rt.event_id = m.reply_to_event_id
                                AND m.reply_to_event_id IS NOT NULL
                          LEFT JOIN users ru ON ru.user_id = rt.sender_id
                         WHERE m.conversation_id = ?
                           AND m.hidden_at IS NULL
                         ORDER BY COALESCE(m.conversation_seq, 9223372036854775807), m.message_id
                        """.trimIndent(),
                        arrayOf(conversationId.toString())
                    ).use { c ->
                        while (c.moveToNext()) {
                            val localId = c.getLong(0)
                            val isMine = c.getInt(7) == 1
                            val replyToEventId = if (c.isNull(9)) null else c.getString(9)
                            val extraPreview = if (c.isNull(15)) null else parseReplyPreview(c.getString(15))
                            val targetDeleted = !c.isNull(18)
                            val targetBody = if (c.isNull(17)) null else c.getString(17)
                            val replyPreview = when {
                                replyToEventId == null -> null
                                targetDeleted -> "This message was deleted"
                                !targetBody.isNullOrBlank() -> targetBody
                                else -> extraPreview ?: "Message"
                            }
                            val replySenderId = if (c.isNull(20)) null else c.getInt(20)
                            val replySenderName = when {
                                replyToEventId == null -> null
                                replySenderId == myUserId -> "You"
                                !c.isNull(19) -> c.getString(19)
                                else -> null
                            }
                            val status = when (c.getString(16)) {
                                "seen" -> MessageStatus.SEEN
                                "delivered" -> MessageStatus.DELIVERED
                                "sent" -> MessageStatus.SENT
                                else -> MessageStatus.SENT
                            }
                            list.add(
                                ChatMessage(
                                    localId = localId,
                                    eventId = c.getString(1),
                                    conversationId = c.getInt(2),
                                    seq = if (c.isNull(3)) null else c.getLong(3),
                                    senderId = c.getInt(4),
                                    senderName = c.getString(5) ?: if (isMine) "You" else "Unknown",
                                    senderPic = if (c.isNull(6)) null else c.getString(6),
                                    isMine = isMine,
                                    body = c.getString(8) ?: "",
                                    replyToEventId = replyToEventId,
                                    replyPreview = replyPreview,
                                    replySenderName = replySenderName,
                                    isForwarded = c.getInt(10) == 1,
                                    sendState = c.getString(11) ?: "sent",
                                    status = status,
                                    sentAt = c.getLong(12),
                                    editedAt = if (c.isNull(13)) null else c.getLong(13),
                                    deletedAt = if (c.isNull(14)) null else c.getLong(14),
                                    reactions = reactionsByMsg[localId].orEmpty(),
                                    attachments = attachmentsByMsg[localId].orEmpty(),
                                )
                            )
                        }
                    }
                    mergeMessagesChronologically(list)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't load messages", e)
                emptyList()
            }
        }

    /** Returns the stored body & original sentAt for an outgoing message (used for edit/retry validation). */
    suspend fun findMessageByEventId(conversationId: Int, eventId: String): StoredMessageRef? =
        withContext(Dispatchers.IO) {
            try {
                synchronized(LocalDatabase) {
                    LocalDatabase.database().rawQuery(
                        """
                        SELECT sender_id, body, is_outgoing, is_forwarded,
                               COALESCE(sent_at, received_at), deleted_at
                          FROM messages
                         WHERE conversation_id = ? AND event_id = ?
                         LIMIT 1
                        """.trimIndent(),
                        arrayOf(conversationId.toString(), eventId)
                    ).use { c ->
                        if (!c.moveToFirst()) null
                        else StoredMessageRef(
                            senderId = c.getInt(0),
                            body = c.getString(1) ?: "",
                            isOutgoing = c.getInt(2) == 1,
                            isForwarded = c.getInt(3) == 1,
                            sentAt = c.getLong(4),
                            isDeleted = !c.isNull(5),
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't find message $eventId", e)
                null
            }
        }

    // ---------------------------------------------------------------------------------------
    // Writing outgoing messages
    // ---------------------------------------------------------------------------------------

    suspend fun saveOutgoingMessage(
        eventId: String,
        conversationId: Int,
        senderId: Int,
        senderDeviceId: Int,
        body: String,
        replyToEventId: String?,
        replyPreview: String?,
        isForwarded: Boolean,
        sentAt: Long,
    ): Long = withContext(Dispatchers.IO) {
        val id = synchronized(LocalDatabase) {
            val db = LocalDatabase.database()
            val extra = replyPreview?.takeIf { it.isNotBlank() }?.let {
                JSONObject().put("reply_preview", it.take(120)).toString()
            }
            val values = ContentValues().apply {
                put("event_id", eventId)
                put("conversation_id", conversationId)
                put("sender_id", senderId)
                put("sender_device_id", senderDeviceId)
                put("is_outgoing", 1)
                put("kind", "text")
                put("body", body)
                put("reply_to_event_id", replyToEventId)
                put("is_forwarded", if (isForwarded) 1 else 0)
                put("send_state", "queued")
                put("sent_at", sentAt)
                put("received_at", System.currentTimeMillis())
                put("extra", extra)
            }
            db.insertWithOnConflict("messages", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        }
        emitChange(conversationId)
        id
    }

    suspend fun markMessageSent(eventId: String, conversationId: Int, seqNum: Long) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                db.beginTransaction()
                try {
                    db.execSQL(
                        "UPDATE messages SET send_state = 'sent', conversation_seq = ? " +
                                "WHERE conversation_id = ? AND event_id = ?",
                        arrayOf<Any>(seqNum, conversationId, eventId)
                    )
                    bumpConversationLastSeq(db, conversationId, seqNum)
                    bumpConversationLastReadSeq(db, conversationId, seqNum)
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            emitChange(conversationId)
        }
    }

    suspend fun markMessageFailed(eventId: String, conversationId: Int) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                LocalDatabase.database().execSQL(
                    "UPDATE messages SET send_state = 'failed' " +
                            "WHERE conversation_id = ? AND event_id = ? AND send_state <> 'sent'",
                    arrayOf<Any>(conversationId, eventId)
                )
            }
            emitChange(conversationId)
        }
    }

    suspend fun markMessageSending(eventId: String, conversationId: Int) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                LocalDatabase.database().execSQL(
                    "UPDATE messages SET send_state = 'queued' " +
                            "WHERE conversation_id = ? AND event_id = ? AND send_state = 'failed'",
                    arrayOf<Any>(conversationId, eventId)
                )
            }
            emitChange(conversationId)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Writing incoming messages (new_message, reply, forward)
    // ---------------------------------------------------------------------------------------

    /**
     * Stores an incoming visible message. Returns true if it was newly inserted (false for
     * duplicate deliveries from WS + FCM overlap).
     */
    suspend fun saveIncomingMessage(
        eventId: String,
        conversationId: Int,
        seqNum: Long,
        senderId: Int,
        senderDeviceId: Int,
        myUserId: Int,
        body: String,
        replyToEventId: String?,
        replyPreview: String?,
        isForwarded: Boolean,
        sentAt: Long,
        markRead: Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        val inserted = synchronized(LocalDatabase) {
            val db = LocalDatabase.database()
            db.beginTransaction()
            try {
                val extra = replyPreview?.takeIf { it.isNotBlank() }?.let {
                    JSONObject().put("reply_preview", it.take(120)).toString()
                }
                val isOutgoing = senderId == myUserId
                val values = ContentValues().apply {
                    put("event_id", eventId)
                    put("conversation_id", conversationId)
                    put("conversation_seq", seqNum)
                    put("sender_id", senderId)
                    put("sender_device_id", senderDeviceId)
                    put("is_outgoing", if (isOutgoing) 1 else 0)
                    put("kind", "text")
                    put("body", body)
                    put("reply_to_event_id", replyToEventId)
                    put("is_forwarded", if (isForwarded) 1 else 0)
                    put("send_state", "sent")
                    put("sent_at", sentAt)
                    put("received_at", System.currentTimeMillis())
                    put("extra", extra)
                }
                val rowId = db.insertWithOnConflict(
                    "messages", null, values, SQLiteDatabase.CONFLICT_IGNORE
                )
                bumpConversationLastSeq(db, conversationId, seqNum)
                if (isOutgoing) {
                    bumpConversationLastReadSeq(db, conversationId, seqNum)
                }
                db.setTransactionSuccessful()
                rowId != -1L
            } finally {
                db.endTransaction()
            }
        }
        emitChange(conversationId)
        inserted
    }

    // ---------------------------------------------------------------------------------------
    // Reactions, edits, deletes
    // ---------------------------------------------------------------------------------------

    /** Applies a reaction (empty emoji = remove reaction). Safe to apply multiple times. */
    suspend fun applyReaction(
        conversationId: Int,
        targetEventId: String,
        reactorId: Int,
        emoji: String,
        reactionSeq: Long?,
        reactedAt: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        val changed = synchronized(LocalDatabase) {
            val db = LocalDatabase.database()
            val messageId = findLocalMessageId(db, conversationId, targetEventId) ?: return@synchronized false
            if (reactionSeq != null) {
                bumpConversationLastSeq(db, conversationId, reactionSeq)
                val existingSeq = db.rawQuery(
                    "SELECT reaction_seq FROM message_reactions WHERE message_id = ? AND reactor_id = ?",
                    arrayOf(messageId.toString(), reactorId.toString())
                ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
                if (existingSeq != null && reactionSeq < existingSeq) return@synchronized false
            }
            if (emoji.isBlank()) {
                db.delete(
                    "message_reactions",
                    "message_id = ? AND reactor_id = ?",
                    arrayOf(messageId.toString(), reactorId.toString())
                )
            } else {
                val values = ContentValues().apply {
                    put("message_id", messageId)
                    put("reactor_id", reactorId)
                    put("emoji", emoji)
                    put("reaction_seq", reactionSeq)
                    put("reacted_at", reactedAt)
                }
                db.insertWithOnConflict(
                    "message_reactions", null, values, SQLiteDatabase.CONFLICT_REPLACE
                )
            }
            true
        }
        if (changed) emitChange(conversationId)
        changed
    }

    /**
     * Applies an edit event if the target belongs to [senderId], is not deleted, is within the
     * 10-minute window, and [editSeq] is newer than the last applied edit.
     */
    suspend fun applyEdit(
        conversationId: Int,
        targetEventId: String,
        senderId: Int,
        newBody: String,
        editSeq: Long?,
        editedAt: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        val updated = synchronized(LocalDatabase) {
            val db = LocalDatabase.database()
            if (editSeq != null) {
                bumpConversationLastSeq(db, conversationId, editSeq)
            }
            val target = db.rawQuery(
                """
                SELECT message_id, sender_id, COALESCE(sent_at, received_at), deleted_at, edit_seq
                  FROM messages
                 WHERE conversation_id = ? AND event_id = ?
                 LIMIT 1
                """.trimIndent(),
                arrayOf(conversationId.toString(), targetEventId)
            ).use { c ->
                if (!c.moveToFirst()) null
                else Triple(
                    Triple(c.getLong(0), c.getInt(1), c.getLong(2)),
                    !c.isNull(3),
                    if (c.isNull(4)) null else c.getLong(4),
                )
            } ?: return@synchronized false

            val (idsAndTime, isDeleted, existingEditSeq) = target
            val (messageId, targetSenderId, origSentAt) = idsAndTime
            if (targetSenderId != senderId || isDeleted) return@synchronized false
            if (editedAt - origSentAt > MessageEventType.EDIT_WINDOW_MS) {
                Log.w(TAG, "Ignoring edit outside 10-minute window for $targetEventId")
                return@synchronized false
            }
            if (editSeq != null && existingEditSeq != null && editSeq < existingEditSeq) {
                return@synchronized false
            }

            val values = ContentValues().apply {
                put("body", newBody)
                put("edited_at", editedAt)
                if (editSeq != null) put("edit_seq", editSeq)
            }
            db.update("messages", values, "message_id = ?", arrayOf(messageId.toString())) > 0
        }
        if (updated) emitChange(conversationId)
        updated
    }

    /** Deletes a message for everyone (tombstone: clears body, keeps row). Only sender may do this. */
    suspend fun applyDeleteForEveryone(
        conversationId: Int,
        targetEventId: String,
        senderId: Int,
        deleteSeq: Long?,
        deletedAt: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        val updated = synchronized(LocalDatabase) {
            val db = LocalDatabase.database()
            if (deleteSeq != null) {
                bumpConversationLastSeq(db, conversationId, deleteSeq)
            }
            val row = db.rawQuery(
                "SELECT message_id, sender_id FROM messages WHERE conversation_id = ? AND event_id = ? LIMIT 1",
                arrayOf(conversationId.toString(), targetEventId)
            ).use { c -> if (c.moveToFirst()) c.getLong(0) to c.getInt(1) else null }
                ?: return@synchronized false

            if (row.second != senderId) return@synchronized false

            val values = ContentValues().apply {
                put("body", "")
                put("deleted_at", deletedAt)
                put("deleted_by", senderId)
            }
            db.delete("message_reactions", "message_id = ?", arrayOf(row.first.toString()))
            LocalMediaStore.deleteFor(db, row.first)
            db.update("messages", values, "message_id = ?", arrayOf(row.first.toString())) > 0
        }
        if (updated) emitChange(conversationId)
        updated
    }

    /** Hides a message locally ("Delete for me"). Never sent to the server. */
    suspend fun deleteForMe(conversationId: Int, eventId: String) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                LocalDatabase.database().execSQL(
                    "UPDATE messages SET hidden_at = ? WHERE conversation_id = ? AND event_id = ?",
                    arrayOf<Any>(System.currentTimeMillis(), conversationId, eventId)
                )
            }
            emitChange(conversationId)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Receipts, read state, metadata for notifications
    // ---------------------------------------------------------------------------------------

    suspend fun updateLastDeliveredSeq(conversationId: Int, userId: Int, seqNum: Long) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                LocalDatabase.database().execSQL(
                    "UPDATE conversation_members " +
                            "SET last_delivered_seq = MAX(last_delivered_seq, ?) " +
                            "WHERE conversation_id = ? AND user_id = ?",
                    arrayOf<Any>(seqNum, conversationId, userId)
                )
            }
            emitChange(conversationId)
        }
    }

    /** Updates both last_delivered_seq and last_seen_seq for [userId] (seen implies delivered). */
    suspend fun updateLastSeenSeq(conversationId: Int, userId: Int, seqNum: Long) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                LocalDatabase.database().execSQL(
                    "UPDATE conversation_members " +
                            "SET last_seen_seq = MAX(last_seen_seq, ?), " +
                            "    last_delivered_seq = MAX(last_delivered_seq, ?) " +
                            "WHERE conversation_id = ? AND user_id = ?",
                    arrayOf<Any>(seqNum, seqNum, conversationId, userId)
                )
            }
            emitChange(conversationId)
        }
    }

    /** Bulk update from `message:receipts_status` received on WebSocket connect. */
    suspend fun applyReceiptsStatus(receipts: List<ReceiptWatermark>) {
        if (receipts.isEmpty()) return
        val touched = mutableSetOf<Int>()
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                db.beginTransaction()
                try {
                    for (r in receipts) {
                        val effectiveDelivered = maxOf(r.lastDeliveredSeq, r.lastSeenSeq)
                        db.execSQL(
                            "UPDATE conversation_members " +
                                    "SET last_delivered_seq = MAX(last_delivered_seq, ?), " +
                                    "    last_seen_seq = MAX(last_seen_seq, ?) " +
                                    "WHERE conversation_id = ? AND user_id = ?",
                            arrayOf<Any>(effectiveDelivered, r.lastSeenSeq, r.conversationId, r.userId)
                        )
                        touched.add(r.conversationId)
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }
        touched.forEach { emitChange(it) }
    }

    /** Returns `(last_read_seq, last_seen_sent_seq)` for [conversationId]. */
    suspend fun readAndSeenSeqs(conversationId: Int): Pair<Long, Long> =
        withContext(Dispatchers.IO) {
            try {
                synchronized(LocalDatabase) {
                    LocalDatabase.database().rawQuery(
                        "SELECT last_read_seq, last_seen_sent_seq FROM conversations WHERE conversation_id = ?",
                        arrayOf(conversationId.toString())
                    ).use { c ->
                        if (c.moveToFirst()) c.getLong(0) to c.getLong(1) else 0L to 0L
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't read last_read_seq/last_seen_sent_seq", e)
                0L to 0L
            }
        }

    /** Advances `last_read_seq` locally up to [seqNum] (only moves forward). */
    suspend fun markReadUpTo(conversationId: Int, seqNum: Long): Boolean {
        if (seqNum <= 0L) return false
        val changed = withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val prev = db.rawQuery(
                    "SELECT last_read_seq FROM conversations WHERE conversation_id = ?",
                    arrayOf(conversationId.toString())
                ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
                if (seqNum <= prev) false
                else {
                    db.execSQL(
                        "UPDATE conversations SET last_read_seq = MAX(last_read_seq, ?) " +
                                "WHERE conversation_id = ?",
                        arrayOf<Any>(seqNum, conversationId)
                    )
                    true
                }
            }
        }
        if (changed) emitChange(conversationId)
        return changed
    }

    /** Records that the server acked `message:seen` up to [seqNum]. Also bumps `last_read_seq`. */
    suspend fun markSeenSent(conversationId: Int, seqNum: Long) {
        if (seqNum <= 0L) return
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                LocalDatabase.database().execSQL(
                    "UPDATE conversations " +
                            "SET last_seen_sent_seq = MAX(last_seen_sent_seq, ?), " +
                            "    last_read_seq = MAX(last_read_seq, ?) " +
                            "WHERE conversation_id = ?",
                    arrayOf<Any>(seqNum, seqNum, conversationId)
                )
            }
        }
        emitChange(conversationId)
    }

    /** Highest incoming message with `seq <= upToSeq` (used to resend `message:seen` after reconnect). */
    suspend fun latestIncomingUpTo(conversationId: Int, upToSeq: Long): IncomingSeenTarget? =
        withContext(Dispatchers.IO) {
            try {
                synchronized(LocalDatabase) {
                    LocalDatabase.database().rawQuery(
                        """
                        SELECT sender_id, event_id, conversation_seq
                          FROM messages
                         WHERE conversation_id = ?
                           AND is_outgoing = 0
                           AND conversation_seq IS NOT NULL
                           AND conversation_seq <= ?
                         ORDER BY conversation_seq DESC
                         LIMIT 1
                        """.trimIndent(),
                        arrayOf(conversationId.toString(), upToSeq.toString())
                    ).use { c ->
                        if (!c.moveToFirst()) null
                        else IncomingSeenTarget(
                            senderId = c.getInt(0),
                            eventId = c.getString(1),
                            seq = c.getLong(2),
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't load latest incoming target", e)
                null
            }
        }

    /** Count of incoming visible messages with `conversation_seq > last_read_seq`. */
    suspend fun unreadCount(conversationId: Int): Int = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                LocalDatabase.database().rawQuery(
                    """
                    SELECT COUNT(*)
                      FROM messages m
                      JOIN conversations c ON c.conversation_id = m.conversation_id
                     WHERE m.conversation_id = ?
                       AND m.is_outgoing = 0
                       AND m.conversation_seq > c.last_read_seq
                       AND m.hidden_at IS NULL
                       AND m.deleted_at IS NULL
                    """.trimIndent(),
                    arrayOf(conversationId.toString())
                ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            }
        } catch (_: Exception) {
            0
        }
    }

    /** Marks all locally stored messages in [conversationId] as read (clears unread badge). */
    suspend fun markConversationRead(conversationId: Int) {
        withContext(Dispatchers.IO) {
            val changed = synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val maxSeq = db.rawQuery(
                    "SELECT COALESCE(MAX(conversation_seq), 0) FROM messages WHERE conversation_id = ?",
                    arrayOf(conversationId.toString())
                ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
                if (maxSeq <= 0L) false
                else {
                    db.execSQL(
                        "UPDATE conversations SET last_read_seq = MAX(last_read_seq, ?) " +
                                "WHERE conversation_id = ? AND last_read_seq < ?",
                        arrayOf<Any>(maxSeq, conversationId, maxSeq)
                    )
                    true
                }
            }
            if (changed) emitChange(conversationId)
        }
    }

    /** Metadata needed to build a professional notification for [conversationId]. */
    suspend fun conversationMeta(conversationId: Int): ConversationMeta? =
        withContext(Dispatchers.IO) {
            try {
                synchronized(LocalDatabase) {
                    LocalDatabase.database().rawQuery(
                        """
                        SELECT c.type, c.name, c.picture_url, u.name, u.profile_pic
                          FROM conversations c
                          LEFT JOIN users u ON u.user_id = c.peer_user_id
                         WHERE c.conversation_id = ?
                        """.trimIndent(),
                        arrayOf(conversationId.toString())
                    ).use { c ->
                        if (!c.moveToFirst()) null
                        else {
                            val isGroup = c.getString(0) == "group"
                            ConversationMeta(
                                conversationId = conversationId,
                                isGroup = isGroup,
                                title = (if (isGroup) c.getString(1) else c.getString(3)) ?: "PingPong",
                                pic = if (isGroup) {
                                    if (c.isNull(2)) null else c.getString(2)
                                } else {
                                    if (c.isNull(4)) null else c.getString(4)
                                },
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't load conversation meta", e)
                null
            }
        }

    /** Recent unread incoming messages for [conversationId], oldest first (up to [limit]). */
    suspend fun unreadNotificationLines(
        conversationId: Int,
        limit: Int = 8,
    ): List<NotificationMessageLine> = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                val list = mutableListOf<NotificationMessageLine>()
                LocalDatabase.database().rawQuery(
                    """
                    SELECT m.sender_id, u.name, u.profile_pic,
                           CASE WHEN IFNULL(m.body, '') <> '' OR m.kind = 'text' THEN m.body
                                WHEN m.kind = 'image' THEN '📷 Photo'
                                ELSE '📎 File' END,
                           COALESCE(m.sent_at, m.received_at)
                      FROM messages m
                      JOIN conversations c ON c.conversation_id = m.conversation_id
                      LEFT JOIN users u ON u.user_id = m.sender_id
                     WHERE m.conversation_id = ?
                       AND m.is_outgoing = 0
                       AND m.conversation_seq > c.last_read_seq
                       AND m.hidden_at IS NULL
                       AND m.deleted_at IS NULL
                     ORDER BY m.conversation_seq DESC
                     LIMIT ?
                    """.trimIndent(),
                    arrayOf(conversationId.toString(), limit.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        list.add(
                            NotificationMessageLine(
                                senderId = c.getInt(0),
                                senderName = c.getString(1) ?: "Someone",
                                senderPic = if (c.isNull(2)) null else c.getString(2),
                                body = c.getString(3) ?: "",
                                timestamp = c.getLong(4),
                            )
                        )
                    }
                }
                list.reversed()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't load unread notification lines", e)
            emptyList()
        }
    }

    /** All active (non-left) conversation IDs (used to sweep pending messages on reconnect). */
    suspend fun activeConversationIds(): List<Int> = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                buildList {
                    LocalDatabase.database().rawQuery(
                        "SELECT conversation_id FROM conversations WHERE left_at IS NULL", null
                    ).use { c -> while (c.moveToNext()) add(c.getInt(0)) }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't load conversation IDs", e)
            emptyList()
        }
    }

    /** Returns my reaction emoji for a target message (if any). */
    suspend fun myReactionFor(conversationId: Int, targetEventId: String, myUserId: Int): String? =
        withContext(Dispatchers.IO) {
            try {
                synchronized(LocalDatabase) {
                    val db = LocalDatabase.database()
                    val msgId = findLocalMessageId(db, conversationId, targetEventId)
                        ?: return@synchronized null
                    db.rawQuery(
                        "SELECT emoji FROM message_reactions WHERE message_id = ? AND reactor_id = ?",
                        arrayOf(msgId.toString(), myUserId.toString())
                    ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
                }
            } catch (_: Exception) {
                null
            }
        }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    private fun loadReactionsMap(
        db: SQLiteDatabase,
        conversationId: Int,
        myUserId: Int,
    ): Map<Long, List<MessageReactionSummary>> {
        val grouped = HashMap<Long, LinkedHashMap<String, Pair<Int, Boolean>>>()
        db.rawQuery(
            """
            SELECT r.message_id, r.emoji, r.reactor_id
              FROM message_reactions r
              JOIN messages m ON m.message_id = r.message_id
             WHERE m.conversation_id = ?
             ORDER BY r.reacted_at
            """.trimIndent(),
            arrayOf(conversationId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val msgId = c.getLong(0)
                val emoji = c.getString(1)
                val isMine = c.getInt(2) == myUserId
                val map = grouped.getOrPut(msgId) { LinkedHashMap() }
                val prev = map[emoji]
                map[emoji] = if (prev == null) 1 to isMine else (prev.first + 1) to (prev.second || isMine)
            }
        }
        return grouped.mapValues { (_, map) ->
            map.map { (emoji, info) -> MessageReactionSummary(emoji, info.first, info.second) }
        }
    }

    private fun findLocalMessageId(db: SQLiteDatabase, conversationId: Int, eventId: String): Long? =
        db.rawQuery(
            "SELECT message_id FROM messages WHERE conversation_id = ? AND event_id = ? LIMIT 1",
            arrayOf(conversationId.toString(), eventId)
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    private fun bumpConversationLastSeq(db: SQLiteDatabase, conversationId: Int, seqNum: Long) {
        db.execSQL(
            "UPDATE conversations SET last_seq = MAX(last_seq, ?) WHERE conversation_id = ?",
            arrayOf<Any>(seqNum, conversationId)
        )
    }

    private fun bumpConversationLastReadSeq(db: SQLiteDatabase, conversationId: Int, seqNum: Long) {
        db.execSQL(
            "UPDATE conversations SET last_read_seq = MAX(last_read_seq, ?) WHERE conversation_id = ?",
            arrayOf<Any>(seqNum, conversationId)
        )
    }

    private fun parseReplyPreview(extraJson: String): String? = try {
        JSONObject(extraJson).optString("reply_preview").takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    internal fun emitChange(conversationId: Int) {
        _changes.tryEmit(conversationId)
        LocalChatStore.notifyChanged()
    }
}

/**
 * Keeps confirmed messages (`seq != null`) strictly in `conversation_seq` order while placing
 * unsent/failed messages (`seq == null`) at their chronological `sentAt` position.
 */
internal fun mergeMessagesChronologically(messages: List<ChatMessage>): List<ChatMessage> {
    val confirmed = ArrayList<ChatMessage>(messages.size)
    val unsent = ArrayList<ChatMessage>()
    for (m in messages) {
        if (m.seq != null) confirmed.add(m) else unsent.add(m)
    }
    if (unsent.isEmpty()) return confirmed
    unsent.sortWith(compareBy<ChatMessage> { it.sentAt }.thenBy { it.localId })
    if (confirmed.isEmpty()) return unsent

    val merged = ArrayList<ChatMessage>(messages.size)
    var uIdx = 0
    var maxConfirmedTime = Long.MIN_VALUE
    for (c in confirmed) {
        if (c.sentAt > maxConfirmedTime) maxConfirmedTime = c.sentAt
        while (
            uIdx < unsent.size &&
            (unsent[uIdx].sentAt < maxConfirmedTime ||
                (unsent[uIdx].sentAt == maxConfirmedTime && unsent[uIdx].localId < c.localId))
        ) {
            merged.add(unsent[uIdx++])
        }
        merged.add(c)
    }
    while (uIdx < unsent.size) {
        merged.add(unsent[uIdx++])
    }
    return merged
}

data class StoredMessageRef(
    val senderId: Int,
    val body: String,
    val isOutgoing: Boolean,
    val isForwarded: Boolean,
    val sentAt: Long,
    val isDeleted: Boolean,
)

data class ReceiptWatermark(
    val conversationId: Int,
    val userId: Int,
    val lastDeliveredSeq: Long,
    val lastSeenSeq: Long,
)

data class IncomingSeenTarget(
    val senderId: Int,
    val eventId: String,
    val seq: Long,
)
