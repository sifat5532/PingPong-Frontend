I read the backend `src/group` again (`group.ws.js`, `group.service.js`, `group.schema.js`). Here is what the app will do with each event:

| Feature | Event | Who can do it | App behaviour |
|---|---|---|---|
| Members list | `group:members` | any member | Group info screen, kept in sync with the local DB |
| Make admin | `group:makeAdmin` | admin | ⋮ menu on a member |
| Remove member | `group:kick` | admin | ⋮ menu on a member |
| Leave group | `group:leave` | any member | If you are the only admin, the server promotes the oldest member. If you are the last member, the group is deleted. |
| Delete group | `group:delete` | admin | Deletes it for everyone |

The app also handles the events the server pushes (`conversation:new`, `group:members_added`, `group:admin_changed`, `group:member_removed`, `group:removed`, `group:deleted`). This fixes the earlier problem where other people's phones never got the group. If you are kicked or the group is deleted while it is open, the screen closes by itself.

---

## 1. `LocalChatStore.kt` (edit)
**Path:** `app/src/main/java/com/sifat/pingpong/data/local/LocalChatStore.kt`

**1a. Import.** Add next to `import com.sifat.pingpong.data.user.UserSummary`:
```kotlin
import com.sifat.pingpong.data.chat.GroupMember
```

**1b. New functions.** Add them **after** the `// ===== ADD UNTIL HERE =====` that ends the block I gave you last time (the one ending with the `insertMember` function), and **before** `/** Highest conversation_seq we know for this conversation (0 if unknown). */`:
```kotlin
    // ===== ADD FROM HERE =====
    /**
     * Makes the local copy of a group equal to what the server says (name + members + roles).
     * People who are not in [members] any more are marked as left. Also clears conversations.left_at,
     * so a group I was added to again shows up in the chat list again.
     */
    suspend fun saveGroupSnapshot(
        conversationId: Int,
        name: String,
        createdBy: Int?,
        members: List<GroupMember>,
    ) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                val now = System.currentTimeMillis()
                db.beginTransaction()
                try {
                    for (m in members) upsertMemberProfile(db, m, now)

                    val conversationValues = ContentValues().apply {
                        put("conversation_id", conversationId)
                        put("type", "group")
                        put("name", name)
                        if (createdBy != null) put("created_by", createdBy)
                        put("created_at", now)
                    }
                    db.insertWithOnConflict(
                        "conversations", null, conversationValues, SQLiteDatabase.CONFLICT_IGNORE
                    )
                    db.execSQL(
                        "UPDATE conversations SET name = ?, left_at = NULL WHERE conversation_id = ?",
                        arrayOf<Any>(name, conversationId)
                    )

                    // everybody is "left" first, then the people the server listed are brought back
                    db.execSQL(
                        "UPDATE conversation_members SET left_at = ? " +
                                "WHERE conversation_id = ? AND left_at IS NULL",
                        arrayOf<Any>(now, conversationId)
                    )
                    for (m in members) {
                        insertMember(db, conversationId, m.userId, m.role, now)
                        db.execSQL(
                            "UPDATE conversation_members SET role = ?, left_at = NULL " +
                                    "WHERE conversation_id = ? AND user_id = ?",
                            arrayOf<Any>(m.role, conversationId, m.userId)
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

    /** Active members of a group, admins first. */
    suspend fun loadGroupMembers(conversationId: Int): List<GroupMember> = withContext(Dispatchers.IO) {
        try {
            synchronized(LocalDatabase) {
                val list = mutableListOf<GroupMember>()
                LocalDatabase.database().rawQuery(
                    """
                    SELECT cm.user_id, u.username, u.name, u.profile_pic, cm.role
                      FROM conversation_members cm
                      LEFT JOIN users u ON u.user_id = cm.user_id
                     WHERE cm.conversation_id = ? AND cm.left_at IS NULL
                     ORDER BY (cm.role = 'admin') DESC, cm.joined_at, cm.user_id
                    """.trimIndent(),
                    arrayOf(conversationId.toString())
                ).use { c ->
                    while (c.moveToNext()) {
                        list.add(
                            GroupMember(
                                userId = c.getInt(0),
                                username = c.getString(1) ?: "",
                                name = c.getString(2) ?: "",
                                profilePic = c.getString(3),
                                role = c.getString(4) ?: "member",
                            )
                        )
                    }
                }
                list
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't load the group members", e)
            emptyList()
        }
    }

    suspend fun setMemberRole(conversationId: Int, userId: Int, role: String) =
        runSql(
            "UPDATE conversation_members SET role = ? WHERE conversation_id = ? AND user_id = ?",
            role, conversationId, userId
        )

    suspend fun markMemberLeft(conversationId: Int, userId: Int) =
        runSql(
            "UPDATE conversation_members SET left_at = ?, role = 'member' " +
                    "WHERE conversation_id = ? AND user_id = ?",
            System.currentTimeMillis(), conversationId, userId
        )

    /** I left / was removed: the chat disappears from the list (messages stay in the database). */
    suspend fun markConversationLeft(conversationId: Int) =
        runSql(
            "UPDATE conversations SET left_at = ? WHERE conversation_id = ?",
            System.currentTimeMillis(), conversationId
        )

    /** The group was deleted for everyone: members, messages, reactions... go with it (ON DELETE CASCADE). */
    suspend fun deleteConversation(conversationId: Int) =
        runSql("DELETE FROM conversations WHERE conversation_id = ?", conversationId)

    private suspend fun runSql(sql: String, vararg args: Any) {
        withContext(Dispatchers.IO) {
            try {
                synchronized(LocalDatabase) {
                    LocalDatabase.database().execSQL(sql, arrayOf<Any>(*args))
                }
            } catch (e: Exception) {
                Log.e(TAG, "SQL failed: $sql", e)
            }
            _changes.tryEmit(Unit)
        }
    }

    // like upsertUser, but never overwrites the bio (a group member list doesn't contain it)
    private fun upsertMemberProfile(db: SQLiteDatabase, m: GroupMember, now: Long) {
        val values = ContentValues().apply {
            put("user_id", m.userId)
            put("username", m.username)
            put("name", m.name)
            put("profile_pic", m.profilePic)
            put("updated_at", now)
        }
        val inserted = db.insertWithOnConflict("users", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        if (inserted == -1L) {
            values.remove("user_id")
            db.update("users", values, "user_id = ?", arrayOf(m.userId.toString()))
        }
    }
    // ===== ADD UNTIL HERE =====
```

---

## 2. `GroupRepository.kt` (replace the whole file)
**Path:** `app/src/main/java/com/sifat/pingpong/data/chat/GroupRepository.kt`
Delete everything in this file and paste this. The `createGroup` and `addMembers` parts are unchanged.

```kotlin
package com.sifat.pingpong.data.chat

import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.user.UserSummary
import com.sifat.pingpong.data.ws.WebSocketManager
import org.json.JSONArray
import org.json.JSONObject

sealed interface AddMembersResult {
    data class Success(val addedCount: Int) : AddMembersResult
    data class Failure(val message: String) : AddMembersResult
}

/** Result of make admin / remove / leave / delete / refresh. */
sealed interface GroupActionResult {
    data object Success : GroupActionResult
    data class Failure(val message: String) : GroupActionResult
}

/** One member of a group (backend 'group:members'). [role] is "admin" or "member". */
data class GroupMember(
    val userId: Int,
    val username: String,
    val name: String,
    val profilePic: String?,
    val role: String,
) {
    val isAdmin: Boolean get() = role == "admin"
}

/** Talks to the backend's src/chat ('conversation:create', type group) and src/group ('group:*'). */
object GroupRepository {

    private const val TAG = "PingPongGroup"

    const val MAX_NAME = 100           // conversations.name is VARCHAR(100)
    const val MAX_MEMBERS_PER_ADD = 50 // group.schema.js: user_ids max 50

    // ---------------------------------------------------------------------------------------
    // Create / add
    // ---------------------------------------------------------------------------------------

    /**
     * 1) conversation:create (group, name, participants = the picked users; the server adds me as admin)
     * 2) saves the group locally so it shows in the chat list
     * 3) opens it (conversation:openOrExit "open")
     */
    suspend fun createGroup(name: String, members: List<UserSummary>): StartConversationResult {
        val created = WebSocketManager.request(
            "conversation:create",
            JSONObject()
                .put("type", "group")
                .put("name", name.trim())
                .put("participants", JSONArray(members.map { it.userId }))
        )
        if (!created.success) {
            return StartConversationResult.Failure(created.error ?: "Couldn't create the group.")
        }
        val data = created.data
            ?: return StartConversationResult.Failure("The server sent an unexpected response.")
        if (!data.optBoolean("created", false)) {
            return StartConversationResult.Failure(
                data.optString("message").takeIf { it.isNotBlank() } ?: "Couldn't create the group."
            )
        }
        val conversationId = data.optInt("conversation_id", -1)
        if (conversationId <= 0) {
            return StartConversationResult.Failure("The server sent an unexpected response.")
        }

        val myUserId = AuthRepository.session.value?.userId
        if (myUserId != null) {
            try {
                LocalChatStore.saveGroupConversation(conversationId, myUserId, name.trim(), members)
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't save the group locally", e) // not fatal
            }
        }
        return ConversationSession.enter(conversationId)
    }

    /** group:addMembers. Only the users the server really added (not already members) are saved locally. */
    suspend fun addMembers(conversationId: Int, users: List<UserSummary>): AddMembersResult {
        if (users.isEmpty()) return AddMembersResult.Failure("Pick at least one person.")
        val response = WebSocketManager.request(
            "group:addMembers",
            JSONObject()
                .put("conversation_id", conversationId)
                .put("user_ids", JSONArray(users.map { it.userId }))
        )
        if (!response.success) {
            return AddMembersResult.Failure(response.error ?: "Couldn't add the members.")
        }
        val data = response.data
            ?: return AddMembersResult.Failure("The server sent an unexpected response.")

        val array = data.optJSONArray("user_ids")
        val addedIds = buildSet {
            if (array != null) for (i in 0 until array.length()) add(array.optInt(i, -1))
        }
        val added = users.filter { it.userId in addedIds }
        try {
            LocalChatStore.addGroupMembers(conversationId, added)
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't save the new members locally", e) // not fatal
        }
        return AddMembersResult.Success(added.size)
    }

    // ---------------------------------------------------------------------------------------
    // Members list (group:members) -> saved into the local database
    // ---------------------------------------------------------------------------------------

    /** Asks the server for the group (name, members, roles) and stores it locally. */
    suspend fun refreshGroup(conversationId: Int): GroupActionResult {
        val response = WebSocketManager.request(
            "group:members",
            JSONObject().put("conversation_id", conversationId)
        )
        if (!response.success) {
            return GroupActionResult.Failure(response.error ?: "Couldn't load the group.")
        }
        val data = response.data
        val group = data?.optJSONObject("group")
        val array = data?.optJSONArray("members")
        if (group == null || array == null) {
            return GroupActionResult.Failure("The server sent an unexpected response.")
        }
        return try {
            val members = buildList {
                for (i in 0 until array.length()) {
                    val u = array.optJSONObject(i) ?: continue
                    add(
                        GroupMember(
                            userId = u.getInt("user_id"),
                            username = u.getString("username"),
                            name = u.getString("name"),
                            profilePic = u.stringOrNull("profile_pic_url"),
                            role = u.getString("role"),
                        )
                    )
                }
            }
            val createdBy = if (group.isNull("created_by")) null else group.getInt("created_by")
            LocalChatStore.saveGroupSnapshot(
                conversationId = conversationId,
                name = group.getString("name"),
                createdBy = createdBy,
                members = members,
            )
            GroupActionResult.Success
        } catch (e: Exception) {
            Log.e(TAG, "Bad group:members response", e)
            GroupActionResult.Failure("The server sent an unexpected response.")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Admin / member actions
    // ---------------------------------------------------------------------------------------

    /** group:makeAdmin (admin only). */
    suspend fun makeAdmin(conversationId: Int, userId: Int): GroupActionResult =
        act(
            event = "group:makeAdmin",
            payload = JSONObject().put("conversation_id", conversationId).put("user_id", userId),
            okKey = "updated",
            fallback = "Couldn't make this person an admin.",
        ) { LocalChatStore.setMemberRole(conversationId, userId, "admin") }

    /** group:kick (admin only). */
    suspend fun kickMember(conversationId: Int, userId: Int): GroupActionResult =
        act(
            event = "group:kick",
            payload = JSONObject().put("conversation_id", conversationId).put("user_id", userId),
            okKey = "kicked",
            fallback = "Couldn't remove this person.",
        ) { LocalChatStore.markMemberLeft(conversationId, userId) }

    /** group:leave (any member). If I was the only admin the server promotes the oldest member. */
    suspend fun leaveGroup(conversationId: Int): GroupActionResult =
        act(
            event = "group:leave",
            payload = JSONObject().put("conversation_id", conversationId),
            okKey = "left",
            fallback = "Couldn't leave the group.",
        ) {
            ConversationSession.leave(conversationId)
            LocalChatStore.markConversationLeft(conversationId)
        }

    /** group:delete (admin only). Deletes the group for everybody. */
    suspend fun deleteGroup(conversationId: Int): GroupActionResult =
        act(
            event = "group:delete",
            payload = JSONObject().put("conversation_id", conversationId),
            okKey = "deleted",
            fallback = "Couldn't delete the group.",
        ) {
            ConversationSession.leave(conversationId)
            LocalChatStore.deleteConversation(conversationId)
        }

    /**
     * Sends [event]; the backend answers success = false with an error text (not admin, not a member...)
     * or success = true with a flag ([okKey]) that is false when nothing happened.
     * [onSuccess] updates the local database.
     */
    private suspend fun act(
        event: String,
        payload: JSONObject,
        okKey: String,
        fallback: String,
        onSuccess: suspend () -> Unit,
    ): GroupActionResult {
        val response = WebSocketManager.request(event, payload)
        if (!response.success) return GroupActionResult.Failure(response.error ?: fallback)
        val data = response.data
            ?: return GroupActionResult.Failure("The server sent an unexpected response.")
        if (!data.optBoolean(okKey, false)) {
            return GroupActionResult.Failure(
                data.optString("message").takeIf { it.isNotBlank() } ?: fallback
            )
        }
        try {
            onSuccess()
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't update the local database after $event", e) // not fatal
        }
        return GroupActionResult.Success
    }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else getString(key)
}
```

---

## 3. NEW FILE: `GroupEvents.kt`
**Create:** `app/src/main/java/com/sifat/pingpong/data/chat/GroupEvents.kt` (same folder as `ConversationSession.kt`)

```kotlin
package com.sifat.pingpong.data.chat

import android.util.Log
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.ws.WebSocketManager
import com.sifat.pingpong.data.ws.WsEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/** I am not in this group any more. [reason] is "kicked", "left" (from another device) or "deleted". */
data class GroupRemoval(val conversationId: Int, val reason: String)

/**
 * Handles the group events the server pushes to me (backend group.service.js / chat.service.js):
 *  conversation:new (type group)   -> I was added to a group (or created one on another device)
 *  group:members_added / group:admin_changed / group:member_removed -> reload the group
 *  group:removed                   -> I left (other device) or was kicked
 *  group:deleted                   -> an admin deleted the group
 * The local database is updated; the UI reads it (LocalChatStore.changes).
 */
object GroupEvents {

    private const val TAG = "PingPongGroupEvents"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    private val _removed = MutableSharedFlow<GroupRemoval>(extraBufferCapacity = 8)
    /** Emits when I lose access to a group, so an open screen of it can close itself. */
    val removed: SharedFlow<GroupRemoval> = _removed.asSharedFlow()

    /** Call once in MainActivity.onCreate, BEFORE WebSocketManager.start() (events are not buffered). */
    fun start() {
        synchronized(this) {
            if (started) return
            started = true
        }
        scope.launch { WebSocketManager.events.collect { handle(it) } }
    }

    private suspend fun handle(event: WsEvent) {
        val data = event.data ?: return
        val conversationId = data.optInt("conversation_id", -1)
        if (conversationId <= 0) return

        val handled = when (event.event) {
            "conversation:new" ->
                if (data.optString("type") == "group") reload(conversationId) else false
            "group:members_added", "group:admin_changed", "group:member_removed" ->
                reload(conversationId)
            "group:removed" -> {
                val reason = data.optString("reason", "left")
                LocalChatStore.markConversationLeft(conversationId)
                _removed.tryEmit(GroupRemoval(conversationId, reason))
                true
            }
            "group:deleted" -> {
                LocalChatStore.deleteConversation(conversationId)
                _removed.tryEmit(GroupRemoval(conversationId, "deleted"))
                true
            }
            else -> false // not ours: don't ack what nobody stored
        }
        if (handled && event.ackId != null) WebSocketManager.ack(event.ackId)
    }

    private suspend fun reload(conversationId: Int): Boolean {
        val result = GroupRepository.refreshGroup(conversationId)
        if (result is GroupActionResult.Failure) Log.w(TAG, "Group reload failed: ${result.message}")
        return result is GroupActionResult.Success
    }
}
```

---

## 4. NEW FILE: `GroupInfoScreen.kt`
**Create:** `app/src/main/java/com/sifat/pingpong/ui/group/GroupInfoScreen.kt` (same folder as `NewGroupScreen.kt`)

```kotlin
package com.sifat.pingpong.ui.group

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.chat.GroupActionResult
import com.sifat.pingpong.data.chat.GroupMember
import com.sifat.pingpong.data.chat.GroupRepository
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.ui.auth.MessageBanner
import com.sifat.pingpong.ui.components.Avatar
import kotlinx.coroutines.launch

private sealed interface Confirm {
    data class MakeAdmin(val member: GroupMember) : Confirm
    data class Remove(val member: GroupMember) : Confirm
    data object Leave : Confirm
    data object Delete : Confirm
}

/**
 * Group info: members (admins first), add members, and the admin / member actions.
 * The list is read from the local database (kept up to date by GroupRepository / GroupEvents),
 * and the server copy is requested once when the screen opens.
 */
@Composable
fun GroupInfoScreen(
    conversationId: Int,
    groupName: String,
    onBack: () -> Unit,
    onAddMembers: () -> Unit,
    onGroupGone: () -> Unit, // I left or deleted the group: close every screen of it
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val session by AuthRepository.session.collectAsState()
    val myId = session?.userId

    var members by remember { mutableStateOf<List<GroupMember>?>(null) } // null = loading
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Confirm?>(null) }

    // local database -> screen (reloads on every change)
    LaunchedEffect(conversationId) {
        members = LocalChatStore.loadGroupMembers(conversationId)
        LocalChatStore.changes.collect { members = LocalChatStore.loadGroupMembers(conversationId) }
    }
    // server -> local database (its result shows up through the effect above)
    LaunchedEffect(conversationId) { GroupRepository.refreshGroup(conversationId) }

    val list = members.orEmpty()
    val iAmAdmin = list.any { it.userId == myId && it.isAdmin }

    fun displayName(m: GroupMember): String = when {
        m.userId == myId -> session?.name ?: "You"
        m.name.isNotBlank() -> m.name
        else -> "Unknown"
    }

    fun perform(block: suspend () -> GroupActionResult, onOk: () -> Unit = {}) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            when (val result = block()) {
                is GroupActionResult.Success -> onOk()
                is GroupActionResult.Failure -> error = result.message
            }
            busy = false
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .background(cs.background) // opaque, so nothing shows through while sliding
    ) {
        Surface(color = cs.surface, shadowElevation = 3.dp) {
            Row(
                Modifier.statusBarsPadding().padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(
                    "Group info",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
                if (busy) {
                    CircularProgressIndicator(Modifier.padding(end = 16.dp).size(22.dp), strokeWidth = 2.dp)
                }
            }
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = WindowInsets.navigationBars.asPaddingValues()
        ) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Avatar(name = groupName, size = 96.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        groupName,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        if (members == null) "Loading…" else "Group · ${list.size} member(s)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                }
            }

            error?.let {
                item(key = "error") {
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        MessageBanner(it, isError = true)
                    }
                }
            }

            item(key = "add") {
                ActionRow(Icons.Default.PersonAdd, "Add members", enabled = !busy, onClick = onAddMembers)
            }

            item(key = "label") {
                Text(
                    "Members",
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }

            items(list, key = { it.userId }) { member ->
                MemberRow(
                    member = member,
                    name = displayName(member),
                    isMe = member.userId == myId,
                    canManage = iAmAdmin && member.userId != myId,
                    enabled = !busy,
                    onMakeAdmin = { confirm = Confirm.MakeAdmin(member) },
                    onRemove = { confirm = Confirm.Remove(member) },
                )
            }

            item(key = "leave") {
                Spacer(Modifier.height(12.dp))
                ActionRow(
                    Icons.AutoMirrored.Filled.ExitToApp, "Leave group",
                    destructive = true, enabled = !busy, onClick = { confirm = Confirm.Leave }
                )
            }
            if (iAmAdmin) {
                item(key = "delete") {
                    ActionRow(
                        Icons.Default.Delete, "Delete group",
                        destructive = true, enabled = !busy, onClick = { confirm = Confirm.Delete }
                    )
                }
            }
        }
    }

    confirm?.let { c ->
        val title: String
        val text: String
        val label: String
        when (c) {
            is Confirm.MakeAdmin -> {
                title = "Make admin?"
                text = "${displayName(c.member)} will be able to add and remove members and delete the group."
                label = "Make admin"
            }
            is Confirm.Remove -> {
                title = "Remove member?"
                text = "${displayName(c.member)} will be removed from this group."
                label = "Remove"
            }
            Confirm.Leave -> {
                title = "Leave group?"
                text = "You will not receive messages from this group any more."
                label = "Leave"
            }
            Confirm.Delete -> {
                title = "Delete group?"
                text = "The group will be deleted for everyone. This can't be undone."
                label = "Delete"
            }
        }
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    when (c) {
                        is Confirm.MakeAdmin ->
                            perform({ GroupRepository.makeAdmin(conversationId, c.member.userId) })
                        is Confirm.Remove ->
                            perform({ GroupRepository.kickMember(conversationId, c.member.userId) })
                        Confirm.Leave ->
                            perform({ GroupRepository.leaveGroup(conversationId) }) { onGroupGone() }
                        Confirm.Delete ->
                            perform({ GroupRepository.deleteGroup(conversationId) }) { onGroupGone() }
                    }
                }) { Text(label, color = if (c is Confirm.MakeAdmin) cs.primary else cs.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    enabled: Boolean,
    onClick: () -> Unit,
    destructive: Boolean = false,
) {
    val cs = MaterialTheme.colorScheme
    val tint = if (destructive) cs.error else cs.primary
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape)
                .background(if (destructive) cs.errorContainer else cs.primaryContainer),
            contentAlignment = Alignment.Center
        ) { Icon(icon, contentDescription = null, tint = tint) }
        Spacer(Modifier.width(12.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (destructive) cs.error else cs.onSurface
        )
    }
}

@Composable
private fun MemberRow(
    member: GroupMember,
    name: String,
    isMe: Boolean,
    canManage: Boolean,
    enabled: Boolean,
    onMakeAdmin: () -> Unit,
    onRemove: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var menuOpen by remember { mutableStateOf(false) }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(name = name, imageFile = member.profilePic, size = 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (isMe) "$name (You)" else name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (member.username.isNotBlank()) {
                Text(
                    "@${member.username}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (member.isAdmin) {
            Surface(shape = CircleShape, color = cs.primaryContainer) {
                Text(
                    "Admin",
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onPrimaryContainer
                )
            }
        }
        if (canManage) {
            Box {
                IconButton(onClick = { menuOpen = true }, enabled = enabled) {
                    Icon(Icons.Default.MoreVert, "Manage $name")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (!member.isAdmin) {
                        DropdownMenuItem(
                            text = { Text("Make admin") },
                            onClick = { menuOpen = false; onMakeAdmin() }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Remove from group", color = cs.error) },
                        onClick = { menuOpen = false; onRemove() }
                    )
                }
            }
        }
    }
}
```

---

## 5. `ConversationScreen.kt` (edit: an "info" icon in group chats)
**Path:** `app/src/main/java/com/sifat/pingpong/ui/conversation/ConversationScreen.kt`

**5a. Import.** Add next to `import androidx.compose.material.icons.filled.PersonAdd`:
```kotlin
import androidx.compose.material.icons.filled.Info
```

**5b. Parameter.** In `fun ConversationScreen(`, right after `onAddMembers: () -> Unit = {},         // <-- ADD`:
```kotlin
    onGroupInfo: () -> Unit = {},          // <-- ADD
```

**5c. Top bar call.** Replace:
```kotlin
            isGroup = isGroup, onAddMembers = onAddMembers
        )
```
with:
```kotlin
            isGroup = isGroup, onAddMembers = onAddMembers, onGroupInfo = onGroupInfo
        )
```

**5d. Top bar signature.** In `private fun ConversationTopBar(`, replace the line:
```kotlin
    isGroup: Boolean, onAddMembers: () -> Unit,
```
with:
```kotlin
    isGroup: Boolean, onAddMembers: () -> Unit, onGroupInfo: () -> Unit,
```

**5e. Icons.** In the same function, replace:
```kotlin
            if (isGroup) {
                IconButton(onClick = onAddMembers) { Icon(Icons.Default.PersonAdd, "Add members") }
            } else {
```
with:
```kotlin
            if (isGroup) {
                IconButton(onClick = onAddMembers) { Icon(Icons.Default.PersonAdd, "Add members") }
                IconButton(onClick = onGroupInfo) { Icon(Icons.Default.Info, "Group info") }
            } else {
```

---

## 6. `MainActivity.kt` (edit: start listening to group events)
**Path:** `app/src/main/java/com/sifat/pingpong/MainActivity.kt`

**6a. Import.** Add next to `import com.sifat.pingpong.data.chat.ConversationSession`:
```kotlin
import com.sifat.pingpong.data.chat.GroupEvents
```

**6b.** In `onCreate`, replace:
```kotlin
        ConversationSession.start()   // must come BEFORE WebSocketManager.start()
        WebSocketManager.start()
```
with:
```kotlin
        ConversationSession.start()   // must come BEFORE WebSocketManager.start()
        GroupEvents.start()           // also BEFORE WebSocketManager.start()
        WebSocketManager.start()
```

---

## 7. `PingPongApp.kt` (edit: wiring)
**Path:** `app/src/main/java/com/sifat/pingpong/ui/PingPongApp.kt`

**7a. Imports.** Add:
```kotlin
import androidx.compose.runtime.LaunchedEffect
import com.sifat.pingpong.data.chat.GroupEvents
import com.sifat.pingpong.ui.group.GroupInfoScreen
```

**7b. State.** Right after `var showAddMembers by rememberSaveable { mutableStateOf(false) }`:
```kotlin
    var showGroupInfo by rememberSaveable { mutableStateOf(false) }
```

**7c. Close the screens when I lose the group.** Add this **after** the closing `}` of `fun openExistingChat(chat: Chat) { ... }` and **before** the `// ===== ADD UNTIL HERE =====` that follows it:
```kotlin
    // Kicked from the group / group deleted by an admin / left on another device:
    // close the screens of that group if it is the one on screen.
    LaunchedEffect(Unit) {
        GroupEvents.removed.collect { removal ->
            if (showRealChat && realChatId == removal.conversationId) {
                showAddMembers = false
                showGroupInfo = false
                showRealChat = false
                val text = when (removal.reason) {
                    "kicked" -> "You were removed from this group"
                    "deleted" -> "This group was deleted"
                    else -> null
                }
                if (text != null) Toast.makeText(context, text, Toast.LENGTH_LONG).show()
            }
        }
    }
```

**7d. Back button.** The order matters (the last handler wins, and the top-most screen must be last). Replace:
```kotlin
    BackHandler(enabled = showAddMembers) { showAddMembers = false }
```
with:
```kotlin
    BackHandler(enabled = showGroupInfo) { showGroupInfo = false }
    BackHandler(enabled = showAddMembers) { showAddMembers = false }
```

**7e. Conversation call and the group info screen.** Replace the `ConversationScreen(...)` call (the one with `isGroup = realChatIsGroup`) and add the new block directly after the `}` that closes its `AnimatedVisibility`. It must sit **before** the `// Add members to the group that is open` block, so Add members is drawn above Group info.
```kotlin
            ConversationScreen(
                chatId = realChatId,
                onBack = { closeRealChat() },
                peerName = realChatName,
                peerOnline = realChatOnline,
                peerPic = realChatPic,
                isGroup = realChatIsGroup,
                onAddMembers = { showAddMembers = true },
                onGroupInfo = { showGroupInfo = true }
            )
        }

        // Group info: members, make admin, remove, leave, delete (drawn above the conversation)
        AnimatedVisibility(
            visible = showGroupInfo,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            GroupInfoScreen(
                conversationId = realChatId,
                groupName = realChatName,
                onBack = { showGroupInfo = false },
                onAddMembers = { showAddMembers = true },
                onGroupGone = {
                    showGroupInfo = false
                    showAddMembers = false
                    showRealChat = false
                }
            )
        }
```
As before, the `}` after `ConversationScreen(...)` closes the existing `AnimatedVisibility`. The `AddMembersScreen` block from last time stays unchanged right after the new block.

---

## Things to know
- **Add members now also works from Group info**, via the "Add members" row. The member list refreshes by itself when you come back.
- **`group:addMembers` only reports success for people who were not already in the group.** Everyone else is skipped, so the toast count can be lower than what you picked.
- **Removing or leaving hides the chat but keeps the old messages** in the local database. If you are added again, the chat returns because `conversation:new` makes the app reload the group. A deleted group is erased locally, with its messages.
- **Direct-chat `conversation:new` events are still ignored.** Only group ones are handled. The other person's direct chat with you won't appear on their phone until you handle that event too, which I can add next.
- **Two server quirks:** an admin can remove another admin (the backend only checks that you are an admin), and there is no rename-group event in the backend, so the app has no rename either.