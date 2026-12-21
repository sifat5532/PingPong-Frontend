package com.sifat.pingpong.data.chat

import android.util.Log
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.ws.WebSocketManager
import com.sifat.pingpong.data.ws.WsEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/** I am not in this group any more. [reason] is "kicked", "left" (from another device) or "deleted". */
data class GroupRemoval(val conversationId: Int, val reason: String)

/**
 * Handles the group events the server pushes to me (backend group.service.js / chat.service.js):
 *  group:members_added / group:admin_changed / group:member_removed -> reload the group
 *  group:removed                   -> I left (other device) or was kicked
 *  group:deleted                   -> an admin deleted the group
 * The local database is updated; the UI reads it (LocalChatStore.changes).
 */
object GroupEvents {

    private const val TAG = "PingPongGroupEvents"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    private val _removed = MutableSharedFlow<GroupRemoval>(extraBufferCapacity = 8)
    /** Emits when I lose access to a group, so an open screen of it can close itself. */
    val removed: SharedFlow<GroupRemoval> = _removed.asSharedFlow()

    /** Call once in MainActivity.onCreate, BEFORE WebSocketManager.start() (events are not buffered). */
    fun start() {
        synchronized(this) {
            if (started) return
            started = true
        }
        scope.launch { WebSocketManager.events.collect { handle(it) } }
    }

    private suspend fun handle(event: WsEvent) {
        val data = event.data ?: return
        val conversationId = data.optInt("conversation_id", -1)
        if (conversationId <= 0) return

        val handled = when (event.event) {
    "group:members_added", "group:admin_changed", "group:member_removed" ->
                reload(conversationId)
            "group:removed" -> {
                val reason = data.optString("reason", "left")
                LocalChatStore.markConversationLeft(conversationId)
                _removed.tryEmit(GroupRemoval(conversationId, reason))
                true
            }
            "group:deleted" -> {
                LocalChatStore.deleteConversation(conversationId)
                _removed.tryEmit(GroupRemoval(conversationId, "deleted"))
                true
            }
            "group:picture_changed" -> {
                val url = data.optString("picture_url")
                if (url.isNotBlank()) {
                    LocalChatStore.setGroupPicture(conversationId, url)
                    true
                } else false
            }
            else -> false // not ours: don't ack what nobody stored
        }
        if (handled && event.ackId != null) WebSocketManager.ack(event.ackId)
    }

    private suspend fun reload(conversationId: Int): Boolean {
        val result = GroupRepository.refreshGroup(conversationId)
        if (result is GroupActionResult.Failure) Log.w(TAG, "Group reload failed: ${result.message}")
        return result is GroupActionResult.Success
    }
}
