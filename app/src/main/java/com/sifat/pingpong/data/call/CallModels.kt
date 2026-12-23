package com.sifat.pingpong.data.call

enum class CallStage { OUTGOING, RINGING, INCOMING, CONNECTING, CONNECTED, ENDED }

/** Everything the call screen needs. null state = no call. */
data class CallState(
    val callId: String,
    val conversationId: Int,
    val peerName: String,
    val peerPic: String?,
    val isVideo: Boolean,
    val isCaller: Boolean,
    val stage: CallStage,
    val muted: Boolean = false,
    val speakerOn: Boolean = false,
    val videoOn: Boolean = true,       // my camera
    val peerVideoOn: Boolean = true,   // their camera
    val connectedAtMillis: Long = 0,
    val endText: String = "",
    val answerRequested: Boolean = false, // "Answer" was tapped on the notification
)
