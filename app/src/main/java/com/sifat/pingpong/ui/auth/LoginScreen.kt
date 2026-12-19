package com.sifat.pingpong.ui.auth

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.auth.AuthResult
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(
    initialIdentity: String,
    notice: String?,
    onGoToRegister: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var identity by rememberSaveable(initialIdentity) { mutableStateOf(initialIdentity) }
    var password by remember { mutableStateOf("") } // deliberately not saved across rotation
    var loading by remember { mutableStateOf(false) }
    var identityError by remember { mutableStateOf<String?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var banner by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (loading) return
        // usernames and emails are stored lowercase on the backend
        val id = identity.trim().removePrefix("@").lowercase()
        identityError = when {
            id.isEmpty() -> "Enter your email or username"
            id.length > 254 -> "That's too long"
            else -> null
        }
        passwordError = when {
            password.isEmpty() -> "Enter your password"
            password.length > 50 -> "Password is too long"
            else -> null
        }
        banner = null
        if (identityError != null || passwordError != null) return

        focus.clearFocus()
        loading = true
        scope.launch {
            when (val result = AuthRepository.login(id, password)) {
                AuthResult.Success -> Unit // session flips -> MainActivity switches to the main app
                is AuthResult.Failure -> {
                    identityError = result.fieldErrors["identity"]
                    passwordError = result.fieldErrors["password"]
                    banner = result.bannerFor(setOf("identity", "password"))
                }
            }
            loading = false
        }
    }

    AuthScaffold(title = "Welcome back", subtitle = "Log in to continue chatting.") {
        if (notice != null && banner == null) {
            MessageBanner(notice, isError = false)
            Spacer(Modifier.height(16.dp))
        }
        banner?.let {
            MessageBanner(it, isError = true)
            Spacer(Modifier.height(16.dp))
        }

        AuthTextField(
            value = identity,
            onValueChange = { identity = it; identityError = null },
            label = "Email or username",
            error = identityError,
            enabled = !loading,
            keyboardType = KeyboardType.Email,
        )
        Spacer(Modifier.height(12.dp))
        AuthTextField(
            value = password,
            onValueChange = { password = it; passwordError = null },
            label = "Password",
            error = passwordError,
            enabled = !loading,
            isPassword = true,
            imeAction = ImeAction.Done,
            onDone = { submit() },
        )
        Spacer(Modifier.height(24.dp))
        SubmitButton(text = "Log in", loading = loading, onClick = { submit() })

        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("New here?", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onGoToRegister, enabled = !loading) { Text("Create an account") }
        }
    }
}
