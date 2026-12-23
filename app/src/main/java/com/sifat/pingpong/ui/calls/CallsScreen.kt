package com.sifat.pingpong.ui.calls

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.call.CallHistoryItem
import com.sifat.pingpong.data.call.CallLogStore
import com.sifat.pingpong.ui.components.Avatar
import com.sifat.pingpong.ui.model.CallType

@Composable
fun CallsScreen(modifier: Modifier = Modifier) {
    var calls by remember { mutableStateOf<List<CallHistoryItem>?>(null) }
    val version by CallLogStore.changes.collectAsState()
    val startCall = rememberCallStarter()

    LaunchedEffect(version) { calls = CallLogStore.load() }

    Column(modifier.fillMaxSize()) {
        Text(
            "Calls",
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        val list = calls ?: return@Column
        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No calls yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        LazyColumn {
            items(list, key = { it.callId }) { call ->
                CallRow(call) { startCall(call.conversationId, call.name, call.pic, call.isVideo) }
            }
        }
    }
}

@Composable
private fun CallRow(call: CallHistoryItem, onCallBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val missed = call.type == CallType.MISSED
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onCallBack)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(name = call.name, imageFile = call.pic)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                call.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (missed) cs.error else cs.onSurface
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = when (call.type) {
                        CallType.INCOMING -> Icons.AutoMirrored.Filled.CallReceived
                        CallType.OUTGOING -> Icons.AutoMirrored.Filled.CallMade
                        CallType.MISSED -> Icons.AutoMirrored.Filled.CallMissed
                    },
                    contentDescription = call.type.name,
                    modifier = Modifier.size(16.dp),
                    tint = if (missed) cs.error else cs.primary
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    DateUtils.getRelativeTimeSpanString(call.startedAt).toString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant
                )
            }
        }
        IconButton(onClick = onCallBack) {
            Icon(
                imageVector = if (call.isVideo) Icons.Default.Videocam else Icons.Default.Call,
                contentDescription = "Call back",
                tint = cs.primary
            )
        }
    }
}
