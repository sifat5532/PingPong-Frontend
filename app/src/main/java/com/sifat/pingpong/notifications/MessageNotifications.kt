package com.sifat.pingpong.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import com.sifat.pingpong.MainActivity
import com.sifat.pingpong.data.chat.ConversationMeta
import com.sifat.pingpong.data.chat.NotificationMessageLine
import com.sifat.pingpong.data.image.AvatarKind
import com.sifat.pingpong.data.image.AvatarLoader
import com.sifat.pingpong.data.local.LocalMessageStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * WhatsApp-style grouped message notifications using `NotificationCompat.MessagingStyle`:
 *  - Shows conversation name, message text, and circular DP bitmap (falls back to initials avatar).
 *  - All unread messages in the same conversation stack into ONE notification.
 *  - Multiple conversations group under a single summary notification.
 *  - Group chats prefix each message with the sender's first word only.
 *  - Direct chats show no sender prefix inside the message line.
 */
object MessageNotifications {

    private const val MESSAGE_NOTIFICATION_ID_BASE = 2_000_000
    private const val MESSAGES_GROUP_KEY = "com.sifat.pingpong.MESSAGES"
    private const val MESSAGES_SUMMARY_ID = 1_999_999

    private val activeConversations = ConcurrentHashMap<Int, String>() // conversationId -> title

    private val _openConversationRequests = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    /** Emits when the user taps a message notification; PingPongApp observes and opens that chat. */
    val openConversationRequests: SharedFlow<Int> = _openConversationRequests.asSharedFlow()

    fun requestOpenConversation(conversationId: Int) {
        if (conversationId > 0) _openConversationRequests.tryEmit(conversationId)
    }

    /** Shows or updates the grouped notification for [conversationId] using unread messages in SQLite. */
    @SuppressLint("MissingPermission")
    suspend fun showForConversation(context: Context, conversationId: Int) {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val meta = LocalMessageStore.conversationMeta(conversationId) ?: return
        val lines = LocalMessageStore.unreadNotificationLines(conversationId, limit = 8)
        if (lines.isEmpty()) return

        ensureChannel(app)

        val me = Person.Builder().setName("You").build()
        val convBitmap = loadCircularAvatar(
            name = meta.title,
            pic = meta.pic,
            kind = if (meta.isGroup) AvatarKind.GROUP else AvatarKind.PROFILE
        )
        val convIcon = IconCompat.createWithBitmap(convBitmap)

        val style = NotificationCompat.MessagingStyle(me)
        if (meta.isGroup) {
            style.setGroupConversation(true)
            style.setConversationTitle(meta.title)
        } else {
            style.setGroupConversation(false)
        }

        val senderIcons = HashMap<Int, IconCompat>()
        for (line in lines) {
            val person = if (meta.isGroup) {
                val firstName = firstWord(line.senderName)
                val icon = senderIcons.getOrPut(line.senderId) {
                    IconCompat.createWithBitmap(
                        loadCircularAvatar(line.senderName, line.senderPic, AvatarKind.PROFILE)
                    )
                }
                Person.Builder()
                    .setKey(line.senderId.toString())
                    .setName(firstName)
                    .setIcon(icon)
                    .build()
            } else {
                Person.Builder()
                    .setKey(line.senderId.toString())
                    .setName(meta.title)
                    .setIcon(convIcon)
                    .build()
            }
            style.addMessage(line.body, line.timestamp, person)
        }

        val notificationId = MESSAGE_NOTIFICATION_ID_BASE + conversationId
        val intent = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(AppNotifications.EXTRA_CONVERSATION_ID, conversationId)
        val pendingIntent = PendingIntent.getActivity(
            app,
            notificationId,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val lastLine = lines.last()
        val previewText = if (meta.isGroup) "${firstWord(lastLine.senderName)}: ${lastLine.body}"
        else lastLine.body

        val notification = NotificationCompat.Builder(app, AppNotifications.CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setLargeIcon(convBitmap)
            .setContentTitle(meta.title)
            .setContentText(previewText)
            .setStyle(style)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(MESSAGES_GROUP_KEY)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setWhen(lastLine.timestamp)
            .setShowWhen(true)
            .setNumber(lines.size)
            .setContentIntent(pendingIntent)
            .build()

        activeConversations[conversationId] = meta.title
        val manager = NotificationManagerCompat.from(app)
        manager.notify(notificationId, notification)
        updateSummary(app, manager)
    }

    /** Clears the notification for [conversationId] (called when user opens the conversation). */
    @SuppressLint("MissingPermission")
    fun clear(context: Context, conversationId: Int) {
        val app = context.applicationContext
        val manager = NotificationManagerCompat.from(app)
        manager.cancel(MESSAGE_NOTIFICATION_ID_BASE + conversationId)
        activeConversations.remove(conversationId)
        updateSummary(app, manager)
    }

    @SuppressLint("MissingPermission")
    private fun updateSummary(context: Context, manager: NotificationManagerCompat) {
        if (activeConversations.size <= 1) {
            manager.cancel(MESSAGES_SUMMARY_ID)
            return
        }
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pendingIntent = PendingIntent.getActivity(
            context,
            MESSAGES_SUMMARY_ID,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val summary = NotificationCompat.Builder(context, AppNotifications.CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("PingPong")
            .setContentText("${activeConversations.size} conversations with new messages")
            .setStyle(
                NotificationCompat.InboxStyle()
                    .setSummaryText("${activeConversations.size} chats")
            )
            .setGroup(MESSAGES_GROUP_KEY)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        manager.notify(MESSAGES_SUMMARY_ID, summary)
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                AppNotifications.CHANNEL_MESSAGES,
                "Messages",
                NotificationManager.IMPORTANCE_HIGH
            )
        )
    }

    private fun firstWord(fullName: String): String =
        fullName.trim().substringBefore(' ').ifBlank { "Someone" }

    private suspend fun loadCircularAvatar(
        name: String,
        pic: String?,
        kind: AvatarKind,
    ): Bitmap {
        val raw = if (!pic.isNullOrBlank()) {
            AvatarLoader.cached(pic, kind) ?: AvatarLoader.load(pic, kind)
        } else null
        return if (raw != null) toCircularBitmap(raw, 128) else initialsBitmap(name, 128)
    }

    private fun toCircularBitmap(src: Bitmap, sizePx: Int): Bitmap {
        val scaled = Bitmap.createScaledBitmap(src, sizePx, sizePx, true)
        val output = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val radius = sizePx / 2f
        canvas.drawCircle(radius, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(scaled, Rect(0, 0, sizePx, sizePx), Rect(0, 0, sizePx, sizePx), paint)
        return output
    }

    private fun initialsBitmap(name: String, sizePx: Int): Bitmap {
        val palette = intArrayOf(
            Color.parseColor("#2563EB"),
            Color.parseColor("#7C3AED"),
            Color.parseColor("#0EA5E9"),
            Color.parseColor("#4F46E5"),
            Color.parseColor("#0284C7"),
        )
        val bg = palette[Math.floorMod(name.hashCode(), palette.size)]
        val initials = name.split(" ")
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
            .ifBlank { "?" }

        val output = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg }
        val r = sizePx / 2f
        canvas.drawCircle(r, r, r, bgPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = sizePx * 0.4f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val y = r - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(initials, r, y, textPaint)
        return output
    }
}
