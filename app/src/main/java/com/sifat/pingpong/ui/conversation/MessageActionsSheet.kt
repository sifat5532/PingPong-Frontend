package com.sifat.pingpong.ui.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sifat.pingpong.data.chat.ChatMessage
import com.sifat.pingpong.data.chat.MessageEventType

private val EXTRA_EMOJIS = listOf(
    "😀", "😃", "😄", "😁", "😆", "😅", "🤣", "😊",
    "😇", "🙂", "😉", "😍", "🥰", "😘", "😎", "🤩",
    "🥳", "😏", "😒", "😞", "😔", "😟", "😕", "🙁",
    "😭", "😤", "😠", "😡", "🤬", "🤯", "😳", "🥵",
    "🥶", "😱", "😨", "🤔", "🤗", "🤭", "🤫", "🤐",
    "👏", "🙏", "🤝", "✌️", "🤞", "👌", "👎", "💪",
    "🔥", "💯", "✨", "🎉", "🎊", "💔", "❤️‍🔥", "👀",
)

/**
 * Long-press menu for a message:
 *  - Quick bar with 5 common reactions + "+" button to pick/enter any custom emoji
 *  - Contextual actions: Reply, Forward, Edit (within 10 min), Copy, Delete for me, Delete for everyone
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageActionsSheet(
    message: ChatMessage,
    onDismiss: () -> Unit,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onForward: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showCustomEmojiDialog by remember { mutableStateOf(false) }

    val myCurrentEmoji = message.reactions.firstOrNull { it.isMine }?.emoji
    val canEdit = message.canEdit()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 20.dp)
        ) {
            if (!message.isDeleted) {
                // Quick reaction bar: 5 common reactions + "+" custom picker
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MessageEventType.QUICK_REACTIONS.forEach { emoji ->
                        val selected = emoji == myCurrentEmoji
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(
                                    if (selected) cs.primaryContainer else cs.surfaceContainerHigh
                                )
                                .clickable { onReact(emoji) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(emoji, fontSize = 22.sp)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(cs.surfaceContainerHigh)
                            .clickable { showCustomEmojiDialog = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "More reactions",
                            tint = cs.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(4.dp))
            }

            if (!message.isDeleted) {
                ActionRow(Icons.AutoMirrored.Filled.Reply, "Reply", onClick = onReply)
                ActionRow(Icons.AutoMirrored.Filled.Forward, "Forward", onClick = onForward)
                if (canEdit) {
                    ActionRow(Icons.Default.Edit, "Edit", onClick = onEdit)
                }
                ActionRow(Icons.Default.ContentCopy, "Copy", onClick = onCopy)
            }
            ActionRow(Icons.Default.Delete, "Delete", tint = cs.error, onClick = onDelete)
        }
    }

    if (showCustomEmojiDialog) {
        CustomEmojiDialog(
            onDismiss = { showCustomEmojiDialog = false },
            onPick = { emoji ->
                showCustomEmojiDialog = false
                onReact(emoji)
            }
        )
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = tint)
    }
}

@Composable
private fun CustomEmojiDialog(
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
) {
    var customInput by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose reaction", fontWeight = FontWeight.SemiBold) },
        text = {
            Column {
                OutlinedTextField(
                    value = customInput,
                    onValueChange = { if (it.length <= 8) customInput = it },
                    placeholder = { Text("Type any emoji") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(8),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(EXTRA_EMOJIS) { emoji ->
                        Surface(
                            shape = CircleShape,
                            color = Color.Transparent,
                            modifier = Modifier
                                .size(34.dp)
                                .clickable { onPick(emoji) }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(emoji, fontSize = 20.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = customInput.isNotBlank(),
                onClick = { onPick(customInput.trim()) }
            ) {
                Text("React")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** WhatsApp-style delete dialog. */
@Composable
fun DeleteMessageDialog(
    canDeleteForEveryone: Boolean,
    onDismiss: () -> Unit,
    onDeleteForMe: () -> Unit,
    onDeleteForEveryone: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete message?") },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                if (canDeleteForEveryone) {
                    TextButton(onClick = onDeleteForEveryone) { Text("Delete for everyone") }
                }
                TextButton(onClick = onDeleteForMe) { Text("Delete for me") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
