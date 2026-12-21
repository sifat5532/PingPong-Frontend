package com.sifat.pingpong.ui.conversation

import android.text.format.DateUtils
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.chat.ConversationSession
import com.sifat.pingpong.data.local.AvatarInfo
import com.sifat.pingpong.data.image.AvatarKind
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.ui.components.Avatar
import com.sifat.pingpong.ui.components.MessageTicks
import com.sifat.pingpong.ui.model.Chat
import com.sifat.pingpong.ui.model.DummyData
import com.sifat.pingpong.ui.model.Message
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ConversationScreen(
    chatId: Int,
    onBack: () -> Unit,
    peerName: String? = null,
    peerOnline: Boolean = false,
    peerPic: String? = null,   // <-- add back; the type must match what PingPongApp.kt passes
    isGroup: Boolean = false,              // <-- ADD
    onAddMembers: () -> Unit = {},         // <-- ADD
    onGroupInfo: () -> Unit = {},          // <-- ADD
    isLeft: Boolean = false,               // true = I'm not in this group any more: read-only
    modifier: Modifier = Modifier,
) {
    val isReal = peerName != null // false = the old dummy-data path
    val chat = remember(chatId, peerName) {
        if (peerName != null) {
            Chat(id = chatId, name = peerName, lastMessage = "", time = "", isOnline = peerOnline)
        } else {
            DummyData.chats.first { it.id == chatId }
        }
    }
    val messages = remember(chatId, peerName) {
        (if (peerName != null) emptyList<Message>() else DummyData.messagesFor(chatId)).toMutableStateList()
    }
    var draft by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()

    // group photo: read from the local database, so a change made by another member shows up live
    var groupPic by remember(chatId) { mutableStateOf(if (isGroup) peerPic else null) }
    LaunchedEffect(chatId, isGroup) {
        if (isGroup) {
            groupPic = LocalChatStore.loadGroupPicture(chatId)
            LocalChatStore.changes.collect { groupPic = LocalChatStore.loadGroupPicture(chatId) }
        }
    }

    // ---- live status: online / last seen (open response + presence:update) and typing ----
    val presence by ConversationSession.presence.collectAsState()
    val typingMap by ConversationSession.typing.collectAsState()
    val peerTyping = isReal && !typingMap[chatId].isNullOrEmpty()
    // who is typing right now (1 person in a direct chat, maybe several in a group) + their dp/name
    val typerIds: Set<Int> = if (isReal) typingMap[chatId].orEmpty() else emptySet()
    var typerProfiles by remember { mutableStateOf<Map<Int, AvatarInfo>>(emptyMap()) }
    LaunchedEffect(typerIds) {
        val missing = typerIds.filter { it !in typerProfiles }
        if (missing.isNotEmpty()) typerProfiles = typerProfiles + LocalChatStore.loadAvatarInfo(missing)
    }
    val typers: List<AvatarInfo> = typerIds.map { id ->
        typerProfiles[id] ?: if (!isGroup) AvatarInfo(chat.name, peerPic) else AvatarInfo("?", null)
    }
    val liveChat = if (isReal) {
        chat.copy(isOnline = !isGroup && (presence?.online ?: peerOnline), isTyping = peerTyping)
    } else chat
    val status = when {
        liveChat.isTyping -> "typing…"
        isLeft -> "You are no longer in this group"
        isGroup -> "Group chat"
        liveChat.isOnline -> "online"
        isReal -> lastSeenLabel(presence?.lastSeenAtMillis)
        else -> "last seen recently"
    }

    // ---- safety net for conversation:openOrExit ----
    // Normal open/exit already happen in PingPongApp. This covers the cases where the screen
    // appears/disappears without them: rotation and the app being restored after the process died.
    DisposableEffect(chatId, isReal, isLeft) {
        val track = isReal && !isLeft // a group I left can't be opened on the server
        if (track) ConversationSession.attach(chatId)
        onDispose { if (track) ConversationSession.detach(chatId) }
    }

    // ---- our typing: only when the message field goes empty <-> not empty ----
    // The session sends "start" once the conversation is open, "end" before every exit
    // (back, Home, recents), and "start" again after re-opening. The text stays in the field.
    val hasText = draft.isNotBlank()
    LaunchedEffect(chatId, isReal, hasText) {
        if (isReal && !isLeft) ConversationSession.setComposing(chatId, hasText)
    }

    // list = [date chip] + messages + [typing bubble]
    val lastIndex = messages.size + if (liveChat.isTyping) 1 else 0
    LaunchedEffect(messages.size, liveChat.isTyping) { listState.animateScrollToItem(lastIndex) }

    val sendMessage = {
        val text = draft.trim()
        if (text.isNotEmpty()) {
            messages.add(
                Message(
                    id = (messages.maxOfOrNull { it.id } ?: 0) + 1,
                    text = text,
                    time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date()),
                    isMine = true
                )
            )
            draft = "" // hasText turns false -> typing end
        }
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ConversationTopBar(
            chat = liveChat, status = status, peerPic = if (isGroup) groupPic else peerPic, onBack = onBack,
            isGroup = isGroup, onAddMembers = onAddMembers, onGroupInfo = onGroupInfo, isLeft = isLeft
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item(key = "date") { DateChip("Today") }
            items(messages, key = { it.id }) { message ->
                MessageBubble(message, Modifier.animateItem())
            }
            if (liveChat.isTyping) {
                item(key = "typing") { TypingBubble(typers = typers, modifier = Modifier.animateItem()) }
            }
        }

        if (isLeft) {
            LeftGroupBar()
        } else {
            MessageComposer(
                draft = draft,
                onDraftChange = { draft = it },
                onSend = sendMessage,
                modifier = Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            )
        }
    }
}

/** "last seen today at 9:14 AM" / "yesterday at ..." / "Dec 18 at ..."; null = hidden or unknown. */
private fun lastSeenLabel(millis: Long?): String {
    if (millis == null) return "last seen recently"
    val locale = Locale.getDefault()
    val time = SimpleDateFormat("h:mm a", locale).format(Date(millis))
    return when {
        DateUtils.isToday(millis) -> "last seen today at $time"
        DateUtils.isToday(millis + DateUtils.DAY_IN_MILLIS) -> "last seen yesterday at $time"
        else -> "last seen ${SimpleDateFormat("MMM d", locale).format(Date(millis))} at $time"
    }
}

@Composable
private fun ConversationTopBar(
    chat: Chat, status: String, peerPic: String?, onBack: () -> Unit,
    isGroup: Boolean, onAddMembers: () -> Unit, onGroupInfo: () -> Unit, isLeft: Boolean,
) {
    val cs = MaterialTheme.colorScheme
    val highlight = chat.isTyping || chat.isOnline
    Surface(color = cs.surface, shadowElevation = 3.dp) {
        Row(
            Modifier.statusBarsPadding().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Avatar(
                name = chat.name,
                imageFile = peerPic,
                kind = if (isGroup) AvatarKind.GROUP else AvatarKind.PROFILE,
                size = 42.dp,
                isOnline = chat.isOnline
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    chat.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Crossfade(targetState = status to highlight, label = "presence") { (text, active) ->
                    Text(
                        text,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) cs.primary else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isGroup) {
                if (!isLeft) { // the server would refuse both for a group I'm not in
                    IconButton(onClick = onAddMembers) { Icon(Icons.Default.PersonAdd, "Add members") }
                    IconButton(onClick = onGroupInfo) { Icon(Icons.Default.Info, "Group info") }
                }
            } else {
                IconButton(onClick = { /* TODO voice call */ }) { Icon(Icons.Default.Call, "Voice call") }
                IconButton(onClick = { /* TODO video call */ }) { Icon(Icons.Default.Videocam, "Video call") }
            }
        }
    }
}

@Composable
private fun DateChip(label: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer) {
            Text(
                label,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MessageBubble(message: Message, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val bubbleColor = if (message.isMine) cs.primary else cs.surfaceContainerHigh
    val textColor = if (message.isMine) cs.onPrimary else cs.onSurface

    Box(
        modifier.fillMaxWidth(),
        contentAlignment = if (message.isMine) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Surface(
            color = bubbleColor,
            shape = RoundedCornerShape(22.dp), // fully rounded, no tail
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Text(message.text, color = textColor, style = MaterialTheme.typography.bodyLarge)
                Row(
                    Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        message.time,
                        style = MaterialTheme.typography.labelSmall,
                        color = textColor.copy(alpha = 0.7f)
                    )
                    if (message.isMine) {
                        MessageTicks(
                            status = message.status,
                            defaultTint = textColor.copy(alpha = 0.7f),
                            seenTint = Color(0xFF67E8F9)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TypingBubble(typers: List<AvatarInfo>, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "typing")
    val shown = typers.take(3) // at most 3 small dps, they overlap each other
    val avatarSize = 28.dp
    val step = 18.dp           // distance between the left edges of two overlapping dps

    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        Row(verticalAlignment = Alignment.Bottom) {
            if (shown.isNotEmpty()) {
                Box(Modifier.width(avatarSize + step * (shown.size - 1))) {
                    shown.forEachIndexed { index, user ->
                        Avatar(
                            name = user.name,
                            imageFile = user.pic,
                            size = avatarSize,
                            modifier = Modifier
                                .offset(x = step * index)
                                .border(2.dp, cs.background, CircleShape)
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
            }
            Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(22.dp)) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    repeat(3) { index ->
                        val dotAlpha by transition.animateFloat(
                            initialValue = 0.3f,
                            targetValue = 1f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(500),
                                repeatMode = RepeatMode.Reverse,
                                initialStartOffset = StartOffset(index * 150)
                            ),
                            label = "dot$index"
                        )
                        Box(
                            Modifier
                                .size(8.dp)
                                .graphicsLayer { alpha = dotAlpha }
                                .clip(CircleShape)
                                .background(cs.onSurfaceVariant)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageComposer(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val hasText = draft.isNotBlank()
    val sendScale by animateFloatAsState(if (hasText) 1f else 0.88f, label = "sendScale")

    Row(
        Modifier
            .fillMaxWidth()
            .background(cs.background)
            .then(modifier)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        TextField(
            value = draft,
            onValueChange = onDraftChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text("Message") },
            leadingIcon = { Icon(Icons.Default.AttachFile, "Attach") },
            maxLines = 5,
            shape = RoundedCornerShape(26.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = cs.surfaceContainerHigh,
                unfocusedContainerColor = cs.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            )
        )
        Spacer(Modifier.width(8.dp))
        FilledIconButton(
            onClick = onSend,
            enabled = hasText,
            modifier = Modifier.size(52.dp).scale(sendScale)
        ) {
            Icon(Icons.AutoMirrored.Filled.Send, "Send")
        }
    }
}

@Composable
private fun LeftGroupBar() {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
            "You can't send messages to this group because you are no longer a member.",
            modifier = Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}