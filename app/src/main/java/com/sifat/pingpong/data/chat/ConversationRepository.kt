package com.sifat.pingpong.data.chat

import com.sifat.pingpong.data.ws.WebSocketManager
import org.json.JSONArray
import org.json.JSONObject

sealed interface StartConversationResult {
    data class Success(val conversationId: Int, val peerOnline: Boolean) : StartConversationResult
    data class Failure(val message: String) : StartConversationResult
}

/** Talks to the backend's src/chat (websocket events 'conversation:create' and 'conversation:openOrExit'). */
object ConversationRepository {

    /**
     * 1) conversation:create (direct, one participant)
     * 2) only if that worked: conversation:openOrExit with action = "open"
     * Creating a direct conversation that already exists just returns the existing one.
     */
    suspend fun startDirectConversation(otherUserId: Int): StartConversationResult {
        val created = WebSocketManager.request(
            "conversation:create",
            JSONObject()
                .put("type", "direct")
                .put("participants", JSONArray().put(otherUserId))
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

        // TODO(local db): last_message_seq_num is 0 because the app has no local database yet.
        // The server accepts any value <= the conversation's last seq. Send the real one later.
        val opened = WebSocketManager.request(
            "conversation:openOrExit",
            JSONObject()
                .put("conversation_id", conversationId)
                .put("action", "open")
                .put("last_message_seq_num", 0)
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

    /** Tells the server this socket left the conversation (needed for the seen status). Best effort. */
    suspend fun exitConversation(conversationId: Int) {
        WebSocketManager.request(
            "conversation:openOrExit",
            JSONObject()
                .put("conversation_id", conversationId)
                .put("action", "exit")
        )
    }
}
