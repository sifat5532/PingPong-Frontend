package com.sifat.pingpong.data.chat

import android.content.Context
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.ws.WebSocketManager
import com.sifat.pingpong.data.ws.WsEvent
import com.sifat.pingpong.notifications.ConversationNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONException
import java.io.IOException

/**
 * 'convoparticipants:info': "a conversation was created with you".
 *  - websocket: carries conversation + members + devices, sent WITH ack. We save, notify, then ack.
 *    (No ack = the server falls back to FCM.)
 *  - FCM: carries only the conversation. We save it, GET /conversations/participants/:id for the
 *    members + devices, save those, then notify.
 * Both paths end in the same save, so running both for one conversation is harmless, and the
 * notification is only shown when the conversation was new for this device.
 */
object ConversationInfoRepository {

    const val EVENT = "convoparticipants:info"
    private const val TAG = "PingPongConvoInfo"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    /** Call once in MainActivity.onCreate, BEFORE WebSocketManager.start() (events are not buffered). */
    fun start(context: Context) {
        synchronized(this) {
            if (started) return
            started = true
        }
        val app = context.applicationContext
        scope.launch {
            WebSocketManager.events.collect { event ->
                try { // an error must not kill the collector
                    when (event.event) {
                        EVENT -> {
                            // ack only AFTER it is saved (and the notification is shown)
                            if (handleWsEvent(app, event) && event.ackId != null) {
                                WebSocketManager.ack(event.ackId)
                            }
                        }
                        // I was added to an existing group
                        "conversation:new" -> handleConversationNew(app, event)
                        // other people were added to a group I'm in
                        "group:members_added" -> {
                            val id = event.data?.optInt("conversation_id", -1) ?: -1
                            if (id > 0) refreshParticipants(id)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Couldn't handle ${event.event}", e)
                }
            }
        }
    }

    // same steps as the FCM push: save the conversation, download members + devices, notify
    private suspend fun handleConversationNew(context: Context, event: WsEvent) {
        val data = event.data ?: return
        handlePush(
            context,
            mapOf(
                "conversation_id" to data.optInt("conversation_id", -1).toString(),
                "conversation_type" to data.optString("type"),
                "creator_id" to data.optInt("creator_id", -1).toString(),
                "name" to if (data.isNull("name")) "" else data.optString("name"),
            )
        )
    }

    /** Downloads members + devices again. If the network fails, it is retried at the next app start. */
    suspend fun refreshParticipants(conversationId: Int) {
        LocalChatStore.setParticipantsPending(conversationId, true)
        retryPending()
    }

    // ---------------------------------------------------------------------------------------
    // Websocket
    // ---------------------------------------------------------------------------------------

    private suspend fun handleWsEvent(context: Context, event: WsEvent): Boolean {
        val data = event.data ?: return false
        val info = try {
            ConversationInfo(
                conversationId = data.getInt("conversation_id"),
                type = data.getString("type"),
                creatorId = if (data.isNull("creator_id")) null else data.getInt("creator_id"),
                name = if (data.isNull("name")) null else data.getString("name"),
                users = ConversationInfoParser.users(data.getJSONArray("participants")),
                devices = ConversationInfoParser.devices(data.getJSONArray("participantDevices")),
            )
        } catch (e: JSONException) {
            Log.w(TAG, "Bad $EVENT payload", e)
            return false
        }
        if (info.type != "direct" && info.type != "group") return false

        val me = AuthRepository.session.value?.userId ?: return false
        val isNew = LocalChatStore.saveConversationInfo(me, info)
        LocalChatStore.setParticipantsPending(info.conversationId, false)
        if (isNew) notifyIfNeeded(context, info, me)
        return true
    }

    // ---------------------------------------------------------------------------------------
    // FCM (called by ConversationInfoPushHandler)
    // ---------------------------------------------------------------------------------------

    /** [data] = the FCM data map: conversation_id, conversation_type, creator_id, name. */
    suspend fun handlePush(context: Context, data: Map<String, String>): Boolean {
        val id = data["conversation_id"]?.toIntOrNull() ?: return false
        val type = data["conversation_type"]?.takeIf { it == "direct" || it == "group" } ?: return false
        val creatorId = data["creator_id"]?.toIntOrNull()
        val name = data["name"]?.takeIf { it.isNotBlank() && it != "null" } // FCM turns null into "null"
        val me = AuthRepository.session.value?.userId ?: return false

        // 1) the conversation itself
        var info = ConversationInfo(id, type, creatorId, name)
        val isNew = LocalChatStore.saveConversationInfo(me, info)

        // 2) members + devices
        when (val fetched = fetchParticipants(id)) {
            is Fetched.Ok -> {
                info = info.copy(users = fetched.users, devices = fetched.devices)
                LocalChatStore.saveConversationInfo(me, info)
                LocalChatStore.setParticipantsPending(id, false)
            }
            Fetched.Retry -> LocalChatStore.setParticipantsPending(id, true) // retried at the next app start
            Fetched.Drop -> Unit
        }

        // 3) tell the user (generic text if step 2 failed)
        if (isNew) notifyIfNeeded(context, info, me)
        return true
    }

    /** Downloads the members + devices of conversations whose push arrived while we were offline. */
    suspend fun retryPending() {
        val me = AuthRepository.session.value?.userId ?: return
        for (id in LocalChatStore.pendingParticipantIds()) {
            val header = LocalChatStore.loadConversationHeader(id)
            if (header == null) {
                LocalChatStore.setParticipantsPending(id, false)
                continue
            }
            when (val fetched = fetchParticipants(id)) {
                is Fetched.Ok -> {
                    LocalChatStore.saveConversationInfo(
                        me, header.copy(users = fetched.users, devices = fetched.devices)
                    )
                    LocalChatStore.setParticipantsPending(id, false)
                }
                Fetched.Retry -> Unit
                Fetched.Drop -> LocalChatStore.setParticipantsPending(id, false)
            }
        }
    }

    // ---------------------------------------------------------------------------------------

    private sealed interface Fetched {
        data class Ok(val users: List<InfoUser>, val devices: List<InfoDevice>) : Fetched
        data object Retry : Fetched // network / server problem
        data object Drop : Fetched  // the server said no (not a member...), asking again is pointless
    }

    private suspend fun fetchParticipants(conversationId: Int): Fetched {
        // refreshes an expired access token and retries once (see AuthRepository.callWithAuth)
        val response = try {
            AuthRepository.callWithAuth { ConversationSyncApi.getParticipants(it.accessToken, conversationId) }
        } catch (e: IOException) {
            Log.w(TAG, "Participants request failed (network)", e)
            return Fetched.Retry
        } ?: return Fetched.Retry // logged out
        if (!response.isSuccess) {
            Log.w(TAG, "Participants request: server answered ${response.status}")
            return if (response.status in 400..499) Fetched.Drop else Fetched.Retry
        }
        val data = response.body?.optJSONObject("data") ?: return Fetched.Retry
        return try {
            Fetched.Ok(
                users = ConversationInfoParser.users(data.getJSONArray("users")),
                devices = ConversationInfoParser.devices(data.getJSONArray("devices")),
            )
        } catch (e: JSONException) {
            Log.e(TAG, "Bad participants response", e)
            Fetched.Drop
        }
    }

    // the creator's own devices get this event too: no notification for what I created myself
    private fun notifyIfNeeded(context: Context, info: ConversationInfo, myUserId: Int) {
        if (info.creatorId == myUserId) return
        try {
            ConversationNotifications.newConversation(context, info)
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't show the notification", e) // the data is saved, that is what matters
        }
    }
}
