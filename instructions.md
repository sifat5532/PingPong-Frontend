# Sending media: what to add and where

Line numbers refer to the files **as they are now** (before any edit). Within each file the edits are listed bottom to top, so applying them in order keeps the numbers correct.

## A. New files (create these, contents are in the zip)

- `app/src/main/java/com/sifat/pingpong/ui/conversation/AttachmentsContent.kt`
- `app/src/main/java/com/sifat/pingpong/data/media/MediaApi.kt`
- `app/src/main/java/com/sifat/pingpong/data/media/MediaCrypto.kt`
- `app/src/main/java/com/sifat/pingpong/data/media/MediaRepository.kt`
- `app/src/main/java/com/sifat/pingpong/data/local/LocalMediaStore.kt`
- `app/src/main/res/xml/file_paths.xml`

## B. Edits to existing files

### `app/src/main/AndroidManifest.xml`

**1. Insert after line 38**

Goes between:

```xml
            </intent-filter>
        </service>
        <!-- NEW CODE HERE -->
    </application>
 
```

New code:

```xml
 
        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.files"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/file_paths" />
        </provider>
```

### `app/src/main/java/com/sifat/pingpong/data/chat/MessageModels.kt`

**1. Insert after line 92**

Goes between:

```kotlin
    val deletedAt: Long?,
    val reactions: List<MessageReactionSummary> = emptyList(),
        // >>> NEW CODE HERE <<<
) {
    val isDeleted: Boolean get() = deletedAt != null
```

New code:

```kotlin
    val attachments: List<Attachment> = emptyList(),
```

**2. Insert after line 65**

Goes between:

```kotlin
}
 
        // >>> NEW CODE HERE <<<
data class MessageReactionSummary(
    val emoji: String,
```

New code:

```kotlin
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
)
 
```

**3. Insert after line 58**

Goes between:

```kotlin
                replyPreview = replyPreview,
                isForwarded = isForwarded,
        // >>> NEW CODE HERE <<<
            )
        } catch (_: JSONException) {
```

New code:

```kotlin
                attachments = MediaRef.listFrom(o.optJSONArray("attachments")),
```

**4. Insert after line 37**

Goes between:

```kotlin
        if (!replyPreview.isNullOrBlank()) put("reply_preview", replyPreview)
        if (isForwarded) put("is_forwarded", true)
        // >>> NEW CODE HERE <<<
    }
 
```

New code:

```kotlin
        if (attachments.isNotEmpty()) {
            put("attachments", JSONArray(attachments.map { it.toJson() }))
        }
```

**5. Insert after line 29**

Goes between:

```kotlin
    val replyPreview: String? = null,
    val isForwarded: Boolean = false,
        // >>> NEW CODE HERE <<<
) {
    fun toJson(): JSONObject = JSONObject().apply {
```

New code:

```kotlin
    val attachments: List<MediaRef> = emptyList(),
```

**6. Insert after line 14**

Goes between:

```kotlin
    const val DELETE = "delete" // delete for everyone
    const val EDIT = "edit"
        // >>> NEW CODE HERE <<<
 
    const val EDIT_WINDOW_MS = 10L * 60L * 1000L // 10 minutes
```

New code:

```kotlin
    const val MEDIA = "media" // photos / files
```

**7. Insert after line 3**

Goes between:

```kotlin
 
import com.sifat.pingpong.ui.model.MessageStatus
        // >>> NEW CODE HERE <<<
import org.json.JSONException
import org.json.JSONObject
```

New code:

```kotlin
import org.json.JSONArray
```

### `app/src/main/java/com/sifat/pingpong/data/chat/MessageRepository.kt`

**1. Insert after line 548**

Goes between:

```kotlin
                ProcessOutcome(ackable = true, shouldNotify = inserted && isFromOther && !isOpen)
            }
        // >>> NEW CODE HERE <<<
            MessageEventType.REACTION -> {
                val targetId = payload.onMessage
```

New code:

```kotlin
            MessageEventType.MEDIA -> {
                val inserted = LocalMessageStore.saveIncomingMessage(
                    eventId = eventId,
                    conversationId = conversationId,
                    seqNum = seqNum,
                    senderId = senderId,
                    senderDeviceId = senderDeviceId,
                    myUserId = session.userId,
                    body = payload.message,
                    replyToEventId = null,
                    replyPreview = null,
                    isForwarded = payload.isForwarded,
                    sentAt = payload.sentAt,
                    markRead = false,
                )
                LocalMediaStore.insert(
                    conversationId, eventId, senderId, MediaRepository.toAttachments(payload.attachments)
                )
                ProcessOutcome(ackable = true, shouldNotify = inserted && isFromOther && !isOpen)
            }
```

**2. Insert after line 361**

Goes between:

```kotlin
    }
 
        // >>> NEW CODE HERE <<<
    // ---------------------------------------------------------------------------------------
    // Incoming WS events
```

New code:

```kotlin
    /** Used by MediaRepository after the upload. Temp-open: the user may have left the chat meanwhile. */
    internal suspend fun sendMediaPayload(
        conversationId: Int,
        eventId: String,
        payload: EncryptedMessagePayload,
    ): SendMessageResult = encryptAndSendVisible(conversationId, eventId, payload, useTempOpen = true)
 
```

**3. Insert after line 351**

Goes between:

```kotlin
        val ref = LocalMessageStore.findMessageByEventId(conversationId, eventId)
            ?: return SendMessageResult.Failure("Message not found")
        // >>> NEW CODE HERE <<<
        LocalMessageStore.markMessageSending(eventId, conversationId)
        val payload = EncryptedMessagePayload(
```

New code:

```kotlin
        val context = appContext
        if (context != null && LocalMediaStore.forMessage(conversationId, eventId).isNotEmpty()) {
            return MediaRepository.retry(context, conversationId, eventId)
        }
```

**4. Replace line 185**

Find:

```kotlin
        val preview = (if (replyTo.isDeleted) "This message was deleted" else replyTo.body).take(120)
```

Replace with:

```kotlin
        val preview = (if (replyTo.isDeleted) "This message was deleted"
        else replyTo.body.ifBlank { "📎 Attachment" }).take(120)
```

Line before: `val sentAt = System.currentTimeMillis()`, line after: `LocalMessageStore.saveOutgoingMessage(`

**5. Insert after line 9**

Goes between:

```kotlin
import com.sifat.pingpong.data.local.LocalMessageStore
import com.sifat.pingpong.data.local.ReceiptWatermark
        // >>> NEW CODE HERE <<<
import com.sifat.pingpong.data.ws.WebSocketManager
import com.sifat.pingpong.data.ws.WsEvent
```

New code:

```kotlin
import com.sifat.pingpong.data.media.MediaRepository
```

**6. Insert after line 7**

Goes between:

```kotlin
import com.sifat.pingpong.data.crypto.CryptoManager
import com.sifat.pingpong.data.local.LocalChatStore
        // >>> NEW CODE HERE <<<
import com.sifat.pingpong.data.local.LocalMessageStore
import com.sifat.pingpong.data.local.ReceiptWatermark
```

New code:

```kotlin
import com.sifat.pingpong.data.local.LocalMediaStore
```

### `app/src/main/java/com/sifat/pingpong/data/local/LocalMessageStore.kt`

**1. Replace line 909**

Find:

```kotlin
    private fun emitChange(conversationId: Int) {
```

Replace with:

```kotlin
    internal fun emitChange(conversationId: Int) {
```

Line before: `(blank)`, line after: `_changes.tryEmit(conversationId)`

**2. Replace line 780**

Find:

```kotlin
                    SELECT m.sender_id, u.name, u.profile_pic, m.body,
```

Replace with:

```kotlin
                    SELECT m.sender_id, u.name, u.profile_pic,
                           CASE WHEN IFNULL(m.body, '') <> '' OR m.kind = 'text' THEN m.body
                                WHEN m.kind = 'image' THEN '📷 Photo'
                                ELSE '📎 File' END,
```

Line before: `"""`, line after: `COALESCE(m.sent_at, m.received_at)`

**3. Insert after line 513**

Goes between:

```kotlin
            }
            db.delete("message_reactions", "message_id = ?", arrayOf(row.first.toString()))
        // >>> NEW CODE HERE <<<
            db.update("messages", values, "message_id = ?", arrayOf(row.first.toString())) > 0
        }
```

New code:

```kotlin
            LocalMediaStore.deleteFor(db, row.first)
```

**4. Insert after line 186**

Goes between:

```kotlin
                                    deletedAt = if (c.isNull(14)) null else c.getLong(14),
                                    reactions = reactionsByMsg[localId].orEmpty(),
        // >>> NEW CODE HERE <<<
                                )
                            )
```

New code:

```kotlin
                                    attachments = attachmentsByMsg[localId].orEmpty(),
```

**5. Insert after line 101**

Goes between:

```kotlin
                    val db = LocalDatabase.database()
                    val reactionsByMsg = loadReactionsMap(db, conversationId, myUserId)
        // >>> NEW CODE HERE <<<
                    val list = mutableListOf<ChatMessage>()
                    db.rawQuery(
```

New code:

```kotlin
                    val attachmentsByMsg = LocalMediaStore.forConversation(db, conversationId)
```

### `app/src/main/java/com/sifat/pingpong/data/local/LocalChatStore.kt`

**1. Replace line 801**

Find:

```kotlin
                           v.last_message_body,      -- 5
```

Replace with:

```kotlin
                           CASE WHEN IFNULL(v.last_message_body, '') <> '' OR v.last_message_kind = 'text'
                                  THEN v.last_message_body
                                WHEN v.last_message_kind = 'image' THEN '📷 Photo'
                                ELSE '📎 File' END,      -- 5
```

Line before: `v.last_message_id,        -- 4`, line after: `v.last_message_deleted_at,-- 6`

### `app/src/main/java/com/sifat/pingpong/ui/conversation/ConversationScreen.kt`

**1. Replace line 936**

Find:

```kotlin
                leadingIcon = { Icon(Icons.Default.AttachFile, "Attach") },
```

Replace with:

```kotlin
                leadingIcon = {
                    IconButton(onClick = onAttach, enabled = editingMessage == null) {
                        Icon(Icons.Default.AttachFile, "Attach")
                    }
                },
```

Line before: `placeholder = { Text(if (editingMessage != null) "Edit message" else "Message") },`, line after: `maxLines = 5,`

**2. Replace line 879**

Find:

```kotlin
            else replyingTo?.body.orEmpty()
```

Replace with:

```kotlin
            else replyingTo?.body?.ifBlank { "📎 Attachment" }.orEmpty()
```

Line before: `val preview = if (isEditing) editingMessage?.body.orEmpty()`, line after: `Surface(`

**3. Insert after line 857**

Goes between:

```kotlin
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
        // >>> NEW CODE HERE <<<
    replyingTo: ChatMessage?,
    onCancelReply: () -> Unit,
```

New code:

```kotlin
    onAttach: () -> Unit,
```

**4. Replace lines 761-765**

Find:

```kotlin
                        Text(
                            message.body,
                            color = textColor,
                            style = MaterialTheme.typography.bodyLarge
                        )
```

Replace with:

```kotlin
                        if (message.attachments.isNotEmpty()) {
                            AttachmentsContent(
                                conversationId = message.conversationId,
                                attachments = message.attachments,
                                textColor = textColor,
                                onLongClick = onLongClick
                            )
                        }
                        if (message.body.isNotBlank()) {
                            Text(
                                message.body,
                                color = textColor,
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
```

Line before: `} else {`, line after: `}`

**5. Replace line 511**

Find:

```kotlin
                    val res = MessageRepository.sendForward(targetChat.id, msg.body)
```

Replace with:

```kotlin
                    val res = if (msg.attachments.isEmpty()) {
                        MessageRepository.sendForward(targetChat.id, msg.body)
                    } else {
                        MediaRepository.forward(context, targetChat.id, msg)
                    }
```

Line before: `scope.launch {`, line after: `val toastText = when (res) {`

**6. Insert after line 439**

Goes between:

```kotlin
                onDraftChange = { draft = it },
                onSend = sendAction,
        // >>> NEW CODE HERE <<<
                replyingTo = replyingTo,
                onCancelReply = { replyingTo = null },
```

New code:

```kotlin
                onAttach = {
                    if (isReal && editingMessage == null) filePicker.launch(arrayOf("*/*"))
                },
```

**7. Insert after line 298**

Goes between:

```kotlin
    }
 
        // >>> NEW CODE HERE <<<
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ConversationTopBar(
```

New code:

```kotlin
    // ---- attach files: pick, confirm with an optional caption, send ----
    var pickedFiles by remember(chatId) { mutableStateOf<List<Uri>>(emptyList()) }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.size > MediaRepository.MAX_FILES) {
            Toast.makeText(context, "You can send up to 5 files at once", Toast.LENGTH_SHORT).show()
        }
        pickedFiles = uris.take(MediaRepository.MAX_FILES)
    }
    if (pickedFiles.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { pickedFiles = emptyList() },
            title = { Text(if (pickedFiles.size == 1) "Send 1 file?" else "Send ${pickedFiles.size} files?") },
            text = {
                TextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("Caption (optional)") },
                    maxLines = 4
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val uris = pickedFiles
                    val caption = draft
                    pickedFiles = emptyList()
                    draft = ""
                    scope.launch {
                        val res = MediaRepository.send(context, chatId, uris, caption)
                        if (res is SendMessageResult.Failure) {
                            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text("Send") }
            },
            dismissButton = { TextButton(onClick = { pickedFiles = emptyList() }) { Text("Cancel") } }
        )
    }
 
```

**8. Insert after line 77**

Goes between:

```kotlin
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.local.LocalMessageStore
        // >>> NEW CODE HERE <<<
import com.sifat.pingpong.data.profile.UserProfileRepository
import com.sifat.pingpong.ui.components.Avatar
```

New code:

```kotlin
import com.sifat.pingpong.data.media.MediaRepository
```

**9. Insert after line 4**

Goes between:

```kotlin
import android.text.format.DateUtils
import android.widget.Toast
        // >>> NEW CODE HERE <<<
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
```

New code:

```kotlin
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
```

**10. Insert after line 3**

Goes between:

```kotlin
 
import android.text.format.DateUtils
        // >>> NEW CODE HERE <<<
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
```

New code:

```kotlin
import android.net.Uri
```

### Backend: `src/mediaSend/mediaSend.controller.js`

**1. Replace line 18**

Find:

```js
    res.status(error.statusCode || 500).json({ error: "Failed to get media" });
```

Replace with:

```js
    res.status(error.status || 500).json({ error: "Failed to get media" });
```

Line before: `} catch (error) {`, line after: `}`

**2. Replace line 7**

Find:

```js
    res.status(201).json({ message: "Media uploaded successfully", mediaIds: req.files.map(m => m.id) });
```

Replace with:

```js
    res.status(201).json({ message: "Media uploaded successfully", mediaIds: req.files.map(f => f.filename) });
```

Line before: `const media = await service.insertMedia({ files: req.files, conversation_id: req.validated.params.conversation_id, uploader_id: req.loggedInUser.user_id });`, line after: `} catch (error) {`
 