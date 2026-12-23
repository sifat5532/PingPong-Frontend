package com.sifat.pingpong.data.call

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import com.sifat.pingpong.notifications.CallNotifications

/**
 * Foreground service of a running call. While it runs, Android keeps the app (and its websocket)
 * alive and lets it use the microphone / camera in the background.
 */
class CallService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val name = intent?.getStringExtra(EXTRA_NAME) ?: "PingPong"
        val isVideo = intent?.getBooleanExtra(EXTRA_VIDEO, false) ?: false

        var type = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (isVideo) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        try {
            ServiceCompat.startForeground(
                this, CallNotifications.ONGOING_ID, CallNotifications.ongoing(this, name, isVideo), type
            )
        } catch (e: Exception) {
            Log.e("PingPongCall", "Couldn't start the call service", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    // swiped away from recents: end the call properly
    override fun onTaskRemoved(rootIntent: Intent?) {
        CallManager.hangUp()
        stopSelf()
    }

    companion object {
        private const val EXTRA_NAME = "name"
        private const val EXTRA_VIDEO = "video"

        // called while the app is on screen (calling / answering), so startService is allowed
        fun start(context: Context, name: String, isVideo: Boolean) {
            val intent = Intent(context, CallService::class.java)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_VIDEO, isVideo)
            runCatching { context.startService(intent) }
                .onFailure { Log.e("PingPongCall", "Couldn't start the call service", it) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallService::class.java))
        }
    }
}
