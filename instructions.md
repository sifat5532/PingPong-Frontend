## 1. NEW FILE: `LocalChatStore.kt`

Right-click `com.sifat.pingpong.data.local` → **New → Kotlin Class/File** → **Object** → name it `LocalChatStore`, then replace its content with:

Path: `app/src/main/java/com/sifat/pingpong/data/local/LocalChatStore.kt`

```kotlin
package com.sifat.pingpong.data.local

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.text.format.DateUtils
import android.util.Log
import com.sifat.pingpong.data.user.UserSummary
import com.sifat.pingpong.ui.model.Chat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Reads/writes the chats in the local SQLite database (users, conversations, conversation_members).
 * Every function runs on Dispatchers.IO. The lock on [LocalDatabase] keeps them from running while
 * LocalDatabase.ensureForUser() closes and reopens the database (login / app start).
 */
object LocalChatStore {

    private const val TAG = "PingPongChatStore"

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits every time the chat list in the database changed, so the UI reloads it. */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    /**
     * Saves the person we just started a direct conversation with, the conversation itself and its
     * two members (me + the peer). Safe to call again for a conversation that already exists:
     * the peer's profile is refreshed, nothing is duplicated, and is_blocked / last_seen_at are kept.
     */
    suspend fun saveDirectConversation(conversationId: Int, myUserId: Int, peer: UserSummary) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val now = System.currentTimeMillis()
                db.beginTransaction()
                try {
                    // 1) the peer -> users table
                    val userValues = ContentValues().apply {
                        put("user_id", peer.userId)
                        put("username", peer.username)
                        put("name", peer.name)
                        put("bio", peer.bio)
                        put("profile_pic", peer.profilePicUrl)
                        put("updated_at", now)
                    }
                    val inserted = db.insertWithOnConflict(
                        "users", null, userValues, SQLiteDatabase.CONFLICT_IGNORE
                    )
                    if (inserted == -1L) { // already known: only refresh the profile fields
                        userValues.remove("user_id")
                        db.update("users", userValues, "user_id = ?", arrayOf(peer.userId.toString()))
                    }

                    // 2) the conversation -> conversations table (the chat list reads this)
                    val conversationValues = ContentValues().apply {
                        put("conversation_id", conversationId)
                        put("type", "direct")
                        put("peer_user_id", peer.userId)
                        put("created_at", now)
                    }
                    db.insertWithOnConflict(
                        "conversations", null, conversationValues, SQLiteDatabase.CONFLICT_IGNORE
                    )

                    // 3) both members -> conversation_members table (receipts are stored here later)
                    for (userId in listOf(myUserId, peer.userId)) {
                        val memberValues = ContentValues().apply {
                            put("conversation_id", conversationId)
                            put("user_id", userId)
                            put("role", "member")
                            put("joined_at", now)
                        }
                        db.insertWithOnConflict(
                            "conversation_members", null, memberValues, SQLiteDatabase.CONFLICT_IGNORE
                        )
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
            _changes.tryEmit(Unit)
        }
    }

    /** Highest conversation_seq we know for this conversation (0 if unknown). */
    suspend fun lastSeq(conversationId: Int): Int = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                LocalDatabase.database().rawQuery(
                    "SELECT last_seq FROM conversations WHERE conversation_id = ?",
                    arrayOf(conversationId.toString())
                ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't read last_seq", e)
            0
        }
    }

    /** The chat list for the UI: pinned first, then the newest activity first. */
    suspend fun loadChatList(): List<Chat> = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val list = mutableListOf<Chat>()
                db.rawQuery(
                    """
                    SELECT v.conversation_id,        -- 0
                           v.type,                   -- 1
                           v.name,                   -- 2 (group name)
                           u.name,                   -- 3 (the other person's name)
                           v.last_message_id,        -- 4
                           v.last_message_body,      -- 5
                           v.last_message_deleted_at,-- 6
                           v.last_activity_at,       -- 7
                           v.unread_count,           -- 8
                           v.muted_until,            -- 9
                           v.is_pinned               -- 10
                      FROM v_chat_list v
                      LEFT JOIN users u ON u.user_id = v.peer_user_id
                     WHERE v.is_archived = 0 AND v.left_at IS NULL
                     ORDER BY v.is_pinned DESC, v.last_activity_at DESC
                    """.trimIndent(),
                    null
                ).use { c ->
                    val now = System.currentTimeMillis()
                    while (c.moveToNext()) {
                        val hasLastMessage = !c.isNull(4)
                        val isGroup = c.getString(1) == "group"
                        val title = (if (isGroup) c.getString(2) else c.getString(3)) ?: "Unknown"
                        val lastText = when {
                            !hasLastMessage -> "No messages yet"
                            !c.isNull(6) -> "This message was deleted"
                            else -> c.getString(5) ?: ""
                        }
                        list.add(
                            Chat(
                                id = c.getInt(0),
                                name = title,
                                lastMessage = lastText,
                                time = if (hasLastMessage) formatTime(c.getLong(7)) else "",
                                unreadCount = c.getInt(8),
                                isMuted = !c.isNull(9) && c.getLong(9) > now,
                                isPinned = c.getInt(10) == 1,
                                // TODO: lastMessageStatus (ticks) comes from the v_message_status view
                            )
                        )
                    }
                }
                list
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't load the chat list", e)
            emptyList()
        }
    }

    private fun formatTime(millis: Long): String {
        val pattern = if (DateUtils.isToday(millis)) "h:mm a" else "MMM d"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
    }
}
```

---

## 2. REPLACE THE WHOLE FILE: `ConversationRepository.kt`

File: `app/src/main/java/com/sifat/pingpong/data/chat/ConversationRepository.kt`

Select everything in this file and replace it with the code below. The changes are:
- `startDirectConversation` now takes the whole `UserSummary` and saves it to SQLite right after `conversation:create` succeeds.
- A new `openConversation(...)` function opens an existing chat from the chat list.
- The `last_message_seq_num` TODO is gone, because the real local value is sent now.

```kotlin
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
     * 3) conversation:openOrExit with action = "open"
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

        return openOnServer(conversationId, LocalChatStore.lastSeq(conversationId))
    }

    /** Opens a conversation that is already in the chat list (conversation:openOrExit, "open"). */
    suspend fun openConversation(conversationId: Int): StartConversationResult =
        openOnServer(conversationId, LocalChatStore.lastSeq(conversationId))

    /** Tells the server this socket left the conversation (needed for the seen status). Best effort. */
    suspend fun exitConversation(conversationId: Int) {
        WebSocketManager.request(
            "conversation:openOrExit",
            JSONObject()
                .put("conversation_id", conversationId)
                .put("action", "exit")
        )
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

    private suspend fun openOnServer(conversationId: Int, lastSeq: Int): StartConversationResult {
        val opened = WebSocketManager.request(
            "conversation:openOrExit",
            JSONObject()
                .put("conversation_id", conversationId)
                .put("action", "open")
                .put("last_message_seq_num", lastSeq)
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
}
```

---

## 3. EDIT `NewChatScreen.kt` (one line)

File: `app/src/main/java/com/sifat/pingpong/ui/newchat/NewChatScreen.kt`

Inside `fun startConversation(user: UserSummary) { ... }`, find:

```kotlin
        scope.launch {
            when (val result = ConversationRepository.startDirectConversation(user.userId)) {
                is StartConversationResult.Success ->
```

Change only the middle line to:

```kotlin
            when (val result = ConversationRepository.startDirectConversation(user)) {
```

---

## 4. EDIT `ChatListScreen.kt`

File: `app/src/main/java/com/sifat/pingpong/ui/chatlist/ChatListScreen.kt`

**4.1 Imports.** Find this part of the import list:

```kotlin
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.ui.components.Avatar
import com.sifat.pingpong.ui.components.MessageTicks
import com.sifat.pingpong.ui.model.Chat
import com.sifat.pingpong.ui.model.DummyData
import com.sifat.pingpong.ui.theme.PingPongOrange
```

Replace it with:

```kotlin
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign                 // <-- ADD
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.local.LocalChatStore             // <-- ADD
import com.sifat.pingpong.ui.components.Avatar
import com.sifat.pingpong.ui.components.MessageTicks
import com.sifat.pingpong.ui.model.Chat
import com.sifat.pingpong.ui.theme.PingPongOrange
```

The `DummyData` import is removed.

**4.2 The top of `ChatListScreen`.** Find:

```kotlin
@Composable
fun ChatListScreen(
    onChatClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val cs = MaterialTheme.colorScheme
    val chats = remember(query) {
        DummyData.chats
            .filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
            .sortedByDescending { it.isPinned }
    }
```

Replace it with:

```kotlin
@Composable
fun ChatListScreen(
    onChatClick: (Chat) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val cs = MaterialTheme.colorScheme

    // Chats from the local SQLite database. null = still loading (so "No chats yet" doesn't flash).
    var allChats by remember { mutableStateOf<List<Chat>?>(null) }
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
```

**4.3 The list.** Find the end of the `TextField(...)` and the start of the `LazyColumn`:

```kotlin
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )

        LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) { // room for the FAB
            items(chats, key = { it.id }) { chat ->
                ChatRow(chat = chat, onClick = { onChatClick(chat.id) }, modifier = Modifier.animateItem())
            }
        }
```

Replace it with:

```kotlin
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )

        if (allChats != null && chats.isEmpty()) {
            Text(
                if (allChats.isNullOrEmpty()) "No chats yet. Tap the pencil button to start one."
                else "No chats match your search.",
                modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant
            )
        }

        LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) { // room for the FAB
            items(chats, key = { it.id }) { chat ->
                ChatRow(chat = chat, onClick = { onChatClick(chat) }, modifier = Modifier.animateItem())
            }
        }
```

Don't touch `ChatRow`.

---

## 5. EDIT `PingPongApp.kt`

File: `app/src/main/java/com/sifat/pingpong/ui/PingPongApp.kt`

**5.1 Imports.** Add each line next to its neighbour:

```kotlin
import androidx.activity.compose.BackHandler
import android.widget.Toast                                            // <-- ADD (above BackHandler; any spot in the import list is fine)
```
```kotlin
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember                               // <-- ADD (after mutableStateOf)
import androidx.compose.runtime.rememberCoroutineScope
```
```kotlin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext                       // <-- ADD (after ImageVector)
import com.sifat.pingpong.data.chat.ConversationRepository
import com.sifat.pingpong.data.chat.StartConversationResult            // <-- ADD (after ConversationRepository)
```
```kotlin
import com.sifat.pingpong.ui.conversation.ConversationScreen
import com.sifat.pingpong.ui.model.Chat                                // <-- ADD (after ConversationScreen)
import com.sifat.pingpong.ui.newchat.NewChatScreen
```

**5.2 Function to open a chat from the list.** Inside `fun PingPongApp(...)`, find:

```kotlin
    fun closeRealChat() {
        val id = realChatId
        showRealChat = false
        scope.launch { ConversationRepository.exitConversation(id) } // conversation:openOrExit (exit)
    }
    // ===== ADD UNTIL HERE =====
```

Insert the new block between the closing `}` of `closeRealChat()` and `// ===== ADD UNTIL HERE =====`:

```kotlin
    fun closeRealChat() {
        val id = realChatId
        showRealChat = false
        scope.launch { ConversationRepository.exitConversation(id) } // conversation:openOrExit (exit)
    }

    // Tapping a chat in the chat list: open it on the server, then show the real conversation screen
    val context = LocalContext.current
    var openingChat by remember { mutableStateOf(false) }
    fun openExistingChat(chat: Chat) {
        if (openingChat || showRealChat) return
        openingChat = true
        scope.launch {
            when (val result = ConversationRepository.openConversation(chat.id)) {
                is StartConversationResult.Success -> {
                    realChatId = chat.id
                    realChatName = chat.name
                    realChatOnline = result.peerOnline
                    showRealChat = true
                }
                is StartConversationResult.Failure ->
                    Toast.makeText(context, result.message, Toast.LENGTH_SHORT).show()
            }
            openingChat = false
        }
    }
    // ===== ADD UNTIL HERE =====
```

**5.3 The `HomeScaffold(...)` call.** Inside the `AnimatedContent(... ) { chatId -> if (chatId == null) { ... } }` block, find:

```kotlin
                HomeScaffold(
                    selectedTab = selectedTab,
                    onTabSelected = { selectedTab = it },
                    onChatClick = { openChatId = it },
```

Change the last line to:

```kotlin
                    onChatClick = { chat -> openExistingChat(chat) },
```

**5.4 The `HomeScaffold` parameter type.** At the bottom of the file, in `private fun HomeScaffold(`, find:

```kotlin
    selectedTab: Int,
    onTabSelected: (Int) -> Unit,
    onChatClick: (Int) -> Unit,
```

Change the last line to:

```kotlin
    onChatClick: (Chat) -> Unit,
```

Leave `openChatId` and its `BackHandler` where they are. Nothing sets `openChatId` any more, so that old dummy-chat path is simply dead code.

---
