package com.sifat.pingpong.firebase.push

import android.content.Context
import android.util.Log
import com.sifat.pingpong.data.chat.MessageRepository

/**
 * Handles FCM `type = "new_message"` data pushes.
 * Backend sends only metadata (`conversation_id`, `event_id`, `sender_id`, `conversation_seq`).
 * We fetch encrypted pending messages over HTTP, decrypt, store, delete from server queue,
 * and show a grouped notification if the conversation isn't currently open.
 */
object MessagePushHandler : PushHandler {

    override val type: String = "new_message"
    private const val TAG = "PingPongMsgPush"

    override suspend fun handle(context: Context, data: Map<String, String>): Boolean {
        val conversationId = data["conversation_id"]?.toIntOrNull()
        if (conversationId == null || conversationId <= 0) {
            Log.w(TAG, "Ignoring new_message push without valid conversation_id")
            return false
        }
        return MessageRepository.syncPendingMessages(context.applicationContext, conversationId)
    }
}

/** `media:deleted`: nothing to show. The encrypted "delete" message removes the local copy. */
object MediaDeletedPushHandler : PushHandler {
    override val type: String = "media:deleted"
    override suspend fun handle(context: Context, data: Map<String, String>): Boolean = true
}
