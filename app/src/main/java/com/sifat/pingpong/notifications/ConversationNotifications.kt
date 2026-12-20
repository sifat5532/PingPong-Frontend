package com.sifat.pingpong.notifications

import android.content.Context
import com.sifat.pingpong.data.chat.ConversationInfo

internal object ConversationNotifications {

    /**
     * Direct: "New conversation" / "Ayesha started a conversation with you"
     * Group:  "<group name>"     / "Ayesha added you to this group · 5 members"
     * Falls back to a generic text when the names are not known (push without the HTTP data).
     */
    fun newConversation(context: Context, info: ConversationInfo) {
        val creator = info.users.firstOrNull { it.userId == info.creatorId }
            ?.name?.takeIf { it.isNotBlank() }

        val title: String
        val body: String
        if (info.type == "group") {
            title = info.name ?: "New group"
            val count = if (info.users.isNotEmpty()) " · ${info.users.size} members" else ""
            body = (if (creator != null) "$creator added you to this group" else "You were added to this group") + count
        } else {
            title = "New conversation"
            body = if (creator != null) "$creator started a conversation with you"
            else "Someone started a conversation with you"
        }

        AppNotifications.show(
            context = context,
            notificationId = AppNotifications.NEW_CONVERSATION_ID_BASE + info.conversationId,
            channelId = AppNotifications.CHANNEL_CONVERSATIONS,
            title = title,
            body = body,
            conversationId = info.conversationId,
        )
    }
}
