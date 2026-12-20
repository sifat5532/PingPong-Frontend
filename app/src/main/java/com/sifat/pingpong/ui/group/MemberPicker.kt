package com.sifat.pingpong.ui.group

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.user.SearchResult
import com.sifat.pingpong.data.user.UserRepository
import com.sifat.pingpong.data.user.UserSummary
import com.sifat.pingpong.ui.components.Avatar
import kotlinx.coroutines.delay

/**
 * Search users by username (backend 'user:search') and pick several of them.
 * The parent owns [selected]; this only reports taps through [onToggle].
 * Users in [excludedIds] are shown greyed out as "Already in the group".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemberPicker(
    selected: List<UserSummary>,
    onToggle: (UserSummary) -> Unit,
    modifier: Modifier = Modifier,
    excludedIds: Set<Int> = emptySet(),
    maxSelected: Int = 50,
) {
    val cs = MaterialTheme.colorScheme

    var query by rememberSaveable { mutableStateOf("") }
    var users by remember { mutableStateOf<List<UserSummary>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }

    // usernames are lowercase on the backend; "@name" works too
    val cleanQuery = query.trim().removePrefix("@").lowercase()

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

    Column(modifier) {
        // the people picked so far (tap a chip to remove)
        if (selected.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(selected, key = { it.userId }) { user ->
                    InputChip(
                        selected = true,
                        onClick = { onToggle(user) },
                        label = { Text(user.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = {
                            Icon(Icons.Default.Close, "Remove ${user.name}", Modifier.size(16.dp))
                        }
                    )
                }
            }
        }

        TextField(
            value = query,
            onValueChange = { if (it.length <= 51) query = it },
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
        )

        val error = searchError
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                cleanQuery.length < 2 -> Hint("Type at least 2 characters to search by username.")
                error != null -> Hint(error, isError = true)
                searching && users.isEmpty() -> CircularProgressIndicator(
                    Modifier.align(Alignment.TopCenter).padding(top = 32.dp)
                )
                users.isEmpty() -> Hint("No users found.")
                else -> LazyColumn {
                    items(users, key = { it.userId }) { user ->
                        val alreadyIn = user.userId in excludedIds
                        val isSelected = selected.any { it.userId == user.userId }
                        PickerRow(
                            user = user,
                            checked = isSelected,
                            enabled = !alreadyIn && (isSelected || selected.size < maxSelected),
                            note = if (alreadyIn) "Already in the group" else null,
                            onClick = { onToggle(user) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerRow(
    user: UserSummary,
    checked: Boolean,
    enabled: Boolean,
    note: String?,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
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
                overflow = TextOverflow.Ellipsis,
                color = if (enabled || checked) cs.onSurface else cs.onSurfaceVariant
            )
            Text(
                note ?: "@${user.username}",
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Checkbox(checked = checked || note != null, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun Hint(text: String, isError: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    Text(
        text,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) cs.error else cs.onSurfaceVariant
    )
}
