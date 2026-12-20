package com.sifat.pingpong.ui.group

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.chat.GroupRepository
import com.sifat.pingpong.data.chat.StartConversationResult
import com.sifat.pingpong.data.user.UserSummary
import com.sifat.pingpong.ui.auth.MessageBanner
import kotlinx.coroutines.launch

@Composable
fun NewGroupScreen(
    onBack: () -> Unit,
    onGroupCreated: (conversationId: Int, groupName: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()

    var groupName by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf<List<UserSummary>>(emptyList()) }
    var creating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val canCreate = groupName.isNotBlank() && selected.isNotEmpty() && !creating

    fun create() {
        if (!canCreate) return
        error = null
        creating = true
        val name = groupName.trim()
        scope.launch {
            when (val result = GroupRepository.createGroup(name, selected)) {
                is StartConversationResult.Success -> onGroupCreated(result.conversationId, name)
                is StartConversationResult.Failure -> error = result.message
            }
            creating = false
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
                    "New group",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        OutlinedTextField(
            value = groupName,
            onValueChange = { if (it.length <= GroupRepository.MAX_NAME) groupName = it; error = null },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            label = { Text("Group name") },
            singleLine = true,
            enabled = !creating,
            supportingText = { Text("${groupName.length}/${GroupRepository.MAX_NAME}") }
        )

        MemberPicker(
            selected = selected,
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
                onClick = { create() },
                enabled = canCreate,
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                if (creating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = cs.onPrimary
                    )
                } else {
                    Text(
                        if (selected.isEmpty()) "Create group" else "Create group (${selected.size})",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
