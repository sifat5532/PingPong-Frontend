package com.sifat.pingpong.ui.model

enum class MessageStatus { SENT, DELIVERED, SEEN }

data class Chat(
    val id: Int,
    val name: String,
    val lastMessage: String,
    val time: String,
    val unreadCount: Int = 0,
    val isOnline: Boolean = false,
    val isMuted: Boolean = false,
    val isPinned: Boolean = false,
    val isTyping: Boolean = false,
    val lastMessageStatus: MessageStatus? = null, // null = last message came from the other person
    val profilePic: String? = null, // dp file name served from /dps, null = show the text avatar
    val isGroup: Boolean = false,
    val hasLeft: Boolean = false // I left / was removed from this group: shown in the list, but read-only
)

data class Message(
    val id: Int,
    val text: String,
    val time: String,
    val isMine: Boolean,
    val status: MessageStatus = MessageStatus.SENT,
)

enum class CallType { INCOMING, OUTGOING, MISSED }

data class CallLog(
    val id: Int,
    val name: String,
    val time: String,
    val type: CallType,
    val isVideo: Boolean,
)

/** Temporary fake data, so the UI has something to show. Delete when the real data layer exists. */
object DummyData {
    val chats = listOf(
        Chat(1, "Ayesha Rahman", "Are we still on for the demo tomorrow?", "10:42 AM", unreadCount = 2, isOnline = true, isPinned = true),
        Chat(2, "Dev Squad", "Rafi: pushed the websocket fix 🚀", "9:15 AM", unreadCount = 5, isMuted = true),
        Chat(3, "Tanvir Hasan", "Sounds good!", "Yesterday", isOnline = true, isTyping = true),
        Chat(4, "Nabila Khan", "See you at 5 👍", "Yesterday", lastMessageStatus = MessageStatus.SEEN),
        Chat(5, "Rafi Ahmed", "Okay, will check it out", "Mon", lastMessageStatus = MessageStatus.DELIVERED),
        Chat(6, "Mom", "Call me when you're free", "Sun", isPinned = true),
        Chat(7, "Ping-Pong Club", "Friday 7pm, table 3", "Sat", isMuted = true, lastMessageStatus = MessageStatus.SENT),
    )

    @Suppress("UNUSED_PARAMETER")
    fun messagesFor(chatId: Int): List<Message> = listOf(
        Message(1, "Hey! Did you get a chance to look at the new UI?", "10:30 AM", isMine = false),
        Message(2, "Yes! The bluish theme looks really clean 😍", "10:32 AM", isMine = true, status = MessageStatus.SEEN),
        Message(3, "Glad you like it. Dark mode is also ready.", "10:35 AM", isMine = false),
        Message(4, "Nice. Let's test the messages on two phones", "10:38 AM", isMine = true, status = MessageStatus.DELIVERED),
        Message(5, "Are we still on for the demo tomorrow?", "10:42 AM", isMine = false),
    )

    val calls = listOf(
        CallLog(1, "Ayesha Rahman", "Today, 10:05 AM", CallType.INCOMING, isVideo = false),
        CallLog(2, "Tanvir Hasan", "Today, 8:40 AM", CallType.OUTGOING, isVideo = true),
        CallLog(3, "Mom", "Yesterday, 9:12 PM", CallType.MISSED, isVideo = false),
        CallLog(4, "Nabila Khan", "Yesterday, 4:30 PM", CallType.OUTGOING, isVideo = false),
        CallLog(5, "Rafi Ahmed", "Mon, 11:20 AM", CallType.INCOMING, isVideo = true),
    )
}