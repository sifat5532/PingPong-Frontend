package com.sifat.pingpong.ui.auth

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/** What a logged-out user sees: login <-> register. */
@Composable
fun AuthFlow() {
    var showRegister by rememberSaveable { mutableStateOf(false) }
    var prefillIdentity by rememberSaveable { mutableStateOf("") }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(enabled = showRegister) { showRegister = false }

    // themed background behind the cross-fade (same trick as PingPongApp)
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        AnimatedContent(
            targetState = showRegister,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
            label = "auth"
        ) { registering ->
            if (registering) {
                RegisterScreen(
                    onBackToLogin = { showRegister = false },
                    onRegistered = { username ->
                        prefillIdentity = username
                        notice = "Account created. Log in to continue."
                        showRegister = false
                    }
                )
            } else {
                LoginScreen(
                    initialIdentity = prefillIdentity,
                    notice = notice,
                    onGoToRegister = {
                        notice = null
                        showRegister = true
                    }
                )
            }
        }
    }
}
