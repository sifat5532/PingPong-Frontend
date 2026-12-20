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
