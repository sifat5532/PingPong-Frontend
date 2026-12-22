package com.sifat.pingpong.data.chat

import androidx.compose.runtime.Immutable
import com.sifat.pingpong.ui.model.MessageStatus
import org.json.JSONArray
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
    const val MEDIA = "media" // photos / files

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
    val attachments: List<MediaRef> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type)
        if (!onMessage.isNullOrBlank()) put("on_message", onMessage)
        put("message", message)
        put("sent_at", sentAt)
        if (!replyPreview.isNullOrBlank()) put("reply_preview", replyPreview)
        if (isForwarded) put("is_forwarded", true)
        if (attachments.isNotEmpty()) {
            put("attachments", JSONArray(attachments.map { it.toJson() }))
        }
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
                attachments = MediaRef.listFrom(o.optJSONArray("attachments")),
            )
        } catch (_: JSONException) {
            null
        }
    }
}

/** What the receiver needs to fetch and decrypt one file. Travels only inside the E2EE payload. */
data class MediaRef(
    val remoteId: String,
    val key: String,
    val header: String,
    val name: String,
    val mime: String,
    val size: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("remote_id", remoteId).put("key", key).put("header", header)
        .put("name", name).put("mime", mime).put("size", size)

    companion object {
        fun listFrom(array: JSONArray?): List<MediaRef> = buildList {
            for (i in 0 until (array?.length() ?: 0)) {
                val o = array?.optJSONObject(i) ?: continue
                add(
                    MediaRef(
                        o.optString("remote_id"), o.optString("key"), o.optString("header"),
                        o.optString("name"), o.optString("mime"), o.optLong("size")
                    )
                )
            }
        }
    }
}

/** One row of the local `attachments` table. */
@Immutable
data class Attachment(
    val id: Long,
    val position: Int,
    val mediaType: String, // image | video | audio | file
    val mimeType: String,
    val fileName: String,
    val sizeBytes: Long,
    val remoteId: String?,
    val key: ByteArray?,
    val header: ByteArray?,
    val localPath: String?,
    val state: String, // pending | uploading | uploaded | downloading | downloaded | failed
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Attachment) return false
        return id == other.id &&
            position == other.position &&
            mediaType == other.mediaType &&
            mimeType == other.mimeType &&
            fileName == other.fileName &&
            sizeBytes == other.sizeBytes &&
            remoteId == other.remoteId &&
            (key contentEquals other.key) &&
            (header contentEquals other.header) &&
            localPath == other.localPath &&
            state == other.state
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + position
        result = 31 * result + mediaType.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + (remoteId?.hashCode() ?: 0)
        result = 31 * result + (key?.contentHashCode() ?: 0)
        result = 31 * result + (header?.contentHashCode() ?: 0)
        result = 31 * result + (localPath?.hashCode() ?: 0)
        result = 31 * result + state.hashCode()
        return result
    }
}

@Immutable
data class MessageReactionSummary(
    val emoji: String,
    val count: Int,
    val isMine: Boolean,
)

/** A visible message loaded from SQLite for the conversation screen. */
@Immutable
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
    val attachments: List<Attachment> = emptyList(),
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
