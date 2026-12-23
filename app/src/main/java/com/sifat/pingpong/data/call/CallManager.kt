package com.sifat.pingpong.data.call

import android.content.Context
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.ws.WebSocketManager
import com.sifat.pingpong.data.ws.WsEvent
import com.sifat.pingpong.data.ws.WsResponse
import com.sifat.pingpong.data.ws.WsState
import com.sifat.pingpong.notifications.CallNotifications
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.webrtc.PeerConnection
import org.webrtc.VideoTrack
import java.util.UUID

/**
 * The one call of this phone: signaling over the websocket + WebRTC + audio + notifications.
 * Everything here runs on the main thread, so no locks are needed.
 */
object CallManager {

    private const val TAG = "PingPongCall"
    private const val OUTGOING_TIMEOUT_MS = 60_000L
    private const val INCOMING_TIMEOUT_MS = 50_000L // the server ends it at 45s, this is only a backup
    private const val CONNECT_TIMEOUT_MS = 30_000L
    private const val ENDED_SCREEN_MS = 1_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var appContext: Context
    private var started = false

    private val _state = MutableStateFlow<CallState?>(null)
    val state = _state.asStateFlow()

    private val _localVideo = MutableStateFlow<VideoTrack?>(null)
    val localVideo = _localVideo.asStateFlow()

    private val _remoteVideo = MutableStateFlow<VideoTrack?>(null)
    val remoteVideo = _remoteVideo.asStateFlow()

    // ---- things of the current call ----
    private var rtc: WebRtcClient? = null
    private var offer = CompletableDeferred<String>()
    private var registered = false                  // the server knows my side, signals can be sent
    private val unsentSignals = mutableListOf<JSONObject>()
    private var timeoutJob: Job? = null
    private val overCallIds = mutableSetOf<String>()   // never ring again for these

    /** Call once (MainActivity.onCreate), BEFORE WebSocketManager.start(). */
    fun start(context: Context) {
        if (started) return
        started = true
        appContext = context.applicationContext

        scope.launch { WebSocketManager.events.collect { onEvent(it) } }
        scope.launch {
            WebSocketManager.state.collect { if (it == WsState.CONNECTED) launch { checkPending() } }
        }
        scope.launch {
            AuthRepository.session.collect { if (it == null) finish("hangup", tellServer = false) }
        }
    }

    private fun current(): CallState? = _state.value?.takeIf { it.stage != CallStage.ENDED }

    // ---------------------------------------------------------------------------------------
    // Actions (from the UI / notification)
    // ---------------------------------------------------------------------------------------

    fun startCall(conversationId: Int, peerName: String, peerPic: String?, isVideo: Boolean) {
        if (current() != null) return
        val callId = UUID.randomUUID().toString()
        newCall(
            CallState(
                callId = callId,
                conversationId = conversationId,
                peerName = peerName,
                peerPic = peerPic,
                isVideo = isVideo,
                isCaller = true,
                stage = CallStage.OUTGOING,
                speakerOn = isVideo,
            )
        )
        CallLogStore.insert(callId, conversationId, AuthRepository.session.value?.userId, isVideo, outgoing = true)
        startMedia()
        startTimeout(OUTGOING_TIMEOUT_MS, "missed")

        scope.launch {
            val client = createClient(callId) ?: return@launch
            client.createOffer { sdp -> scope.launch { sendStart(callId, conversationId, isVideo, sdp) } }
        }
    }

    fun answer() {
        val call = current() ?: return
        if (call.stage != CallStage.INCOMING) return
        _state.value = call.copy(stage = CallStage.CONNECTING, answerRequested = false)
        CallNotifications.cancelIncoming(appContext)
        startMedia()
        startTimeout(CONNECT_TIMEOUT_MS, "failed")

        scope.launch {
            // answered from the notification: the offer may still be on its way
            val sdp = offer.await()
            val client = createClient(call.callId) ?: return@launch
            client.createAnswer(sdp) { answer -> scope.launch { sendAnswer(call.callId, answer) } }
        }
    }

    fun requestAnswer() {
        val call = current() ?: return
        if (call.stage == CallStage.INCOMING) _state.value = call.copy(answerRequested = true)
    }

    fun decline() = finish("declined", tellServer = true)

    fun hangUp() = finish("hangup", tellServer = true)

    /** Decline tapped on the notification (the app may have no call loaded). */
    suspend fun declineFromNotification(callId: String) {
        CallNotifications.cancelIncoming(appContext)
        overCallIds.add(callId) // the websocket connects below, don't ring again for this one
        if (current()?.callId == callId) finish("declined", tellServer = false)
        else CallLogStore.finish(callId, "declined")

        WebSocketManager.setKeepAlive(true)
        request("call:end", JSONObject().put("call_id", callId).put("reason", "declined"))
        if (current() == null) WebSocketManager.setKeepAlive(false)
    }

    fun toggleMute() {
        val call = current() ?: return
        rtc?.setMuted(!call.muted)
        _state.value = call.copy(muted = !call.muted)
    }

    fun toggleSpeaker() {
        val call = current() ?: return
        CallAudio.setSpeaker(!call.speakerOn, call.isVideo)
        _state.value = call.copy(speakerOn = !call.speakerOn)
    }

    fun toggleVideo() {
        val call = current() ?: return
        if (!call.isVideo) return // audio calls never get video
        val videoOn = !call.videoOn
        rtc?.setVideoEnabled(videoOn)
        _state.value = call.copy(videoOn = videoOn)
        sendSignal(JSONObject().put("video_on", videoOn))
    }

    // ---------------------------------------------------------------------------------------
    // Incoming call
    // ---------------------------------------------------------------------------------------

    /** Shows the ringing screen. The offer can be added later (app opened from the notification). */
    fun onIncoming(
        callId: String,
        conversationId: Int,
        callerId: Int?,
        callerName: String,
        callerPic: String?,
        isVideo: Boolean,
        sdp: String?,
    ) {
        val call = current()
        if (call != null) {
            if (call.callId == callId) {
                if (sdp != null) offer.complete(sdp)
                if (callerPic != null) _state.value = call.copy(peerPic = callerPic)
            }
            return // the server doesn't ring a busy user, so anything else is stale
        }
        if (callId in overCallIds) return
        newCall(
            CallState(
                callId = callId,
                conversationId = conversationId,
                peerName = callerName,
                peerPic = callerPic,
                isVideo = isVideo,
                isCaller = false,
                stage = CallStage.INCOMING,
                speakerOn = isVideo,
            )
        )
        if (sdp != null) offer.complete(sdp)
        CallLogStore.insert(callId, conversationId, callerId, isVideo, outgoing = false)
        CallNotifications.showIncoming(appContext, callId, conversationId, callerName, isVideo)
        startTimeout(INCOMING_TIMEOUT_MS, "missed", tellServer = false)
    }

    private fun onIncomingJson(data: JSONObject) {
        onIncoming(
            callId = data.getString("call_id"),
            conversationId = data.getInt("conversation_id"),
            callerId = data.getInt("caller_id"),
            callerName = data.getString("caller_name"),
            callerPic = if (data.isNull("caller_pic")) null else data.getString("caller_pic"),
            isVideo = data.getBoolean("is_video"),
            sdp = data.getString("sdp"),
        )
    }

    /** The other side / server ended [callId] (websocket event or push). */
    fun onRemoteEnd(context: Context, callId: String, reason: String, callerName: String, isVideo: Boolean) {
        val call = current()
        val mine = call?.callId == callId
        overCallIds.add(callId)
        val missed = (reason == "missed" || reason == "disconnected") &&
                (call == null || !mine || (!call.isCaller && call.stage == CallStage.INCOMING))
        if (mine) finish(reason, tellServer = false)
        else CallLogStore.finish(callId, reason)

        if (call == null || mine) CallNotifications.cancelIncoming(context)
        if (missed && callerName.isNotBlank()) CallNotifications.showMissed(context, callId, callerName, isVideo)
    }

    // ---------------------------------------------------------------------------------------
    // Signaling
    // ---------------------------------------------------------------------------------------

    private fun onEvent(event: WsEvent) {
        if (!event.event.startsWith("call:")) return
        val data = event.data ?: return
        val callId = data.optString("call_id")
        val call = current()

        when (event.event) {
            "call:incoming" -> {
                onIncomingJson(data)
                event.ackId?.let { WebSocketManager.ack(it) }
            }

            "call:answered" -> {
                if (call == null || call.callId != callId) return
                CallAudio.stopRingback()
                _state.value = call.copy(stage = CallStage.CONNECTING)
                startTimeout(CONNECT_TIMEOUT_MS, "failed")
                rtc?.setRemoteAnswer(data.getString("sdp"))
            }

            "call:signal" -> {
                if (call == null || call.callId != callId) return
                data.optJSONObject("data")?.let { handleSignal(it) }
            }

            "call:end" -> {
                // the caller_name is the OTHER person only when I am not the caller
                val iAmCaller = data.optInt("caller_id") == AuthRepository.session.value?.userId
                onRemoteEnd(
                    appContext, callId, data.optString("reason"),
                    if (iAmCaller) "" else data.optString("caller_name"), data.optBoolean("is_video"),
                )
                event.ackId?.let { WebSocketManager.ack(it) }
            }
        }
    }

    private fun handleSignal(signal: JSONObject) {
        if (signal.has("candidate")) {
            rtc?.addIceCandidate(signal)
        } else if (signal.has("video_on")) {
            val call = current() ?: return
            _state.value = call.copy(peerVideoOn = signal.getBoolean("video_on"))
        }
    }

    private fun sendSignal(signal: JSONObject) {
        val call = current() ?: return
        if (!registered) {
            unsentSignals.add(signal)
            return
        }
        scope.launch {
            WebSocketManager.request("call:signal", JSONObject().put("call_id", call.callId).put("data", signal))
        }
    }

    private fun flushSignals() {
        registered = true
        for (signal in unsentSignals) sendSignal(signal)
        unsentSignals.clear()
    }

    /** request() that first waits for the websocket (it may still be connecting). */
    private suspend fun request(event: String, data: JSONObject = JSONObject()): WsResponse {
        withTimeoutOrNull(8_000) { WebSocketManager.state.first { it == WsState.CONNECTED } }
        return WebSocketManager.request(event, data)
    }

    private suspend fun sendStart(callId: String, conversationId: Int, isVideo: Boolean, sdp: String) {
        if (current()?.callId != callId) return
        val response = request(
            "call:start",
            JSONObject()
                .put("call_id", callId)
                .put("conversation_id", conversationId)
                .put("is_video", isVideo)
                .put("sdp", sdp)
        )
        // I hung up while the request was on its way
        if (current()?.callId != callId) {
            request("call:end", JSONObject().put("call_id", callId).put("reason", "hangup"))
            return
        }
        if (!response.success || response.data?.optBoolean("started") != true) {
            val busy = response.data?.optString("reason") == "busy"
            finish(if (busy) "busy" else "failed", tellServer = false)
            return
        }
        flushSignals()
        val call = current() ?: return
        if (call.stage == CallStage.OUTGOING) {
            _state.value = call.copy(stage = CallStage.RINGING)
            CallAudio.startRingback()
        }
    }

    private suspend fun sendAnswer(callId: String, sdp: String) {
        if (current()?.callId != callId) return
        val response = request("call:answer", JSONObject().put("call_id", callId).put("sdp", sdp))
        if (current()?.callId != callId) return
        if (!response.success || response.data?.optBoolean("answered") != true) {
            finish("failed", tellServer = false)
            return
        }
        flushSignals()
        val signals = response.data?.optJSONArray("signals") ?: return
        for (i in 0 until signals.length()) handleSignal(signals.getJSONObject(i))
    }

    /** Runs every time the websocket connects. */
    private suspend fun checkPending() {
        val response = WebSocketManager.request("call:pending")
        val data = response.data ?: return
        if (!response.success) return

        val incoming = data.optJSONObject("incoming")
        if (incoming != null) {
            onIncomingJson(incoming)
            return
        }
        // the server doesn't have my call any more (it ended while I was disconnected)
        val call = current() ?: return
        val serverId = if (data.isNull("active_call_id")) null else data.getString("active_call_id")
        val serverShouldKnow = registered || call.stage == CallStage.INCOMING
        if (serverShouldKnow && serverId != call.callId) {
            finish(if (call.stage == CallStage.INCOMING) "missed" else "disconnected", tellServer = false)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Start / end of a call
    // ---------------------------------------------------------------------------------------

    private fun newCall(call: CallState) {
        offer = CompletableDeferred()
        registered = false
        unsentSignals.clear()
        _state.value = call
        WebSocketManager.setKeepAlive(true) // stay connected in the background until the call ends
    }

    /** Foreground service + audio routing. Only when I am actually calling / answering. */
    private fun startMedia() {
        val call = current() ?: return
        CallService.start(appContext, call.peerName, call.isVideo)
        CallAudio.start(appContext, call.speakerOn, call.isVideo)
    }

    private fun startTimeout(millis: Long, reason: String, tellServer: Boolean = true) {
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(millis)
            finish(reason, tellServer)
        }
    }

    private suspend fun createClient(callId: String): WebRtcClient? {
        val response = request("call:iceServers")
        if (current()?.callId != callId) return null

        val servers = mutableListOf<PeerConnection.IceServer>()
        val list = response.data?.optJSONArray("ice_servers")
        if (list != null) {
            for (i in 0 until list.length()) {
                val item = list.getJSONObject(i)
                val urls = mutableListOf<String>()
                val array = item.optJSONArray("urls")
                if (array == null) urls.add(item.getString("urls"))
                else for (j in 0 until array.length()) urls.add(array.getString(j))
                servers.add(
                    PeerConnection.IceServer.builder(urls)
                        .setUsername(item.optString("username"))
                        .setPassword(item.optString("credential"))
                        .createIceServer()
                )
            }
        }

        return try {
            val client = WebRtcClient(
                context = appContext,
                iceServers = servers,
                isVideo = current()?.isVideo == true,
                onIceCandidate = { candidate -> onThisCall(callId) { sendSignal(candidate) } },
                onRemoteVideo = { track -> onThisCall(callId) { _remoteVideo.value = track } },
                onConnected = { onThisCall(callId) { connected() } },
                onFailed = { onThisCall(callId) { finish("failed", tellServer = true) } },
            )
            rtc = client
            _localVideo.value = client.localVideoTrack
            client
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't start WebRTC", e)
            finish("failed", tellServer = true)
            null
        }
    }

    // WebRTC callbacks come on their own threads, and may arrive after the call is over
    private fun onThisCall(callId: String, block: () -> Unit) {
        scope.launch { if (current()?.callId == callId) block() }
    }

    private fun connected() {
        val call = current() ?: return
        if (call.stage == CallStage.CONNECTED) return
        timeoutJob?.cancel()
        CallAudio.stopRingback()
        _state.value = call.copy(stage = CallStage.CONNECTED, connectedAtMillis = System.currentTimeMillis())
        CallLogStore.answered(call.callId)
        // tells the other side if I turned my camera off before we were connected
        if (call.isVideo && !call.videoOn) sendSignal(JSONObject().put("video_on", false))
    }

    private fun finish(reason: String, tellServer: Boolean) {
        val call = current() ?: return
        overCallIds.add(call.callId)
        _state.value = call.copy(stage = CallStage.ENDED, endText = endText(reason))

        timeoutJob?.cancel()
        CallLogStore.finish(call.callId, reason)
        CallNotifications.cancelIncoming(appContext)
        _localVideo.value = null
        _remoteVideo.value = null
        rtc?.close()
        rtc = null
        CallAudio.stop()
        CallService.stop(appContext)

        scope.launch {
            if (tellServer) {
                val serverReason = if (reason == "missed") "hangup" else reason
                request("call:end", JSONObject().put("call_id", call.callId).put("reason", serverReason))
            }
            delay(ENDED_SCREEN_MS)
            if (_state.value?.callId == call.callId) _state.value = null
            if (current() == null) WebSocketManager.setKeepAlive(false)
        }
    }

    private fun endText(reason: String): String = when (reason) {
        "declined" -> "Call declined"
        "busy" -> "Busy"
        "missed" -> "No answer"
        "answered_elsewhere" -> "Answered on another device"
        "disconnected" -> "Connection lost"
        "failed" -> "Call failed"
        else -> "Call ended"
    }
}
