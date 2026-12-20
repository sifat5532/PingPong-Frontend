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
     * 3) opens it through [ConversationSession] (conversation:openOrExit, "open")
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

        return ConversationSession.enter(conversationId)
    }

    /** Opens a conversation that is already in the chat list (conversation:openOrExit, "open"). */
    suspend fun openConversation(conversationId: Int): StartConversationResult =
        ConversationSession.enter(conversationId)

    /** Typing end + conversation:openOrExit "exit" (needed for the seen status). Best effort. */
    suspend fun exitConversation(conversationId: Int) {
        ConversationSession.leave(conversationId)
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
}