package com.sifat.pingpong.ui.newchat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.chat.ConversationRepository
import com.sifat.pingpong.data.chat.StartConversationResult
import com.sifat.pingpong.data.user.SearchResult
import com.sifat.pingpong.data.user.UserRepository
import com.sifat.pingpong.data.user.UserSummary
import com.sifat.pingpong.ui.auth.MessageBanner
import com.sifat.pingpong.ui.components.Avatar
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun NewChatScreen(
    onBack: () -> Unit,
    onNewGroup: () -> Unit,
    onConversationOpened: (conversationId: Int, peerName: String, peerOnline: Boolean, peerPic: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }

    var query by rememberSaveable { mutableStateOf("") }
    var users by remember { mutableStateOf<List<UserSummary>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var startingUserId by remember { mutableStateOf<Int?>(null) }
    var startError by remember { mutableStateOf<String?>(null) }

    // usernames are lowercase on the backend; "@name" works too
    val cleanQuery = query.trim().removePrefix("@").lowercase()

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    // Runs again (and cancels the previous run) on every keystroke, so delay() works as a debounce.
    LaunchedEffect(cleanQuery) {
        searchError = null
        if (cleanQuery.length < 2) { // the backend needs at least 2 characters
            users = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(350)
        when (val result = UserRepository.searchUsers(cleanQuery)) {
            is SearchResult.Success -> users = result.users
            is SearchResult.Failure -> {
                users = emptyList()
                searchError = result.message
            }
        }
        searching = false
    }

    fun startConversation(user: UserSummary) {
        if (startingUserId != null) return
        startError = null
        startingUserId = user.userId
        scope.launch {
            when (val result = ConversationRepository.startDirectConversation(user)) {
                is StartConversationResult.Success ->
                    onConversationOpened(result.conversationId, user.name, result.peerOnline, user.profilePicUrl)
                is StartConversationResult.Failure -> startError = result.message
            }
            startingUserId = null
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .background(cs.background) // opaque, so nothing shows through while sliding
            .imePadding()
    ) {
        Surface(color = cs.surface, shadowElevation = 3.dp) {
            Row(
                Modifier.statusBarsPadding().padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(
                    "New chat",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // ===== ADD FROM HERE =====
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onNewGroup)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(cs.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.GroupAdd, contentDescription = null, tint = cs.onPrimaryContainer)
            }
            Spacer(Modifier.width(12.dp))
            Text(
                "New group",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
        // ===== ADD UNTIL HERE =====

        TextField(
            value = query,
            onValueChange = { if (it.length <= 51) query = it; startError = null },
            placeholder = { Text("Search by username") },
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
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .focusRequester(focusRequester)
        )

        startError?.let {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                MessageBanner(it, isError = true)
            }
        }

        val error = searchError
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                cleanQuery.length < 2 -> CenterHint("Type at least 2 characters to search by username.")
                error != null -> CenterHint(error, isError = true)
                searching && users.isEmpty() -> CircularProgressIndicator(
                    Modifier.align(Alignment.TopCenter).padding(top = 32.dp)
                )
                users.isEmpty() -> CenterHint("No users found.")
                else -> LazyColumn(contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
                    items(users, key = { it.userId }) { user ->
                        UserRow(
                            user = user,
                            starting = startingUserId == user.userId,
                            enabled = startingUserId == null,
                            onStart = { startConversation(user) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UserRow(
    user: UserSummary,
    starting: Boolean,
    enabled: Boolean,
    onStart: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(name = user.name, imageFile = user.profilePicUrl)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                user.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "@${user.username}",
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!user.bio.isNullOrBlank()) {
                Text(
                    user.bio,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Button(
            onClick = onStart,
            enabled = enabled,
            shape = RoundedCornerShape(20.dp),
            contentPadding = PaddingValues(horizontal = 14.dp)
        ) {
            if (starting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = cs.onPrimary
                )
            } else {
                Text("Start conversation", style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
    }
}

@Composable
private fun CenterHint(text: String, isError: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    Text(
        text,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) cs.error else cs.onSurfaceVariant
    )
}
