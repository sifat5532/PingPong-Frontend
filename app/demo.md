I read the frontend repo and the backend `src/user` and `src/chat` code. The flow is: the FAB opens a "New chat" screen, which searches via `user:search`. Tapping **Start conversation** sends `conversation:create` (direct), and on success it sends `conversation:openOrExit` (open). The real conversation screen then opens.

No new dependencies and no manifest changes are needed.

## 1. NEW FILE: `data/user/UserRepository.kt`

Create a new package first: right-click `com.sifat.pingpong.data` → **New → Package** → `user`.

Path: `app/src/main/java/com/sifat/pingpong/data/user/UserRepository.kt`

```kotlin
package com.sifat.pingpong.data.user

import com.sifat.pingpong.data.ws.WebSocketManager
import org.json.JSONException
import org.json.JSONObject

data class UserSummary(
    val userId: Int,
    val username: String,
    val name: String,
    val bio: String?,
    val profilePicUrl: String?,
)

sealed interface SearchResult {
    data class Success(val users: List<UserSummary>) : SearchResult
    data class Failure(val message: String) : SearchResult
}

/** Talks to the backend's src/user (websocket event 'user:search'). */
object UserRepository {

    /** The backend requires 2..50 characters. */
    suspend fun searchUsers(query: String): SearchResult {
        val response = WebSocketManager.request("user:search", JSONObject().put("query", query))
        if (!response.success) {
            return SearchResult.Failure(response.error ?: "Search failed. Please try again.")
        }
        val array = response.data?.optJSONArray("users")
            ?: return SearchResult.Failure("The server sent an unexpected response.")

        return try {
            val users = buildList {
                for (i in 0 until array.length()) {
                    val u = array.optJSONObject(i) ?: continue
                    add(
                        UserSummary(
                            userId = u.getInt("user_id"),
                            username = u.getString("username"),
                            name = u.getString("name"),
                            bio = u.stringOrNull("bio"),
                            profilePicUrl = u.stringOrNull("profile_pic_url"),
                        )
                    )
                }
            }
            SearchResult.Success(users)
        } catch (e: JSONException) {
            SearchResult.Failure("The server sent an unexpected response.")
        }
    }

    // JSON null must not become the text "null"
    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else getString(key)
}
```

## 2. NEW FILE: `data/chat/ConversationRepository.kt`

Create a new package: right-click `com.sifat.pingpong.data` → **New → Package** → `chat`.

Path: `app/src/main/java/com/sifat/pingpong/data/chat/ConversationRepository.kt`

```kotlin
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
```

## 3. NEW FILE: `ui/newchat/NewChatScreen.kt`

Create a new package: right-click `com.sifat.pingpong.ui` → **New → Package** → `newchat`.

Path: `app/src/main/java/com/sifat/pingpong/ui/newchat/NewChatScreen.kt`

```kotlin
package com.sifat.pingpong.ui.newchat

import androidx.compose.foundation.background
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
    onConversationOpened: (conversationId: Int, peerName: String, peerOnline: Boolean) -> Unit,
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
            when (val result = ConversationRepository.startDirectConversation(user.userId)) {
                is StartConversationResult.Success ->
                    onConversationOpened(result.conversationId, user.name, result.peerOnline)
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
        Avatar(name = user.name)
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
```

## 4. EDIT `ConversationScreen.kt`

File: `app/src/main/java/com/sifat/pingpong/ui/conversation/ConversationScreen.kt`

Right now the screen does `DummyData.chats.first { it.id == chatId }`, which would crash for a real server conversation id. It also shows fake messages. This edit adds two optional parameters. When `peerName` is set, the screen builds the chat from it and starts with no messages. Dummy chats keep working.

**4.1** Edit the function signature (about line 52):

```kotlin
@Composable
fun ConversationScreen(
    chatId: Int,
    onBack: () -> Unit,
    peerName: String? = null,        // <-- ADD (set = real conversation from the server)
    peerOnline: Boolean = false,     // <-- ADD
    modifier: Modifier = Modifier,
) {
```

**4.2** Replace these two lines directly under the signature (about lines 57–58):

```kotlin
    val chat = remember(chatId) { DummyData.chats.first { it.id == chatId } }
    val messages = remember(chatId) { DummyData.messagesFor(chatId).toMutableStateList() }
```

with:

```kotlin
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
```

Leave `var draft ...` and everything below unchanged. `Chat` and `Message` are already imported in this file.

## 5. EDIT `PingPongApp.kt`

File: `app/src/main/java/com/sifat/pingpong/ui/PingPongApp.kt`

**5.1 Imports.** Add these four lines.

After `import androidx.compose.runtime.mutableStateOf` (about line 33):
```kotlin
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope      // <-- ADD
import androidx.compose.runtime.saveable.rememberSaveable
```

Before `import com.sifat.pingpong.ui.calls.CallsScreen` (about line 38):
```kotlin
import com.sifat.pingpong.data.chat.ConversationRepository  // <-- ADD
import com.sifat.pingpong.ui.calls.CallsScreen
```

After `import com.sifat.pingpong.ui.conversation.ConversationScreen` (about line 40):
```kotlin
import com.sifat.pingpong.ui.conversation.ConversationScreen
import com.sifat.pingpong.ui.newchat.NewChatScreen          // <-- ADD
import com.sifat.pingpong.ui.profile.EditProfileScreen
```

After the last import (`import com.sifat.pingpong.ui.profile.ProfileScreen`, about line 42):
```kotlin
import com.sifat.pingpong.ui.profile.ProfileScreen
import kotlinx.coroutines.launch                            // <-- ADD
```

**5.2 State, `closeRealChat` and back handlers.** In `PingPongApp(...)`, find this block (about lines 57–68):

```kotlin
    var profileName by rememberSaveable { mutableStateOf("Your Name") }
    var profileBio by rememberSaveable { mutableStateOf("") }

    BackHandler(enabled = openChatId != null) { openChatId = null }
    BackHandler(enabled = showEditProfile) { showEditProfile = false }
```

Change it to:

```kotlin
    var profileName by rememberSaveable { mutableStateOf("Your Name") }
    var profileBio by rememberSaveable { mutableStateOf("") }

    // ===== ADD FROM HERE =====
    // New chat (search users) + a real conversation opened from it
    var showNewChat by rememberSaveable { mutableStateOf(false) }
    var showRealChat by rememberSaveable { mutableStateOf(false) }
    var realChatId by rememberSaveable { mutableIntStateOf(0) }
    var realChatName by rememberSaveable { mutableStateOf("") }
    var realChatOnline by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun closeRealChat() {
        val id = realChatId
        showRealChat = false
        scope.launch { ConversationRepository.exitConversation(id) } // conversation:openOrExit (exit)
    }
    // ===== ADD UNTIL HERE =====

    BackHandler(enabled = openChatId != null) { openChatId = null }
    BackHandler(enabled = showEditProfile) { showEditProfile = false }
    // ===== ADD FROM HERE (must stay BELOW the two lines above: the last handler wins) =====
    BackHandler(enabled = showNewChat) { showNewChat = false }
    BackHandler(enabled = showRealChat) { closeRealChat() }
    // ===== ADD UNTIL HERE =====
```

**5.3 Overlays.** Further down, find the end of the `EditProfileScreen` overlay (about lines 118–130). Add the new block right after it, before the `}` that closes the `Box`:

```kotlin
            EditProfileScreen(
                name = profileName,
                username = "username",
                bio = profileBio,
                onBack = { showEditProfile = false },
                onSave = { newName, newBio ->
                    profileName = newName
                    profileBio = newBio
                    showEditProfile = false
                }
            )
        }

        // ===== ADD FROM HERE =====
        // New chat: search users by username, then start a direct conversation
        AnimatedVisibility(
            visible = showNewChat,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            NewChatScreen(
                onBack = { showNewChat = false },
                onConversationOpened = { conversationId, peerName, peerOnline ->
                    realChatId = conversationId
                    realChatName = peerName
                    realChatOnline = peerOnline
                    showRealChat = true
                    showNewChat = false
                }
            )
        }

        // The conversation that was just created and opened on the server
        AnimatedVisibility(
            visible = showRealChat,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            ConversationScreen(
                chatId = realChatId,
                onBack = { closeRealChat() },
                peerName = realChatName,
                peerOnline = realChatOnline
            )
        }
        // ===== ADD UNTIL HERE =====
    }   // <- this closes the Box (already exists)
}       // <- this closes PingPongApp (already exists)
```

**5.4 `HomeScaffold` call.** In the same file, find the call (about line 96) and add one argument:

```kotlin
                    profileBio = profileBio,
                    onEditProfile = { showEditProfile = true },
                    onNewChat = { showNewChat = true }          // <-- ADD (and add the comma on the line above)
                )
```

**5.5 `HomeScaffold` signature.** At the bottom of the file (about line 142):

```kotlin
    profileBio: String,
    onEditProfile: () -> Unit,
    onNewChat: () -> Unit,          // <-- ADD
) {
```

**5.6 FAB.** In `HomeScaffold`, inside `floatingActionButton` (about line 168), replace:

```kotlin
                    onClick = { /* TODO: search username & start a new chat */ },
```
with:
```kotlin
                    onClick = onNewChat,
```

## 6. Backend fix you will hit when testing (`pingpong` repo)

File: `src/chat/chat.service.js`, function `notifyTheParticipants` (the last function in the file).

```javascript
    for (const participant_id of participant_ids) {
        const participantSockets = getSocketsByUserId(participant_id);
        if (!participantSockets) continue;      // <-- ADD this line
        for (const participantSocket of participantSockets) {
```

If the other user is offline, `getSocketsByUserId` returns `undefined`, and `for...of undefined` throws. `notifyTheParticipants` is async and called without `await` in `createConversation`, so the rejection is unhandled and Node 15+ kills the server. The same pattern exists in `deleteReceivedMessages` (`for (const senderSocket of senderSockets)`). Use `getSocketsByUserId(sender_id) ?? []` there.

## 7. How to test

1. Run the backend and log in on two devices or accounts. The search skips yourself and blocked users.
2. Tap the pencil FAB on the Chats tab and type at least 2 characters. It matches the username prefix or part of the name, and `@name` works.
3. Tap **Start conversation**. The server console should show `conversation:create` and then `conversation:openOrExit`, and the conversation screen slides in. The top bar shows "online" if the other user is connected.
4. Press back. The app sends `conversation:openOrExit` (exit).

## Things to know

- The Chats tab still shows `DummyData`, so the new conversation won't appear in the list until the local SQLite layer exists. Messages typed in the real conversation are also local-only for now.
- Creating a direct conversation with someone you already chat with returns the existing id, so it opens normally.
- Going to the background and returning does not re-send "open" yet. The WebSocket reconnects as a new server-side socket, so the server forgets the open conversation. Hooking `onStart`/`onStop` for this is a good next step, as in your "when a chat is opened or closed" note.
- If the access token has expired (no refresh yet), requests fail with "Not connected" and the screen shows that message.