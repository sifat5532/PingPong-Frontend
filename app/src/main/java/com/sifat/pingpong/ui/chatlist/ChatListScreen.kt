package com.sifat.pingpong.ui.chatlist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign                 // <-- ADD
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.chat.ConversationSession             // <-- ADD
import com.sifat.pingpong.data.chat.ConversationSync
import com.sifat.pingpong.data.local.LocalChatStore             // <-- ADD
import com.sifat.pingpong.data.image.AvatarKind
import com.sifat.pingpong.ui.components.Avatar
import com.sifat.pingpong.ui.components.MessageTicks
import com.sifat.pingpong.ui.model.Chat
import com.sifat.pingpong.ui.theme.PingPongOrange

@Composable
fun ChatListScreen(
    onChatClick: (Chat) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val cs = MaterialTheme.colorScheme

    // Chats from the local SQLite database. null = still loading (so "No chats yet" doesn't flash).
    var allChats by remember { mutableStateOf<List<Chat>?>(null) }
    val isSyncing by ConversationSync.isSyncing.collectAsState()
    LaunchedEffect(Unit) {
        allChats = LocalChatStore.loadChatList()
        // reload whenever a conversation is saved/changed in the database
        LocalChatStore.changes.collect { allChats = LocalChatStore.loadChatList() }
    }
    // the database already returns them pinned first, then newest first
    val chats = remember(query, allChats) {
        allChats.orEmpty()
            .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
    }
    // "typing…" from other people (trigger typing:startOrEnd); ChatRow already knows how to draw it
    val typingMap by ConversationSession.typing.collectAsState()
    val shownChats = remember(chats, typingMap) {
        chats.map { it.copy(isTyping = !typingMap[it.id].isNullOrEmpty()) }
    }

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(PingPongOrange)) // the "ping-pong ball"
            Spacer(Modifier.width(10.dp))
            Text("Chats", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }

        TextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search chats or @username") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = cs.surfaceContainer,
                unfocusedContainerColor = cs.surfaceContainer,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )

        if (allChats != null && chats.isEmpty()) {
            if (allChats.isNullOrEmpty() && isSyncing) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                }
            } else {
                Text(
                    if (allChats.isNullOrEmpty()) "No chats yet. Tap the pencil button to start one."
                    else "No chats match your search.",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant
                )
            }
        }

        LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) { // room for the FAB
            items(shownChats, key = { it.id }) { chat ->
                ChatRow(chat = chat, onClick = { onChatClick(chat) }, modifier = Modifier.animateItem())
            }
        }
    }
}

@Composable
private fun ChatRow(chat: Chat, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(
            name = chat.name,
            isOnline = chat.isOnline,
            imageFile = chat.profilePic,
            kind = if (chat.isGroup) AvatarKind.GROUP else AvatarKind.PROFILE
        )
        Spacer(Modifier.width(12.dp))

        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    chat.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    chat.time,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (chat.unreadCount > 0) cs.primary else cs.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (chat.isTyping) {
                    Text(
                        "typing…",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.primary,
                        maxLines = 1
                    )
                } else {
                    chat.lastMessageStatus?.let {
                        MessageTicks(it)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        if (chat.hasLeft) "You are no longer in this group" else chat.lastMessage,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (chat.isMuted) {
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Default.NotificationsOff, "Muted", Modifier.size(16.dp), tint = cs.onSurfaceVariant)
                }
                if (chat.isPinned) {
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Default.PushPin, "Pinned", Modifier.size(16.dp), tint = cs.onSurfaceVariant)
                }
                if (chat.unreadCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
                            .clip(CircleShape)
                            .background(if (chat.isMuted) cs.outline else cs.primary)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            chat.unreadCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}