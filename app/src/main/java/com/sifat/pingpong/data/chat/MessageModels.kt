package com.sifat.pingpong.data.chat

import com.sifat.pingpong.ui.model.MessageStatus
import org.json.JSONException
import org.json.JSONObject

/** Constants for the encrypted JSON payload `type` field sent via `message:send`. */
object MessageEventType {
    const val NEW_MESSAGE = "new_message"
    const val REPLY = "reply"
    const val REACTION = "reaction"
    const val FORWARD = "forward"
    const val DELETE = "delete" // delete for everyone
    const val EDIT = "edit"

    const val EDIT_WINDOW_MS = 10L * 60L * 1000L // 10 minutes
    val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢")
}

/**
 * Plaintext JSON encrypted per recipient device with libsodium and sent as `ciphertext`.
 */
data class EncryptedMessagePayload(
    val type: String,
    val message: String,
    val onMessage: String? = null,
    val sentAt: Long = System.currentTimeMillis(),
    val replyPreview: String? = null,
    val isForwarded: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        if (!onMessage.isNullOrBlank()) put("on_message", onMessage)
        put("message", message)
        put("sent_at", sentAt)
        if (!replyPreview.isNullOrBlank()) put("reply_preview", replyPreview)
        if (isForwarded) put("is_forwarded", true)
    }

    companion object {
        fun fromJson(text: String): EncryptedMessagePayload? = try {
            val o = JSONObject(text)
            val type = o.optString("type").takeIf { it.isNotBlank() } ?: return null
            val onMessage = if (o.isNull("on_message")) null
            else o.optString("on_message").takeIf { it.isNotBlank() }
            val message = if (o.isNull("message")) "" else o.optString("message")
            val sentAt = o.optLong("sent_at", System.currentTimeMillis())
                .takeIf { it > 0L } ?: System.currentTimeMillis()
            val replyPreview = if (o.isNull("reply_preview")) null
            else o.optString("reply_preview").takeIf { it.isNotBlank() }
            val isForwarded = o.optBoolean("is_forwarded", false) || type == MessageEventType.FORWARD
            EncryptedMessagePayload(
                type = type,
                message = message,
                onMessage = onMessage,
                sentAt = sentAt,
                replyPreview = replyPreview,
                isForwarded = isForwarded,
            )
        } catch (_: JSONException) {
            null
        }
    }
}

data class MessageReactionSummary(
    val emoji: String,
    val count: Int,
    val isMine: Boolean,
)

/** A visible message loaded from SQLite for the conversation screen. */
data class ChatMessage(
    val localId: Long,
    val eventId: String,
    val conversationId: Int,
    val seq: Long?,
    val senderId: Int,
    val senderName: String,
    val senderPic: String?,
    val isMine: Boolean,
    val body: String,
    val replyToEventId: String?,
    val replyPreview: String?,
    val replySenderName: String?,
    val isForwarded: Boolean,
    val sendState: String, // "sending" | "queued" | "sent" | "failed"
    val status: MessageStatus,
    val sentAt: Long,
    val editedAt: Long?,
    val deletedAt: Long?,
    val reactions: List<MessageReactionSummary> = emptyList(),
) {
    val isDeleted: Boolean get() = deletedAt != null
    val isEdited: Boolean get() = editedAt != null
    val isFailed: Boolean get() = sendState == "failed"

    fun canEdit(nowMillis: Long = System.currentTimeMillis()): Boolean =
        isMine && !isDeleted && !isForwarded && (nowMillis - sentAt) in 0..MessageEventType.EDIT_WINDOW_MS
}

data class RecipientDevice(
    val deviceId: Int,
    val userId: Int,
    val publicKey: String,
)

data class ConversationMeta(
    val conversationId: Int,
    val isGroup: Boolean,
    val title: String,
    val pic: String?,
)

data class NotificationMessageLine(
    val senderId: Int,
    val senderName: String,
    val senderPic: String?,
    val body: String,
    val timestamp: Long,
)
