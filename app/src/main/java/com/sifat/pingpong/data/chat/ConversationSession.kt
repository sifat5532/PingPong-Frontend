package com.sifat.pingpong.data.chat

import android.util.Log
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.ws.WebSocketManager
import com.sifat.pingpong.data.ws.WsEvent
import com.sifat.pingpong.data.ws.WsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.Instant

/** Active status of the other person in the opened direct conversation. */
data class PeerPresence(
    val userId: Int,
    val online: Boolean,
    val lastSeenAtMillis: Long?, // null = online, hidden or unknown
)

/**
 * Owns everything that depends on "which conversation is open on the server":
 *  - conversation:openOrExit (open / exit at the right moments)
 *  - the peer's active status (open response + presence:update events)
 *  - typing: sends our typing start/end, receives other people's typing triggers
 *
 * The UI only says what it WANTS (screen showing, draft empty or not, app foreground or not).
 * [reconcileLocked] compares that with what the server knows and sends only the difference.
 * Everything that talks to the server runs under [mutex], one request at a time.
 */
object ConversationSession {

    private const val TAG = "PingPongSession"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    // ---- what the UI wants (written from any thread, always read fresh) ----
    @Volatile private var wantedId: Int? = null      // conversation screen that is showing
    @Volatile private var foreground = false         // activity is started
    @Volatile private var composingId: Int? = null   // conversation whose message field has text

    // ---- what the server knows about THIS websocket connection (only touched under mutex) ----
    private var serverOpenId: Int? = null
    private var typingSent = false

    private var started = false

    private val _isForeground = MutableStateFlow(false)
    /** True while the app is visible in the foreground (onStart..onStop). */
    val isForeground: StateFlow<Boolean> = _isForeground.asStateFlow()

    private val _serverOpenConversationId = MutableStateFlow<Int?>(null)
    /** The conversation_id currently confirmed open on this WebSocket connection (null = none). */
    val serverOpenConversationId: StateFlow<Int?> = _serverOpenConversationId.asStateFlow()

    private val _presence = MutableStateFlow<PeerPresence?>(null)
    /** Active status of the peer of the currently opened direct conversation. */
    val presence: StateFlow<PeerPresence?> = _presence.asStateFlow()

    private val _typing = MutableStateFlow<Map<Int, Set<Int>>>(emptyMap())
    /** conversation_id -> user ids that are typing right now (empty conversations are removed). */
    val typing: StateFlow<Map<Int, Set<Int>>> = _typing.asStateFlow()

    // ---------------------------------------------------------------------------------------
    // Wiring (MainActivity)
    // ---------------------------------------------------------------------------------------

    /** Call once in MainActivity.onCreate, BEFORE WebSocketManager.start() (events are not buffered). */
    fun start() {
        synchronized(this) {
            if (started) return
            started = true
        }
        scope.launch { WebSocketManager.events.collect { handleEvent(it) } }
        scope.launch {
            WebSocketManager.state.collect { state ->
                mutex.withLock {
                    // a new connection never has anything open or typing, an old one is gone
                    serverOpenId = null
                    _serverOpenConversationId.value = null
                    typingSent = false
                    if (state == WsState.CONNECTED) reconcileLocked()
                    else _typing.value = emptyMap() // we may have missed the "end", don't show stale "typing…"
                }
            }
        }
    }

    /** MainActivity.onStart: the app is visible again -> open the conversation that is still showing. */
    fun onAppForeground() {
        foreground = true
        _isForeground.value = true
        kick()
    }

    /** MainActivity.onStop: Home / recents / screen off -> typing end + exit right now. */
    fun onAppBackground() {
        foreground = false
        _isForeground.value = false
        kick()
    }

    // ---------------------------------------------------------------------------------------
    // Called by ConversationRepository (user opened / left a conversation)
    // ---------------------------------------------------------------------------------------

    suspend fun enter(conversationId: Int): StartConversationResult = mutex.withLock {
        if (wantedId != conversationId) _presence.value = null // never show the previous chat's status
        wantedId = conversationId
        val error = reconcileLocked()
        if (serverOpenId == conversationId) {
            StartConversationResult.Success(conversationId, _presence.value?.online ?: false)
        } else {
            if (wantedId == conversationId) wantedId = null
            StartConversationResult.Failure(error ?: "Couldn't open the conversation.")
        }
    }

    suspend fun leave(conversationId: Int) = mutex.withLock {
        if (wantedId == conversationId) wantedId = null
        if (composingId == conversationId) composingId = null
        reconcileLocked()
    }

    /** True if [conversationId] is currently visible on screen while the app is in the foreground. */
    fun isOpenInForeground(conversationId: Int): Boolean =
        foreground && wantedId == conversationId

    /**
     * Temporarily ensures [conversationId] is open on the websocket while executing [block]
     * (used by forward message, because backend `message:send` requires the target conversation
     * to be opened). Restores the previously open conversation afterward.
     */
    suspend fun <T> withTemporaryOpen(conversationId: Int, block: suspend () -> T): Result<T> =
        mutex.withLock {
            if (WebSocketManager.state.value != WsState.CONNECTED) {
                return@withLock Result.failure(IllegalStateException("Not connected"))
            }
            val prevServerOpen = serverOpenId
            if (prevServerOpen == conversationId) {
                return@withLock runCatching { block() }
            }
            // End typing + exit current chat temporarily
            if (typingSent && prevServerOpen != null) {
                sendTyping(prevServerOpen, "end")
                typingSent = false
            }
            if (prevServerOpen != null) {
                exitOnServer(prevServerOpen)
                serverOpenId = null
                _serverOpenConversationId.value = null
            }
            val openError = openOnServer(conversationId)
            if (openError != null) {
                // Restore previous chat on failure
                reconcileLocked()
                return@withLock Result.failure(IllegalStateException(openError))
            }
            val outcome = runCatching { block() }
            // Exit temp chat and restore whatever the UI actually wants open
            exitOnServer(conversationId)
            serverOpenId = null
            _serverOpenConversationId.value = null
            typingSent = false
            reconcileLocked()
            outcome
        }

    // ---------------------------------------------------------------------------------------
    // Called by ConversationScreen
    // ---------------------------------------------------------------------------------------

    /** The screen entered composition (also after rotation / process restore). No-op if already entered. */
    fun attach(conversationId: Int) {
        if (wantedId == conversationId) return
        wantedId = conversationId
        kick()
    }

    /** The screen left composition without [leave] having been called (rotation, logout...). */
    fun detach(conversationId: Int) {
        if (wantedId != conversationId) return
        wantedId = null
        if (composingId == conversationId) composingId = null
        kick()
    }

    /** [hasText] = the message field of this conversation is not empty. Call it only when it changes. */
    fun setComposing(conversationId: Int, hasText: Boolean) {
        composingId = when {
            hasText -> conversationId
            composingId == conversationId -> null
            else -> composingId
        }
        kick()
    }

    // ---------------------------------------------------------------------------------------
    // The reconciler
    // ---------------------------------------------------------------------------------------

    private fun kick() {
        scope.launch { mutex.withLock { reconcileLocked() } }
    }

    /** Must hold [mutex]. Returns an error text if opening the wanted conversation failed. */
    private suspend fun reconcileLocked(): String? {
        if (WebSocketManager.state.value != WsState.CONNECTED) {
            serverOpenId = null
            _serverOpenConversationId.value = null
            typingSent = false
            return "Not connected"
        }

        val target = if (foreground) wantedId else null

        // 1) typing "end" has to go out BEFORE the exit (the server rejects it once the chat is closed)
        val current = serverOpenId
        if (typingSent && current != null && (current != target || composingId != current)) {
            sendTyping(current, "end")
            typingSent = false
        }

        // 2) open / exit
        var error: String? = null
        if (serverOpenId != target) {
            serverOpenId?.let { exitOnServer(it) }
            serverOpenId = null
            _serverOpenConversationId.value = null
            typingSent = false
            if (target != null) error = openOnServer(target)
        }

        // 3) typing "start" (only after the open succeeded)
        val open = serverOpenId
        if (open != null && composingId == open && !typingSent) {
            typingSent = sendTyping(open, "start")
        }
        return error
    }

    private suspend fun exitOnServer(id: Int) {
        WebSocketManager.request(
            "conversation:openOrExit",
            JSONObject().put("conversation_id", id).put("action", "exit")
        )
    }

    private suspend fun openOnServer(id: Int): String? {
        val response = WebSocketManager.request(
            "conversation:openOrExit",
            JSONObject()
                .put("conversation_id", id)
                .put("action", "open")
                .put("last_message_seq_num", LocalChatStore.lastSeq(id))
        )
        if (!response.success) return response.error ?: "Couldn't open the conversation."
        val data = response.data ?: return "The server sent an unexpected response."
        if (!data.optBoolean("opened", false)) {
            return data.optString("message").takeIf { it.isNotBlank() } ?: "Couldn't open the conversation."
        }
        serverOpenId = id
        _serverOpenConversationId.value = id
        _presence.value = parsePresence(data.optJSONObject("presence")) // null for groups
        return null
    }

    private suspend fun sendTyping(id: Int, action: String): Boolean {
        val response = WebSocketManager.request(
            "typing:startOrEnd",
            JSONObject().put("conversation_id", id).put("action", action)
        )
        // the handler answers success = false inside data when the conversation isn't open
        return response.success && response.data?.optBoolean("success", false) == true
    }

    // ---------------------------------------------------------------------------------------
    // Events pushed by the server
    // ---------------------------------------------------------------------------------------

    private fun handleEvent(event: WsEvent) {
        val data = event.data
        val handled = when (event.event) {
            "typing:startOrEnd" -> data != null && handleTyping(data)
            "presence:update" -> data != null && handlePresenceUpdate(data)
            else -> false // not ours (message:receive ...): don't ack what nobody stored
        }
        // ack only AFTER the work above is done
        if (handled && event.ackId != null) WebSocketManager.ack(event.ackId)
    }

    private fun handleTyping(data: JSONObject): Boolean {
        val conversationId = data.optInt("conversation_id", -1)
        val userId = data.optInt("user_id", -1)
        val action = data.optString("action")
        if (conversationId <= 0 || userId <= 0 || (action != "start" && action != "end")) return false

        _typing.update { map ->
            val users = map[conversationId].orEmpty()
            val newUsers = if (action == "start") users + userId else users - userId
            if (newUsers.isEmpty()) map - conversationId else map + (conversationId to newUsers)
        }
        return true
    }

    private fun handlePresenceUpdate(data: JSONObject): Boolean {
        val userId = data.optInt("user_id", -1)
        if (userId <= 0) return false
        val current = _presence.value
        if (current != null && current.userId == userId) {
            val online = data.optBoolean("online", false)
            _presence.value = PeerPresence(userId, online, if (online) null else lastSeenMillis(data))
        }
        if (!data.optBoolean("online", false)) clearTypingOf(userId) // went offline = can't be typing
        return true
    }

    private fun clearTypingOf(userId: Int) {
        _typing.update { map ->
            map.mapNotNull { (conversationId, users) ->
                (users - userId).takeIf { it.isNotEmpty() }?.let { conversationId to it }
            }.toMap()
        }
    }

    private fun parsePresence(json: JSONObject?): PeerPresence? {
        json ?: return null
        val userId = json.optInt("user_id", -1)
        if (userId <= 0) return null
        val online = json.optBoolean("online", false)
        return PeerPresence(userId, online, if (online) null else lastSeenMillis(json))
    }

    /** Backend sends an ISO string (e.g. 2026-12-20T09:14:13.141Z) or null when hidden/unknown. */
    private fun lastSeenMillis(json: JSONObject): Long? {
        if (json.isNull("last_seen_at")) return null
        return try {
            Instant.parse(json.getString("last_seen_at")).toEpochMilli()
        } catch (e: Exception) {
            Log.w(TAG, "Bad last_seen_at", e)
            null
        }
    }
}