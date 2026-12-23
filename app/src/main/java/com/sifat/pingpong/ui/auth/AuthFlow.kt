package com.sifat.pingpong.ui.auth

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.history.HistoryReceiveResult
import com.sifat.pingpong.data.history.HistoryTransferManager
import com.sifat.pingpong.ui.history.QrScannerScreen
import kotlinx.coroutines.launch

private enum class AuthRoute { Welcome, Login, Register, ScanQr, Connecting }

/** What a logged-out user sees: welcome (Login / Register / Connect Device). */
@Composable
fun AuthFlow() {
    val scope = rememberCoroutineScope()
    var route by rememberSaveable { mutableStateOf(AuthRoute.Welcome) }
    var prefillIdentity by rememberSaveable { mutableStateOf("") }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }
    var transferError by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(enabled = route == AuthRoute.Login || route == AuthRoute.Register || route == AuthRoute.ScanQr) {
        route = AuthRoute.Welcome
    }

    // themed background behind the cross-fade (same trick as PingPongApp)
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        AnimatedContent(
            targetState = route,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
            label = "auth"
        ) { current ->
            when (current) {
                AuthRoute.Welcome -> WelcomeScreen(
                    errorBanner = transferError,
                    onDismissError = { transferError = null },
                    onLoginClick = {
                        transferError = null
                        route = AuthRoute.Login
                    },
                    onRegisterClick = {
                        transferError = null
                        notice = null
                        route = AuthRoute.Register
                    },
                    onConnectDeviceConfirmed = {
                        transferError = null
                        route = AuthRoute.ScanQr
                    }
                )
                AuthRoute.Login -> LoginScreen(
                    initialIdentity = prefillIdentity,
                    notice = notice,
                    onGoToRegister = {
                        notice = null
                        route = AuthRoute.Register
                    }
                )
                AuthRoute.Register -> RegisterScreen(
                    onBackToLogin = { route = AuthRoute.Login },
                    onRegistered = { username ->
                        prefillIdentity = username
                        notice = "Account created. Log in to continue."
                        route = AuthRoute.Login
                    }
                )
                AuthRoute.ScanQr -> QrScannerScreen(
                    onBack = { route = AuthRoute.Welcome },
                    onCodeScanned = { code ->
                        transferError = null
                        route = AuthRoute.Connecting
                        scope.launch {
                            when (val result = HistoryTransferManager.receiveAndConnect(code)) {
                                HistoryReceiveResult.Success -> Unit // session flips -> MainActivity switches to PingPongApp
                                is HistoryReceiveResult.Failure -> {
                                    transferError = result.message
                                    route = AuthRoute.Welcome
                                }
                            }
                        }
                    }
                )
                AuthRoute.Connecting -> ConnectingDeviceScreen()
            }
        }
    }
}

@Composable
private fun ConnectingDeviceScreen() {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .background(cs.background)
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator(modifier = Modifier.size(48.dp), strokeWidth = 4.dp)
        Spacer(Modifier.height(24.dp))
        Text(
            "Connecting device…",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Receiving and decrypting your chats. Please keep both devices open.",
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}
