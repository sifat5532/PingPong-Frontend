package com.sifat.pingpong.firebase

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.sifat.pingpong.MainActivity

class PingPongMessagingService : FirebaseMessagingService() {

    /** Called when FCM rotates the token. TODO(backend): send the new token to the server. */
    override fun onNewToken(token: String) {
        Log.d(TAG, "New FCM token: $token")
    }

    /**
     * Your backend sends DATA-ONLY messages with android.priority = 'high',
     * so this is called both in foreground and background (even in Doze), and we build the
     * notification ourselves.
     * Keep the work here tiny (you only have a few seconds). Later: fetch the real message over
     * HTTP, then show the notification.
     */
    override fun onMessageReceived(message: RemoteMessage) {
        val priorityName = when (message.priority) {
            RemoteMessage.PRIORITY_HIGH -> "HIGH"
            RemoteMessage.PRIORITY_NORMAL -> "NORMAL"
            else -> "UNKNOWN"
        }
        Log.d(TAG, "FCM received. priority=$priorityName data=${message.data}")

        val data = message.data
        showNotification(
            title = data["title"] ?: "PingPong",
            body = data["body"] ?: "New message"
        )
    }

    private fun showNotification(title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Messages", NotificationManager.IMPORTANCE_HIGH)
        )

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat) // TODO: replace with the app icon
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()

        NotificationManagerCompat.from(this).notify(
            System.currentTimeMillis().toInt(),
            notification
        )
    }

    companion object {
        private const val TAG = "PingPongFcm"
        private const val CHANNEL_ID = "messages"
    }
}