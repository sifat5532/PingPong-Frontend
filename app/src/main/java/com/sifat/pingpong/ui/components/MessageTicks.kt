package com.sifat.pingpong.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.ui.model.MessageStatus

/** One tick = sent, two ticks = delivered, two colored ticks = seen. */
@Composable
fun MessageTicks(
    status: MessageStatus,
    modifier: Modifier = Modifier,
    defaultTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    seenTint: Color = MaterialTheme.colorScheme.primary,
) {
    val tint by animateColorAsState(
        if (status == MessageStatus.SEEN) seenTint else defaultTint,
        label = "tickTint"
    )
    Icon(
        imageVector = if (status == MessageStatus.SENT) Icons.Default.Done
        else Icons.Default.DoneAll,
        contentDescription = status.name,
        tint = tint,
        modifier = modifier.size(16.dp)
    )
}