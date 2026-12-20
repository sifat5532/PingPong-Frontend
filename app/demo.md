I read `src/ws/*` and `src/app.js` from the backend, plus `env.properties` handling (`AppConfig.WS_URL`) in the app. The app now connects to the socket whenever it is in the foreground and the saved access token is still valid.

## What the backend expects

- **Endpoint:** `WS_URL` already points to `ws://<host>:<port>/ws`. The server destroys any upgrade whose path doesn't start with `/ws`.
- **Auth:** the JWT goes in the upgrade request's `Authorization: Bearer <accessToken>` header. A bad or expired token gets an HTTP `401` (so no point retrying), and a server error gets a `500`. The token is only checked at connect time, so an open socket survives token expiry.
- **Requests** (app → server): `{"type":"request","event":"...","ack_id":"<uuid>","data":{...}}`.
- **Responses** (server → app): `{"type":"response","success":true|false,"event":"...","ack_id":"<same uuid>","data":{...}}`.
- **Triggers and events** (server pushes): `{"type":"trigger"|"event","event":"...","data":{...}}`. If a trigger has an `ack_id`, the app must answer `{"type":"ack","ack_id":"..."}`. Otherwise the server treats the push as undelivered after 5s and falls back to FCM.
- **On connect**, the server pushes pending `message:receive` events (with ack) and one `message:receipts_status` event, which has no `type` field.
- **Heartbeat:** the server pings every 30s, and a second socket from the same device closes the older one with code `4000`.

I did **not** auto-ack incoming triggers. Acking makes the server delete the message from its queue, and the app has no local database yet, so an auto-ack would lose messages. The manager exposes `ack(ackId)` for you to call after a message is stored.

## 1. Add OkHttp (Android has no built-in WebSocket client)

### 1.1 EDIT `gradle/libs.versions.toml`

In `[versions]`, add a new line right after `firebaseBom = "34.7.0"` (about line 13):

```toml
firebaseBom = "34.7.0"
okhttp = "4.12.0"
```

In `[libraries]`, add a new line right after the `firebase-messaging` line (about line 33), before the blank line and `[plugins]`:

```toml
firebase-messaging = { group = "com.google.firebase", name = "firebase-messaging" }
okhttp = { group = "com.squareup.okhttp3", name = "okhttp", version.ref = "okhttp" }
```

### 1.2 EDIT `app/build.gradle.kts`

In the `dependencies { ... }` block (about line 64), add one line after `implementation(libs.firebase.messaging)`:

```kotlin
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.okhttp)          // <-- ADD this line

    implementation(libs.androidx.compose.ui)
```

Then click **Sync Now**.

## 2. New file

First create a new package: right-click `com.sifat.pingpong` → **New → Package** → `data.ws`.

### 2.1 NEW FILE `app/src/main/java/com/sifat/pingpong/data/ws/WebSocketManager.kt`

```kotlin
package com.sifat.pingpong.data.ws

import android.util.Log
import com.sifat.pingpong.config.AppConfig
import com.sifat.pingpong.data.auth.AuthRepository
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
 * message:seen, typing:startOrEnd, presence:update, conversation:new, message:receipts_status.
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)   // long-lived socket
        .pingInterval(30, TimeUnit.SECONDS)      // detects dead connections
        .build()

    private val lock = Any()
    private val generation = AtomicLong(0)       // each connection gets an id; callbacks of old ones are ignored
    private val attempt = AtomicInteger(0)
    private val pending = ConcurrentHashMap<String, CompletableDeferred<WsResponse>>()

    private var socket: WebSocket? = null        // guarded by lock
    private var started = false                  // guarded by lock
    private var reconnectJob: Job? = null        // guarded by lock
    private var backgroundJob: Job? = null       // main thread only

    private val foreground = MutableStateFlow(false)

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
            combine(AuthRepository.session, foreground) { session, fg -> session to fg }
                .collect { (session, fg) -> reconcile(session, fg) }
        }
    }

    fun onAppForeground() {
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
                if (fg && session != null) {
                    Log.w(TAG, "Access token expired, not connecting (token refresh isn't implemented yet)")
                }
                disconnect()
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
                        !foreground.value || session == null -> Unit
                        !isTokenValid(session) ->
                            Log.w(TAG, "Access token expired, not reconnecting (token refresh isn't implemented yet)")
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

    // ---------------------------------------------------------------------------------------
    // Callbacks (run on OkHttp threads). [id] identifies the connection they belong to.
    // ---------------------------------------------------------------------------------------

    private fun onOpened(id: Long, webSocket: WebSocket) {
        synchronized(lock) {
            if (generation.get() != id) return
            socket = webSocket
            attempt.set(0)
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
            httpCode == 401 -> Log.w(TAG, "Server rejected the token (401), not retrying")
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
```

## 3. Edit `MainActivity.kt`

File: `app/src/main/java/com/sifat/pingpong/MainActivity.kt`

### 3.1 Import (about line 20)

Add one line right after `import com.sifat.pingpong.data.auth.AuthRepository`:

```kotlin
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.ws.WebSocketManager     // <-- ADD
import com.sifat.pingpong.ui.auth.AuthFlow
```

### 3.2 Start the manager (about line 34, inside `onCreate`)

```kotlin
        requestRuntimePermissionsIfNeeded()
        AuthRepository.init(applicationContext)
        WebSocketManager.start()                          // <-- ADD this line

        setContent {
```

### 3.3 Foreground/background hooks (about line 70)

Add these two functions as new members of the class, after the closing `}` of `onCreate` and before `private fun requestRuntimePermissionsIfNeeded()`:

```kotlin
            }   // <- end of setContent { ... }
        }       // <- (these lines already exist; this is the end of onCreate)
    }

    // ===== ADD FROM HERE =====
    override fun onStart() {
        super.onStart()
        WebSocketManager.onAppForeground()
    }

    override fun onStop() {
        super.onStop()
        WebSocketManager.onAppBackground()
    }
    // ===== ADD UNTIL HERE =====

    private fun requestRuntimePermissionsIfNeeded() {
```

No manifest changes are needed, because `INTERNET` and `usesCleartextTraffic="true"` are already there.

## 4. How to test

1. Start the backend and confirm `env.properties` has `WS_URL=ws://10.0.2.2:3000/ws` (emulator) or your PC's LAN IP (real phone).
2. Run the app and log in. In Logcat, filter by tag `PingPongWs`. You should see `Connecting to ws://…` and then `Connected`. If you have conversations, you'll also see `Event: message:receipts_status`.
3. Kill the app and reopen it while still logged in. It connects again right away.
4. Stop the backend. You'll see `Connection lost`, then `Reconnecting in 1000ms`, `2000ms` and so on. Start the backend again and it reconnects.
5. Press Home and wait more than 5s. You'll see `Disconnecting`. Open the app again and it reconnects.
6. Log out from Profile. It disconnects, and logging in again reconnects.

## 5. Things to know

- **Access tokens last 15 minutes and refresh isn't implemented yet.** After that, a reopened app or a dropped socket logs "Access token expired" and stays disconnected until the user logs in again. The next step would be a refresh call to `POST /auth/refresh-token` that updates the stored session. The manager reacts to session changes, so that would plug straight in. Do you want me to write it next?
- **A 401 stops retries.** The server sends it for an invalid token or a device that was logged out elsewhere.
- **Sending and receiving:**
    - Use `WebSocketManager.request("conversation:openOrExit", JSONObject()…)` to send.
    - Collect `WebSocketManager.events` to receive.
    - Call `ack(event.ackId)` only after the message is stored.
    - The existing TODO in `ConversationScreen.kt` for `conversation:openOrExit` can use `request` once you want it.
- **Unacked pushes** (like `message:receive` with no collector yet) stay in the server queue, and the server also sends an FCM push for them after its 5s timeout. That is expected until the receiving side is built.