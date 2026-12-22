package com.sifat.pingpong.data.chat

import android.util.Log
import com.sifat.pingpong.data.auth.ApiResponse
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.auth.Session
import com.sifat.pingpong.data.local.LocalChatStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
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
    val lastDeliveredSeq: Long = 0, // not in GET /conversations (yet): 0 keeps what the database has
    val lastSeenSeq: Long = 0,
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
 * Downloads every conversation of the logged-in user (members, member profiles and the ACTIVE
 * DEVICES of those members + my other devices) from GET /conversations and stores it in the
 * local SQLite database.
 *
 * Runs after login ([syncAfterLogin]) and every time the app is opened ([syncOnAppOpen]).
 */
object ConversationSync {

    private const val TAG = "PingPongConvoSync"
    private const val MIN_INTERVAL_MS = 15_000L // rotation / quick app switches don't hit the server again

    // one sync at a time (login and app open can overlap)
    private val syncMutex = Mutex()
    @Volatile private var lastSyncAtMillis = 0L

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    /**
     * Called by AuthRepository.doLogin right after publishing the session.
     * Returns false if it failed (not fatal).
     */
    suspend fun syncAfterLogin(session: Session): Boolean = withContext(Dispatchers.IO) {
        _isSyncing.value = true
        try {
            syncMutex.withLock {
                val response = try {
                    ConversationSyncApi.getAll(session.accessToken)
                } catch (e: IOException) {
                    Log.w(TAG, "Conversation sync failed (network)", e)
                    null
                }
                response != null && store(session, response)
            }
        } finally {
            _isSyncing.value = false
        }
    }

    /**
     * Called from MainActivity.onStart (every time the app comes to the foreground).
     * Does nothing when nobody is logged in or a sync finished less than 15 seconds ago.
     */
    suspend fun syncOnAppOpen(): Boolean = withContext(Dispatchers.IO) {
        if (recentlySynced()) return@withContext false
        syncMutex.withLock {
            if (recentlySynced()) return@withLock false // a login sync finished while we waited
            val session = AuthRepository.session.value ?: return@withLock false
            // refreshes an expired access token and retries once (see AuthRepository.callWithAuth)
            val response = try {
                AuthRepository.callWithAuth { ConversationSyncApi.getAll(it.accessToken) }
            } catch (e: IOException) {
                Log.w(TAG, "Conversation sync failed (network)", e)
                null
            }
            if (response == null) false else store(session, response)
        }
    }

    private fun recentlySynced(): Boolean =
        System.currentTimeMillis() - lastSyncAtMillis < MIN_INTERVAL_MS

    // ---------------------------------------------------------------------------------------

    private suspend fun store(session: Session, response: ApiResponse): Boolean {
        if (AuthRepository.session.value?.deviceId != session.deviceId) return false
        if (!response.isSuccess) {
            Log.w(TAG, "Conversation sync: server answered ${response.status}")
            return false
        }
        val data = response.body?.optJSONObject("data") ?: return false
        return try {
            // membersInfo = everybody except me, so I am added from the session
            val me = SyncUser(
                userId = session.userId,
                username = session.username,
                name = session.name,
                bio = null,
                profilePic = session.profilePicture,
            )
            val users = listOf(me) + data.getJSONArray("membersInfo").let { arr ->
                List(arr.length()) { i -> parseUser(arr.getJSONObject(i)) }
            }
            val membersByConversation = parseMembers(data.getJSONArray("member"))
            val conversations = data.getJSONArray("conversations").let { arr ->
                List(arr.length()) { i -> parseConversation(arr.getJSONObject(i), membersByConversation) }
            }
            val devices = parseDevices(data)

            LocalChatStore.saveConversationSync(
                session.userId, session.deviceId, users, conversations, devices
            )
            lastSyncAtMillis = System.currentTimeMillis()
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

    /** `member` is one flat list for all conversations: group it by conversation_id. */
    private fun parseMembers(array: JSONArray): Map<Int, List<SyncMember>> {
        val map = HashMap<Int, MutableList<SyncMember>>()
        for (i in 0 until array.length()) {
            val m = array.getJSONObject(i)
            map.getOrPut(m.getInt("conversation_id")) { mutableListOf() }.add(
                SyncMember(
                    userId = m.getInt("user_id"),
                    role = m.getString("role"),
                    joinedAt = m.millisOrNull("joined_at"),
                    leftAt = m.millisOrNull("left_at"),
                    lastDeliveredSeq = m.optLong("last_delivered_seq", 0L),
                    lastSeenSeq = m.optLong("last_seen_seq", 0L),
                )
            )
        }
        return map
    }

    private fun parseConversation(
        o: JSONObject,
        membersByConversation: Map<Int, List<SyncMember>>,
    ): SyncConversation {
        val id = o.getInt("conversation_id")
        return SyncConversation(
            conversationId = id,
            type = o.getString("type"),
            name = o.stringOrNull("name"),
            pictureUrl = o.stringOrNull("picture_url"),
            createdBy = if (o.isNull("created_by")) null else o.getInt("created_by"),
            createdAt = o.millisOrNull("created_at"),
            myRole = o.getString("my_role"),
            mutedUntil = o.millisOrNull("muted_until"),
            myLastSeenSeq = o.optLong("my_last_seen_seq", 0L), // pg sends BIGINT as a string, optLong handles it
            members = membersByConversation[id].orEmpty(),
        )
    }

    /** Active devices of the other members (memberDevices) + my other devices (otherDevices). null = not in the response. */
    private fun parseDevices(data: JSONObject): List<InfoDevice>? {
        val contacts = data.optJSONArray("memberDevices")
        val own = data.optJSONArray("otherDevices")
        if (contacts == null && own == null) return null // old server: don't touch the table
        return buildList {
            contacts?.let { addAll(ConversationInfoParser.devices(it)) }
            own?.let { addAll(ConversationInfoParser.devices(it)) }
        }
    }

    // JSON null must not become the text "null"
    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else getString(key)

    /** The backend sends ISO strings (2026-12-20T09:14:13.141Z) or null. */
    private fun JSONObject.millisOrNull(key: String): Long? =
        if (isNull(key)) null else Instant.parse(getString(key)).toEpochMilli()
}
