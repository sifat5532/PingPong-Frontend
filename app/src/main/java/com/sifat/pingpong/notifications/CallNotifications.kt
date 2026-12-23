package com.sifat.pingpong.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.sifat.pingpong.MainActivity
import com.sifat.pingpong.R

/** Ringing and ongoing call notifications. The ringing channel is what plays the ringtone. */
object CallNotifications {

    private const val CHANNEL_RINGING = "calls_ringing"
    private const val CHANNEL_ONGOING = "calls_ongoing"
    private const val INCOMING_ID = 2_000_001
    const val ONGOING_ID = 2_000_002

    const val EXTRA_CALL_ID = "call_id"
    const val EXTRA_CALL_NAME = "call_name"
    const val EXTRA_CALL_VIDEO = "call_video"
    const val EXTRA_CALL_CONVERSATION = "call_conversation_id"
    const val EXTRA_CALL_ANSWER = "call_answer"

    @SuppressLint("MissingPermission") // checked in canNotify
    fun showIncoming(context: Context, callId: String, conversationId: Int, name: String, isVideo: Boolean) {
        val app = context.applicationContext
        if (!canNotify(app)) return
        ensureChannels(app)
        // Posting again would cut off the ringtone that is already playing
        val alreadyRinging = app.getSystemService(NotificationManager::class.java)
            .activeNotifications
            .any { it.id == INCOMING_ID && it.notification.extras.getString(EXTRA_CALL_ID) == callId }
        if (alreadyRinging) return

        fun openApp(requestCode: Int, answer: Boolean): PendingIntent {
            val intent = Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_CALL_ID, callId)
                .putExtra(EXTRA_CALL_NAME, name)
                .putExtra(EXTRA_CALL_VIDEO, isVideo)
                .putExtra(EXTRA_CALL_CONVERSATION, conversationId)
                .putExtra(EXTRA_CALL_ANSWER, answer)
            return PendingIntent.getActivity(
                app, requestCode, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }

        val decline = PendingIntent.getBroadcast(
            app, 3,
            Intent(app, CallActionReceiver::class.java).putExtra(EXTRA_CALL_ID, callId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(app, CHANNEL_RINGING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(name)
            .setContentText(if (isVideo) "Incoming video call" else "Incoming voice call")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(45_000)
            .setContentIntent(openApp(1, answer = false))
            .setFullScreenIntent(openApp(1, answer = false), true)
            .addAction(0, "Decline", decline)
            .addAction(0, "Answer", openApp(2, answer = true))
            .addExtras(android.os.Bundle().apply { putString(EXTRA_CALL_ID, callId) })
            .build()
        notification.flags = notification.flags or Notification.FLAG_INSISTENT // keep ringing
        NotificationManagerCompat.from(app).notify(INCOMING_ID, notification)
    }

    fun cancelIncoming(context: Context) {
        NotificationManagerCompat.from(context).cancel(INCOMING_ID)
    }

    fun showMissed(context: Context, callId: String, name: String, isVideo: Boolean) {
        AppNotifications.show(
            context,
            notificationId = callId.hashCode(), // the same missed call never shows twice
            channelId = AppNotifications.CHANNEL_MESSAGES,
            title = name,
            body = if (isVideo) "Missed video call" else "Missed voice call",
        )
    }

    fun ongoing(context: Context, name: String, isVideo: Boolean): Notification {
        ensureChannels(context)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openApp = PendingIntent.getActivity(
            context, 4, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(context, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(name)
            .setContentText(if (isVideo) "Ongoing video call" else "Ongoing voice call")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setContentIntent(openApp)
            .build()
    }

    private fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val ringing = NotificationChannel(CHANNEL_RINGING, "Incoming calls", NotificationManager.IMPORTANCE_HIGH)
        ringing.setSound(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
        )
        ringing.enableVibration(true)
        ringing.vibrationPattern = longArrayOf(0, 1000, 1000)
        manager.createNotificationChannel(ringing)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ONGOING, "Ongoing call", NotificationManager.IMPORTANCE_LOW)
        )
    }
}
