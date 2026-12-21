package com.sifat.pingpong.ui.profile

import android.content.pm.ApplicationInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.firebase.FcmTokenHelper
import com.sifat.pingpong.ui.components.Avatar
import kotlinx.coroutines.launch

@Composable
fun ProfileScreen(
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    name: String,
    bio: String,
    onEditProfile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    val session by AuthRepository.session.collectAsState()
    var showLogoutConfirm by remember { mutableStateOf(false) }
    val isDebuggable = remember {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(24.dp))
        Avatar(name = name, imageFile = session?.profilePicture, size = 96.dp)
        Spacer(Modifier.height(12.dp))
        Text(name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text("@${session?.username.orEmpty()}", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        if (bio.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                bio,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(28.dp))

        SectionLabel("Account")
        SettingsCard {
            SettingsRow(
                icon = Icons.Default.Edit,
                title = "Edit profile",
                subtitle = "Name, bio and photo",
                onClick = onEditProfile,
                trailing = {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = cs.onSurfaceVariant
                    )
                }
            )
        }
        Spacer(Modifier.height(20.dp))

        SectionLabel("Appearance")
        SettingsCard {
            SettingsRow(
                icon = if (darkTheme) Icons.Default.DarkMode else Icons.Default.LightMode,
                title = "Dark mode",
                subtitle = if (darkTheme) "On" else "Off",
                onClick = { onDarkThemeChange(!darkTheme) },
                trailing = { Switch(checked = darkTheme, onCheckedChange = onDarkThemeChange) }
            )
        }

        Spacer(Modifier.height(20.dp))
        SectionLabel("Session")
        SettingsCard {
            SettingsRow(
                icon = Icons.AutoMirrored.Filled.Logout,
                title = "Log out",
                subtitle = "Sign out of this device",
                onClick = { showLogoutConfirm = true }
            )
        }

        // ===== ADD FROM HERE =====
        if (showLogoutConfirm) {
            AlertDialog(
                onDismissRequest = { showLogoutConfirm = false },
                title = { Text("Log out?") },
                text = { Text("You will be signed out of this device.") },
                confirmButton = {
                    TextButton(onClick = {
                        showLogoutConfirm = false
                        scope.launch { AuthRepository.logout() }
                    }) { Text("Log out", color = cs.error) }
                },
                dismissButton = {
                    TextButton(onClick = { showLogoutConfirm = false }) { Text("Cancel") }
                }
            )
        }
        // ===== ADD UNTIL HERE =====

        if (isDebuggable) {
            Spacer(Modifier.height(20.dp))
            SectionLabel("Developer")
            SettingsCard {
                SettingsRow(
                    icon = Icons.Default.ContentCopy,
                    title = "Copy FCM token",
                    subtitle = "Debug builds only",
                    onClick = { FcmTokenHelper.copyToClipboard(context) }
                )
            }
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold
    )
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(content = content)
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(cs.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = cs.onPrimaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
        trailing?.invoke()
    }
}