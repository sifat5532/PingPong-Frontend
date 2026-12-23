package com.sifat.pingpong.ui

import android.widget.Toast                                            // <-- ADD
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember                               // <-- ADD
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext                       // <-- ADD
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.chat.ConversationRepository
import com.sifat.pingpong.data.chat.GroupEvents
import com.sifat.pingpong.data.chat.StartConversationResult            // <-- ADD
import com.sifat.pingpong.data.history.HistoryTransferManager
import com.sifat.pingpong.data.local.LocalMessageStore
import com.sifat.pingpong.data.profile.UserProfileRepository
import com.sifat.pingpong.notifications.MessageNotifications
import com.sifat.pingpong.ui.calls.CallScreen
import com.sifat.pingpong.ui.calls.CallsScreen
import com.sifat.pingpong.ui.chatlist.ChatListScreen
import com.sifat.pingpong.ui.conversation.ConversationScreen
import com.sifat.pingpong.ui.history.ConnectDeviceScreen
import com.sifat.pingpong.ui.history.DeviceConnectedDialog
import com.sifat.pingpong.ui.model.Chat                                // <-- ADD
import com.sifat.pingpong.ui.newchat.NewChatScreen
import com.sifat.pingpong.ui.group.AddMembersScreen
import com.sifat.pingpong.ui.group.GroupInfoScreen
import com.sifat.pingpong.ui.group.NewGroupScreen
import com.sifat.pingpong.ui.profile.EditProfileScreen
import com.sifat.pingpong.ui.profile.ProfileScreen
import com.sifat.pingpong.ui.profile.UserProfileScreen
import kotlinx.coroutines.launch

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

    var showEditProfile by rememberSaveable { mutableStateOf(false) }
    var showConnectDevice by rememberSaveable { mutableStateOf(false) }
    var viewedUserId by rememberSaveable { mutableIntStateOf(0) }
    val showDeviceConnectedModal by HistoryTransferManager.showSuccessModal.collectAsState()
    val session by AuthRepository.session.collectAsState()
    val myProfile by UserProfileRepository.me.collectAsState()
    val profileName = session?.name.orEmpty()
    val profileBio = myProfile?.takeIf { it.userId == session?.userId }?.bio.orEmpty()

    // refresh my profile each time the Profile tab is opened
    LaunchedEffect(session?.userId, selectedTab) {
        val id = session?.userId
        if (id != null && selectedTab == 2) UserProfileRepository.load(id)
    }

    // ===== ADD FROM HERE =====
    // New chat (search users) + a real conversation opened from it
    var showNewChat by rememberSaveable { mutableStateOf(false) }
    var showRealChat by rememberSaveable { mutableStateOf(false) }
    var realChatId by rememberSaveable { mutableIntStateOf(0) }
    var realChatName by rememberSaveable { mutableStateOf("") }
    var realChatOnline by rememberSaveable { mutableStateOf(false) }
    var realChatPic by rememberSaveable { mutableStateOf<String?>(null) }
    var realChatIsGroup by rememberSaveable { mutableStateOf(false) }
    var realChatLeft by rememberSaveable { mutableStateOf(false) } // true = open read-only (I'm not in this group)
    var showNewGroup by rememberSaveable { mutableStateOf(false) }
    var showAddMembers by rememberSaveable { mutableStateOf(false) }
    var showGroupInfo by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun closeRealChat() {
        val id = realChatId
        showRealChat = false
        scope.launch { ConversationRepository.exitConversation(id) } // conversation:openOrExit (exit)
    }

    // Tapping a chat in the chat list: open it on the server, then show the real conversation screen
    val context = LocalContext.current
    var openingChat by remember { mutableStateOf(false) }
    fun openExistingChat(chat: Chat) {
        if (openingChat || showRealChat) return
        // A group I left / was removed from: the server refuses "open" for non-members,
        // so show the saved chat read-only without asking the server.
        if (chat.hasLeft) {
            realChatId = chat.id
            realChatName = chat.name
            realChatOnline = false
            realChatPic = chat.profilePic
            realChatIsGroup = chat.isGroup
            realChatLeft = true
            showRealChat = true
            return
        }
        openingChat = true
        scope.launch {
            when (val result = ConversationRepository.openConversation(chat.id)) {
                is StartConversationResult.Success -> {
                    realChatId = chat.id
                    realChatName = chat.name
                    realChatOnline = result.peerOnline
                    realChatPic = chat.profilePic
                    realChatIsGroup = chat.isGroup
                    realChatLeft = false
                    showRealChat = true
                }
                is StartConversationResult.Failure ->
                    Toast.makeText(context, result.message, Toast.LENGTH_SHORT).show()
            }
            openingChat = false
        }
    }

    // Kicked from the group / group deleted by an admin / left on another device:
    // close the screens of that group if it is the one on screen.
    LaunchedEffect(Unit) {
        GroupEvents.removed.collect { removal ->
            if (showRealChat && realChatId == removal.conversationId) {
                showAddMembers = false
                showGroupInfo = false
                showRealChat = false
                val text = when (removal.reason) {
                    "kicked" -> "You were removed from this group"
                    "deleted" -> "This group was deleted"
                    else -> null
                }
                if (text != null) Toast.makeText(context, text, Toast.LENGTH_LONG).show()
            }
        }
    }

    // Tapping a message notification opens that conversation directly.
    LaunchedEffect(Unit) {
        MessageNotifications.openConversationRequests.collect { convId ->
            if (showRealChat && realChatId == convId) return@collect
            val meta = LocalMessageStore.conversationMeta(convId) ?: return@collect
            val prevId = realChatId
            if (showRealChat && prevId != convId) {
                ConversationRepository.exitConversation(prevId)
            }
            val chat = Chat(
                id = meta.conversationId,
                name = meta.title,
                lastMessage = "",
                time = "",
                profilePic = meta.pic,
                isGroup = meta.isGroup,
            )
            showNewChat = false
            showNewGroup = false
            showGroupInfo = false
            showAddMembers = false
            showRealChat = false
            openExistingChat(chat)
        }
    }
    // ===== ADD UNTIL HERE =====

    BackHandler(enabled = openChatId != null) { openChatId = null }
    BackHandler(enabled = showEditProfile) { showEditProfile = false }
    BackHandler(enabled = showConnectDevice) { showConnectDevice = false }
    // ===== ADD FROM HERE (must stay BELOW the two lines above: the last handler wins) =====
    BackHandler(enabled = showNewChat) { showNewChat = false }
    BackHandler(enabled = showRealChat) { closeRealChat() }
    BackHandler(enabled = showNewGroup) { showNewGroup = false }
    BackHandler(enabled = showGroupInfo) { showGroupInfo = false }
    BackHandler(enabled = showAddMembers) { showAddMembers = false }
    BackHandler(enabled = viewedUserId != 0) { viewedUserId = 0 }
    // ===== ADD UNTIL HERE =====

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
                    onChatClick = { chat -> openExistingChat(chat) },
                    darkTheme = darkTheme,
                    onDarkThemeChange = onDarkThemeChange,
                    profileName = profileName,
                    profileBio = profileBio,
                    onEditProfile = { showEditProfile = true },
                    onConnectDevice = { showConnectDevice = true },
                    onNewChat = { showNewChat = true }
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
                username = session?.username.orEmpty(),
                bio = profileBio,
                onBack = { showEditProfile = false },
                onSaved = { showEditProfile = false }
            )
        }

        // Connect device (generate transfer QR code) slides over the home screen
        AnimatedVisibility(
            visible = showConnectDevice,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            ConnectDeviceScreen(
                onBack = { showConnectDevice = false }
            )
        }

        // ===== ADD FROM HERE =====
        // New chat: search users by username, then start a direct conversation
        AnimatedVisibility(
            visible = showNewChat,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            NewChatScreen(
                onBack = { showNewChat = false },
                onNewGroup = { showNewGroup = true },
                onConversationOpened = { conversationId, peerName, peerOnline, peerPic ->
                    realChatId = conversationId
                    realChatName = peerName
                    realChatOnline = peerOnline
                    realChatPic = peerPic
                    realChatIsGroup = false
                    realChatLeft = false
                    showRealChat = true
                    showNewChat = false
                }
                )
        }

        // New group: pick members by username, name the group, create it
        AnimatedVisibility(
            visible = showNewGroup,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            NewGroupScreen(
                onBack = { showNewGroup = false },
                onGroupCreated = { conversationId, groupName ->
                    realChatId = conversationId
                    realChatName = groupName
                    realChatOnline = false
                    realChatPic = null
                    realChatIsGroup = true
                    realChatLeft = false
                    showRealChat = true
                    showNewGroup = false
                    showNewChat = false
                }
            )
        }

        // The conversation that was just created and opened on the server
        AnimatedVisibility(
            visible = showRealChat,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            ConversationScreen(
                chatId = realChatId,
                onBack = { closeRealChat() },
                peerName = realChatName,
                peerOnline = realChatOnline,
                peerPic = realChatPic,
                isGroup = realChatIsGroup,
                isLeft = realChatLeft,
                onAddMembers = { showAddMembers = true },
                onGroupInfo = { showGroupInfo = true },
                onViewProfile = { viewedUserId = it }
            )
        }

        // Group info: members, make admin, remove, leave, delete (drawn above the conversation)
        AnimatedVisibility(
            visible = showGroupInfo,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            GroupInfoScreen(
                conversationId = realChatId,
                groupName = realChatName,
                onBack = { showGroupInfo = false },
                onAddMembers = { showAddMembers = true },
                onViewProfile = { viewedUserId = it },
                onGroupGone = {
                    showGroupInfo = false
                    showAddMembers = false
                    showRealChat = false
                }
            )
        }

        // Add members to the group that is open (drawn above the conversation)
        AnimatedVisibility(
            visible = showAddMembers,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            AddMembersScreen(
                conversationId = realChatId,
                groupName = realChatName,
                onBack = { showAddMembers = false },
                onAdded = { count ->
                    showAddMembers = false
                    Toast.makeText(
                        context,
                        if (count > 0) "$count member(s) added" else "They are already in the group",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
        }

        // Another user's profile, drawn above everything else
        AnimatedVisibility(
            visible = viewedUserId != 0,
            enter = slideInHorizontally(tween(300)) { it } + fadeIn(tween(300)),
            exit = slideOutHorizontally(tween(300)) { it } + fadeOut(tween(300))
        ) {
            // remembered so the content doesn't change during the exit animation
            val shownId = remember { viewedUserId }
            UserProfileScreen(userId = shownId, onBack = { viewedUserId = 0 })
        }
        // ===== ADD UNTIL HERE =====

        // Device A confirmation modal when backend emits history:sendSuccessful
        if (showDeviceConnectedModal) {
            DeviceConnectedDialog(
                onOk = {
                    HistoryTransferManager.dismissSuccessModal()
                    showConnectDevice = false
                    showEditProfile = false
                    showNewChat = false
                    showNewGroup = false
                    showGroupInfo = false
                    showAddMembers = false
                    showRealChat = false
                    viewedUserId = 0
                    openChatId = null
                    selectedTab = 0
                }
            )
        }

        // the call screen (incoming / outgoing / running), above everything. Must stay LAST.
        CallScreen()
    }   // <- this closes the Box (already exists)
}

@Composable
private fun HomeScaffold(
    selectedTab: Int,
    onTabSelected: (Int) -> Unit,
    onChatClick: (Chat) -> Unit,
    darkTheme: Boolean,
    onDarkThemeChange: (Boolean) -> Unit,
    profileName: String,
    profileBio: String,
    onEditProfile: () -> Unit,
    onConnectDevice: () -> Unit,
    onNewChat: () -> Unit,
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
                    onClick = onNewChat,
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
                    onEditProfile = onEditProfile,
                    onConnectDevice = onConnectDevice
                )
            }
        }
    }
}