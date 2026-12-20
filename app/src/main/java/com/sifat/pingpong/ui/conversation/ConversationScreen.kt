package com.sifat.pingpong.ui.conversation

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    modifier: Modifier = Modifier,
) {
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

    // TODO(websocket): raise 'conversation:openOrExit' (action = "open") when this screen enters
    // and (action = "exit") when it leaves / the app goes to background.
    // Needed for the seen status.

    // list = [date chip] + messages + [typing bubble]
    val lastIndex = messages.size + if (chat.isTyping) 1 else 0
    LaunchedEffect(messages.size) { listState.animateScrollToItem(lastIndex) }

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
            draft = ""
        }
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ConversationTopBar(chat = chat, onBack = onBack)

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
            if (chat.isTyping) {
                item(key = "typing") { TypingBubble(Modifier.animateItem()) }
            }
        }

        MessageComposer(
            draft = draft,
            onDraftChange = { draft = it },
            onSend = sendMessage,
            modifier = Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
        )
    }
}

@Composable
private fun ConversationTopBar(chat: Chat, onBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.surface, shadowElevation = 3.dp) {
        Row(
            Modifier.statusBarsPadding().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Avatar(name = chat.name, size = 42.dp, isOnline = chat.isOnline)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    chat.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val status = when {
                    chat.isTyping -> "typing…"
                    chat.isOnline -> "online"
                    else -> "last seen recently"
                }
                Crossfade(targetState = status, label = "presence") { s ->
                    Text(
                        s,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (s == "last seen recently") cs.onSurfaceVariant else cs.primary
                    )
                }
            }
            IconButton(onClick = { /* TODO voice call */ }) { Icon(Icons.Default.Call, "Voice call") }
            IconButton(onClick = { /* TODO video call */ }) { Icon(Icons.Default.Videocam, "Video call") }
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
private fun TypingBubble(modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "typing")
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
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