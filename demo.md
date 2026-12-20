
# FRONTEND (Android)

All paths start from `app/src/main/java/com/sifat/pingpong/`.

## 6. NEW FILE: `data/chat/ConversationSyncApi.kt`
Same folder as `ConversationSession.kt`.
```kotlin
package com.sifat.pingpong.data.chat

import com.sifat.pingpong.config.AppConfig
import com.sifat.pingpong.data.auth.ApiResponse
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** GET /conversations. Blocking: call from Dispatchers.IO only. */
internal object ConversationSyncApi {

    @Throws(IOException::class)
    fun getAll(accessToken: String): ApiResponse {
        val conn = URL(AppConfig.BASE_URL + "/conversations").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $accessToken")

            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = try {
                JSONObject(text)
            } catch (e: JSONException) {
                null
            }
            return ApiResponse(status, json)
        } finally {
            conn.disconnect()
        }
    }
}
```

## 7. NEW FILE: `data/chat/ConversationSync.kt`
Same folder.
```kotlin
package com.sifat.pingpong.data.chat

import android.util.Log
import com.sifat.pingpong.data.auth.ApiResponse
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.auth.Session
import com.sifat.pingpong.data.local.LocalChatStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.time.Instant

data class SyncUser(
    val userId: Int,
    val username: String,
    val name: String,
    val bio: String?,
    val profilePic: String?,
)

data class SyncMember(
    val userId: Int,
    val role: String,
    val joinedAt: Long?,
    val leftAt: Long?,
    val lastDeliveredSeq: Long,
    val lastSeenSeq: Long,
)

data class SyncConversation(
    val conversationId: Int,
    val type: String,            // "direct" | "group"
    val name: String?,           // group only
    val pictureUrl: String?,     // group only
    val createdBy: Int?,
    val createdAt: Long?,
    val myRole: String,
    val mutedUntil: Long?,
    val myLastSeenSeq: Long,
    val members: List<SyncMember>,
)

/**
 * Downloads every conversation of the logged-in user (with members and their profiles) from
 * GET /conversations and stores it in the local SQLite database, so an incoming message that only
 * carries a conversation id can be matched to a known direct/group conversation.
 */
object ConversationSync {

    private const val TAG = "PingPongConvoSync"

    /**
     * Called by AuthRepository.doLogin BEFORE the session flips (the session isn't published yet,
     * so the fresh access token is used directly). Returns false if it failed (not fatal).
     */
    suspend fun syncAfterLogin(session: Session): Boolean = withContext(Dispatchers.IO) {
        val response = try {
            ConversationSyncApi.getAll(session.accessToken)
        } catch (e: IOException) {
            Log.w(TAG, "Conversation sync failed (network)", e)
            return@withContext false
        }
        store(session.userId, session.deviceId, response)
    }

    /**
     * Safety net for app start: if this device never finished the sync (e.g. no internet right
     * after login), do it now. Does nothing when the sync already happened for this device id.
     */
    suspend fun syncIfNeeded() {
        val session = AuthRepository.session.value ?: return
        if (LocalChatStore.syncedDeviceId() == session.deviceId) return
        val response = try {
            AuthRepository.callWithAuth { ConversationSyncApi.getAll(it.accessToken) }
        } catch (e: IOException) {
            Log.w(TAG, "Conversation sync failed (network)", e)
            null
        } ?: return
        store(session.userId, session.deviceId, response)
    }

    // ---------------------------------------------------------------------------------------

    private suspend fun store(myUserId: Int, deviceId: Int, response: ApiResponse): Boolean {
        if (!response.isSuccess) {
            Log.w(TAG, "Conversation sync: server answered ${response.status}")
            return false
        }
        val data = response.body?.optJSONObject("data") ?: return false
        return try {
            val users = data.getJSONArray("users").let { arr ->
                List(arr.length()) { i -> parseUser(arr.getJSONObject(i)) }
            }
            val conversations = data.getJSONArray("conversations").let { arr ->
                List(arr.length()) { i -> parseConversation(arr.getJSONObject(i)) }
            }
            LocalChatStore.saveConversationSync(myUserId, deviceId, users, conversations)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Conversation sync: bad response", e)
            false
        }
    }

    private fun parseUser(o: JSONObject) = SyncUser(
        userId = o.getInt("user_id"),
        username = o.getString("username"),
        name = o.getString("name"),
        bio = o.stringOrNull("bio"),
        profilePic = o.stringOrNull("profile_pic_url"),
    )

    private fun parseConversation(o: JSONObject): SyncConversation {
        val membersArray = o.getJSONArray("members")
        return SyncConversation(
            conversationId = o.getInt("conversation_id"),
            type = o.getString("type"),
            name = o.stringOrNull("name"),
            pictureUrl = o.stringOrNull("picture_url"),
            createdBy = if (o.isNull("created_by")) null else o.getInt("created_by"),
            createdAt = o.millisOrNull("created_at"),
            myRole = o.getString("my_role"),
            mutedUntil = o.millisOrNull("muted_until"),
            myLastSeenSeq = o.getLong("my_last_seen_seq"),
            members = List(membersArray.length()) { i ->
                val m = membersArray.getJSONObject(i)
                SyncMember(
                    userId = m.getInt("user_id"),
                    role = m.getString("role"),
                    joinedAt = m.millisOrNull("joined_at"),
                    leftAt = m.millisOrNull("left_at"),
                    lastDeliveredSeq = m.getLong("last_delivered_seq"),
                    lastSeenSeq = m.getLong("last_seen_seq"),
                )
            },
        )
    }

    // JSON null must not become the text "null"
    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else getString(key)

    /** The backend sends ISO strings (2026-12-20T09:14:13.141Z) or null. */
    private fun JSONObject.millisOrNull(key: String): Long? =
        if (isNull(key)) null else Instant.parse(getString(key)).toEpochMilli()
}
```

## 8. EDIT: `data/local/LocalChatStore.kt`

**8a. Imports.** Directly under `import com.sifat.pingpong.data.chat.GroupMember`:
```kotlin
import com.sifat.pingpong.data.chat.GroupMember
import com.sifat.pingpong.data.chat.SyncConversation      // <-- ADD
import com.sifat.pingpong.data.chat.SyncUser              // <-- ADD
import com.sifat.pingpong.data.user.UserSummary
```

**8b. New functions.** Paste them **after** the `// ===== ADD UNTIL HERE =====` that closes the block ending with `upsertMemberProfile(...)`, and **before** this line:
```kotlin
    /** Highest conversation_seq we know for this conversation (0 if unknown). */
```
Code:
```kotlin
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
```

## 9. EDIT: `data/auth/AuthRepository.kt` (sync on login)

**9a. Import.** Under `import com.sifat.pingpong.data.local.LocalDatabase`:
```kotlin
import com.sifat.pingpong.data.chat.ConversationSync   // <-- ADD
```

**9b. In `private suspend fun doLogin(...)`.** Find this existing block and add the new block between its `// ===== ADD UNTIL HERE =====` and `_session.value = session`:
```kotlin
        // ===== ADD UNTIL HERE =====     <- the end of the existing LocalDatabase block

        // ===== ADD FROM HERE =====
        // Download all conversations + members + user profiles into SQLite BEFORE the session flips,
        // so they are already there when the websocket connects and messages start arriving.
        // Not fatal: if it fails, ConversationSync.syncIfNeeded() retries at the next app start.
        if (!ConversationSync.syncAfterLogin(session)) {
            Log.w(TAG, "Conversations were not synced at login")
        }
        // ===== ADD UNTIL HERE =====

        _session.value = session          // <- existing line, stays as it is
        return AuthResult.Success
```

## 10. EDIT: `MainActivity.kt` (retry at app start)

**10a. Import.** Under `import com.sifat.pingpong.data.chat.ConversationSession`:
```kotlin
import com.sifat.pingpong.data.chat.ConversationSync   // <-- ADD
```

**10b. In `onCreate`**, inside the existing "App restarted while logged in" block, add one line after `ensureForUser`:
```kotlin
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    LocalDatabase.ensureForUser(s.userId, s.deviceId)
                    ConversationSync.syncIfNeeded()          // <-- ADD
                } catch (e: Exception) {
                    Log.e("PingPongDb", "Couldn't prepare the local database", e)
                }
            }
```
