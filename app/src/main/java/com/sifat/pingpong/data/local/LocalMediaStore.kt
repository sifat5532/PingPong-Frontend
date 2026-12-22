package com.sifat.pingpong.data.local

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.sifat.pingpong.data.chat.Attachment
import com.sifat.pingpong.data.media.MediaBitmapCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Reads/writes the `attachments` table (already part of schema v1). */
object LocalMediaStore {

    private var recovered = false

    private const val COLUMNS = "a.attachment_id, a.message_id, a.position, a.media_type, a.mime_type, " +
            "a.file_name, a.size_bytes, a.remote_id, a.enc_key, a.enc_header, a.local_path, a.transfer_state"

    /** Once per app process: transfers cut off by a killed app must not spin forever. */
    suspend fun recoverInterrupted() = withContext(Dispatchers.IO) {
        synchronized(LocalDatabase) { recover(LocalDatabase.database()) }
    }

    private fun recover(db: SQLiteDatabase) {
        if (recovered) return
        db.execSQL("UPDATE messages SET send_state = 'failed' WHERE send_state = 'queued' AND kind <> 'text'")
        db.execSQL("UPDATE attachments SET transfer_state = 'pending' WHERE transfer_state = 'downloading'")
        recovered = true
    }

    /** Adds the attachments of an already saved message and sets the message kind. Safe to repeat. */
    suspend fun insert(conversationId: Int, eventId: String, senderId: Int, items: List<Attachment>) {
        if (items.isEmpty()) return
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                recover(db)
                val messageId = messageId(db, conversationId, eventId, senderId) ?: return@synchronized
                db.beginTransaction()
                try {
                    items.forEach { a ->
                        val reusedPath = if (a.localPath == null && !a.remoteId.isNullOrBlank()) {
                            findExistingLocalPath(db, a.remoteId)
                        } else null
                        val values = ContentValues().apply {
                            put("message_id", messageId)
                            put("position", a.position)
                            put("media_type", a.mediaType)
                            put("mime_type", a.mimeType)
                            put("file_name", a.fileName)
                            put("size_bytes", a.sizeBytes)
                            put("remote_id", a.remoteId)
                            put("enc_key", a.key)
                            put("enc_header", a.header)
                            put("local_path", reusedPath ?: a.localPath)
                            put("transfer_state", if (reusedPath != null) "downloaded" else a.state)
                        }
                        db.insertWithOnConflict("attachments", null, values, SQLiteDatabase.CONFLICT_IGNORE)
                    }
                    db.execSQL(
                        "UPDATE messages SET kind = ? WHERE message_id = ? AND deleted_at IS NULL",
                        arrayOf<Any>(items.first().mediaType, messageId)
                    )
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            LocalMessageStore.emitChange(conversationId)
        }
    }

    suspend fun forMessage(conversationId: Int, eventId: String): List<Attachment> =
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                query(
                    LocalDatabase.database(),
                    "m.conversation_id = ? AND m.event_id = ?",
                    arrayOf(conversationId.toString(), eventId)
                ).values.flatten()
            }
        }

    /** message_id -> attachments. Call while holding the LocalDatabase lock. */
    internal fun forConversation(db: SQLiteDatabase, conversationId: Int): Map<Long, List<Attachment>> {
        recover(db)
        return query(db, "m.conversation_id = ?", arrayOf(conversationId.toString()))
    }

    suspend fun setUploaded(conversationId: Int, a: Attachment) =
        update(conversationId, a.id, ContentValues().apply {
            put("remote_id", a.remoteId)
            put("enc_key", a.key)
            put("enc_header", a.header)
            put("transfer_state", "uploaded")
        })

    suspend fun setState(conversationId: Int, id: Long, state: String, localPath: String? = null) =
        update(conversationId, id, ContentValues().apply {
            put("transfer_state", state)
            if (localPath != null) put("local_path", localPath)
        })

    suspend fun findLocalPathByRemoteId(remoteId: String): String? =
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) { findExistingLocalPath(LocalDatabase.database(), remoteId) }
        }

    /** Removes the files of a message deleted for everyone when no other row references them. Call while holding the LocalDatabase lock. */
    internal fun deleteFor(db: SQLiteDatabase, messageId: Long) {
        val attachments = query(db, "m.message_id = ?", arrayOf(messageId.toString())).values.flatten()
        db.delete("attachments", "message_id = ?", arrayOf(messageId.toString()))
        attachments.forEach { a ->
            val path = a.localPath ?: return@forEach
            val stillReferenced = db.rawQuery(
                "SELECT 1 FROM attachments WHERE local_path = ? LIMIT 1",
                arrayOf(path)
            ).use { c -> c.moveToFirst() }
            if (!stillReferenced) {
                MediaBitmapCache.evict(path)
                File(path).delete()
            }
        }
    }

    private fun findExistingLocalPath(db: SQLiteDatabase, remoteId: String): String? {
        db.rawQuery(
            "SELECT local_path FROM attachments WHERE remote_id = ? AND local_path IS NOT NULL",
            arrayOf(remoteId)
        ).use { c ->
            while (c.moveToNext()) {
                val path = c.getString(0)
                if (!path.isNullOrBlank() && File(path).let { it.exists() && it.length() > 0L }) {
                    return path
                }
            }
        }
        return null
    }

    private suspend fun update(conversationId: Int, id: Long, values: ContentValues) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                LocalDatabase.database().update("attachments", values, "attachment_id = ?", arrayOf(id.toString()))
            }
            LocalMessageStore.emitChange(conversationId)
        }
    }

    private fun messageId(db: SQLiteDatabase, conversationId: Int, eventId: String, senderId: Int): Long? =
        db.rawQuery(
            "SELECT message_id FROM messages WHERE conversation_id = ? AND event_id = ? AND sender_id = ?",
            arrayOf(conversationId.toString(), eventId, senderId.toString())
        ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    private fun query(db: SQLiteDatabase, where: String, args: Array<String>): Map<Long, List<Attachment>> {
        val result = LinkedHashMap<Long, MutableList<Attachment>>()
        db.rawQuery(
            "SELECT $COLUMNS FROM attachments a JOIN messages m ON m.message_id = a.message_id " +
                    "WHERE $where ORDER BY a.message_id, a.position",
            args
        ).use { c ->
            while (c.moveToNext()) result.getOrPut(c.getLong(1)) { mutableListOf() }.add(read(c))
        }
        return result
    }

    private fun read(c: Cursor) = Attachment(
        id = c.getLong(0),
        position = c.getInt(2),
        mediaType = c.getString(3),
        mimeType = c.getString(4) ?: "application/octet-stream",
        fileName = c.getString(5) ?: "file",
        sizeBytes = c.getLong(6),
        remoteId = c.getString(7),
        key = c.getBlob(8),
        header = c.getBlob(9),
        localPath = c.getString(10),
        state = c.getString(11),
    )
}
