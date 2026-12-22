package com.sifat.pingpong.data.local

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.text.format.DateUtils
import android.util.Log
import com.sifat.pingpong.data.chat.GroupMember
import com.sifat.pingpong.data.chat.ConversationInfo      // <-- ADD
import com.sifat.pingpong.data.chat.SyncConversation      // <-- ADD
import com.sifat.pingpong.data.chat.SyncUser              // <-- ADD
import com.sifat.pingpong.data.chat.InfoDevice
import com.sifat.pingpong.data.user.UserSummary
import com.sifat.pingpong.ui.model.Chat
import com.sifat.pingpong.ui.model.MessageStatus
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

    /** Triggers a chat list reload (called by LocalMessageStore after message updates). */
    fun notifyChanged() {
        _changes.tryEmit(Unit)
    }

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
     * Stores the result of GET /conversations: users, conversations and members.
     * Safe to run again over existing data: nothing is duplicated, and local-only fields
     * (last_seq, pin, archive, draft, is_blocked, ...) are kept. Receipt watermarks only move forward.
     * The last statement remembers that this device id is synced (see [syncedDeviceId]).
     */
    suspend fun saveConversationSync(
        myUserId: Int,
        deviceId: Int,
        users: List<SyncUser>,
        conversations: List<SyncConversation>,
        devices: List<InfoDevice>? = null, // null = the server didn't send devices: leave user_devices alone
    ) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val now = System.currentTimeMillis()
                db.beginTransaction()
                try {
                    // 1) every user that appears in a member list (me included)
                    for (u in users) {
                        val values = ContentValues().apply {
                            put("user_id", u.userId)
                            put("username", u.username)
                            put("name", u.name)
                            put("bio", u.bio)
                            put("profile_pic", u.profilePic)
                            put("updated_at", now)
                        }
                        val inserted = db.insertWithOnConflict("users", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                        if (inserted == -1L) {
                            values.remove("user_id")
                            db.update("users", values, "user_id = ?", arrayOf(u.userId.toString()))
                        }
                    }

                    for (c in conversations) {
                        // direct chat: the peer is the member who is not me
                        val peerId: Int? =
                            if (c.type == "direct") c.members.firstOrNull { it.userId != myUserId }?.userId else null

                        // 2) the conversation (insert if new, otherwise refresh the server-owned fields)
                        val conversationValues = ContentValues().apply {
                            put("conversation_id", c.conversationId)
                            put("type", c.type)
                            put("peer_user_id", peerId)
                            put("name", c.name)
                            put("picture_url", c.pictureUrl)
                            put("created_by", c.createdBy)
                            put("created_at", c.createdAt ?: now)
                        }
                        db.insertWithOnConflict(
                            "conversations", null, conversationValues, SQLiteDatabase.CONFLICT_IGNORE
                        )
                        db.execSQL(
                            "UPDATE conversations SET type = ?, peer_user_id = ?, name = ?, picture_url = ?, " +
                                    "created_by = ?, muted_until = ?, left_at = NULL, " +
                                    "last_read_seq = MAX(last_read_seq, ?), " +
                                    "last_seen_sent_seq = MAX(last_seen_sent_seq, ?) " +
                                    "WHERE conversation_id = ?",
                            arrayOf<Any?>(
                                c.type, peerId, c.name, c.pictureUrl, c.createdBy, c.mutedUntil,
                                c.myLastSeenSeq, c.myLastSeenSeq, c.conversationId
                            )
                        )

                        // 3) every member row with its receipt watermarks
                        for (m in c.members) {
                            val memberValues = ContentValues().apply {
                                put("conversation_id", c.conversationId)
                                put("user_id", m.userId)
                                put("role", m.role)
                                put("joined_at", m.joinedAt)
                            }
                            db.insertWithOnConflict(
                                "conversation_members", null, memberValues, SQLiteDatabase.CONFLICT_IGNORE
                            )
                            db.execSQL(
                                "UPDATE conversation_members SET role = ?, joined_at = ?, left_at = ?, " +
                                        "last_delivered_seq = MAX(last_delivered_seq, ?), " +
                                        "last_seen_seq = MAX(last_seen_seq, ?) " +
                                        "WHERE conversation_id = ? AND user_id = ?",
                                arrayOf<Any?>(
                                    m.role, m.joinedAt, m.leftAt, m.lastDeliveredSeq, m.lastSeenSeq,
                                    c.conversationId, m.userId
                                )
                            )
                        }

                        // the server lists active members only: anybody else left / was removed
                        // while the app was closed
                        if (c.members.isNotEmpty()) {
                            val listed = c.members.map { it.userId }
                            db.execSQL(
                                "UPDATE conversation_members SET left_at = ?, role = 'member' " +
                                        "WHERE conversation_id = ? AND left_at IS NULL " +
                                        "AND user_id NOT IN (${placeholders(listed.size)})",
                                arrayOf<Any?>(now, c.conversationId, *listed.toTypedArray())
                            )
                        }
                    }

                    // 3b) active devices of the members (+ my other devices): listed = active,
                    // every other device is marked revoked (kept as a row, so a late
                    // "device:new" can't bring back a logged-out device)
                    if (devices != null) {
                        for (d in devices) {
                            val deviceValues = ContentValues().apply {
                                put("device_id", d.deviceId)
                                put("user_id", d.userId)
                                put("public_key", d.publicKey)
                                put("device_name", d.deviceName)
                                put("platform", d.platform)
                                put("is_revoked", 0)
                                put("fetched_at", now)
                            }
                            db.insertWithOnConflict("user_devices", null, deviceValues, SQLiteDatabase.CONFLICT_IGNORE)
                            db.execSQL(
                                "UPDATE user_devices SET user_id = ?, public_key = ?, device_name = ?, " +
                                        "platform = ?, is_revoked = 0, fetched_at = ? WHERE device_id = ?",
                                arrayOf<Any?>(d.userId, d.publicKey, d.deviceName, d.platform, now, d.deviceId)
                            )
                        }
                        val deviceIds = devices.map { it.deviceId }
                        if (deviceIds.isEmpty()) {
                            db.execSQL(
                                "UPDATE user_devices SET is_revoked = 1, fetched_at = ? WHERE is_revoked = 0",
                                arrayOf<Any>(now)
                            )
                        } else {
                            db.execSQL(
                                "UPDATE user_devices SET is_revoked = 1, fetched_at = ? " +
                                        "WHERE is_revoked = 0 AND device_id NOT IN (${placeholders(deviceIds.size)})",
                                arrayOf<Any?>(now, *deviceIds.toTypedArray())
                            )
                        }
                    }

                    // 4) this device id is synced
                    db.execSQL(
                        "INSERT OR REPLACE INTO kv (key, value) VALUES ('conversations_synced_device', ?)",
                        arrayOf<Any>(deviceId.toString())
                    )
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            _changes.tryEmit(Unit)
        }
    }

    /** The device id the last successful conversation sync was done for (null = never). */
    suspend fun syncedDeviceId(): Int? = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                LocalDatabase.database().rawQuery(
                    "SELECT value FROM kv WHERE key = 'conversations_synced_device'", null
                ).use { c -> if (c.moveToFirst()) c.getString(0)?.toIntOrNull() else null }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't read the sync flag", e)
            null
        }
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
        pictureUrl: String? = null,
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
                        "UPDATE conversations SET name = ?, picture_url = ?, left_at = NULL WHERE conversation_id = ?",
                        arrayOf<Any?>(name, pictureUrl, conversationId)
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

    /** Name + dp of the given users from the local users table (users that are unknown are missing from the map). */
    suspend fun loadAvatarInfo(userIds: Collection<Int>): Map<Int, AvatarInfo> = withContext(Dispatchers.IO) {
        if (userIds.isEmpty()) return@withContext emptyMap()
        try {
            synchronized(LocalDatabase) {
                val map = mutableMapOf<Int, AvatarInfo>()
                LocalDatabase.database().rawQuery(
                    "SELECT user_id, name, profile_pic FROM users WHERE user_id IN (${placeholders(userIds.size)})",
                    userIds.map { it.toString() }.toTypedArray()
                ).use { c ->
                    while (c.moveToNext()) {
                        map[c.getInt(0)] = AvatarInfo(name = c.getString(1) ?: "?", pic = c.getString(2))
                    }
                }
                map
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't load the avatars", e)
            emptyMap()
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

    /** Group photo file name (with ?v=...) of a group, null = none. */
    suspend fun loadGroupPicture(conversationId: Int): String? = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                LocalDatabase.database().rawQuery(
                    "SELECT picture_url FROM conversations WHERE conversation_id = ?",
                    arrayOf(conversationId.toString())
                ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't read the group picture", e)
            null
        }
    }

    suspend fun setGroupPicture(conversationId: Int, pictureUrl: String) =
        runSql("UPDATE conversations SET picture_url = ? WHERE conversation_id = ?", pictureUrl, conversationId)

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

    // ===== ADD FROM HERE =====
/**
 * Stores a 'convoparticipants:info' (conversation, members, users, devices). Safe to run again
 * and for things the database already knows (same conversation, same users, same devices):
 * everything is inserted-or-refreshed, local-only fields (last_seq, pin, draft, is_blocked...)
 * and receipt watermarks are kept.
 *
 * If [ConversationInfo.users] is empty (FCM push, before the HTTP call) only the conversation
 * row is saved. Otherwise it also makes the members and the devices of those members equal to
 * what the server says (members who are not listed = left, devices not listed = revoked).
 *
 * @return true when this conversation is new for me (not in the database yet, or I had left it).
 */
suspend fun saveConversationInfo(myUserId: Int, info: ConversationInfo): Boolean {
    val brandNew = withContext(Dispatchers.IO) {
        synchronized(LocalDatabase) {
            val db = LocalDatabase.database()
            val now = System.currentTimeMillis()
            val full = info.users.isNotEmpty()
            db.beginTransaction()
            try {
                val isNew = isNewForMe(db, info.conversationId)

                // 1) users (new ones are inserted, known ones refreshed; is_blocked/last_seen_at kept)
                for (u in info.users) {
                    val values = ContentValues().apply {
                        put("user_id", u.userId)
                        put("username", u.username)
                        put("name", u.name)
                        put("bio", u.bio)
                        put("profile_pic", u.profilePic)
                        put("updated_at", now)
                    }
                    val inserted = db.insertWithOnConflict("users", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                    if (inserted == -1L) {
                        values.remove("user_id")
                        db.update("users", values, "user_id = ?", arrayOf(u.userId.toString()))
                    }
                }

                // 2) the conversation row
                val peerId: Int? = when {
                    info.type != "direct" -> null
                    full -> info.users.firstOrNull { it.userId != myUserId }?.userId
                    else -> info.creatorId?.takeIf { it != myUserId } // push only: the creator is my peer
                }
                val createdBy: Int? = if (info.type == "group") info.creatorId else null
                val conversationValues = ContentValues().apply {
                    put("conversation_id", info.conversationId)
                    put("type", info.type)
                    put("peer_user_id", peerId)
                    put("name", info.name)
                    put("created_by", createdBy)
                    put("created_at", now)
                }
                db.insertWithOnConflict("conversations", null, conversationValues, SQLiteDatabase.CONFLICT_IGNORE)
                db.execSQL(
                    "UPDATE conversations SET type = ?, peer_user_id = COALESCE(?, peer_user_id), " +
                            "name = COALESCE(?, name), created_by = COALESCE(?, created_by), left_at = NULL " +
                            "WHERE conversation_id = ?",
                    arrayOf<Any?>(info.type, peerId, info.name, createdBy, info.conversationId)
                )

                if (full) {
                    // 3) members
                    for (u in info.users) {
                        val memberValues = ContentValues().apply {
                            put("conversation_id", info.conversationId)
                            put("user_id", u.userId)
                            put("role", u.role)
                            put("joined_at", u.joinedAt)
                        }
                        db.insertWithOnConflict(
                            "conversation_members", null, memberValues, SQLiteDatabase.CONFLICT_IGNORE
                        )
                        db.execSQL(
                            "UPDATE conversation_members SET role = ?, joined_at = COALESCE(?, joined_at), " +
                                    "left_at = NULL WHERE conversation_id = ? AND user_id = ?",
                            arrayOf<Any?>(u.role, u.joinedAt, info.conversationId, u.userId)
                        )
                    }
                    // the server lists active members only: anybody else is gone
                    val userIds = info.users.map { it.userId }
                    db.execSQL(
                        "UPDATE conversation_members SET left_at = ?, role = 'member' " +
                                "WHERE conversation_id = ? AND left_at IS NULL " +
                                "AND user_id NOT IN (${placeholders(userIds.size)})",
                        arrayOf<Any?>(now, info.conversationId, *userIds.toTypedArray())
                    )

                    // 4) devices (insert new, refresh known ones, un-revoke a device that is listed again)
                    for (d in info.devices) {
                        val deviceValues = ContentValues().apply {
                            put("device_id", d.deviceId)
                            put("user_id", d.userId)
                            put("public_key", d.publicKey)
                            put("device_name", d.deviceName)
                            put("platform", d.platform)
                            put("is_revoked", 0)
                            put("fetched_at", now)
                        }
                        db.insertWithOnConflict("user_devices", null, deviceValues, SQLiteDatabase.CONFLICT_IGNORE)
                        db.execSQL(
                            "UPDATE user_devices SET user_id = ?, public_key = ?, device_name = ?, platform = ?, " +
                                    "is_revoked = 0, fetched_at = ? WHERE device_id = ?",
                            arrayOf<Any?>(d.userId, d.publicKey, d.deviceName, d.platform, now, d.deviceId)
                        )
                    }
                    // a device of these users that the server doesn't list any more is logged out
                    val deviceIds = info.devices.map { it.deviceId }
                    val revoke = StringBuilder(
                        "UPDATE user_devices SET is_revoked = 1, fetched_at = ? " +
                                "WHERE is_revoked = 0 AND user_id IN (${placeholders(userIds.size)})"
                    )
                    if (deviceIds.isNotEmpty()) {
                        revoke.append(" AND device_id NOT IN (${placeholders(deviceIds.size)})")
                    }
                    db.execSQL(
                        revoke.toString(),
                        arrayOf<Any?>(now, *userIds.toTypedArray(), *deviceIds.toTypedArray())
                    )
                }

                db.setTransactionSuccessful()
                isNew
            } finally {
                db.endTransaction()
            }
        }
    }
    _changes.tryEmit(Unit)
    return brandNew
}

// not in the database yet, or I had left it (then I was added again)
private fun isNewForMe(db: SQLiteDatabase, conversationId: Int): Boolean =
    db.rawQuery(
        "SELECT left_at FROM conversations WHERE conversation_id = ?",
        arrayOf(conversationId.toString())
    ).use { c -> !c.moveToFirst() || !c.isNull(0) }

private fun placeholders(count: Int): String = List(count) { "?" }.joinToString(",")

/** type / name / creator of a conversation that is already saved (no members). null = unknown. */
suspend fun loadConversationHeader(conversationId: Int): ConversationInfo? = withContext(Dispatchers.IO) {
    try {
        synchronized(LocalDatabase) {
            LocalDatabase.database().rawQuery(
                "SELECT type, name, created_by FROM conversations WHERE conversation_id = ?",
                arrayOf(conversationId.toString())
            ).use { c ->
                if (!c.moveToFirst()) null
                else ConversationInfo(
                    conversationId = conversationId,
                    type = c.getString(0),
                    creatorId = if (c.isNull(2)) null else c.getInt(2),
                    name = c.getString(1),
                )
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Couldn't read the conversation", e)
        null
    }
}

// Conversations whose members/devices could not be downloaded yet (push arrived while offline).
private const val PENDING_KEY = "pending_participants"

suspend fun pendingParticipantIds(): List<Int> = withContext(Dispatchers.IO) {
    try {
        synchronized(LocalDatabase) { readPending(LocalDatabase.database()).toList() }
    } catch (e: Exception) {
        Log.e(TAG, "Couldn't read the pending list", e)
        emptyList()
    }
}

suspend fun setParticipantsPending(conversationId: Int, pending: Boolean) {
    withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val current = readPending(db)
                val changed = if (pending) current.add(conversationId) else current.remove(conversationId)
                if (changed) {
                    db.execSQL(
                        "INSERT OR REPLACE INTO kv (key, value) VALUES (?, ?)",
                        arrayOf<Any>(PENDING_KEY, current.joinToString(","))
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't update the pending list", e)
        }
    }
}

private fun readPending(db: SQLiteDatabase): MutableSet<Int> =
    db.rawQuery("SELECT value FROM kv WHERE key = ?", arrayOf(PENDING_KEY)).use { c ->
        if (c.moveToFirst()) {
            c.getString(0).orEmpty().split(',').mapNotNull { it.toIntOrNull() }.toMutableSet()
        } else mutableSetOf()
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
                           CASE WHEN IFNULL(v.last_message_body, '') <> '' OR v.last_message_kind = 'text'
                                  THEN v.last_message_body
                                WHEN v.last_message_kind = 'image' THEN '📷 Photo'
                                ELSE '📎 File' END,      -- 5
                           v.last_message_deleted_at,-- 6
                           v.last_activity_at,       -- 7
                           v.unread_count,           -- 8
                           v.muted_until,            -- 9
                           v.is_pinned,              -- 10
                           u.profile_pic,            -- 11 (dp file name)
                           v.left_at,                -- 12 (set = I left / was removed)
                           v.picture_url,            -- 13 (group photo)
                           v.last_message_is_outgoing, -- 14
                           ms.status,                -- 15 (tick status for outgoing)
                           su.name                   -- 16 (sender name for group preview)
                      FROM v_chat_list v
                      LEFT JOIN users u ON u.user_id = v.peer_user_id
                      LEFT JOIN v_message_status ms ON ms.message_id = v.last_message_id
                      LEFT JOIN users su ON su.user_id = v.last_message_sender_id
                     WHERE v.is_archived = 0
                     ORDER BY v.is_pinned DESC, v.last_activity_at DESC
                    """.trimIndent(),
                    null
                ).use { c ->
                    val now = System.currentTimeMillis()
                    while (c.moveToNext()) {
                        val hasLastMessage = !c.isNull(4)
                        val isGroup = c.getString(1) == "group"
                        val isOutgoing = hasLastMessage && c.getInt(14) == 1
                        val title = (if (isGroup) c.getString(2) else c.getString(3)) ?: "Unknown"
                        val rawBody = c.getString(5) ?: ""
                        val senderFirst = if (!c.isNull(16)) {
                            c.getString(16).trim().substringBefore(' ').takeIf { it.isNotBlank() }
                        } else null
                        val lastText = when {
                            !hasLastMessage -> "No messages yet"
                            !c.isNull(6) -> "This message was deleted"
                            isGroup && !isOutgoing && senderFirst != null -> "$senderFirst: $rawBody"
                            else -> rawBody
                        }
                        val lastStatus = if (hasLastMessage && isOutgoing && c.isNull(6)) {
                            when (c.getString(15)) {
                                "seen" -> MessageStatus.SEEN
                                "delivered" -> MessageStatus.DELIVERED
                                "sent" -> MessageStatus.SENT
                                else -> MessageStatus.SENT
                            }
                        } else null
                        list.add(
                            Chat(
                                id = c.getInt(0),
                                name = title,
                                lastMessage = lastText,
                                time = if (hasLastMessage) formatTime(c.getLong(7)) else "",
                                unreadCount = c.getInt(8),
                                isMuted = !c.isNull(9) && c.getLong(9) > now,
                                isPinned = c.getInt(10) == 1,
                                profilePic = if (isGroup) c.getString(13) else c.getString(11),
                                isGroup = isGroup,
                                hasLeft = !c.isNull(12),
                                lastMessageStatus = lastStatus,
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

/** Name + dp file name of a user (used for the small avatars in the typing bubble). */
data class AvatarInfo(val name: String, val pic: String?)
