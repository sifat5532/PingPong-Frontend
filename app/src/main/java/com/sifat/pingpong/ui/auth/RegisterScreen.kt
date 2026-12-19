package com.sifat.pingpong.ui.auth

import android.util.Patterns
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.auth.AuthResult
import kotlinx.coroutines.launch

// Same rules as the backend (auth.schema.js)
private val USERNAME_REGEX = Regex("^[a-z][a-z0-9_]{0,49}$")

@Composable
fun RegisterScreen(
    onBackToLogin: () -> Unit,
    onRegistered: (username: String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var name by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }

    var nameError by remember { mutableStateOf<String?>(null) }
    var usernameError by remember { mutableStateOf<String?>(null) }
    var emailError by remember { mutableStateOf<String?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var confirmError by remember { mutableStateOf<String?>(null) }
    var banner by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (loading) return
        val n = name.trim()
        val u = username.trim()
        val e = email.trim().lowercase()

        nameError = when {
            n.isEmpty() -> "Name is required"
            n.length > 100 -> "Name must be at most 100 characters"
            else -> null
        }
        usernameError = when {
            u.isEmpty() -> "Username is required"
            !USERNAME_REGEX.matches(u) ->
                "Start with a letter. Only lowercase letters, digits and underscores (max 50)."
            else -> null
        }
        emailError = when {
            e.isEmpty() -> "Email is required"
            e.length > 254 || !Patterns.EMAIL_ADDRESS.matcher(e).matches() -> "Enter a valid email address"
            else -> null
        }
        passwordError = when {
            password.length < 6 -> "Your password must contain at least 6 characters"
            password.length > 50 -> "Your password must be within 50 characters"
            else -> null
        }
        confirmError = if (confirm != password) "Passwords don't match" else null
        banner = null

        if (listOf(nameError, usernameError, emailError, passwordError, confirmError).any { it != null }) return

        focus.clearFocus()
        loading = true
        scope.launch {
            when (val result = AuthRepository.register(u, n, e, password)) {
                AuthResult.Success -> {
                    loading = false
                    onRegistered(u)
                }
                is AuthResult.Failure -> {
                    loading = false
                    nameError = result.fieldErrors["name"]
                    usernameError = result.fieldErrors["username"]
                    emailError = result.fieldErrors["email"]
                    passwordError = result.fieldErrors["password"]
                    banner = result.bannerFor(setOf("name", "username", "email", "password"))
                }
            }
        }
    }

    AuthScaffold(title = "Create your account", subtitle = "It only takes a minute.") {
        banner?.let {
            MessageBanner(it, isError = true)
            Spacer(Modifier.height(16.dp))
        }

        AuthTextField(
            value = name,
            onValueChange = { if (it.length <= 100) name = it; nameError = null },
            label = "Name",
            error = nameError,
            enabled = !loading,
            capitalization = KeyboardCapitalization.Words,
        )
        Spacer(Modifier.height(12.dp))
        AuthTextField(
            value = username,
            onValueChange = { if (it.length <= 50) username = it.lowercase().replace(" ", ""); usernameError = null },
            label = "Username",
            helper = "Lowercase letters, digits and underscores",
            error = usernameError,
            enabled = !loading,
            keyboardType = KeyboardType.Ascii,
        )
        Spacer(Modifier.height(12.dp))
        AuthTextField(
            value = email,
            onValueChange = { if (it.length <= 254) email = it.replace(" ", ""); emailError = null },
            label = "Email",
            error = emailError,
            enabled = !loading,
            keyboardType = KeyboardType.Email,
        )
        Spacer(Modifier.height(12.dp))
        AuthTextField(
            value = password,
            onValueChange = { password = it; passwordError = null },
            label = "Password",
            helper = "6 to 50 characters",
            error = passwordError,
            enabled = !loading,
            isPassword = true,
        )
        Spacer(Modifier.height(12.dp))
        AuthTextField(
            value = confirm,
            onValueChange = { confirm = it; confirmError = null },
            label = "Confirm password",
            error = confirmError,
            enabled = !loading,
            isPassword = true,
            imeAction = ImeAction.Done,
            onDone = { submit() },
        )
        Spacer(Modifier.height(24.dp))
        SubmitButton(text = "Create account", loading = loading, onClick = { submit() })

        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Already have an account?", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onBackToLogin, enabled = !loading) { Text("Log in") }
        }
    }
}
