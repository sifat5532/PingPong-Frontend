package com.sifat.pingpong.firebase.push

import android.content.Context
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.local.LocalDatabase
import com.sifat.pingpong.notifications.AppNotifications

/**
 * Sends every FCM data push to the handler of its "type".
 * To support a new push type: write a PushHandler and add it to [handlers]. Nothing else changes.
 */
object PushRouter {

    private const val TAG = "PingPongPush"

    private val handlers: Map<String, PushHandler> = listOf<PushHandler>(
        ConversationInfoPushHandler,
        DeviceNewPushHandler,          // <-- ADD
        DeviceLoggedOutPushHandler,    // <-- ADD
        GroupAdminChangedPushHandler,  // <-- ADD
        GroupMemberRemovedPushHandler, // <-- ADD
        GroupRemovedPushHandler,       // <-- ADD
        GroupDeletedPushHandler,       // <-- ADD
        MessagePushHandler,            // <-- ADD ('new_message')
        MediaDeletedPushHandler,
        IncomingCallPushHandler,       // 'incoming_call'
        CallEndedPushHandler,          // 'call_ended'
    ).associateBy { it.type }

    suspend fun route(context: Context, data: Map<String, String>) {
        val app = context.applicationContext
        val handler = data["type"]?.let { handlers[it] }

        if (handler == null) {
            // a type without a handler yet (e.g. 'new_message'): same generic notification as before
            AppNotifications.show(
                app,
                notificationId = System.currentTimeMillis().toInt(),
                channelId = AppNotifications.CHANNEL_MESSAGES,
                title = data["title"] ?: "PingPong",
                body = data["body"] ?: "New message",
            )
            return
        }

        // The push may have started the app process without MainActivity: set up what handlers need
        // (both calls do nothing when already initialized).
        AuthRepository.init(app)
        LocalDatabase.init(app)
        if (AuthRepository.session.value == null) {
            Log.d(TAG, "Push '${handler.type}' ignored: nobody is logged in")
            return
        }
        try {
            handler.handle(app, data)
        } catch (e: Exception) {
            Log.e(TAG, "Push handler '${handler.type}' failed", e)
        }
    }
}
