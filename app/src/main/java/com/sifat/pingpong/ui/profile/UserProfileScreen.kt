package com.sifat.pingpong.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.profile.ProfileResult
import com.sifat.pingpong.data.profile.UserProfileRepository
import com.sifat.pingpong.ui.components.Avatar

/** Read-only profile of any user. */
@Composable
fun UserProfileScreen(userId: Int, onBack: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember(userId, attempt) { mutableStateOf<ProfileResult?>(null) }
    LaunchedEffect(userId, attempt) { result = UserProfileRepository.load(userId) }

    Column(
        Modifier.fillMaxSize().background(cs.background).statusBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        IconButton(onClick = onBack, modifier = Modifier.align(Alignment.Start)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
        }
        when (val r = result) {
            null -> CircularProgressIndicator()
            is ProfileResult.Failure -> {
                Text(r.message, Modifier.padding(24.dp), color = cs.error, textAlign = TextAlign.Center)
                TextButton(onClick = { attempt++ }) { Text("Try again") }
            }
            is ProfileResult.Success -> {
                val user = r.profile
                Avatar(name = user.name, imageFile = user.picture, size = 128.dp)
                Spacer(Modifier.height(16.dp))
                Text(user.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text("@${user.username}", color = cs.onSurfaceVariant)
                if (user.bio.isNotBlank()) {
                    Spacer(Modifier.height(16.dp))
                    Text(user.bio, Modifier.padding(horizontal = 32.dp), textAlign = TextAlign.Center)
                }
            }
        }
    }
}
