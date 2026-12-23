package com.sifat.pingpong.ui.auth

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.ui.theme.PingPongOrange

@Composable
fun WelcomeScreen(
    errorBanner: String?,
    onDismissError: () -> Unit,
    onLoginClick: () -> Unit,
    onRegisterClick: () -> Unit,
    onConnectDeviceConfirmed: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var showConnectModal by remember { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxSize()
            .background(cs.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 28.dp)
    ) {
        // Top center: app logo & name
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 56.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(cs.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(PingPongOrange)
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "PingPong",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                color = cs.primary
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Private, end-to-end encrypted messaging",
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }

        // Middle: Login, Register, Connect Device buttons
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (errorBanner != null) {
                MessageBanner(errorBanner, isError = true)
                TextButton(onClick = onDismissError) { Text("Dismiss") }
                Spacer(Modifier.height(4.dp))
            }

            Button(
                onClick = onLoginClick,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp)
            ) {
                Text("Login", fontWeight = FontWeight.SemiBold)
            }

            FilledTonalButton(
                onClick = onRegisterClick,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp)
            ) {
                Text("Register", fontWeight = FontWeight.SemiBold)
            }

            OutlinedButton(
                onClick = { showConnectModal = true },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                border = BorderStroke(1.dp, cs.outline)
            ) {
                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Connect Device", fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (showConnectModal) {
        AlertDialog(
            onDismissRequest = { showConnectModal = false },
            title = { Text("Connect to an existing device") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("• Open PingPong on your logged-in device.")
                    Text("• Go to Profile → Connect Device and generate a QR code.")
                    Text("• Keep that device open and connected to the internet.")
                    Text("• Tap OK to scan the QR code and securely transfer all your chats.")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConnectModal = false
                        onConnectDeviceConfirmed()
                    }
                ) {
                    Text("OK", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConnectModal = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
