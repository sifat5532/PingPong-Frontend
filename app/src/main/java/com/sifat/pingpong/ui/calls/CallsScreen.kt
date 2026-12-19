package com.sifat.pingpong.ui.calls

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.ui.components.Avatar
import com.sifat.pingpong.ui.model.CallLog
import com.sifat.pingpong.ui.model.CallType
import com.sifat.pingpong.ui.model.DummyData

@Composable
fun CallsScreen(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize()) {
        Text(
            "Calls",
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        LazyColumn {
            items(DummyData.calls, key = { it.id }) { call -> CallRow(call) }
        }
    }
}

@Composable
private fun CallRow(call: CallLog) {
    val cs = MaterialTheme.colorScheme
    val missed = call.type == CallType.MISSED
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { /* TODO start call */ }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(name = call.name)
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
                Text(call.time, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            }
        }
        Icon(
            imageVector = if (call.isVideo) Icons.Default.Videocam else Icons.Default.Call,
            contentDescription = "Call back",
            tint = cs.primary
        )
    }
}