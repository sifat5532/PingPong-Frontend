package com.sifat.pingpong.ui.history

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.sifat.pingpong.data.history.ConnectDeviceState
import com.sifat.pingpong.data.history.HistoryTransferManager
import com.sifat.pingpong.ui.auth.MessageBanner
import com.sifat.pingpong.ui.theme.OnlineGreen
import kotlinx.coroutines.delay

@Composable
fun ConnectDeviceScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val state by HistoryTransferManager.state.collectAsState()
    val lastGeneratedAt by HistoryTransferManager.lastCodeGeneratedAt.collectAsState()

    var showConfirmModal by remember { mutableStateOf(false) }
    var cooldownSeconds by remember { mutableIntStateOf(0) }

    // Update the 2-minute cooldown countdown every second while active.
    LaunchedEffect(lastGeneratedAt) {
        if (lastGeneratedAt <= 0L) {
            cooldownSeconds = 0
            return@LaunchedEffect
        }
        while (true) {
            val remainingMs = (lastGeneratedAt + HistoryTransferManager.CODE_COOLDOWN_MS) - System.currentTimeMillis()
            if (remainingMs <= 0L) {
                cooldownSeconds = 0
                break
            }
            cooldownSeconds = ((remainingMs + 999L) / 1000L).toInt()
            delay(500L)
        }
    }

    val qrBitmap = remember(state) {
        val code = (state as? ConnectDeviceState.CodeReady)?.transferCode
        if (code != null) QrCodeUtils.generateQrBitmap(code, sizePx = 800) else null
    }

    Column(
        modifier
            .fillMaxSize()
            .background(cs.background)
    ) {
        Surface(color = cs.surface, shadowElevation = 3.dp) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text(
                    "Connect Device",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (state is ConnectDeviceState.CodeReady && qrBitmap != null) {
                Text(
                    "Scan this QR code",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Open PingPong on your other device, tap Connect Device, and scan this code. Keep this app open until the transfer finishes.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(28.dp))

                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = Color.White,
                    shadowElevation = 4.dp,
                    modifier = Modifier.size(280.dp)
                ) {
                    Box(Modifier.fillMaxSize().padding(18.dp), contentAlignment = Alignment.Center) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Transfer QR code",
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                Spacer(Modifier.height(24.dp))
                Text(
                    "Waiting for the other device to scan…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.primary,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "This code expires in 30 minutes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant
                )
                Spacer(Modifier.height(28.dp))
            } else {
                Box(
                    Modifier
                        .size(88.dp)
                        .clip(CircleShape)
                        .background(cs.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Devices,
                        contentDescription = null,
                        tint = cs.onPrimaryContainer,
                        modifier = Modifier.size(44.dp)
                    )
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    "Link another device",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "Generate a one-time QR code to securely encrypt and transfer all your chats to a new device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(28.dp))
            }

            when (val current = state) {
                is ConnectDeviceState.GeneratingCode -> {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Generating QR code…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant
                    )
                }
                is ConnectDeviceState.Sending -> {
                    CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Encrypting and sending your chats…",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.primary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Please keep this app open until the transfer completes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
                is ConnectDeviceState.Error -> {
                    MessageBanner(current.message, isError = true)
                    Spacer(Modifier.height(20.dp))
                }
                else -> Unit
            }

            val showButton = state !is ConnectDeviceState.GeneratingCode && state !is ConnectDeviceState.Sending
            if (showButton) {
                val canGenerate = cooldownSeconds == 0
                val buttonLabel = if (state is ConnectDeviceState.CodeReady) {
                    if (canGenerate) "Generate new QR Code" else "New code in ${formatCooldown(cooldownSeconds)}"
                } else {
                    if (canGenerate) "Generate QR Code" else "Wait ${formatCooldown(cooldownSeconds)}"
                }
                Button(
                    onClick = { showConfirmModal = true },
                    enabled = canGenerate,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(26.dp)
                ) {
                    Icon(Icons.Default.QrCode2, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(buttonLabel, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    if (showConfirmModal) {
        AlertDialog(
            onDismissRequest = { showConfirmModal = false },
            title = { Text("Before you continue") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("• Keep PingPong open on this device until the transfer finishes.")
                    Text("• Open PingPong on the new device, tap Connect Device, and scan the QR code.")
                    Text("• Your chats will be encrypted on this device before transfer.")
                    Text("• You won't be able to generate a new QR code for the next 2 minutes.")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmModal = false
                        HistoryTransferManager.requestTransferCode()
                    }
                ) {
                    Text("Confirm", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmModal = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Modal shown on Device A when the backend confirms `history:sendSuccessful`.
 */
@Composable
fun DeviceConnectedDialog(
    onOk: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scale = remember { Animatable(0.4f) }
    LaunchedEffect(Unit) {
        scale.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        )
    }

    Dialog(
        onDismissRequest = { },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = cs.surfaceContainerHigh,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    Modifier
                        .size(76.dp)
                        .scale(scale.value)
                        .clip(CircleShape)
                        .background(OnlineGreen.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(OnlineGreen),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = "Success",
                            tint = Color.White,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    "Device successfully connected",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "All chats have been transferred.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(24.dp))
                Button(
                    onClick = onOk,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Text("OK", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private fun formatCooldown(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return if (m > 0) "%d:%02d".format(m, s) else "${s}s"
}
