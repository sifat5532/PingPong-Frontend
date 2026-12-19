package com.sifat.pingpong.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.sifat.pingpong.ui.calls.CallsScreen
import com.sifat.pingpong.ui.chatlist.ChatListScreen
import com.sifat.pingpong.ui.conversation.ConversationScreen
import com.sifat.pingpong.ui.profile.EditProfileScreen
import com.sifat.pingpong.ui.profile.ProfileScreen

private enum class Tab(val label: String, val icon: ImageVector) {
    Chats("Chats", Icons.AutoMirrored.Filled.Chat),
    Calls("Calls", Icons.Default.Call),
    Profile("Profile", Icons.Default.Person),
}

@Composable
fun PingPongApp(
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
) {
    var openChatId by rememberSaveable { mutableStateOf<Int?>(null) }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    // Edit profile (temporary in-memory values; TODO(backend): load/save from the server)
    var showEditProfile by rememberSaveable { mutableStateOf(false) }
    var profileName by rememberSaveable { mutableStateOf("Your Name") }
    var profileBio by rememberSaveable { mutableStateOf("") }

    BackHandler(enabled = openChatId != null) { openChatId = null }
    BackHandler(enabled = showEditProfile) { showEditProfile = false }

    // FIX: this themed background sits behind the slide/fade transitions.
    // Before, the window's (light) background showed through in dark mode.
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        AnimatedContent(
            targetState = openChatId,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (targetState != null) {
                    // opening a conversation: new screen slides in from the right
                    (slideInHorizontally(tween(320)) { it } + fadeIn(tween(320))) togetherWith
                            (slideOutHorizontally(tween(320)) { -it / 4 } + fadeOut(tween(320)))
                } else {
                    // going back: conversation slides out to the right
                    (slideInHorizontally(tween(320)) { -it / 4 } + fadeIn(tween(320))) togetherWith
                            (slideOutHorizontally(tween(320)) { it } + fadeOut(tween(320)))
                }
            },
            label = "root"
        ) { chatId ->
            if (chatId == null) {
                HomeScaffold(
                    selectedTab = selectedTab,
                    onTabSelected = { selectedTab = it },
                    onChatClick = { openChatId = it },
                    darkTheme = darkTheme,
                    onDarkThemeChange = onDarkThemeChange,
                    profileName = profileName,
                    profileBio = profileBio,
                    onEditProfile = { showEditProfile = true }
                )
            } else {
                ConversationScreen(chatId = chatId, onBack = { openChatId = null })
            }
        }

        // Edit profile slides over the home screen
        AnimatedVisibility(
            visible = showEditProfile,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            EditProfileScreen(
                name = profileName,
                username = "username",
                bio = profileBio,
                onBack = { showEditProfile = false },
                onSave = { newName, newBio ->
                    profileName = newName
                    profileBio = newBio
                    showEditProfile = false
                }
            )
        }
    }
}

@Composable
private fun HomeScaffold(
    selectedTab: Int,
    onTabSelected: (Int) -> Unit,
    onChatClick: (Int) -> Unit,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    profileName: String,
    profileBio: String,
    onEditProfile: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { onTabSelected(index) },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = selectedTab == 0,
                enter = scaleIn() + fadeIn(),
                exit = scaleOut() + fadeOut()
            ) {
                FloatingActionButton(
                    onClick = { /* TODO: search username & start a new chat */ },
                    containerColor = cs.primary,
                    contentColor = cs.onPrimary
                ) {
                    Icon(Icons.Default.Edit, contentDescription = "New chat")
                }
            }
        }
    ) { innerPadding ->
        AnimatedContent(
            targetState = selectedTab,
            modifier = Modifier.padding(innerPadding),
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
            label = "tabs"
        ) { tab ->
            when (tab) {
                0 -> ChatListScreen(onChatClick = onChatClick)
                1 -> CallsScreen()
                else -> ProfileScreen(
                    darkTheme = darkTheme,
                    onDarkThemeChange = onDarkThemeChange,
                    name = profileName,
                    bio = profileBio,
                    onEditProfile = onEditProfile
                )
            }
        }
    }
}