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
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.ui.platform.LocalContext
import com.sifat.pingpong.data.image.AvatarKind
import com.sifat.pingpong.data.profile.DpResult
import com.sifat.pingpong.data.profile.ProfileRepository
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
    onViewProfile: (Int) -> Unit,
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

    val context = LocalContext.current
    var groupPic by remember { mutableStateOf<String?>(null) }
    var uploadingPic by remember { mutableStateOf(false) }

    // Any member can change the photo. Picking one uploads it right away.
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !uploadingPic) {
            error = null
            uploadingPic = true
            scope.launch {
                when (val result = ProfileRepository.uploadGroupPicture(context, conversationId, uri)) {
                    is DpResult.Success ->
                        Toast.makeText(context, "Group photo updated", Toast.LENGTH_SHORT).show()
                    is DpResult.Failure -> error = result.message
                }
                uploadingPic = false
            }
        }
    }

    // local database -> screen (reloads on every change)
    LaunchedEffect(conversationId) {
        members = LocalChatStore.loadGroupMembers(conversationId)
        groupPic = LocalChatStore.loadGroupPicture(conversationId)
        LocalChatStore.changes.collect {
            members = LocalChatStore.loadGroupMembers(conversationId)
            groupPic = LocalChatStore.loadGroupPicture(conversationId)
        }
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
                    Box(
                        Modifier.clickable(enabled = !uploadingPic && !busy) {
                            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    ) {
                        Avatar(name = groupName, imageFile = groupPic, kind = AvatarKind.GROUP, size = 96.dp)
                        if (uploadingPic) {
                            Box(
                                Modifier
                                    .size(96.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.45f)),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(30.dp),
                                    strokeWidth = 3.dp,
                                    color = Color.White
                                )
                            }
                        }
                        Box(
                            Modifier
                                .align(Alignment.BottomEnd)
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(cs.background)
                                .padding(3.dp)
                                .clip(CircleShape)
                                .background(cs.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.CameraAlt,
                                contentDescription = "Change group photo",
                                tint = cs.onPrimary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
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
                    onClick = { onViewProfile(member.userId) },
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
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var menuOpen by remember { mutableStateOf(false) }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(name = name, imageFile = member.profilePic, size = 44.dp, modifier = Modifier.clickable(onClick = onClick))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).clickable(onClick = onClick)) {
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
