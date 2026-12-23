package com.sifat.pingpong.data.call

import android.content.Context
import android.util.Log
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/** One WebRTC peer connection. A new one for every call, [close] it when the call ends. */
class WebRtcClient(
    context: Context,
    iceServers: List<PeerConnection.IceServer>,
    isVideo: Boolean,
    private val onIceCandidate: (JSONObject) -> Unit,
    private val onRemoteVideo: (VideoTrack) -> Unit,
    private val onConnected: () -> Unit,
    private val onFailed: () -> Unit,
) {
    companion object {
        private const val TAG = "PingPongRtc"
        private const val STREAM_ID = "pingpong"

        /** Shared with the video views. Created once, never released. */
        val eglBase: EglBase by lazy { EglBase.create() }
    }

    private val factory: PeerConnectionFactory
    private val connection: PeerConnection

    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var capturer: CameraVideoCapturer? = null
    private var textureHelper: SurfaceTextureHelper? = null
    var localVideoTrack: VideoTrack? = null
        private set

    // candidates that arrive before the remote description has to wait
    private val waitingCandidates = mutableListOf<IceCandidate>()
    private var hasRemoteDescription = false
    private var closed = false

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions()
        )
        val audioModule = JavaAudioDeviceModule.builder(context.applicationContext).createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioModule)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
        audioModule.release() // the factory keeps its own reference

        val config = PeerConnection.RTCConfiguration(iceServers)
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN

        connection = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                onIceCandidate.invoke(
                    JSONObject()
                        .put("candidate", candidate.sdp)
                        .put("sdp_mid", candidate.sdpMid)
                        .put("sdp_m_line_index", candidate.sdpMLineIndex)
                )
            }

            override fun onTrack(transceiver: RtpTransceiver) {
                val track = transceiver.receiver.track()
                if (track is VideoTrack) onRemoteVideo(track)
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                if (newState == PeerConnection.PeerConnectionState.CONNECTED) onConnected()
                if (newState == PeerConnection.PeerConnectionState.FAILED) onFailed()
            }

            override fun onSignalingChange(state: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
            override fun onAddStream(stream: MediaStream) {}
            override fun onRemoveStream(stream: MediaStream) {}
            override fun onDataChannel(channel: DataChannel) {}
            override fun onRenegotiationNeeded() {}
        }) ?: error("createPeerConnection returned null")

        addAudio()
        if (isVideo) addVideo(context.applicationContext)
    }

    private fun addAudio() {
        val source = factory.createAudioSource(MediaConstraints())
        val track = factory.createAudioTrack("audio", source)
        connection.addTrack(track, listOf(STREAM_ID))
        audioSource = source
        audioTrack = track
    }

    private fun addVideo(context: Context) {
        val cameras = Camera2Enumerator(context)
        var cameraName: String? = null
        for (name in cameras.deviceNames) {
            if (cameras.isFrontFacing(name)) {
                cameraName = name
                break
            }
        }
        val name = cameraName ?: cameras.deviceNames.firstOrNull() ?: return

        val camera = cameras.createCapturer(name, null)
        val helper = SurfaceTextureHelper.create("CallCapture", eglBase.eglBaseContext)
        val source = factory.createVideoSource(false)
        camera.initialize(helper, context, source.capturerObserver)
        camera.startCapture(1280, 720, 30)
        val track = factory.createVideoTrack("video", source)
        connection.addTrack(track, listOf(STREAM_ID))

        capturer = camera
        textureHelper = helper
        videoSource = source
        localVideoTrack = track
    }

    fun createOffer(onSdp: (String) -> Unit) {
        connection.createOffer(sdpObserver(onCreated = { setLocal(it, onSdp) }), MediaConstraints())
    }

    fun createAnswer(offerSdp: String, onSdp: (String) -> Unit) {
        setRemote(SessionDescription(SessionDescription.Type.OFFER, offerSdp)) {
            connection.createAnswer(sdpObserver(onCreated = { setLocal(it, onSdp) }), MediaConstraints())
        }
    }

    fun setRemoteAnswer(answerSdp: String) {
        setRemote(SessionDescription(SessionDescription.Type.ANSWER, answerSdp)) {}
    }

    private fun setLocal(sdp: SessionDescription, onSdp: (String) -> Unit) {
        if (closed) return
        connection.setLocalDescription(sdpObserver(onSet = { onSdp(sdp.description) }), sdp)
    }

    private fun setRemote(sdp: SessionDescription, then: () -> Unit) {
        if (closed) return
        connection.setRemoteDescription(sdpObserver(onSet = {
            synchronized(waitingCandidates) {
                if (!closed) {
                    hasRemoteDescription = true
                    for (candidate in waitingCandidates) connection.addIceCandidate(candidate)
                    waitingCandidates.clear()
                    then()
                }
            }
        }), sdp)
    }

    fun addIceCandidate(data: JSONObject) {
        val candidate = IceCandidate(
            data.getString("sdp_mid"),
            data.getInt("sdp_m_line_index"),
            data.getString("candidate"),
        )
        synchronized(waitingCandidates) {
            if (closed) return
            if (hasRemoteDescription) connection.addIceCandidate(candidate)
            else waitingCandidates.add(candidate)
        }
    }

    fun setMuted(muted: Boolean) {
        audioTrack?.setEnabled(!muted)
    }

    fun setVideoEnabled(enabled: Boolean) {
        localVideoTrack?.setEnabled(enabled)
        // also stop the camera itself, so its indicator light goes off
        if (enabled) capturer?.startCapture(1280, 720, 30) else capturer?.stopCapture()
    }

    fun close() {
        synchronized(waitingCandidates) {
            if (closed) return
            closed = true
        }
        runCatching { capturer?.stopCapture() }
        capturer?.dispose()
        textureHelper?.dispose()
        connection.dispose()
        audioTrack?.dispose()
        localVideoTrack?.dispose()
        audioSource?.dispose()
        videoSource?.dispose()
        factory.dispose()
    }

    private fun sdpObserver(
        onCreated: (SessionDescription) -> Unit = {},
        onSet: () -> Unit = {},
    ) = object : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) = onCreated(sdp)
        override fun onSetSuccess() = onSet()
        override fun onCreateFailure(error: String?) {
            Log.e(TAG, "Creating SDP failed: $error")
            onFailed()
        }

        override fun onSetFailure(error: String?) {
            Log.e(TAG, "Setting SDP failed: $error")
            onFailed()
        }
    }
}
