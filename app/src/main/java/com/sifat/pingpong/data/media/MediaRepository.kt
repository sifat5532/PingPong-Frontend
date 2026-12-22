package com.sifat.pingpong.data.media

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.chat.Attachment
import com.sifat.pingpong.data.chat.ChatMessage
import com.sifat.pingpong.data.chat.EncryptedMessagePayload
import com.sifat.pingpong.data.chat.MediaRef
import com.sifat.pingpong.data.chat.MessageEventType
import com.sifat.pingpong.data.chat.MessageRepository
import com.sifat.pingpong.data.chat.SendMessageResult
import com.sifat.pingpong.data.local.LocalMediaStore
import com.sifat.pingpong.data.local.LocalMessageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Sending: copy into app storage -> save locally -> encrypt each file -> upload -> send the
 * ids + keys through the normal E2EE `message:send`.
 * Receiving: download -> decrypt -> keep in app storage.
 * Work runs in its own scope, so leaving the chat doesn't cancel a transfer.
 */
object MediaRepository {

    const val MAX_FILES = 5
    // backend limit is 25 MiB per ENCRYPTED file, so leave room for the encryption overhead
    private const val MAX_BYTES = 25L * 1024 * 1024 - 16 * 1024
    private const val TAG = "PingPongMedia"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloading = ConcurrentHashMap.newKeySet<Long>()
    private val downloadSemaphore = Semaphore(3)

    private class Source(val file: File, val name: String, val mime: String)

    suspend fun send(context: Context, conversationId: Int, uris: List<Uri>, caption: String): SendMessageResult {
        val app = context.applicationContext
        return scope.async {
            if (uris.isEmpty() || uris.size > MAX_FILES) {
                return@async SendMessageResult.Failure("Pick 1 to $MAX_FILES files")
            }
            val sources = mutableListOf<Source>()
            try {
                uris.forEach { sources += import(app, it) }
            } catch (e: Exception) { // IOException, SecurityException, ...
                sources.forEach { it.file.delete() }
                return@async SendMessageResult.Failure(e.message ?: "Couldn't read the file")
            }
            queue(app, conversationId, sources, caption.trim(), forwarded = false)
        }.await()
    }

    /** Media can't reuse the old upload: the server only lets members of that conversation download it. */
    suspend fun forward(context: Context, targetConversationId: Int, message: ChatMessage): SendMessageResult {
        val app = context.applicationContext
        return scope.async {
            val sources = mutableListOf<Source>()
            for (a in message.attachments) {
                val original = a.localPath?.let(::File)?.takeIf { it.exists() }
                    ?: return@async SendMessageResult.Failure("Download the file first, then forward it")
                val copy = newFile(app, a.fileName)
                original.copyTo(copy)
                sources += Source(copy, a.fileName, a.mimeType)
            }
            queue(app, targetConversationId, sources, message.body, forwarded = true)
        }.await()
    }

    suspend fun retry(context: Context, conversationId: Int, eventId: String): SendMessageResult {
        val app = context.applicationContext
        return scope.async {
            LocalMessageStore.markMessageSending(eventId, conversationId)
            uploadAndSend(app, conversationId, eventId)
        }.await()
    }

    /** Download + decrypt one attachment, or reuse an already saved local file for its remoteId. */
    fun download(context: Context, conversationId: Int, a: Attachment) {
        val app = context.applicationContext
        if (!downloading.add(a.id)) return
        scope.launch {
            downloadSemaphore.withPermit {
                val id = try {
                    UUID.fromString(a.remoteId).toString() // comes from the sender: never trust it in a URL
                } catch (_: Exception) {
                    LocalMediaStore.setState(conversationId, a.id, "failed")
                    downloading.remove(a.id)
                    return@withPermit
                }

                // Reuse the already-saved decrypted file if present on disk (no network or decryption).
                val existingOnDisk = sequenceOf(
                    a.localPath?.let(::File),
                    LocalMediaStore.findLocalPathByRemoteId(id)?.let(::File),
                    remoteFile(app, id, a.fileName)
                ).filterNotNull().firstOrNull { it.exists() && it.length() > 0L }

                if (existingOnDisk != null) {
                    if (a.localPath != existingOnDisk.absolutePath || a.state != "downloaded") {
                        LocalMediaStore.setState(conversationId, a.id, "downloaded", existingOnDisk.absolutePath)
                    }
                    downloading.remove(a.id)
                    return@withPermit
                }

                val encrypted = File(app.cacheDir, "${UUID.randomUUID()}.enc")
                val target = remoteFile(app, id, a.fileName)
                val tempTarget = File(target.parentFile, "${target.name}.part")
                try {
                    LocalMediaStore.setState(conversationId, a.id, "downloading")
                    val response = AuthRepository.callWithAuth { MediaApi.download(id, encrypted, it.accessToken) }
                    if (response?.isSuccess != true) throw IOException("Server returned ${response?.status}")
                    MediaCrypto.decrypt(encrypted, tempTarget, a.key!!, a.header!!)
                    if (!tempTarget.renameTo(target)) {
                        tempTarget.copyTo(target, overwrite = true)
                        tempTarget.delete()
                    }
                    LocalMediaStore.setState(conversationId, a.id, "downloaded", target.absolutePath)
                } catch (e: CancellationException) {
                    tempTarget.delete()
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Download failed", e)
                    tempTarget.delete()
                    if (!target.exists() || target.length() == 0L) target.delete()
                    LocalMediaStore.setState(conversationId, a.id, "failed")
                } finally {
                    encrypted.delete()
                    downloading.remove(a.id)
                }
            }
        }
    }

    /**
     * Removes the server copies of a message deleted for everyone. Runs in this object's scope, so
     * leaving the chat doesn't cancel it. If every try fails, the files stay until they expire.
     */
    fun deleteFromServer(mediaIds: List<String>) {
        if (mediaIds.isEmpty()) return
        scope.launch {
            repeat(3) { attempt ->
                try {
                    val response = AuthRepository.callWithAuth { MediaApi.delete(mediaIds, it.accessToken) }
                        ?: return@launch // logged out
                    // 404 = already gone (expired, or deleted from another device)
                    if (response.isSuccess || response.status == 404) return@launch
                    Log.w(TAG, "Media delete failed: ${response.status}")
                    if (response.status < 500) return@launch
                } catch (e: IOException) {
                    Log.w(TAG, "Media delete failed", e)
                }
                delay(2_000L * (attempt + 1))
            }
        }
    }

    private suspend fun queue(
        context: Context,
        conversationId: Int,
        sources: List<Source>,
        caption: String,
        forwarded: Boolean,
    ): SendMessageResult {
        val session = AuthRepository.session.value ?: return SendMessageResult.Failure("Not logged in")
        LocalMediaStore.recoverInterrupted()
        val eventId = UUID.randomUUID().toString()
        LocalMessageStore.saveOutgoingMessage(
            eventId = eventId,
            conversationId = conversationId,
            senderId = session.userId,
            senderDeviceId = session.deviceId,
            body = caption,
            replyToEventId = null,
            replyPreview = null,
            isForwarded = forwarded,
            sentAt = System.currentTimeMillis(),
        )
        LocalMediaStore.insert(conversationId, eventId, session.userId, sources.mapIndexed { i, s ->
            Attachment(
                id = 0, position = i, mediaType = typeOf(s.mime), mimeType = s.mime, fileName = s.name,
                sizeBytes = s.file.length(), remoteId = null, key = null, header = null,
                localPath = s.file.absolutePath, state = "uploading",
            )
        })
        return uploadAndSend(context, conversationId, eventId)
    }

    private suspend fun uploadAndSend(context: Context, conversationId: Int, eventId: String): SendMessageResult {
        suspend fun fail(message: String): SendMessageResult {
            LocalMessageStore.markMessageFailed(eventId, conversationId)
            return SendMessageResult.Failure(message)
        }
        return try {
            var items = LocalMediaStore.forMessage(conversationId, eventId)
            if (items.isEmpty()) return fail("The files are no longer available")

            if (items.any { it.remoteId == null }) {
                val temps = mutableListOf<File>()
                try {
                    val sealed = items.map { a ->
                        val temp = File(context.cacheDir, "${UUID.randomUUID()}.enc")
                        temps += temp
                        MediaCrypto.encrypt(File(a.localPath!!), temp)
                    }
                    val response = AuthRepository.callWithAuth {
                        MediaApi.upload(conversationId, temps, it.accessToken)
                    } ?: return fail("You are logged out")
                    if (!response.isSuccess) return fail("Upload failed (error ${response.status})")
                    val ids = response.body?.optJSONArray("mediaIds")
                    if (ids == null || ids.length() != items.size || (0 until ids.length()).any { ids.isNull(it) }) {
                        return fail("Server sent no media ids")
                    }
                    items = items.mapIndexed { i, a ->
                        a.copy(remoteId = ids.getString(i), key = sealed[i].key, header = sealed[i].header)
                    }
                    items.forEach { LocalMediaStore.setUploaded(conversationId, it) }
                } finally {
                    temps.forEach { it.delete() }
                }
            }

            val ref = LocalMessageStore.findMessageByEventId(conversationId, eventId)
                ?: return fail("Message not found")
            val payload = EncryptedMessagePayload(
                type = MessageEventType.MEDIA,
                message = ref.body,
                sentAt = ref.sentAt,
                isForwarded = ref.isForwarded,
                attachments = items.map {
                    MediaRef(
                        remoteId = it.remoteId!!,
                        key = Base64.encodeToString(it.key, Base64.NO_WRAP),
                        header = Base64.encodeToString(it.header, Base64.NO_WRAP),
                        name = it.fileName,
                        mime = it.mimeType,
                        size = it.sizeBytes,
                    )
                },
            )
            MessageRepository.sendMediaPayload(conversationId, eventId, payload)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Sending media failed", e)
            fail("Couldn't send the file. Check your connection.")
        }
    }

    /** Turns a received description into a not-yet-downloaded attachment; bad entries are dropped. */
    fun toAttachments(refs: List<MediaRef>): List<Attachment> = refs.take(MAX_FILES).mapIndexedNotNull { i, r ->
        try {
            Attachment(
                id = 0, position = i, mediaType = typeOf(r.mime), mimeType = r.mime,
                fileName = safeName(r.name), sizeBytes = r.size, remoteId = r.remoteId,
                key = Base64.decode(r.key, Base64.NO_WRAP), header = Base64.decode(r.header, Base64.NO_WRAP),
                localPath = null, state = "pending",
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun typeOf(mime: String) = when {
        mime.startsWith("image/") -> "image"
        mime.startsWith("video/") -> "video"
        mime.startsWith("audio/") -> "audio"
        else -> "file"
    }

    private fun safeName(name: String) =
        File(name).name.takeLast(100).takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "file"

    private fun newFile(context: Context, name: String): File {
        val dir = File(context.filesDir, "media/${UUID.randomUUID()}").apply { mkdirs() }
        return File(dir, safeName(name))
    }

    private fun remoteFile(context: Context, remoteId: String, name: String): File {
        val dir = File(context.filesDir, "media/remote_$remoteId").apply { mkdirs() }
        return File(dir, safeName(name))
    }

    @Throws(IOException::class)
    private fun import(context: Context, uri: Uri): Source {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "file"
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val file = newFile(context, name)
        try {
            val input = resolver.openInputStream(uri) ?: throw IOException("Couldn't open $name")
            input.use { source ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) throw IOException("$name is larger than 25 MB")
                        out.write(buffer, 0, n)
                    }
                    if (total == 0L) throw IOException("$name is empty")
                }
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        return Source(file, safeName(name), mime)
    }
}
