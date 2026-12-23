package com.sifat.pingpong.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.call.CallManager
import com.sifat.pingpong.data.local.LocalDatabase
import com.sifat.pingpong.data.ws.WebSocketManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** "Decline" on the ringing notification: tells the server without opening the app. */
class CallActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val callId = intent.getStringExtra(CallNotifications.EXTRA_CALL_ID) ?: return
        val app = context.applicationContext

        // the process may have been started just for this
        AuthRepository.init(app)
        LocalDatabase.init(app)
        CallManager.start(app)
        WebSocketManager.start()

        val result = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            withTimeoutOrNull(9_000) { CallManager.declineFromNotification(callId) }
            result.finish()
        }
    }
}
