package com.sifat.pingpong.ui.group

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.chat.AddMembersResult
import com.sifat.pingpong.data.chat.GroupRepository
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.user.UserSummary
import com.sifat.pingpong.ui.auth.MessageBanner
import kotlinx.coroutines.launch

@Composable
fun AddMembersScreen(
    conversationId: Int,
    groupName: String,
    onBack: () -> Unit,
    onAdded: (addedCount: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()

    var selected by remember { mutableStateOf<List<UserSummary>>(emptyList()) }
    var adding by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    // people who are already in the group (and me) can't be picked again
    var excluded by remember { mutableStateOf<Set<Int>>(emptySet()) }
    LaunchedEffect(conversationId) {
        val me = AuthRepository.session.value?.userId
        excluded = LocalChatStore.activeMemberIds(conversationId) + listOfNotNull(me)
    }

    fun add() {
        if (adding || selected.isEmpty()) return
        error = null
        adding = true
        scope.launch {
            when (val result = GroupRepository.addMembers(conversationId, selected)) {
                is AddMembersResult.Success -> onAdded(result.addedCount)
                is AddMembersResult.Failure -> error = result.message
            }
            adding = false
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .background(cs.background)
            .imePadding()
    ) {
        Surface(color = cs.surface, shadowElevation = 3.dp) {
            Row(
                Modifier.statusBarsPadding().padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text(
                        "Add members",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        groupName,
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        MemberPicker(
            selected = selected,
            excludedIds = excluded,
            maxSelected = GroupRepository.MAX_MEMBERS_PER_ADD,
            onToggle = { user ->
                selected = if (selected.any { it.userId == user.userId }) {
                    selected.filterNot { it.userId == user.userId }
                } else {
                    selected + user
                }
                error = null
            },
            modifier = Modifier.weight(1f)
        )

        Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
            error?.let {
                MessageBanner(it, isError = true)
                Spacer(Modifier.height(8.dp))
            }
            Button(
                onClick = { add() },
                enabled = selected.isNotEmpty() && !adding,
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                if (adding) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = cs.onPrimary
                    )
                } else {
                    Text(
                        if (selected.isEmpty()) "Add members" else "Add (${selected.size})",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
