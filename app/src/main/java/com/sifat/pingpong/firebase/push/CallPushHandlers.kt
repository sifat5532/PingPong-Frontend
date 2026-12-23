package com.sifat.pingpong.firebase.push

import android.content.Context
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.call.CallLogStore
import com.sifat.pingpong.data.call.CallManager
import com.sifat.pingpong.notifications.CallNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * `incoming_call`: the app had no websocket, so just ring. The offer (SDP) is fetched with
 * call:pending after the user opens the app from the notification.
 */
object IncomingCallPushHandler : PushHandler {

    override val type: String = "incoming_call"

    override suspend fun handle(context: Context, data: Map<String, String>): Boolean {
        val callId = data["call_id"] ?: return false
        val conversationId = data["conversation_id"]?.toIntOrNull() ?: return false
        val name = data["caller_name"] ?: "PingPong"
        val isVideo = data["is_video"] == "true"

        CallLogStore.insert(callId, conversationId, data["caller_id"]?.toIntOrNull(), isVideo, outgoing = false)
        withContext(Dispatchers.Main) {
            CallNotifications.showIncoming(context, callId, conversationId, name, isVideo)
        }
        return true
    }
}

/** `call_ended`: stop ringing, show "missed call" if nobody picked up. */
object CallEndedPushHandler : PushHandler {

    override val type: String = "call_ended"

    override suspend fun handle(context: Context, data: Map<String, String>): Boolean {
        val callId = data["call_id"] ?: return false
        // if I am the caller, caller_name is my own name: no "missed call" for me
        val iAmCaller = data["caller_id"]?.toIntOrNull() == AuthRepository.session.value?.userId
        withContext(Dispatchers.Main) {
            CallManager.start(context) // does nothing when already started
            CallManager.onRemoteEnd(
                context, callId, data["reason"] ?: "",
                if (iAmCaller) "" else data["caller_name"] ?: "", data["is_video"] == "true",
            )
        }
        return true
    }
}
