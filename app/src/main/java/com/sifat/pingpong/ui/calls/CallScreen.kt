package com.sifat.pingpong.ui.calls

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.sifat.pingpong.data.call.CallManager
import com.sifat.pingpong.data.call.CallStage
import com.sifat.pingpong.data.call.CallState
import com.sifat.pingpong.data.call.WebRtcClient
import com.sifat.pingpong.ui.components.Avatar
import kotlinx.coroutines.delay
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** Full screen call UI, drawn above the whole app. Shows nothing when there is no call. */
@Composable
fun CallScreen() {
    val state by CallManager.state.collectAsState()
    val call = state ?: return

    val localVideo by CallManager.localVideo.collectAsState()
    val remoteVideo by CallManager.remoteVideo.collectAsState()
    val withPermission = rememberCallPermission()
    val activity = LocalActivity.current
    val focus: FocusManager = LocalFocusManager.current

    // close the keyboard of the chat below
    LaunchedEffect(call.callId) { focus.clearFocus() }

    // back doesn't end the call, it only leaves the app (the call goes on in the background)
    BackHandler { activity?.moveTaskToBack(true) }

    fun answer() = withPermission(call.isVideo) { CallManager.answer() }
    LaunchedEffect(call.answerRequested) {
        if (call.answerRequested) answer()
    }

    val showRemoteVideo = call.isVideo && call.stage == CallStage.CONNECTED && call.peerVideoOn && remoteVideo != null

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0E1621))
            .pointerInput(Unit) { detectTapGestures { } } // nothing below can be tapped
    ) {
        if (showRemoteVideo) VideoView(remoteVideo!!, Modifier.fillMaxSize())

        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                call.peerName,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Spacer(Modifier.height(4.dp))
            CallStatus(call)

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (!showRemoteVideo) Avatar(name = call.peerName, imageFile = call.peerPic, size = 140.dp)
                val local = localVideo
                if (local != null && call.videoOn) {
                    VideoView(
                        local,
                        Modifier.align(Alignment.BottomEnd).size(width = 110.dp, height = 160.dp),
                        onTop = true,
                        mirror = true,
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                when (call.stage) {
                    CallStage.ENDED -> Spacer(Modifier.size(64.dp))
                    CallStage.INCOMING -> {
                        CallButton(Icons.Default.CallEnd, "Decline", Color(0xFFE53935)) { CallManager.decline() }
                        CallButton(
                            if (call.isVideo) Icons.Default.Videocam else Icons.Default.Call,
                            "Answer",
                            Color(0xFF2E7D32),
                        ) { answer() }
                    }
                    else -> {
                        CallButton(Icons.AutoMirrored.Filled.VolumeUp, "Speaker", active = call.speakerOn) {
                            CallManager.toggleSpeaker()
                        }
                        if (call.isVideo) {
                            CallButton(
                                if (call.videoOn) Icons.Default.Videocam else Icons.Default.VideocamOff,
                                "Video",
                                active = !call.videoOn,
                            ) { CallManager.toggleVideo() }
                        }
                        CallButton(
                            if (call.muted) Icons.Default.MicOff else Icons.Default.Mic,
                            "Mute",
                            active = call.muted,
                        ) { CallManager.toggleMute() }
                        CallButton(Icons.Default.CallEnd, "End call", Color(0xFFE53935)) { CallManager.hangUp() }
                    }
                }
            }
        }
    }
}

@Composable
private fun CallStatus(call: CallState) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(call.stage) {
        while (call.stage == CallStage.CONNECTED) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val text = when (call.stage) {
        CallStage.OUTGOING -> "Calling…"
        CallStage.RINGING -> "Ringing…"
        CallStage.INCOMING -> if (call.isVideo) "Incoming video call" else "Incoming voice call"
        CallStage.CONNECTING -> "Connecting…"
        CallStage.CONNECTED -> {
            val seconds = ((now - call.connectedAtMillis) / 1000).coerceAtLeast(0)
            "%02d:%02d".format(seconds / 60, seconds % 60)
        }
        CallStage.ENDED -> call.endText
    }
    Text(text, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.8f))
}

@Composable
private fun CallButton(
    icon: ImageVector,
    label: String,
    color: Color? = null,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    val background = color ?: if (active) Color.White else Color.White.copy(alpha = 0.2f)
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(64.dp),
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = background,
            contentColor = if (color == null && active) Color.Black else Color.White,
        ),
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(28.dp))
    }
}

@Composable
private fun VideoView(track: VideoTrack, modifier: Modifier, onTop: Boolean = false, mirror: Boolean = false) {
    key(track) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                SurfaceViewRenderer(context).apply {
                    init(WebRtcClient.eglBase.eglBaseContext, null)
                    setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                    setMirror(mirror)
                    setZOrderMediaOverlay(onTop) // my small preview stays above their video
                    runCatching { track.addSink(this) }
                }
            },
            onRelease = { view ->
                runCatching { track.removeSink(view) } // the track may already be disposed
                view.release()
            },
        )
    }
}
