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
import org.json.JSONObject

/** I am not in this group any more. [reason] is "kicked", "left" (from another device) or "deleted". */
data class GroupRemoval(val conversationId: Int, val reason: String)

/**
 * The small payload of the group events. The backend (group.service.js notifyUsers) sends the same keys
 * over the websocket (JSON) and over FCM (strings), so one class reads both:
 *   conversation_id (always), user_id, reason, new_admin_id (only when the event has them)
 */
data class GroupEventData(
    val conversationId: Int,
    val userId: Int?,
    val reason: String?,
    val newAdminId: Int?,
) {
    companion object {
        fun fromJson(o: JSONObject): GroupEventData? {
            val conversationId = o.optInt("conversation_id", -1)
            if (conversationId <= 0) return null
            return GroupEventData(
                conversationId = conversationId,
                userId = if (o.isNull("user_id")) null else o.optInt("user_id", -1).takeIf { it > 0 },
                reason = if (o.isNull("reason")) null else o.optString("reason").takeIf { it.isNotBlank() },
                newAdminId = if (o.isNull("new_admin_id")) null else o.optInt("new_admin_id", -1).takeIf { it > 0 },
            )
        }

        fun fromPush(data: Map<String, String>): GroupEventData? {
            val conversationId = data["conversation_id"]?.toIntOrNull() ?: return null
            if (conversationId <= 0) return null
            return GroupEventData(
                conversationId = conversationId,
                userId = data["user_id"]?.toIntOrNull()?.takeIf { it > 0 },
                reason = data["reason"]?.takeIf { it.isNotBlank() },
                newAdminId = data["new_admin_id"]?.toIntOrNull()?.takeIf { it > 0 },
            )
        }
    }
}

/**
 * Handles the group events the server sends to me (backend group.service.js / chat.service.js):
 *  group:admin_changed   -> someone became admin
 *  group:member_removed  -> someone left / was kicked (and maybe a new admin was chosen)
 *  group:removed         -> I left (other device) or was kicked
 *  group:deleted         -> an admin deleted the group
 * They arrive over the websocket (with ack) or, when the app is in the background / the ack failed,
 * over FCM (see firebase/push/GroupPushHandlers.kt). Both end in [apply], so the result is the same.
 * The local database is updated; the UI reads it (LocalChatStore.changes).
 */
object GroupEvents {

    private const val TAG = "PingPongGroupEvents"

    const val ADMIN_CHANGED = "group:admin_changed"
    const val MEMBER_REMOVED = "group:member_removed"
    const val REMOVED = "group:removed"
    const val DELETED = "group:deleted"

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

    // ---------------------------------------------------------------------------------------
    // Websocket
    // ---------------------------------------------------------------------------------------

    private suspend fun handle(event: WsEvent) {
        val data = event.data ?: return
        val conversationId = data.optInt("conversation_id", -1)
        if (conversationId <= 0) return

        val handled = try {
            when (event.event) {
                ADMIN_CHANGED, MEMBER_REMOVED, REMOVED, DELETED ->
                    GroupEventData.fromJson(data)?.let { apply(event.event, it) } ?: false
                "group:members_added" -> reload(conversationId)
                "group:picture_changed" -> {
                    val url = data.optString("picture_url")
                    if (url.isNotBlank()) {
                        LocalChatStore.setGroupPicture(conversationId, url)
                        true
                    } else false
                }
                else -> false // not ours: don't ack what nobody stored
            }
        } catch (e: Exception) { // an error must not kill the collector; no ack = the server uses FCM
            Log.e(TAG, "Couldn't handle ${event.event}", e)
            false
        }
        // ack only AFTER the local database is updated
        if (handled && event.ackId != null) WebSocketManager.ack(event.ackId)
    }

    // ---------------------------------------------------------------------------------------
    // Shared by the websocket path and the FCM path
    // ---------------------------------------------------------------------------------------

    /**
     * Applies one group event to the local database. Safe to run twice for the same event
     * (the device may get the websocket trigger AND the FCM push), and safe for the device that did
     * the action itself (it gets the event too). Returns false when the event type is not ours
     * or its data is incomplete.
     */
    suspend fun apply(event: String, d: GroupEventData): Boolean {
        when (event) {
            ADMIN_CHANGED -> {
                val userId = d.userId ?: return false
                LocalChatStore.setMemberRole(d.conversationId, userId, "admin")
            }
            MEMBER_REMOVED -> {
                val userId = d.userId ?: return false
                LocalChatStore.markMemberLeft(d.conversationId, userId)
                // the one who left was the only admin: the server made the oldest member an admin
                d.newAdminId?.let { LocalChatStore.setMemberRole(d.conversationId, it, "admin") }
            }
            REMOVED -> {
                LocalChatStore.markConversationLeft(d.conversationId)
                _removed.tryEmit(GroupRemoval(d.conversationId, d.reason ?: "left"))
            }
            DELETED -> {
                LocalChatStore.deleteConversation(d.conversationId)
                _removed.tryEmit(GroupRemoval(d.conversationId, "deleted"))
            }
            else -> return false
        }
        return true
    }

    private suspend fun reload(conversationId: Int): Boolean {
        val result = GroupRepository.refreshGroup(conversationId)
        if (result is GroupActionResult.Failure) Log.w(TAG, "Group reload failed: ${result.message}")
        return result is GroupActionResult.Success
    }
}
