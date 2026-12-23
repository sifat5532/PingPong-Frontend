package com.sifat.pingpong.data.ws

import android.util.Log
import com.sifat.pingpong.config.AppConfig
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.auth.RefreshResult
import com.sifat.pingpong.data.auth.Session
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class WsState { DISCONNECTED, CONNECTING, CONNECTED }

/** Reply to a [WebSocketManager.request]. On local failures (not connected, timeout) [success] is false. */
data class WsResponse(val success: Boolean, val data: JSONObject?) {
    val error: String? get() = data?.optString("error")?.takeIf { it.isNotBlank() }

    companion object {
        fun failure(message: String) = WsResponse(false, JSONObject().put("error", message))
    }
}

/**
 * Something the server pushed (backend "trigger" / "event"), e.g. message:receive, message:delivered,
 * message:seen, typing:startOrEnd, presence:update, convoparticipants:info, message:receipts_status.
 * If [ackId] is not null the server waits for [WebSocketManager.ack] (see backend ack.js).
 */
data class WsEvent(val event: String, val data: JSONObject?, val ackId: String?)

/**
 * Keeps ONE websocket to the backend (/ws) while: the app is in the foreground AND a session with a
 * still-valid access token exists. Reconnects with backoff when the connection drops.
 *
 * Wiring: MainActivity calls [start], [onAppForeground] and [onAppBackground].
 */
object WebSocketManager {

    private const val TAG = "PingPongWs"
    private const val BACKGROUND_GRACE_MS = 5_000L   // survives rotation / short app switches
    private const val TOKEN_MARGIN_MS = 10_000L      // don't connect with a token about to expire
    private const val MAX_BACKOFF_MS = 30_000L
    private const val CLOSE_REPLACED = 4000          // backend: "replaced by newer connection"
    private const val MAX_AUTH_FAILURES = 2          // 401s in a row before giving up

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)   // long-lived socket
        .pingInterval(30, TimeUnit.SECONDS)      // detects dead connections
        .build()

    private val lock = Any()
    private val generation = AtomicLong(0)       // each connection gets an id; callbacks of old ones are ignored
    private val attempt = AtomicInteger(0)
    private val authFailures = AtomicInteger(0)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<WsResponse>>()

    private var socket: WebSocket? = null        // guarded by lock
    private var started = false                  // guarded by lock
    private var reconnectJob: Job? = null        // guarded by lock
    private var refreshJob: Job? = null          // guarded by lock
    private var backgroundJob: Job? = null       // main thread only

    private val foreground = MutableStateFlow(false)
    private val keepAlive = MutableStateFlow(false) // true during a call, even in the background

    private val _state = MutableStateFlow(WsState.DISCONNECTED)
    val state: StateFlow<WsState> = _state.asStateFlow()

    // Events are only delivered to collectors that exist at that moment. Un-acked pushes stay in the
    // server queue, so nothing is lost while nobody listens yet.
    private val _events = MutableSharedFlow<WsEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<WsEvent> = _events.asSharedFlow()

    // ---------------------------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------------------------

    /** Call once (MainActivity.onCreate, after AuthRepository.init). */
    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
        }
        scope.launch {
            combine(AuthRepository.session, foreground, keepAlive) { session, fg, keep -> session to (fg || keep) }
                .collect { (session, fg) -> reconcile(session, fg) }
        }
    }

    fun onAppForeground() {
        authFailures.set(0)
        backgroundJob?.cancel()
        backgroundJob = null
        foreground.value = true
    }

    fun onAppBackground() {
        backgroundJob?.cancel()
        backgroundJob = scope.launch {
            delay(BACKGROUND_GRACE_MS)
            foreground.value = false
        }
    }

    /** CallManager sets this so the socket isn't closed while a call is running. */
    fun setKeepAlive(keep: Boolean) {
        keepAlive.value = keep
    }

    private fun shouldRun(): Boolean = foreground.value || keepAlive.value

    /** Sends a backend "request" and waits for its "response". Never throws. */
    suspend fun request(event: String, data: JSONObject = JSONObject(), timeoutMs: Long = 10_000): WsResponse {
        val ws = synchronized(lock) { socket } ?: return WsResponse.failure("Not connected")
        val ackId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<WsResponse>()
        pending[ackId] = deferred
        try {
            val payload = JSONObject()
                .put("type", "request")
                .put("event", event)
                .put("ack_id", ackId)
                .put("data", data)
                .toString()
            if (!ws.send(payload)) return WsResponse.failure("Couldn't send")
            return withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: WsResponse.failure("Request timed out")
        } finally {
            pending.remove(ackId)
        }
    }

    /** Confirms a pushed event that had an [WsEvent.ackId]. Call it only AFTER you stored/handled it. */
    fun ack(ackId: String): Boolean {
        val ws = synchronized(lock) { socket } ?: return false
        return ws.send(JSONObject().put("type", "ack").put("ack_id", ackId).toString())
    }

    // ---------------------------------------------------------------------------------------
    // Connection control
    // ---------------------------------------------------------------------------------------

    private fun isTokenValid(session: Session): Boolean =
        session.accessTokenExpiresAtMillis - System.currentTimeMillis() > TOKEN_MARGIN_MS

    /** Decides what should be happening right now. Runs when the session or the foreground flag changes. */
    private fun reconcile(session: Session?, fg: Boolean) {
        synchronized(lock) {
            val tokenOk = session != null && isTokenValid(session)
            if (fg && session != null && tokenOk) {
                val idle = socket == null &&
                        _state.value == WsState.DISCONNECTED &&
                        reconnectJob?.isActive != true
                if (idle) connect(session)
            } else {
                disconnect()
                if (fg && session != null) {
                    // access token expired: refresh it; the new session triggers reconcile() again
                    refreshTokenThenConnect(session.accessToken)
                }
            }
        }
    }

    private fun connect(session: Session) {
        synchronized(lock) {
            val id = generation.incrementAndGet()
            _state.value = WsState.CONNECTING
            Log.d(TAG, "Connecting to ${AppConfig.WS_URL}")
            val request = Request.Builder()
                .url(AppConfig.WS_URL)
                .header("Authorization", "Bearer ${session.accessToken}")
                .build()
            socket = client.newWebSocket(request, Listener(id))
        }
    }

    private fun disconnect() {
        val old = synchronized(lock) {
            generation.incrementAndGet()          // makes every callback of the old socket a no-op
            reconnectJob?.cancel()
            reconnectJob = null
            val s = socket
            socket = null
            attempt.set(0)
            _state.value.let { previous ->
                _state.value = WsState.DISCONNECTED
                if (s != null) Log.d(TAG, "Disconnecting (was $previous)")
            }
            s
        }
        // CONNECTED -> graceful close; still connecting -> just abort
        old?.cancel()
        failPending("Disconnected")
    }

    private fun scheduleReconnect() {
        synchronized(lock) {
            reconnectJob?.cancel()
            val wait = minOf(1_000L shl minOf(attempt.getAndIncrement(), 5), MAX_BACKOFF_MS)
            Log.d(TAG, "Reconnecting in ${wait}ms")
            reconnectJob = scope.launch {
                delay(wait)
                synchronized(lock) {
                    val session = AuthRepository.session.value
                    when {
                        socket != null -> Unit
                        !shouldRun() || session == null -> Unit
                        !isTokenValid(session) -> refreshTokenThenConnect(session.accessToken)
                        else -> connect(session)
                    }
                }
            }
        }
    }

    private fun failPending(message: String) {
        for (key in pending.keys.toList()) {
            pending.remove(key)?.complete(WsResponse.failure(message))
        }
    }

    // ===== ADD FROM HERE =====
    /** Gets a new access token, then connects. Only one refresh runs at a time. */
    private fun refreshTokenThenConnect(staleAccessToken: String) {
        synchronized(lock) {
            if (refreshJob?.isActive == true) return
            refreshJob = scope.launch {
                when (AuthRepository.refreshAccessToken(staleAccessToken)) {
                    // reconcile() is safe to call twice: it only connects when nothing is connected/connecting
                    RefreshResult.REFRESHED -> reconcile(AuthRepository.session.value, shouldRun())                    // session is now null, the session flow makes reconcile() disconnect
                    RefreshResult.SESSION_ENDED -> Log.w(TAG, "Session ended, the user has to log in again")
                    // network / server problem: try again with backoff
                    RefreshResult.FAILED -> scheduleReconnect()
                }
            }
        }
    }
    // ===== ADD UNTIL HERE =====

    // ---------------------------------------------------------------------------------------
    // Callbacks (run on OkHttp threads). [id] identifies the connection they belong to.
    // ---------------------------------------------------------------------------------------

    private fun onOpened(id: Long, webSocket: WebSocket) {
        synchronized(lock) {
            if (generation.get() != id) return
            socket = webSocket
            attempt.set(0)
            authFailures.set(0)
            _state.value = WsState.CONNECTED
        }
        Log.d(TAG, "Connected")
    }

    private fun handleLost(id: Long, why: String, httpCode: Int?, closeCode: Int?) {
        synchronized(lock) {
            if (generation.get() != id) return   // stale callback (we already moved on)
            generation.incrementAndGet()
            socket = null
            _state.value = WsState.DISCONNECTED
        }
        failPending("Connection lost")
        Log.w(TAG, "Connection lost: $why")
        when {
            httpCode == 401 -> {
                // token rejected: expired, or this device was logged out. Refresh (the refresh call
                // itself tells us if the device is logged out), but give up if it keeps happening.
                if (authFailures.incrementAndGet() <= MAX_AUTH_FAILURES) {
                    val stale = AuthRepository.session.value?.accessToken
                    if (stale != null) refreshTokenThenConnect(stale)
                } else {
                    Log.w(TAG, "Server keeps rejecting the token (401), giving up until the app is reopened")
                }
            }
            closeCode == CLOSE_REPLACED -> Log.w(TAG, "Replaced by a newer connection, not retrying")
            else -> scheduleReconnect()
        }
    }

    private fun onText(id: Long, text: String) {
        if (generation.get() != id) return
        val json = try {
            JSONObject(text)
        } catch (e: JSONException) {
            return
        }

        if (json.stringOrNull("type") == "response") {
            val ackId = json.stringOrNull("ack_id") ?: return
            pending.remove(ackId)?.complete(
                WsResponse(json.optBoolean("success", false), json.optJSONObject("data"))
            )
            return
        }

        // "trigger" / "event" (and message:receipts_status, which has no "type")
        val event = json.stringOrNull("event") ?: return
        Log.d(TAG, "Event: $event")   // name only, never the (encrypted) payload
        _events.tryEmit(WsEvent(event, json.optJSONObject("data"), json.stringOrNull("ack_id")))
    }

    private class Listener(private val id: Long) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = onOpened(id, webSocket)

        override fun onMessage(webSocket: WebSocket, text: String) = onText(id, text)

        // The server started closing; answer with a normal close (1005 etc. can't be echoed back).
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) =
            handleLost(id, "closed ($code $reason)", httpCode = null, closeCode = code)

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
            handleLost(id, t.message ?: t.javaClass.simpleName, httpCode = response?.code, closeCode = null)
    }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else getString(key)
}
