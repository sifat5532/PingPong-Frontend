package com.sifat.pingpong.data.chat

import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.user.UserSummary
import com.sifat.pingpong.data.ws.WebSocketManager
import org.json.JSONArray
import org.json.JSONObject

sealed interface StartConversationResult {
    data class Success(val conversationId: Int, val peerOnline: Boolean) : StartConversationResult
    data class Failure(val message: String) : StartConversationResult
}

/** Talks to the backend's src/chat (websocket events 'conversation:create' and 'conversation:openOrExit'). */
object ConversationRepository {

    private const val TAG = "PingPongConvo"

    /**
     * 1) conversation:create (direct, one participant)
     * 2) saves the peer + the conversation in the local SQLite database (so it shows in the chat list)
     * 3) conversation:openOrExit with action = "open"
     * Creating a direct conversation that already exists just returns the existing one.
     */
    suspend fun startDirectConversation(peer: UserSummary): StartConversationResult {
        val created = WebSocketManager.request(
            "conversation:create",
            JSONObject()
                .put("type", "direct")
                .put("participants", JSONArray().put(peer.userId))
        )
        if (!created.success) {
            return StartConversationResult.Failure(created.error ?: "Couldn't create the conversation.")
        }
        val createdData = created.data
            ?: return StartConversationResult.Failure("The server sent an unexpected response.")
        if (!createdData.optBoolean("created", false)) {
            return StartConversationResult.Failure(
                createdData.optString("message").takeIf { it.isNotBlank() }
                    ?: "Couldn't create the conversation."
            )
        }
        val conversationId = createdData.optInt("conversation_id", -1)
        if (conversationId <= 0) {
            return StartConversationResult.Failure("The server sent an unexpected response.")
        }

        // The conversation exists on the server now, so keep it locally even if "open" fails below
        // (the user can then open it again from the chat list).
        saveLocally(conversationId, peer)

        return openOnServer(conversationId, LocalChatStore.lastSeq(conversationId))
    }

    /** Opens a conversation that is already in the chat list (conversation:openOrExit, "open"). */
    suspend fun openConversation(conversationId: Int): StartConversationResult =
        openOnServer(conversationId, LocalChatStore.lastSeq(conversationId))

    /** Tells the server this socket left the conversation (needed for the seen status). Best effort. */
    suspend fun exitConversation(conversationId: Int) {
        WebSocketManager.request(
            "conversation:openOrExit",
            JSONObject()
                .put("conversation_id", conversationId)
                .put("action", "exit")
        )
    }

    // ---------------------------------------------------------------------------------------

    private suspend fun saveLocally(conversationId: Int, peer: UserSummary) {
        val myUserId = AuthRepository.session.value?.userId ?: return
        try {
            LocalChatStore.saveDirectConversation(conversationId, myUserId, peer)
        } catch (e: Exception) {
            // not fatal: the chat still works, it just won't be in the list until it is saved again
            Log.e(TAG, "Couldn't save the conversation locally", e)
        }
    }

    private suspend fun openOnServer(conversationId: Int, lastSeq: Int): StartConversationResult {
        val opened = WebSocketManager.request(
            "conversation:openOrExit",
            JSONObject()
                .put("conversation_id", conversationId)
                .put("action", "open")
                .put("last_message_seq_num", lastSeq)
        )
        if (!opened.success) {
            return StartConversationResult.Failure(opened.error ?: "Couldn't open the conversation.")
        }
        val openedData = opened.data
            ?: return StartConversationResult.Failure("The server sent an unexpected response.")
        if (!openedData.optBoolean("opened", false)) {
            return StartConversationResult.Failure(
                openedData.optString("message").takeIf { it.isNotBlank() }
                    ?: "Couldn't open the conversation."
            )
        }
        val peerOnline = openedData.optJSONObject("presence")?.optBoolean("online", false) ?: false
        return StartConversationResult.Success(conversationId, peerOnline)
    }
}
