package com.sifat.pingpong.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.sifat.pingpong.MainActivity

/** The one place that builds and shows notifications. Every push handler uses this. */
object AppNotifications {

    const val CHANNEL_MESSAGES = "messages"
    const val CHANNEL_CONVERSATIONS = "conversations"

    /** Added to the conversation id, so one conversation always replaces its own notification. */
    const val NEW_CONVERSATION_ID_BASE = 1_000_000

    /** Put on the intent of the notification, for opening that chat later (MainActivity doesn't read it yet). */
    const val EXTRA_CONVERSATION_ID = "conversation_id"

    /** @return false when it could not be shown (no notification permission). */
    @SuppressLint("MissingPermission") // checked just below
    fun show(
        context: Context,
        notificationId: Int,
        channelId: String,
        title: String,
        body: String,
        conversationId: Int? = null,
    ): Boolean {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false

        ensureChannels(app)

        val intent = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (conversationId != null) intent.putExtra(EXTRA_CONVERSATION_ID, conversationId)
        val openApp = PendingIntent.getActivity(
            app, notificationId, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(app, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat) // TODO: replace with the app icon
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(openApp)
            .build()
        NotificationManagerCompat.from(app).notify(notificationId, notification)
        return true
    }

    // creating a channel that already exists does nothing
    private fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH)
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_CONVERSATIONS, "New conversations", NotificationManager.IMPORTANCE_HIGH)
        )
    }
}
