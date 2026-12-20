package com.sifat.pingpong.firebase

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.sifat.pingpong.firebase.push.PushRouter
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

class PingPongMessagingService : FirebaseMessagingService() {

    /** Called when FCM rotates the token. TODO(backend): send the new token to the server. */
    override fun onNewToken(token: String) {
        Log.d(TAG, "New FCM token: $token")
    }

    /**
     * The backend sends DATA-ONLY, high-priority messages, so this runs in the foreground and the
     * background (even in Doze). It runs on a background thread, and the process may be killed
     * soon after it returns, so the work is finished here (with a time limit) before returning.
     * Which code does the work is decided by PushRouter (data["type"]).
     */
    override fun onMessageReceived(message: RemoteMessage) {
        Log.d(TAG, "FCM received. priority=${message.priority} type=${message.data["type"]}")
        runBlocking {
            val finished = withTimeoutOrNull(WORK_LIMIT_MS) {
                PushRouter.route(applicationContext, message.data)
            }
            if (finished == null) Log.w(TAG, "Push handling took too long and was cancelled")
        }
    }

    companion object {
        private const val TAG = "PingPongFcm"
        private const val WORK_LIMIT_MS = 18_000L // FCM gives about 20 seconds
    }
}
