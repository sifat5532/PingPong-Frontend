package com.sifat.pingpong.data.call

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.sifat.pingpong.data.local.LocalDatabase
import com.sifat.pingpong.ui.model.CallType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CallHistoryItem(
    val callId: String,
    val conversationId: Int,
    val name: String,
    val pic: String?,
    val type: CallType,
    val isVideo: Boolean,
    val startedAt: Long,
)

/** Call history, only on this phone (table call_logs, already in the local schema). */
object CallLogStore {

    // one at a time, so the writes of a call happen in the order they were asked
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _changes = MutableStateFlow(0)
    val changes = _changes.asStateFlow()

    fun insert(callId: String, conversationId: Int, initiatorId: Int?, isVideo: Boolean, outgoing: Boolean) = write { db ->
        val values = ContentValues().apply {
            put("call_id", callId)
            put("conversation_id", conversationId)
            put("initiator_id", initiatorId)
            put("call_type", if (isVideo) "video" else "voice")
            put("direction", if (outgoing) "outgoing" else "incoming")
            put("status", "ringing")
            put("started_at", System.currentTimeMillis())
        }
        db.insertWithOnConflict("call_logs", null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun answered(callId: String) = write { db ->
        db.execSQL(
            "UPDATE call_logs SET status = 'accepted', answered_at = ? WHERE call_id = ?",
            arrayOf<Any>(System.currentTimeMillis(), callId)
        )
    }

    fun finish(callId: String, reason: String) = write { db ->
        // only the first end of a call counts
        db.execSQL(
            """
            UPDATE call_logs
               SET ended_at = ?,
                   status = CASE
                       WHEN answered_at IS NOT NULL OR ? = 'answered_elsewhere' THEN 'ended'
                       WHEN ? IN ('declined', 'busy') THEN 'rejected'
                       WHEN ? = 'missed' OR direction = 'incoming' THEN 'missed'
                       ELSE 'failed'
                   END
             WHERE call_id = ? AND ended_at IS NULL
            """.trimIndent(),
            arrayOf<Any>(System.currentTimeMillis(), reason, reason, reason, callId)
        )
    }

    suspend fun load(): List<CallHistoryItem> = withContext(dispatcher) {
        val items = mutableListOf<CallHistoryItem>()
        synchronized(LocalDatabase) {
            LocalDatabase.database().rawQuery(
                """
                SELECT l.call_id, l.conversation_id, u.name, u.profile_pic, l.direction, l.status, l.call_type, l.started_at
                  FROM call_logs l
                  JOIN conversations c ON c.conversation_id = l.conversation_id
                  LEFT JOIN users u ON u.user_id = c.peer_user_id
                 ORDER BY l.started_at DESC
                 LIMIT 200
                """.trimIndent(),
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val outgoing = c.getString(4) == "outgoing"
                    val type = when {
                        outgoing -> CallType.OUTGOING
                        c.getString(5) == "missed" -> CallType.MISSED
                        else -> CallType.INCOMING
                    }
                    items.add(
                        CallHistoryItem(
                            callId = c.getString(0),
                            conversationId = c.getInt(1),
                            name = c.getString(2) ?: "Unknown",
                            pic = if (c.isNull(3)) null else c.getString(3),
                            type = type,
                            isVideo = c.getString(6) == "video",
                            startedAt = c.getLong(7),
                        )
                    )
                }
            }
        }
        items
    }

    private fun write(block: (SQLiteDatabase) -> Unit) {
        scope.launch {
            try {
                synchronized(LocalDatabase) { block(LocalDatabase.database()) }
                _changes.update { it + 1 }
            } catch (e: Exception) {
                // e.g. the conversation isn't saved on this phone yet (foreign key)
                Log.e("PingPongCall", "Couldn't save the call log", e)
            }
        }
    }
}
