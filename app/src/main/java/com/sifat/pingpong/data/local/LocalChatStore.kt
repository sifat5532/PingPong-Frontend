package com.sifat.pingpong.data.local

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.text.format.DateUtils
import android.util.Log
import com.sifat.pingpong.data.user.UserSummary
import com.sifat.pingpong.ui.model.Chat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Reads/writes the chats in the local SQLite database (users, conversations, conversation_members).
 * Every function runs on Dispatchers.IO. The lock on [LocalDatabase] keeps them from running while
 * LocalDatabase.ensureForUser() closes and reopens the database (login / app start).
 */
object LocalChatStore {

    private const val TAG = "PingPongChatStore"

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits every time the chat list in the database changed, so the UI reloads it. */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    /**
     * Saves the person we just started a direct conversation with, the conversation itself and its
     * two members (me + the peer). Safe to call again for a conversation that already exists:
     * the peer's profile is refreshed, nothing is duplicated, and is_blocked / last_seen_at are kept.
     */
    suspend fun saveDirectConversation(conversationId: Int, myUserId: Int, peer: UserSummary) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val now = System.currentTimeMillis()
                db.beginTransaction()
                try {
                    // 1) the peer -> users table
                    val userValues = ContentValues().apply {
                        put("user_id", peer.userId)
                        put("username", peer.username)
                        put("name", peer.name)
                        put("bio", peer.bio)
                        put("profile_pic", peer.profilePicUrl)
                        put("updated_at", now)
                    }
                    val inserted = db.insertWithOnConflict(
                        "users", null, userValues, SQLiteDatabase.CONFLICT_IGNORE
                    )
                    if (inserted == -1L) { // already known: only refresh the profile fields
                        userValues.remove("user_id")
                        db.update("users", userValues, "user_id = ?", arrayOf(peer.userId.toString()))
                    }

                    // 2) the conversation -> conversations table (the chat list reads this)
                    val conversationValues = ContentValues().apply {
                        put("conversation_id", conversationId)
                        put("type", "direct")
                        put("peer_user_id", peer.userId)
                        put("created_at", now)
                    }
                    db.insertWithOnConflict(
                        "conversations", null, conversationValues, SQLiteDatabase.CONFLICT_IGNORE
                    )

                    // 3) both members -> conversation_members table (receipts are stored here later)
                    for (userId in listOf(myUserId, peer.userId)) {
                        val memberValues = ContentValues().apply {
                            put("conversation_id", conversationId)
                            put("user_id", userId)
                            put("role", "member")
                            put("joined_at", now)
                        }
                        db.insertWithOnConflict(
                            "conversation_members", null, memberValues, SQLiteDatabase.CONFLICT_IGNORE
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            _changes.tryEmit(Unit)
        }
    }

    /** Highest conversation_seq we know for this conversation (0 if unknown). */
    suspend fun lastSeq(conversationId: Int): Int = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                LocalDatabase.database().rawQuery(
                    "SELECT last_seq FROM conversations WHERE conversation_id = ?",
                    arrayOf(conversationId.toString())
                ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't read last_seq", e)
            0
        }
    }

    /** The chat list for the UI: pinned first, then the newest activity first. */
    suspend fun loadChatList(): List<Chat> = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val list = mutableListOf<Chat>()
                db.rawQuery(
                    """
                    SELECT v.conversation_id,        -- 0
                           v.type,                   -- 1
                           v.name,                   -- 2 (group name)
                           u.name,                   -- 3 (the other person's name)
                           v.last_message_id,        -- 4
                           v.last_message_body,      -- 5
                           v.last_message_deleted_at,-- 6
                           v.last_activity_at,       -- 7
                           v.unread_count,           -- 8
                           v.muted_until,            -- 9
                           v.is_pinned,              -- 10
                           u.profile_pic             -- 11 (dp file name)
                      FROM v_chat_list v
                      LEFT JOIN users u ON u.user_id = v.peer_user_id
                     WHERE v.is_archived = 0 AND v.left_at IS NULL
                     ORDER BY v.is_pinned DESC, v.last_activity_at DESC
                    """.trimIndent(),
                    null
                ).use { c ->
                    val now = System.currentTimeMillis()
                    while (c.moveToNext()) {
                        val hasLastMessage = !c.isNull(4)
                        val isGroup = c.getString(1) == "group"
                        val title = (if (isGroup) c.getString(2) else c.getString(3)) ?: "Unknown"
                        val lastText = when {
                            !hasLastMessage -> "No messages yet"
                            !c.isNull(6) -> "This message was deleted"
                            else -> c.getString(5) ?: ""
                        }
                        list.add(
                            Chat(
                                id = c.getInt(0),
                                name = title,
                                lastMessage = lastText,
                                time = if (hasLastMessage) formatTime(c.getLong(7)) else "",
                                unreadCount = c.getInt(8),
                                isMuted = !c.isNull(9) && c.getLong(9) > now,
                                isPinned = c.getInt(10) == 1,
                                profilePic = c.getString(11),
                                // TODO: lastMessageStatus (ticks) comes from the v_message_status view
                            )
                        )
                    }
                }
                list
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't load the chat list", e)
            emptyList()
        }
    }

    private fun formatTime(millis: Long): String {
        val pattern = if (DateUtils.isToday(millis)) "h:mm a" else "MMM d"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
    }
}
