package com.sifat.pingpong.ui.profile

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.profile.DpResult
import com.sifat.pingpong.data.profile.ProfileRepository
import com.sifat.pingpong.ui.auth.MessageBanner
import com.sifat.pingpong.ui.components.Avatar
import kotlinx.coroutines.launch

private const val MAX_NAME = 100 // same limits as the backend
private const val MAX_BIO = 250

@Composable
fun EditProfileScreen(
    name: String,
    username: String,
    bio: String,
    onBack: () -> Unit,
    onSave: (name: String, bio: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session by AuthRepository.session.collectAsState()

    var draftName by rememberSaveable { mutableStateOf(name) }
    var draftBio by rememberSaveable { mutableStateOf(bio) }
    val canSave = draftName.isNotBlank() &&
            (draftName.trim() != name || draftBio.trim() != bio)

    // The dp is saved on its own: picking a photo uploads it right away, "Save" is not involved.
    var uploadingDp by remember { mutableStateOf(false) }
    var dpError by remember { mutableStateOf<String?>(null) }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !uploadingDp) {
            dpError = null
            uploadingDp = true
            scope.launch {
                when (val result = ProfileRepository.uploadDp(context, uri)) {
                    is DpResult.Success ->
                        Toast.makeText(context, "Profile picture updated", Toast.LENGTH_SHORT).show()
                    is DpResult.Failure -> dpError = result.message
                }
                uploadingDp = false
            }
        }
    }

    Column(
        modifier
            .fillMaxSize()
            .background(cs.background) // opaque, so nothing shows through while sliding
            .imePadding()
    ) {
        Surface(color = cs.surface, shadowElevation = 3.dp) {
            Row(
                Modifier.statusBarsPadding().padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(
                    "Edit profile",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = { onSave(draftName.trim(), draftBio.trim()) },
                    enabled = canSave
                ) { Text("Save") }
            }
        }

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(24.dp))

            // Avatar with a camera badge: tap = pick a photo and upload it immediately
            Box(
                Modifier.clickable(enabled = !uploadingDp) {
                    pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            ) {
                Avatar(
                    name = draftName.ifBlank { "?" },
                    imageFile = session?.profilePicture,
                    size = 104.dp
                )
                if (uploadingDp) {
                    Box(
                        Modifier
                            .size(104.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(32.dp),
                            strokeWidth = 3.dp,
                            color = Color.White
                        )
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(cs.background)
                        .padding(3.dp)
                        .clip(CircleShape)
                        .background(cs.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.CameraAlt,
                        contentDescription = "Change photo",
                        tint = cs.onPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (uploadingDp) "Uploading…" else "Tap to change your photo. It is saved right away.",
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant
            )
            dpError?.let {
                Spacer(Modifier.height(12.dp))
                MessageBanner(it, isError = true)
            }

            Spacer(Modifier.height(24.dp))

            OutlinedTextField(
                value = draftName,
                onValueChange = { if (it.length <= MAX_NAME) draftName = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Name") },
                singleLine = true,
                isError = draftName.isBlank(),
                supportingText = { if (draftName.isBlank()) Text("Name can't be empty") }
            )
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = "@$username",
                onValueChange = {},
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Username") },
                singleLine = true,
                readOnly = true,
                enabled = false,
                supportingText = { Text("Username can't be changed here") }
            )
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = draftBio,
                onValueChange = { if (it.length <= MAX_BIO) draftBio = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Bio") },
                minLines = 3,
                maxLines = 5,
                supportingText = { Text("${draftBio.length}/$MAX_BIO") }
            )
            Spacer(Modifier.height(32.dp))
        }
    }
}
