package com.sifat.pingpong.data.local

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.text.format.DateUtils
import android.util.Log
import com.sifat.pingpong.data.chat.GroupMember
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

    // ===== ADD FROM HERE =====
    /** Saves a group I just created: the members, the conversation (type 'group') and the member rows (me = admin). */
    suspend fun saveGroupConversation(
        conversationId: Int,
        myUserId: Int,
        name: String,
        members: List<UserSummary>,
    ) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val now = System.currentTimeMillis()
                db.beginTransaction()
                try {
                    members.forEach { upsertUser(db, it, now) }
                    val conversationValues = ContentValues().apply {
                        put("conversation_id", conversationId)
                        put("type", "group")
                        put("name", name)
                        put("created_by", myUserId)
                        put("created_at", now)
                    }
                    db.insertWithOnConflict(
                        "conversations", null, conversationValues, SQLiteDatabase.CONFLICT_IGNORE
                    )
                    insertMember(db, conversationId, myUserId, "admin", now)
                    members.forEach { insertMember(db, conversationId, it.userId, "member", now) }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            _changes.tryEmit(Unit)
        }
    }

    /** Saves the people the server really added to an existing group. */
    suspend fun addGroupMembers(conversationId: Int, members: List<UserSummary>) {
        if (members.isEmpty()) return
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val now = System.currentTimeMillis()
                db.beginTransaction()
                try {
                    for (member in members) {
                        upsertUser(db, member, now)
                        insertMember(db, conversationId, member.userId, "member", now)
                        // someone who left earlier and was added again
                        db.execSQL(
                            "UPDATE conversation_members SET left_at = NULL " +
                                    "WHERE conversation_id = ? AND user_id = ?",
                            arrayOf<Any>(conversationId, member.userId)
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

    /** User ids that are active members of this conversation (used to grey them out in "Add members"). */
    suspend fun activeMemberIds(conversationId: Int): Set<Int> = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                LocalDatabase.database().rawQuery(
                    "SELECT user_id FROM conversation_members WHERE conversation_id = ? AND left_at IS NULL",
                    arrayOf(conversationId.toString())
                ).use { c -> buildSet { while (c.moveToNext()) add(c.getInt(0)) } }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't read the members", e)
            emptySet()
        }
    }

    // must be called inside synchronized(LocalDatabase) and inside a transaction
    private fun upsertUser(db: SQLiteDatabase, user: UserSummary, now: Long) {
        val values = ContentValues().apply {
            put("user_id", user.userId)
            put("username", user.username)
            put("name", user.name)
            put("bio", user.bio)
            put("profile_pic", user.profilePicUrl)
            put("updated_at", now)
        }
        val inserted = db.insertWithOnConflict("users", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted == -1L) {
            values.remove("user_id")
            db.update("users", values, "user_id = ?", arrayOf(user.userId.toString()))
        }
    }

    private fun insertMember(db: SQLiteDatabase, conversationId: Int, userId: Int, role: String, now: Long) {
        val values = ContentValues().apply {
            put("conversation_id", conversationId)
            put("user_id", userId)
            put("role", role)
            put("joined_at", now)
        }
        db.insertWithOnConflict("conversation_members", null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }
    // ===== ADD UNTIL HERE =====

    // ===== ADD FROM HERE =====
    /**
     * Makes the local copy of a group equal to what the server says (name + members + roles).
     * People who are not in [members] any more are marked as left. Also clears conversations.left_at,
     * so a group I was added to again shows up in the chat list again.
     */
    suspend fun saveGroupSnapshot(
        conversationId: Int,
        name: String,
        createdBy: Int?,
        members: List<GroupMember>,
    ) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val now = System.currentTimeMillis()
                db.beginTransaction()
                try {
                    for (m in members) upsertMemberProfile(db, m, now)

                    val conversationValues = ContentValues().apply {
                        put("conversation_id", conversationId)
                        put("type", "group")
                        put("name", name)
                        if (createdBy != null) put("created_by", createdBy)
                        put("created_at", now)
                    }
                    db.insertWithOnConflict(
                        "conversations", null, conversationValues, SQLiteDatabase.CONFLICT_IGNORE
                    )
                    db.execSQL(
                        "UPDATE conversations SET name = ?, left_at = NULL WHERE conversation_id = ?",
                        arrayOf<Any>(name, conversationId)
                    )

                    // everybody is "left" first, then the people the server listed are brought back
                    db.execSQL(
                        "UPDATE conversation_members SET left_at = ? " +
                                "WHERE conversation_id = ? AND left_at IS NULL",
                        arrayOf<Any>(now, conversationId)
                    )
                    for (m in members) {
                        insertMember(db, conversationId, m.userId, m.role, now)
                        db.execSQL(
                            "UPDATE conversation_members SET role = ?, left_at = NULL " +
                                    "WHERE conversation_id = ? AND user_id = ?",
                            arrayOf<Any>(m.role, conversationId, m.userId)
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

    /** Active members of a group, admins first. */
    suspend fun loadGroupMembers(conversationId: Int): List<GroupMember> = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                val list = mutableListOf<GroupMember>()
                LocalDatabase.database().rawQuery(
                    """
                    SELECT cm.user_id, u.username, u.name, u.profile_pic, cm.role
                      FROM conversation_members cm
                      LEFT JOIN users u ON u.user_id = cm.user_id
                     WHERE cm.conversation_id = ? AND cm.left_at IS NULL
                     ORDER BY (cm.role = 'admin') DESC, cm.joined_at, cm.user_id
                    """.trimIndent(),
                    arrayOf(conversationId.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        list.add(
                            GroupMember(
                                userId = c.getInt(0),
                                username = c.getString(1) ?: "",
                                name = c.getString(2) ?: "",
                                profilePic = c.getString(3),
                                role = c.getString(4) ?: "member",
                            )
                        )
                    }
                }
                list
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't load the group members", e)
            emptyList()
        }
    }

    suspend fun setMemberRole(conversationId: Int, userId: Int, role: String) =
        runSql(
            "UPDATE conversation_members SET role = ? WHERE conversation_id = ? AND user_id = ?",
            role, conversationId, userId
        )

    suspend fun markMemberLeft(conversationId: Int, userId: Int) =
        runSql(
            "UPDATE conversation_members SET left_at = ?, role = 'member' " +
                    "WHERE conversation_id = ? AND user_id = ?",
            System.currentTimeMillis(), conversationId, userId
        )

    /** I left / was removed: the chat stays in the list as read-only (messages stay in the database). */
    suspend fun markConversationLeft(conversationId: Int) =
        runSql(
            "UPDATE conversations SET left_at = ? WHERE conversation_id = ?",
            System.currentTimeMillis(), conversationId
        )

    /** The group was deleted for everyone: members, messages, reactions... go with it (ON DELETE CASCADE). */
    suspend fun deleteConversation(conversationId: Int) =
        runSql("DELETE FROM conversations WHERE conversation_id = ?", conversationId)

    private suspend fun runSql(sql: String, vararg args: Any) {
        withContext(Dispatchers.IO) {
            try {
                synchronized(LocalDatabase) {
                    LocalDatabase.database().execSQL(sql, arrayOf<Any>(*args))
                }
            } catch (e: Exception) {
                Log.e(TAG, "SQL failed: $sql", e)
            }
            _changes.tryEmit(Unit)
        }
    }

    // like upsertUser, but never overwrites the bio (a group member list doesn't contain it)
    private fun upsertMemberProfile(db: SQLiteDatabase, m: GroupMember, now: Long) {
        val values = ContentValues().apply {
            put("user_id", m.userId)
            put("username", m.username)
            put("name", m.name)
            put("profile_pic", m.profilePic)
            put("updated_at", now)
        }
        val inserted = db.insertWithOnConflict("users", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted == -1L) {
            values.remove("user_id")
            db.update("users", values, "user_id = ?", arrayOf(m.userId.toString()))
        }
    }
    // ===== ADD UNTIL HERE =====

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
                            u.profile_pic,            -- 11 (dp file name)
                            v.left_at                 -- 12 (set = I left / was removed)
                       FROM v_chat_list v
                       LEFT JOIN users u ON u.user_id = v.peer_user_id
                      WHERE v.is_archived = 0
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
                                isGroup = isGroup,                 // <-- ADD
                                hasLeft = !c.isNull(12),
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
