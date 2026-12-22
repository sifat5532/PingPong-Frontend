package com.sifat.pingpong.data.chat

import android.content.Context
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.crypto.CryptoManager
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.local.LocalMediaStore
import com.sifat.pingpong.data.local.LocalMessageStore
import com.sifat.pingpong.data.local.ReceiptWatermark
import com.sifat.pingpong.data.media.MediaRepository
import com.sifat.pingpong.data.ws.WebSocketManager
import com.sifat.pingpong.data.ws.WsEvent
import com.sifat.pingpong.data.ws.WsState
import com.sifat.pingpong.notifications.MessageNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

sealed interface SendMessageResult {
    data object Sent : SendMessageResult
    data class Failure(val message: String) : SendMessageResult
}

/**
 * Single owner for sending, receiving, encrypting, decrypting, and syncing messages:
 *  - WS `message:send` (new_message, reply, reaction, forward, delete, edit)
 *  - WS `message:receive` (decrypt, apply, ack AFTER saving, notify if convo not open)
 *  - WS `message:delivered` (update delivered watermark)
 *  - FCM `new_message` / reconnect sweep (`GET /chat/pending-msgs/:id` -> `POST /chat/delete-received-msgs`)
 */
object MessageRepository {

    private const val TAG = "PingPongMessages"
    private const val EVENT_RECEIVE = "message:receive"
    private const val EVENT_DELIVERED = "message:delivered"
    private const val EVENT_SEEN = "message:seen"
    private const val EVENT_RECEIPTS_STATUS = "message:receipts_status"
    private const val EVENT_MEDIA_DELETED = "media:deleted"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val seenMutex = Mutex()
    private var appContext: Context? = null
    private var started = false

    /** Call once in MainActivity.onCreate, BEFORE WebSocketManager.start(). */
    fun start(context: Context) {
        synchronized(this) {
            appContext = context.applicationContext
            if (started) return
            started = true
        }
        scope.launch { WebSocketManager.events.collect { handleWsEvent(it) } }
        scope.launch {
            WebSocketManager.state.collect { state ->
                if (state == WsState.CONNECTED) {
                    syncAllPending()
                }
            }
        }
        // Whenever a conversation finishes opening on the server (initial open, reconnect, or
        // return from background), send any pending seen watermark that wasn't acked yet.
        scope.launch {
            ConversationSession.serverOpenConversationId.collect { openId ->
                if (openId != null && openId > 0) {
                    flushPendingSeen(openId)
                }
            }
        }
    }

    /**
     * Called when a conversation screen opens. Does NOT mark messages as read/seen automatically —
     * only messages actually visible on screen trigger `last_read_seq` and `message:seen`.
     */
    suspend fun onConversationOpened(context: Context, conversationId: Int) {
        syncPendingMessages(context, conversationId)
        flushPendingSeen(conversationId)
    }

    /**
     * Called by ConversationScreen whenever an incoming message with [seqNum] becomes actually
     * visible in the viewport while the app is in the foreground.
     *
     * Advances local `last_read_seq` and sends `message:seen` to the server. Only marks
     * `last_seen_sent_seq` after the server acknowledges `{ seen: true }`.
     */
    suspend fun reportMessageSeen(
        conversationId: Int,
        msgSenderId: Int,
        eventId: String,
        seqNum: Long,
    ) = seenMutex.withLock {
        if (seqNum <= 0L) return@withLock
        if (!ConversationSession.isOpenInForeground(conversationId)) return@withLock

        val (_, lastSeenSent) = LocalMessageStore.readAndSeenSeqs(conversationId)
        if (seqNum <= lastSeenSent) return@withLock

        // Record that the user actually saw this message locally
        LocalMessageStore.markReadUpTo(conversationId, seqNum)

        // Clear notification once caught up with all unread messages
        val ctx = appContext
        if (ctx != null && LocalMessageStore.unreadCount(conversationId) == 0) {
            MessageNotifications.clear(ctx, conversationId)
        }

        // Only send message:seen when this conversation is confirmed open on the active WS
        if (ConversationSession.serverOpenConversationId.value != conversationId) return@withLock

        val response = WebSocketManager.request(
            EVENT_SEEN,
            JSONObject()
                .put("msg_sender_id", msgSenderId)
                .put("event_id", eventId)
                .put("conversation_id", conversationId)
                .put("last_seq_num", seqNum)
        )
        if (response.success && response.data?.optBoolean("seen", false) == true) {
            LocalMessageStore.markSeenSent(conversationId, seqNum)
        }
    }

    /** Re-sends `message:seen` if local `last_read_seq > last_seen_sent_seq` (e.g. after reconnect). */
    suspend fun flushPendingSeen(conversationId: Int) {
        if (!ConversationSession.isOpenInForeground(conversationId)) return
        if (ConversationSession.serverOpenConversationId.value != conversationId) return
        val (lastRead, lastSeenSent) = LocalMessageStore.readAndSeenSeqs(conversationId)
        if (lastRead <= lastSeenSent) return
        val target = LocalMessageStore.latestIncomingUpTo(conversationId, lastRead) ?: return
        if (target.seq <= lastSeenSent) return
        reportMessageSeen(conversationId, target.senderId, target.eventId, target.seq)
    }

    // ---------------------------------------------------------------------------------------
    // Sending: new_message, reply, forward, reaction, edit, delete
    // ---------------------------------------------------------------------------------------

    suspend fun sendNewMessage(conversationId: Int, text: String): SendMessageResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return SendMessageResult.Failure("Message is empty")
        val session = AuthRepository.session.value
            ?: return SendMessageResult.Failure("Not logged in")

        val eventId = UUID.randomUUID().toString()
        val sentAt = System.currentTimeMillis()
        LocalMessageStore.saveOutgoingMessage(
            eventId = eventId,
            conversationId = conversationId,
            senderId = session.userId,
            senderDeviceId = session.deviceId,
            body = trimmed,
            replyToEventId = null,
            replyPreview = null,
            isForwarded = false,
            sentAt = sentAt,
        )
        val payload = EncryptedMessagePayload(
            type = MessageEventType.NEW_MESSAGE,
            message = trimmed,
            sentAt = sentAt,
        )
        return encryptAndSendVisible(conversationId, eventId, payload, useTempOpen = false)
    }

    suspend fun sendReply(
        conversationId: Int,
        text: String,
        replyTo: ChatMessage,
    ): SendMessageResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return SendMessageResult.Failure("Message is empty")
        val session = AuthRepository.session.value
            ?: return SendMessageResult.Failure("Not logged in")

        val eventId = UUID.randomUUID().toString()
        val sentAt = System.currentTimeMillis()
        val preview = (if (replyTo.isDeleted) "This message was deleted"
        else replyTo.body.ifBlank { "📎 Attachment" }).take(120)
        LocalMessageStore.saveOutgoingMessage(
            eventId = eventId,
            conversationId = conversationId,
            senderId = session.userId,
            senderDeviceId = session.deviceId,
            body = trimmed,
            replyToEventId = replyTo.eventId,
            replyPreview = preview,
            isForwarded = false,
            sentAt = sentAt,
        )
        val payload = EncryptedMessagePayload(
            type = MessageEventType.REPLY,
            onMessage = replyTo.eventId,
            message = trimmed,
            replyPreview = preview,
            sentAt = sentAt,
        )
        return encryptAndSendVisible(conversationId, eventId, payload, useTempOpen = false)
    }

    /**
     * Forwards [text] into [targetConversationId].
     * Uses [ConversationSession.withTemporaryOpen] so forwarding works even when the user is
     * currently viewing a different conversation (backend requires target convo to be open).
     */
    suspend fun sendForward(targetConversationId: Int, text: String): SendMessageResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return SendMessageResult.Failure("Cannot forward an empty message")
        val session = AuthRepository.session.value
            ?: return SendMessageResult.Failure("Not logged in")

        val eventId = UUID.randomUUID().toString()
        val sentAt = System.currentTimeMillis()
        LocalMessageStore.saveOutgoingMessage(
            eventId = eventId,
            conversationId = targetConversationId,
            senderId = session.userId,
            senderDeviceId = session.deviceId,
            body = trimmed,
            replyToEventId = null,
            replyPreview = null,
            isForwarded = true,
            sentAt = sentAt,
        )
        val payload = EncryptedMessagePayload(
            type = MessageEventType.FORWARD,
            message = trimmed,
            isForwarded = true,
            sentAt = sentAt,
        )
        return encryptAndSendVisible(targetConversationId, eventId, payload, useTempOpen = true)
    }

    /** Toggles or sets a reaction emoji on [targetEventId]. Tapping the same emoji removes it. */
    suspend fun sendReaction(conversationId: Int, targetEventId: String, emoji: String): SendMessageResult {
        val session = AuthRepository.session.value
            ?: return SendMessageResult.Failure("Not logged in")
        val current = LocalMessageStore.myReactionFor(conversationId, targetEventId, session.userId)
        val finalEmoji = if (current == emoji) "" else emoji
        val now = System.currentTimeMillis()

        // Optimistically update locally
        LocalMessageStore.applyReaction(
            conversationId = conversationId,
            targetEventId = targetEventId,
            reactorId = session.userId,
            emoji = finalEmoji,
            reactionSeq = null,
            reactedAt = now,
        )
        val eventId = UUID.randomUUID().toString()
        val payload = EncryptedMessagePayload(
            type = MessageEventType.REACTION,
            onMessage = targetEventId,
            message = finalEmoji,
            sentAt = now,
        )
        val result = encryptAndSendRaw(conversationId, eventId, payload, useTempOpen = false)
        return when {
            result.sent -> SendMessageResult.Sent
            else -> SendMessageResult.Failure(result.error ?: "Couldn't send reaction")
        }
    }

    /** Edits an outgoing message if it is still within the 10-minute edit window. */
    suspend fun sendEdit(
        conversationId: Int,
        targetEventId: String,
        newText: String,
    ): SendMessageResult {
        val trimmed = newText.trim()
        if (trimmed.isEmpty()) return SendMessageResult.Failure("Message cannot be empty")
        val session = AuthRepository.session.value
            ?: return SendMessageResult.Failure("Not logged in")
        val ref = LocalMessageStore.findMessageByEventId(conversationId, targetEventId)
            ?: return SendMessageResult.Failure("Message not found")
        val now = System.currentTimeMillis()
        if (!ref.isOutgoing || ref.isDeleted || ref.isForwarded) {
            return SendMessageResult.Failure("This message can't be edited")
        }
        if (now - ref.sentAt > MessageEventType.EDIT_WINDOW_MS) {
            return SendMessageResult.Failure("Messages can only be edited within 10 minutes")
        }

        val eventId = UUID.randomUUID().toString()
        val payload = EncryptedMessagePayload(
            type = MessageEventType.EDIT,
            onMessage = targetEventId,
            message = trimmed,
            sentAt = now,
        )
        val result = encryptAndSendRaw(conversationId, eventId, payload, useTempOpen = false)
        if (!result.sent) return SendMessageResult.Failure(result.error ?: "Couldn't edit message")

        LocalMessageStore.applyEdit(
            conversationId = conversationId,
            targetEventId = targetEventId,
            senderId = session.userId,
            newBody = trimmed,
            editSeq = result.seqNum,
            editedAt = now,
        )
        return SendMessageResult.Sent
    }

    /** Deletes an outgoing message for everyone, including its files on the server. */
    suspend fun sendDeleteForEveryone(conversationId: Int, targetEventId: String): SendMessageResult {
        val session = AuthRepository.session.value
            ?: return SendMessageResult.Failure("Not logged in")
        val ref = LocalMessageStore.findMessageByEventId(conversationId, targetEventId)
            ?: return SendMessageResult.Failure("Message not found")
        if (!ref.isOutgoing) {
            return SendMessageResult.Failure("You can only delete your own messages for everyone")
        }
        // read BEFORE applyDeleteForEveryone, which removes the attachment rows
        val mediaIds = LocalMediaStore.forMessage(conversationId, targetEventId).mapNotNull { it.remoteId }

        val now = System.currentTimeMillis()
        val eventId = UUID.randomUUID().toString()
        val payload = EncryptedMessagePayload(
            type = MessageEventType.DELETE,
            onMessage = targetEventId,
            message = "",
            sentAt = now,
        )
        val result = encryptAndSendRaw(conversationId, eventId, payload, useTempOpen = false)
        if (!result.sent) return SendMessageResult.Failure(result.error ?: "Couldn't delete message")

        // only after the delete message is sent, so nobody is left with a message whose file is gone
        MediaRepository.deleteFromServer(mediaIds)

        LocalMessageStore.applyDeleteForEveryone(
            conversationId = conversationId,
            targetEventId = targetEventId,
            senderId = session.userId,
            deleteSeq = result.seqNum,
            deletedAt = now,
        )
        return SendMessageResult.Sent
    }

    /** Deletes a message locally only ("Delete for me"). */
    suspend fun deleteForMe(conversationId: Int, eventId: String) {
        LocalMessageStore.deleteForMe(conversationId, eventId)
    }

    /** Retries a failed outgoing visible message (re-encrypts for current devices). */
    suspend fun retryMessage(conversationId: Int, eventId: String): SendMessageResult {
        val ref = LocalMessageStore.findMessageByEventId(conversationId, eventId)
            ?: return SendMessageResult.Failure("Message not found")
        val context = appContext
        if (context != null && LocalMediaStore.forMessage(conversationId, eventId).isNotEmpty()) {
            return MediaRepository.retry(context, conversationId, eventId)
        }
        LocalMessageStore.markMessageSending(eventId, conversationId)
        val payload = EncryptedMessagePayload(
            type = if (ref.isForwarded) MessageEventType.FORWARD else MessageEventType.NEW_MESSAGE,
            message = ref.body,
            isForwarded = ref.isForwarded,
            sentAt = ref.sentAt,
        )
        return encryptAndSendVisible(conversationId, eventId, payload, useTempOpen = false)
    }

    /** Used by MediaRepository after the upload. Temp-open: the user may have left the chat meanwhile. */
    internal suspend fun sendMediaPayload(
        conversationId: Int,
        eventId: String,
        payload: EncryptedMessagePayload,
    ): SendMessageResult = encryptAndSendVisible(conversationId, eventId, payload, useTempOpen = true)

    // ---------------------------------------------------------------------------------------
    // Incoming WS events
    // ---------------------------------------------------------------------------------------

    private suspend fun handleWsEvent(event: WsEvent) {
        val data = event.data ?: return
        try {
            when (event.event) {
                EVENT_RECEIVE -> {
                    val outcome = processIncomingPayload(data)
                    if (outcome.ackable && event.ackId != null) {
                        WebSocketManager.ack(event.ackId)
                    }
                    val ctx = appContext
                    if (outcome.shouldNotify && ctx != null) {
                        val conversationId = data.optInt("conversation_id", -1)
                        if (conversationId > 0) {
                            MessageNotifications.showForConversation(ctx, conversationId)
                        }
                    }
                }
                EVENT_MEDIA_DELETED -> {
                    // nothing to store: the encrypted "delete" message removes the local files
                    event.ackId?.let { WebSocketManager.ack(it) }
                }
                EVENT_DELIVERED -> {
                    val conversationId = data.optInt("conversation_id", -1)
                    val userId = data.optInt("user_id", -1)
                    val seqNum = data.optLong("conversation_seq", -1L)
                    if (conversationId > 0 && userId > 0 && seqNum > 0L) {
                        LocalMessageStore.updateLastDeliveredSeq(conversationId, userId, seqNum)
                    }
                }
                EVENT_SEEN -> {
                    val conversationId = data.optInt("conversation_id", -1)
                    val userId = data.optInt("user_id", -1)
                    val lastSeqNum = data.optLong("last_seq_num", -1L)
                    val handled = if (conversationId > 0 && userId > 0 && lastSeqNum > 0L) {
                        LocalMessageStore.updateLastSeenSeq(conversationId, userId, lastSeqNum)
                        true
                    } else false
                    if (handled && event.ackId != null) {
                        WebSocketManager.ack(event.ackId)
                    }
                }
                EVENT_RECEIPTS_STATUS -> {
                    val arr = data.optJSONArray("receipts") ?: return
                    val list = buildList {
                        for (i in 0 until arr.length()) {
                            val r = arr.optJSONObject(i) ?: continue
                            val convId = r.optInt("conversation_id", -1)
                            val userId = r.optInt("user_id", -1)
                            if (convId > 0 && userId > 0) {
                                add(
                                    ReceiptWatermark(
                                        conversationId = convId,
                                        userId = userId,
                                        lastDeliveredSeq = r.optLong("last_delivered_msg_seq_num", 0L),
                                        lastSeenSeq = r.optLong("last_seen_msg_seq_num", 0L),
                                    )
                                )
                            }
                        }
                    }
                    LocalMessageStore.applyReceiptsStatus(list)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling WS event ${event.event}", e)
        }
    }

    // ---------------------------------------------------------------------------------------
    // FCM / HTTP pending sync
    // ---------------------------------------------------------------------------------------

    suspend fun syncAllPending() {
        val ctx = appContext ?: return
        for (conversationId in LocalMessageStore.activeConversationIds()) {
            syncPendingMessages(ctx, conversationId)
        }
    }

    suspend fun syncPendingMessages(context: Context, conversationId: Int): Boolean =
        syncMutex.withLock {
            val response = try {
                AuthRepository.callWithAuth { s ->
                    MessageApi.getPendingMessages(s.accessToken, conversationId)
                }
            } catch (e: IOException) {
                Log.w(TAG, "Pending fetch failed for conversation $conversationId", e)
                return@withLock false
            } ?: return@withLock false

            if (!response.isSuccess) {
                Log.w(TAG, "Pending fetch returned ${response.status} for $conversationId")
                return@withLock false
            }
            val arr = response.body?.optJSONArray("data") ?: return@withLock true
            if (arr.length() == 0) return@withLock true

            var maxSeq = 0L
            var shouldNotify = false
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val seq = item.optLong("conversation_seq", 0L)
                val outcome = processIncomingPayload(item)
                if (outcome.ackable && seq > maxSeq) maxSeq = seq
                if (outcome.shouldNotify) shouldNotify = true
            }

            if (maxSeq > 0L) {
                try {
                    AuthRepository.callWithAuth { s ->
                        MessageApi.deleteReceivedMessages(s.accessToken, conversationId, maxSeq)
                    }
                } catch (e: IOException) {
                    Log.w(TAG, "delete-received-msgs failed for $conversationId", e)
                }
            }
            if (shouldNotify) {
                MessageNotifications.showForConversation(context, conversationId)
            }
            true
        }

    // ---------------------------------------------------------------------------------------
    // Core decrypt & apply
    // ---------------------------------------------------------------------------------------

    private data class ProcessOutcome(val ackable: Boolean, val shouldNotify: Boolean)

    private suspend fun processIncomingPayload(data: JSONObject): ProcessOutcome {
        val session = AuthRepository.session.value ?: return ProcessOutcome(false, false)
        val eventId = data.optString("event_id").takeIf { it.isNotBlank() }
            ?: return ProcessOutcome(true, false)
        val conversationId = data.optInt("conversation_id", -1)
        val senderId = data.optInt("sender_id", -1)
        val senderDeviceId = data.optInt("sender_device_id", -1)
        val ciphertext = data.optString("ciphertext").takeIf { it.isNotBlank() }
            ?: return ProcessOutcome(true, false)
        val seqNum = data.optLong("conversation_seq", -1L)
        if (conversationId <= 0 || senderId <= 0 || senderDeviceId <= 0 || seqNum <= 0L) {
            return ProcessOutcome(true, false)
        }

        // Look up sender device public key (refresh participants once if unknown)
        var senderPubKey = LocalMessageStore.devicePublicKey(senderDeviceId, senderId)
        if (senderPubKey == null) {
            fetchAndSaveParticipants(conversationId, session.userId)
            senderPubKey = LocalMessageStore.devicePublicKey(senderDeviceId, senderId)
        }
        if (senderPubKey == null) {
            Log.w(TAG, "Unknown sender device $senderDeviceId (user $senderId); cannot decrypt")
            // Still return ackable=false? Wait: if it's a legacy/revoked device, keep un-acked
            // so retry can succeed once device list arrives; avoid infinite loop only if revoked.
            return ProcessOutcome(false, false)
        }

        val plaintext = CryptoManager.decryptFromDevice(ciphertext, senderPubKey)
        if (plaintext == null) {
            Log.w(TAG, "Failed to decrypt message $eventId from device $senderDeviceId")
            return ProcessOutcome(true, false) // avoid stuck queue for unreadable legacy/bad ciphertext
        }

        val payload = EncryptedMessagePayload.fromJson(plaintext)
            ?: return ProcessOutcome(true, false)

        val isOpen = ConversationSession.isOpenInForeground(conversationId)
        val isFromOther = senderId != session.userId

        return when (payload.type) {
            MessageEventType.NEW_MESSAGE,
            MessageEventType.REPLY,
            MessageEventType.FORWARD -> {
                val inserted = LocalMessageStore.saveIncomingMessage(
                    eventId = eventId,
                    conversationId = conversationId,
                    seqNum = seqNum,
                    senderId = senderId,
                    senderDeviceId = senderDeviceId,
                    myUserId = session.userId,
                    body = payload.message,
                    replyToEventId = payload.onMessage,
                    replyPreview = payload.replyPreview,
                    isForwarded = payload.isForwarded,
                    sentAt = payload.sentAt,
                    markRead = false, // true seen: only marked when actually visible in viewport
                )
                ProcessOutcome(ackable = true, shouldNotify = inserted && isFromOther && !isOpen)
            }
            MessageEventType.MEDIA -> {
                val inserted = LocalMessageStore.saveIncomingMessage(
                    eventId = eventId,
                    conversationId = conversationId,
                    seqNum = seqNum,
                    senderId = senderId,
                    senderDeviceId = senderDeviceId,
                    myUserId = session.userId,
                    body = payload.message,
                    replyToEventId = null,
                    replyPreview = null,
                    isForwarded = payload.isForwarded,
                    sentAt = payload.sentAt,
                    markRead = false,
                )
                LocalMediaStore.insert(
                    conversationId, eventId, senderId, MediaRepository.toAttachments(payload.attachments)
                )
                ProcessOutcome(ackable = true, shouldNotify = inserted && isFromOther && !isOpen)
            }
            MessageEventType.REACTION -> {
                val targetId = payload.onMessage
                if (!targetId.isNullOrBlank()) {
                    LocalMessageStore.applyReaction(
                        conversationId = conversationId,
                        targetEventId = targetId,
                        reactorId = senderId,
                        emoji = payload.message,
                        reactionSeq = seqNum,
                        reactedAt = payload.sentAt,
                    )
                }
                ProcessOutcome(ackable = true, shouldNotify = false)
            }
            MessageEventType.EDIT -> {
                val targetId = payload.onMessage
                if (!targetId.isNullOrBlank()) {
                    LocalMessageStore.applyEdit(
                        conversationId = conversationId,
                        targetEventId = targetId,
                        senderId = senderId,
                        newBody = payload.message,
                        editSeq = seqNum,
                        editedAt = payload.sentAt,
                    )
                }
                ProcessOutcome(ackable = true, shouldNotify = false)
            }
            MessageEventType.DELETE -> {
                val targetId = payload.onMessage
                if (!targetId.isNullOrBlank()) {
                    LocalMessageStore.applyDeleteForEveryone(
                        conversationId = conversationId,
                        targetEventId = targetId,
                        senderId = senderId,
                        deleteSeq = seqNum,
                        deletedAt = payload.sentAt,
                    )
                }
                ProcessOutcome(ackable = true, shouldNotify = false)
            }
            else -> ProcessOutcome(ackable = true, shouldNotify = false)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Core encrypt & send
    // ---------------------------------------------------------------------------------------

    private data class RawSendResult(
        val sent: Boolean,
        val seqNum: Long? = null,
        val error: String? = null,
    )

    private suspend fun encryptAndSendVisible(
        conversationId: Int,
        eventId: String,
        payload: EncryptedMessagePayload,
        useTempOpen: Boolean,
    ): SendMessageResult {
        val result = encryptAndSendRaw(conversationId, eventId, payload, useTempOpen)
        return if (result.sent && result.seqNum != null) {
            LocalMessageStore.markMessageSent(eventId, conversationId, result.seqNum)
            SendMessageResult.Sent
        } else {
            LocalMessageStore.markMessageFailed(eventId, conversationId)
            SendMessageResult.Failure(result.error ?: "Couldn't send message")
        }
    }

    private suspend fun encryptAndSendRaw(
        conversationId: Int,
        eventId: String,
        payload: EncryptedMessagePayload,
        useTempOpen: Boolean,
    ): RawSendResult = withContext(Dispatchers.IO) {
        val session = AuthRepository.session.value
            ?: return@withContext RawSendResult(false, error = "Not logged in")

        // Ensure we have recipient devices (refresh from server once if empty)
        var devices = LocalMessageStore.recipientDevicesFor(conversationId, session.deviceId)
        if (devices.isEmpty()) {
            fetchAndSaveParticipants(conversationId, session.userId)
            devices = LocalMessageStore.recipientDevicesFor(conversationId, session.deviceId)
        }
        if (devices.isEmpty()) {
            return@withContext RawSendResult(false, error = "No recipient devices found")
        }

        val plaintextJson = payload.toJson().toString()
        val recipientsArray = JSONArray()
        for (device in devices) {
            val cipher = CryptoManager.encryptForDevice(plaintextJson, device.publicKey) ?: continue
            recipientsArray.put(
                JSONObject()
                    .put("recipient_device_id", device.deviceId)
                    .put("ciphertext", cipher)
            )
        }
        if (recipientsArray.length() == 0) {
            return@withContext RawSendResult(
                false,
                error = "Recipient has no compatible encryption key. Ask them to log in again."
            )
        }

        val body = JSONObject()
            .put("event_id", eventId)
            .put("conversation_id", conversationId)
            .put("recipients", recipientsArray)

        val wsResult = if (useTempOpen) {
            ConversationSession.withTemporaryOpen(conversationId) {
                WebSocketManager.request("message:send", body)
            }.getOrElse {
                return@withContext RawSendResult(false, error = it.message ?: "Not connected")
            }
        } else {
            WebSocketManager.request("message:send", body)
        }

        if (!wsResult.success) {
            return@withContext RawSendResult(false, error = wsResult.error ?: "Couldn't send message")
        }
        val data = wsResult.data ?: return@withContext RawSendResult(false, error = "Unexpected server response")
        if (!data.optBoolean("sent", false)) {
            return@withContext RawSendResult(
                false,
                error = data.optString("message").takeIf { it.isNotBlank() } ?: "Couldn't send message"
            )
        }
        val seq = data.optLong("seq_num", -1L).takeIf { it > 0L }
        RawSendResult(true, seqNum = seq)
    }

    private suspend fun fetchAndSaveParticipants(conversationId: Int, myUserId: Int) {
        val response = try {
            AuthRepository.callWithAuth { s ->
                ConversationSyncApi.getParticipants(s.accessToken, conversationId)
            }
        } catch (_: IOException) {
            return
        } ?: return
        if (!response.isSuccess) return
        val data = response.body?.optJSONObject("data") ?: return
        val header = LocalChatStore.loadConversationHeader(conversationId) ?: return
        try {
            LocalChatStore.saveConversationInfo(
                myUserId,
                header.copy(
                    users = ConversationInfoParser.users(data.getJSONArray("users")),
                    devices = ConversationInfoParser.devices(data.getJSONArray("devices")),
                )
            )
        } catch (_: JSONException) {
            // ignore malformed response
        }
    }
}
