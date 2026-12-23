package com.sifat.pingpong.ui.conversation

import android.text.format.DateUtils
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sifat.pingpong.ui.calls.rememberCallStarter
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.chat.ChatMessage
import com.sifat.pingpong.data.chat.ConversationSession
import com.sifat.pingpong.data.chat.MessageRepository
import com.sifat.pingpong.data.chat.SendMessageResult
import com.sifat.pingpong.data.image.AvatarKind
import com.sifat.pingpong.data.local.AvatarInfo
import com.sifat.pingpong.data.local.LocalChatStore
import com.sifat.pingpong.data.local.LocalMessageStore
import com.sifat.pingpong.data.media.MediaRepository
import com.sifat.pingpong.data.profile.UserProfileRepository
import com.sifat.pingpong.ui.components.Avatar
import com.sifat.pingpong.ui.components.MessageTicks
import com.sifat.pingpong.ui.model.Chat
import com.sifat.pingpong.ui.model.DummyData
import com.sifat.pingpong.ui.model.Message
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.exp
import kotlin.math.roundToInt

@Composable
fun ConversationScreen(
    chatId: Int,
    onBack: () -> Unit,
    peerName: String? = null,
    peerOnline: Boolean = false,
    peerPic: String? = null,
    isGroup: Boolean = false,
    onAddMembers: () -> Unit = {},
    onGroupInfo: () -> Unit = {},
    isLeft: Boolean = false, // true = I'm not in this group any more: read-only
    onViewProfile: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val isReal = peerName != null
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val myUserId = AuthRepository.session.collectAsState().value?.userId ?: -1

    val chat = remember(chatId, peerName) {
        if (peerName != null) {
            Chat(id = chatId, name = peerName, lastMessage = "", time = "", isOnline = peerOnline)
        } else {
            DummyData.chats.first { it.id == chatId }
        }
    }

    // ---- real messages from SQLite (reactive) ----
    var realMessages by remember(chatId) { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var initialLoadFinished by remember(chatId) { mutableStateOf(false) }
    var initialScrollDone by remember(chatId) { mutableStateOf(false) }
    var lastMessageCount by remember(chatId) { mutableIntStateOf(0) }
    var wasTyping by remember(chatId) { mutableStateOf(false) }
    var unreadBelowCount by remember(chatId) { mutableIntStateOf(0) }
    val animatedEventIds = remember(chatId) { HashSet<String>() }
    val latestMessages by rememberUpdatedState(realMessages)

    LaunchedEffect(chatId, isReal, myUserId) {
        if (!isReal || myUserId <= 0) return@LaunchedEffect
        realMessages = LocalMessageStore.loadMessages(chatId, myUserId)
        unreadBelowCount = LocalMessageStore.unreadCount(chatId)
        initialLoadFinished = true
        MessageRepository.onConversationOpened(context, chatId)
        LocalMessageStore.changes.collect { changedId ->
            if (changedId == chatId) {
                realMessages = LocalMessageStore.loadMessages(chatId, myUserId)
                unreadBelowCount = LocalMessageStore.unreadCount(chatId)
            }
        }
    }

    // fallback dummy messages for the unused non-real preview path
    val dummyMessages = remember(chatId, isReal) {
        (if (isReal) emptyList() else DummyData.messagesFor(chatId)).toMutableStateList()
    }

    var draft by rememberSaveable(chatId) { mutableStateOf("") }
    var replyingTo by remember(chatId) { mutableStateOf<ChatMessage?>(null) }
    var editingMessage by remember(chatId) { mutableStateOf<ChatMessage?>(null) }
    var selectedMessage by remember(chatId) { mutableStateOf<ChatMessage?>(null) }
    var customEmojiTarget by remember(chatId) { mutableStateOf<ChatMessage?>(null) }
    var forwardingMessage by remember(chatId) { mutableStateOf<ChatMessage?>(null) }
    var deletingMessage by remember(chatId) { mutableStateOf<ChatMessage?>(null) }

    val activeSelected = selectedMessage?.let { sel ->
        realMessages.firstOrNull { it.eventId == sel.eventId } ?: sel
    }
    BackHandler(enabled = activeSelected != null) { selectedMessage = null }

    val bubbleCoords = remember(chatId) { mutableMapOf<String, LayoutCoordinates>() }
    var selectedBubbleBounds by remember(chatId) { mutableStateOf<Pair<Float, Float>?>(null) }
    var listBoxTopPx by remember(chatId) { mutableFloatStateOf(0f) }
    var listBoxHeightPx by remember(chatId) { mutableFloatStateOf(0f) }
    LaunchedEffect(activeSelected?.eventId) {
        val coords = activeSelected?.eventId?.let { bubbleCoords[it] }
        selectedBubbleBounds = if (coords != null && coords.isAttached) {
            val top = coords.positionInRoot().y
            top to (top + coords.size.height)
        } else null
    }

    val listState = rememberLazyListState()

    // group photo: read from the local database, so a change made by another member shows up live
    var groupPic by remember(chatId) { mutableStateOf(if (isGroup) peerPic else null) }
    LaunchedEffect(chatId, isGroup) {
        if (isGroup) {
            groupPic = LocalChatStore.loadGroupPicture(chatId)
            LocalChatStore.changes.collect { groupPic = LocalChatStore.loadGroupPicture(chatId) }
        }
    }

    // ---- live status: online / last seen (open response + presence:update) and typing ----
    val presence by ConversationSession.presence.collectAsState()
    val typingMap by ConversationSession.typing.collectAsState()
    val isForeground by ConversationSession.isForeground.collectAsState()
    val serverOpenId by ConversationSession.serverOpenConversationId.collectAsState()
    val peerTyping = isReal && !typingMap[chatId].isNullOrEmpty()
    val typerIds: Set<Int> = if (isReal) typingMap[chatId].orEmpty() else emptySet()
    var typerProfiles by remember { mutableStateOf<Map<Int, AvatarInfo>>(emptyMap()) }
    LaunchedEffect(typerIds) {
        val missing = typerIds.filter { it !in typerProfiles }
        if (missing.isNotEmpty()) typerProfiles = typerProfiles + LocalChatStore.loadAvatarInfo(missing)
    }
    val typers: List<AvatarInfo> = typerIds.map { id ->
        typerProfiles[id] ?: if (!isGroup) AvatarInfo(chat.name, peerPic) else AvatarInfo("?", null)
    }
    val liveChat = if (isReal) {
        chat.copy(isOnline = !isGroup && (presence?.online ?: peerOnline), isTyping = peerTyping)
    } else chat
    val status = when {
        liveChat.isTyping -> "typing…"
        isLeft -> "You are no longer in this group"
        isGroup -> "Group chat"
        liveChat.isOnline -> "online"
        isReal -> lastSeenLabel(presence?.lastSeenAtMillis)
        else -> "last seen recently"
    }

    // ---- safety net for conversation:openOrExit ----
    DisposableEffect(chatId, isReal, isLeft) {
        val track = isReal && !isLeft
        if (track) ConversationSession.attach(chatId)
        onDispose { if (track) ConversationSession.detach(chatId) }
    }

    // ---- our typing: only when the message field goes empty <-> not empty ----
    val hasText = draft.isNotBlank()
    LaunchedEffect(chatId, isReal, hasText) {
        if (isReal && !isLeft) ConversationSession.setComposing(chatId, hasText)
    }

    // ---- smart scroll: land on first unread on open; smooth-scroll on new messages & keyboard open ----
    val isNearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf true
            lastVisible >= info.totalItemsCount - 2
        }
    }

    LaunchedEffect(isReal, realMessages.size, liveChat.isTyping, initialLoadFinished) {
        if (!isReal) {
            val target = dummyMessages.size + if (liveChat.isTyping) 1 else 0
            if (target > 0) listState.smoothScrollToBottom(target - 1)
            return@LaunchedEffect
        }
        if (!initialLoadFinished) return@LaunchedEffect
        if (realMessages.isEmpty()) {
            initialScrollDone = true
            lastMessageCount = 0
            wasTyping = liveChat.isTyping
            return@LaunchedEffect
        }
        if (!initialScrollDone) {
            animatedEventIds.addAll(realMessages.map { it.eventId })
            val (lastReadSeq, _) = LocalMessageStore.readAndSeenSeqs(chatId)
            val firstUnreadIdx = realMessages.indexOfFirst {
                !it.isMine && it.seq != null && it.seq > lastReadSeq
            }
            val targetIdx = if (firstUnreadIdx >= 0) firstUnreadIdx else realMessages.lastIndex
            listState.scrollToItem(targetIdx)
            initialScrollDone = true
            lastMessageCount = realMessages.size
            wasTyping = liveChat.isTyping
            return@LaunchedEffect
        }
        val added = realMessages.size > lastMessageCount
        val lastIsMine = realMessages.lastOrNull()?.isMine == true
        val typingStarted = liveChat.isTyping && !wasTyping
        lastMessageCount = realMessages.size
        wasTyping = liveChat.isTyping
        val info = listState.layoutInfo
        val lastVisibleIdx = info.visibleItemsInfo.lastOrNull()?.index ?: 0
        val nearBottomBeforeAdd = info.totalItemsCount == 0 ||
            lastVisibleIdx >= (info.totalItemsCount - 3).coerceAtLeast(0)
        if ((added && (lastIsMine || nearBottomBeforeAdd)) || (typingStarted && nearBottomBeforeAdd)) {
            val target = realMessages.size + if (liveChat.isTyping) 1 else 0
            if (target > 0) {
                listState.smoothScrollToBottom(target - 1)
            }
        }
    }

    // Keep latest message visible when keyboard opens or composer expands
    val density = LocalDensity.current
    LaunchedEffect(chatId, isReal) {
        val smallResizeThresholdPx = with(density) { 150.dp.toPx() }
        val nearBottomThresholdPx = with(density) { 120.dp.toPx() }
        var prevHeight = 0
        var wasNearBottom = true
        var keyboardScrollJob: Job? = null

        snapshotFlow {
            val info = listState.layoutInfo
            val ready = !isReal || initialScrollDone
            val lastVisible = info.visibleItemsInfo.lastOrNull()
            val nearBottom = when {
                info.totalItemsCount == 0 -> true
                lastVisible == null -> false
                lastVisible.index >= info.totalItemsCount - 1 -> {
                    val overhang = (lastVisible.offset + lastVisible.size) -
                        (info.viewportEndOffset - info.afterContentPadding)
                    overhang <= nearBottomThresholdPx
                }
                else -> lastVisible.index >= info.totalItemsCount - 2
            }
            ViewportBottomState(info.viewportSize.height, nearBottom, info.totalItemsCount, ready)
        }.collect { (height, nearBottom, totalCount, ready) ->
            if (height <= 0) return@collect
            if (prevHeight == 0) {
                prevHeight = height
                if (ready) wasNearBottom = nearBottom
                return@collect
            }
            val shrink = prevHeight - height
            prevHeight = height
            if (!ready) return@collect

            if (shrink > 0) {
                if (wasNearBottom && totalCount > 0) {
                    if (shrink <= smallResizeThresholdPx && keyboardScrollJob?.isActive != true) {
                        listState.scrollBy(shrink.toFloat())
                    } else if (keyboardScrollJob?.isActive != true) {
                        keyboardScrollJob = launch {
                            listState.smoothScrollToBottom(totalCount - 1)
                        }
                    }
                }
            } else if (keyboardScrollJob?.isActive != true) {
                wasNearBottom = nearBottom
            }
        }
    }

    // ---- TRUE SEEN: only mark incoming messages actually visible in viewport while foregrounded ----
    LaunchedEffect(chatId, isReal, isLeft, isForeground, serverOpenId, initialScrollDone) {
        if (!isReal || isLeft || !isForeground || !initialScrollDone) return@LaunchedEffect
        // First ensure any previously read-but-unacked seen watermark is flushed when convo opens
        if (serverOpenId == chatId) {
            MessageRepository.flushPendingSeen(chatId)
        }
        snapshotFlow {
            val msgs = latestMessages
            if (msgs.isEmpty()) return@snapshotFlow null
            val byKey = msgs.associateBy { it.eventId }
            listState.layoutInfo.visibleItemsInfo
                .mapNotNull { item -> (item.key as? String)?.let { byKey[it] } }
                .filter { !it.isMine && it.seq != null }
                .maxByOrNull { it.seq!! }
        }
            .distinctUntilChanged { a, b -> a?.seq == b?.seq && a?.eventId == b?.eventId }
            .collect { highestVisible ->
                val seq = highestVisible?.seq ?: return@collect
                MessageRepository.reportMessageSeen(
                    conversationId = chatId,
                    msgSenderId = highestVisible.senderId,
                    eventId = highestVisible.eventId,
                    seqNum = seq,
                )
            }
    }

    val sendAction: () -> Unit = {
        val text = draft.trim()
        if (text.isNotEmpty()) {
            if (!isReal) {
                dummyMessages.add(
                    Message(
                        id = (dummyMessages.maxOfOrNull { it.id } ?: 0) + 1,
                        text = text,
                        time = formatMessageTime(System.currentTimeMillis()),
                        isMine = true
                    )
                )
                draft = ""
            } else {
                val editing = editingMessage
                val replying = replyingTo
                draft = ""
                editingMessage = null
                replyingTo = null
                scope.launch {
                    val result = when {
                        editing != null -> MessageRepository.sendEdit(chatId, editing.eventId, text)
                        replying != null -> MessageRepository.sendReply(chatId, text, replying)
                        else -> MessageRepository.sendNewMessage(chatId, text)
                    }
                    if (result is SendMessageResult.Failure) {
                        Toast.makeText(context, result.message, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    // ---- attach files: pick, confirm with an optional caption, send ----
    var pickedFiles by remember(chatId) { mutableStateOf<List<Uri>>(emptyList()) }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.size > MediaRepository.MAX_FILES) {
            Toast.makeText(context, "You can send up to 5 files at once", Toast.LENGTH_SHORT).show()
        }
        pickedFiles = uris.take(MediaRepository.MAX_FILES)
    }
    if (pickedFiles.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { pickedFiles = emptyList() },
            title = { Text(if (pickedFiles.size == 1) "Send 1 file?" else "Send ${pickedFiles.size} files?") },
            text = {
                TextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("Caption (optional)") },
                    maxLines = 4
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val uris = pickedFiles
                    val caption = draft
                    pickedFiles = emptyList()
                    draft = ""
                    scope.launch {
                        val res = MediaRepository.send(context, chatId, uris, caption)
                        if (res is SendMessageResult.Failure) {
                            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text("Send") }
            },
            dismissButton = { TextButton(onClick = { pickedFiles = emptyList() }) { Text("Cancel") } }
        )
    }

    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (activeSelected != null) {
            SelectedMessageTopBar(
                message = activeSelected,
                isLeft = isLeft,
                onClear = { selectedMessage = null },
                onReply = {
                    val msg = activeSelected
                    selectedMessage = null
                    editingMessage = null
                    replyingTo = msg
                },
                onCopy = {
                    val msg = activeSelected
                    selectedMessage = null
                    clipboard.setText(AnnotatedString(msg.body))
                    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                },
                onForward = {
                    val msg = activeSelected
                    selectedMessage = null
                    forwardingMessage = msg
                },
                onEdit = {
                    val msg = activeSelected
                    selectedMessage = null
                    replyingTo = null
                    editingMessage = msg
                    draft = msg.body
                },
                onDelete = {
                    val msg = activeSelected
                    selectedMessage = null
                    deletingMessage = msg
                }
            )
        } else {
            ConversationTopBar(
                chat = liveChat,
                status = status,
                peerPic = if (isGroup) groupPic else peerPic,
                onBack = onBack,
                isGroup = isGroup,
                onAddMembers = onAddMembers,
                onGroupInfo = onGroupInfo,
                isLeft = isLeft,
                onTitleClick = {
                    if (!isGroup) scope.launch { UserProfileRepository.peerOf(chatId)?.let(onViewProfile) }
                }
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .onGloballyPositioned { coords ->
                    listBoxTopPx = coords.positionInRoot().y
                    listBoxHeightPx = coords.size.height.toFloat()
                }
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(activeSelected != null) {
                        if (activeSelected != null) {
                            detectTapGestures { selectedMessage = null }
                        }
                    },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!isReal) {
                    item(key = "date") { DateChip("Today") }
                    itemsIndexed(dummyMessages, key = { _, m -> m.id }) { _, m ->
                        DummyMessageBubble(m)
                    }
                } else {
                    if (realMessages.isEmpty()) {
                        item(key = "empty") {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 48.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "No messages yet. Say hi!",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    itemsIndexed(
                        realMessages,
                        key = { _, m -> m.eventId },
                        contentType = { _, m ->
                            when {
                                m.isDeleted -> "deleted"
                                m.attachments.isNotEmpty() -> "media"
                                else -> "text"
                            }
                        }
                    ) { index, message ->
                        val prev = realMessages.getOrNull(index - 1)
                        val showDate = prev == null || !isSameDay(prev.sentAt, message.sentAt)
                        val isSelected = activeSelected?.eventId == message.eventId
                        val shouldAnimateEnter = remember(message.eventId) {
                            initialScrollDone && animatedEventIds.add(message.eventId)
                        }
                        DisposableEffect(message.eventId) {
                            onDispose { bubbleCoords.remove(message.eventId) }
                        }
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .animateItem(
                                    fadeInSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                                    placementSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow
                                    ),
                                    fadeOutSpec = tween(durationMillis = 150)
                                )
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                    else Color.Transparent
                                )
                        ) {
                            if (showDate) {
                                DateChip(dateSeparatorLabel(message.sentAt))
                            }
                            MessageAppearAnimation(
                                animate = shouldAnimateEnter,
                                isMine = message.isMine
                            ) {
                                SwipeToReplyWrapper(
                                    enabled = !isLeft && !message.isDeleted,
                                    onSwipeReply = {
                                        selectedMessage = null
                                        editingMessage = null
                                        replyingTo = message
                                    }
                                ) {
                                    RealMessageBubble(
                                        message = message,
                                        isGroup = isGroup,
                                        isSelectionActive = activeSelected != null,
                                        onTap = {
                                            selectedMessage =
                                                if (activeSelected?.eventId == message.eventId) null else message
                                        },
                                        onLongClick = { selectedMessage = message },
                                        onPositioned = { coords ->
                                            bubbleCoords[message.eventId] = coords
                                            if (isSelected && coords.isAttached) {
                                                val top = coords.positionInRoot().y
                                                selectedBubbleBounds = top to (top + coords.size.height)
                                            }
                                        },
                                        onReactionClick = { emoji ->
                                            if (!isLeft && !message.isDeleted) {
                                                scope.launch {
                                                    MessageRepository.sendReaction(chatId, message.eventId, emoji)
                                                }
                                            }
                                        },
                                        onRetryClick = {
                                            scope.launch {
                                                val res = MessageRepository.retryMessage(chatId, message.eventId)
                                                if (res is SendMessageResult.Failure) {
                                                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                if (liveChat.isTyping) {
                    item(key = "typing") {
                        TypingBubble(
                            typers = typers,
                            isGroup = isGroup,
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(durationMillis = 160),
                                placementSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                ),
                                fadeOutSpec = tween(durationMillis = 120)
                            )
                        )
                    }
                }
            }

            // WhatsApp-style floating emoji reaction bar above the selected message (keeps IME open)
            val sel = activeSelected
            val bounds = selectedBubbleBounds
            val selectedVisible by remember(sel?.eventId) {
                derivedStateOf {
                    val id = sel?.eventId ?: return@derivedStateOf false
                    listState.layoutInfo.visibleItemsInfo.any { it.key == id }
                }
            }
            if (sel != null && !sel.isDeleted && !isLeft && selectedVisible && bounds != null && listBoxHeightPx > 0f) {
                val density = LocalDensity.current
                val barHeightPx = with(density) { 50.dp.toPx() }
                val gapPx = with(density) { 8.dp.toPx() }
                val topRel = bounds.first - listBoxTopPx
                val bottomRel = bounds.second - listBoxTopPx
                val preferredY = topRel - barHeightPx - gapPx
                val maxY = (listBoxHeightPx - barHeightPx - gapPx).coerceAtLeast(gapPx)
                val barY = if (preferredY >= gapPx) preferredY else (bottomRel + gapPx).coerceAtMost(maxY)

                EmojiReactionBar(
                    message = sel,
                    onReact = { emoji ->
                        selectedMessage = null
                        scope.launch {
                            val res = MessageRepository.sendReaction(chatId, sel.eventId, emoji)
                            if (res is SendMessageResult.Failure) {
                                Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onMoreEmojis = {
                        selectedMessage = null
                        customEmojiTarget = sel
                    },
                    modifier = Modifier
                        .align(if (sel.isMine) Alignment.TopEnd else Alignment.TopStart)
                        .padding(horizontal = 12.dp)
                        .offset { IntOffset(0, barY.roundToInt()) }
                )
            }

            // Floating scroll-to-bottom button (with unread badge when scrolled up)
            if (isReal && !isNearBottom && realMessages.isNotEmpty()) {
                val cs = MaterialTheme.colorScheme
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 14.dp, bottom = 12.dp)
                ) {
                    SmallFloatingActionButton(
                        onClick = {
                            scope.launch {
                                val target = realMessages.size + if (liveChat.isTyping) 1 else 0
                                if (target > 0) listState.smoothScrollToBottom(target - 1)
                            }
                        },
                        shape = CircleShape,
                        containerColor = cs.surfaceContainerHigh,
                        contentColor = cs.onSurface
                    ) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Scroll to latest")
                    }
                    if (unreadBelowCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 4.dp, y = (-4).dp)
                                .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                                .clip(CircleShape)
                                .background(cs.primary)
                                .padding(horizontal = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                unreadBelowCount.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        if (isLeft) {
            LeftGroupBar()
        } else {
            MessageComposer(
                draft = draft,
                onDraftChange = { draft = it },
                onSend = sendAction,
                onAttach = {
                    if (isReal && editingMessage == null) filePicker.launch(arrayOf("*/*"))
                },
                replyingTo = replyingTo,
                onCancelReply = { replyingTo = null },
                editingMessage = editingMessage,
                onCancelEdit = {
                    editingMessage = null
                    draft = ""
                },
                modifier = Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            )
        }
    }

    customEmojiTarget?.let { msg ->
        CustomEmojiDialog(
            onDismiss = { customEmojiTarget = null },
            onPick = { emoji ->
                customEmojiTarget = null
                if (!isLeft) {
                    scope.launch {
                        val res = MessageRepository.sendReaction(chatId, msg.eventId, emoji)
                        if (res is SendMessageResult.Failure) {
                            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        )
    }

    deletingMessage?.let { msg ->
        DeleteMessageDialog(
            // a message still uploading or failed can't be deleted for everyone
            canDeleteForEveryone = msg.isMine && !msg.isDeleted && msg.sendState == "sent" && !isLeft,
            onDismiss = { deletingMessage = null },
            onDeleteForMe = {
                deletingMessage = null
                scope.launch { MessageRepository.deleteForMe(chatId, msg.eventId) }
            },
            onDeleteForEveryone = {
                deletingMessage = null
                scope.launch {
                    val res = MessageRepository.sendDeleteForEveryone(chatId, msg.eventId)
                    if (res is SendMessageResult.Failure) {
                        Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }

    // ---- Forward message sheet (all local conversations + local search) ----
    forwardingMessage?.let { msg ->
        ForwardMessageSheet(
            onDismiss = { forwardingMessage = null },
            onSelectConversation = { targetChat ->
                forwardingMessage = null
                scope.launch {
                    val res = if (msg.attachments.isEmpty()) {
                        MessageRepository.sendForward(targetChat.id, msg.body)
                    } else {
                        MediaRepository.forward(context, targetChat.id, msg)
                    }
                    val toastText = when (res) {
                        SendMessageResult.Sent -> "Forwarded to ${targetChat.name}"
                        is SendMessageResult.Failure -> res.message
                    }
                    Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
                }
            }
        )
    }
}

// ---------------------------------------------------------------------------------------
// Swipe-to-reply gesture container
// ---------------------------------------------------------------------------------------

@Composable
private fun SwipeToReplyWrapper(
    enabled: Boolean,
    onSwipeReply: () -> Unit,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val currentOnSwipeReply by rememberUpdatedState(onSwipeReply)
    val maxDragPx = with(density) { 80.dp.toPx() }
    val triggerPx = with(density) { 56.dp.toPx() }
    val offsetX = remember { Animatable(0f) }
    var triggered by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (!enabled) Modifier
                else Modifier.pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { triggered = false },
                        onDragEnd = {
                            if (offsetX.value >= triggerPx) currentOnSwipeReply()
                            scope.launch { offsetX.animateTo(0f, spring(stiffness = 500f)) }
                        },
                        onDragCancel = {
                            scope.launch { offsetX.animateTo(0f, spring(stiffness = 500f)) }
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            val next = (offsetX.value + dragAmount).coerceIn(0f, maxDragPx)
                            if (next > 0f || offsetX.value > 0f) {
                                change.consume()
                                scope.launch { offsetX.snapTo(next) }
                                if (next >= triggerPx && !triggered) {
                                    triggered = true
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                        }
                    )
                }
            )
    ) {
        val progress = (offsetX.value / triggerPx).coerceIn(0f, 1f)
        if (progress > 0.05f) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp)
                    .size(32.dp)
                    .scale(0.6f + 0.4f * progress)
                    .alpha(progress)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Reply,
                    contentDescription = "Reply",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Box(modifier = Modifier.offset { IntOffset(offsetX.value.roundToInt(), 0) }) {
            content()
        }
    }
}

// ---------------------------------------------------------------------------------------
// Real message bubble (reply preview, forwarded tag, group sender first name, reactions,
// edited label, deleted tombstone, ticks, failed retry)
// ---------------------------------------------------------------------------------------

private val senderPalette = listOf(
    Color(0xFF2563EB),
    Color(0xFF9333EA),
    Color(0xFF0891B2),
    Color(0xFF059669),
    Color(0xFFD97706),
    Color(0xFFDC2626),
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RealMessageBubble(
    message: ChatMessage,
    isGroup: Boolean,
    isSelectionActive: Boolean,
    onTap: () -> Unit,
    onLongClick: () -> Unit,
    onPositioned: (LayoutCoordinates) -> Unit,
    onReactionClick: (String) -> Unit,
    onRetryClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val bubbleColor = if (message.isMine) cs.primary else cs.surfaceContainerHigh
    val textColor = if (message.isMine) cs.onPrimary else cs.onSurface
    val metaColor = textColor.copy(alpha = 0.72f)
    val haptic = LocalHapticFeedback.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.isMine) Alignment.End else Alignment.Start
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (message.isMine && message.isFailed) {
                IconButton(onClick = onRetryClick, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.Default.ErrorOutline,
                        contentDescription = "Tap to retry",
                        tint = cs.error,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Surface(
                color = bubbleColor,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .widthIn(min = 64.dp, max = 300.dp)
                    .onGloballyPositioned(onPositioned)
                    .clip(RoundedCornerShape(20.dp))
                    .combinedClickable(
                        onClick = onTap,
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLongClick()
                        }
                    )
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    // Group sender first word (incoming messages only)
                    if (isGroup && !message.isMine) {
                        val firstWord = message.senderName.trim().substringBefore(' ').ifBlank { "Member" }
                        val senderColor = senderPalette[Math.floorMod(message.senderId, senderPalette.size)]
                        Text(
                            firstWord,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = senderColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                    }

                    // Forwarded label
                    if (message.isForwarded && !message.isDeleted) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Forward,
                                contentDescription = null,
                                tint = metaColor,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                "Forwarded",
                                style = MaterialTheme.typography.labelSmall,
                                fontStyle = FontStyle.Italic,
                                color = metaColor
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                    }

                    // Reply preview quote
                    if (message.replyToEventId != null && !message.isDeleted) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (message.isMine) Color.White.copy(alpha = 0.16f)
                                    else cs.surfaceContainerHighest
                                )
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .width(3.dp)
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(if (message.isMine) cs.onPrimary else cs.primary)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f, fill = false)) {
                                message.replySenderName?.let { rName ->
                                    Text(
                                        if (isGroup) rName.trim().substringBefore(' ') else rName,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (message.isMine) cs.onPrimary else cs.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    message.replyPreview ?: "Message",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = textColor.copy(alpha = 0.85f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }

                    // Body or deleted tombstone
                    if (message.isDeleted) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                Icons.Default.Block,
                                contentDescription = null,
                                tint = metaColor,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                if (message.isMine) "You deleted this message" else "This message was deleted",
                                style = MaterialTheme.typography.bodyMedium,
                                fontStyle = FontStyle.Italic,
                                color = metaColor
                            )
                        }
                    } else {
                        if (message.attachments.isNotEmpty()) {
                            AttachmentsContent(
                                conversationId = message.conversationId,
                                attachments = message.attachments,
                                textColor = textColor,
                                onLongClick = onLongClick,
                                onTapOverride = if (isSelectionActive) onTap else null
                            )
                        }
                        if (message.body.isNotBlank()) {
                            Text(
                                message.body,
                                color = textColor,
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }

                    // Metadata row: edited + time + ticks
                    Row(
                        Modifier.align(Alignment.End).padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (message.isEdited && !message.isDeleted) {
                            Text(
                                "edited",
                                style = MaterialTheme.typography.labelSmall,
                                fontStyle = FontStyle.Italic,
                                color = metaColor
                            )
                        }
                        Text(
                            formatMessageTime(message.sentAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = metaColor
                        )
                        if (message.isMine && !message.isDeleted) {
                            when {
                                message.isFailed -> Unit // error icon shown beside bubble
                                message.seq == null -> Icon(
                                    Icons.Default.Schedule,
                                    contentDescription = "Sending",
                                    tint = metaColor,
                                    modifier = Modifier.size(13.dp)
                                )
                                else -> MessageTicks(
                                    status = message.status,
                                    defaultTint = metaColor,
                                    seenTint = Color(0xFF67E8F9)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Reaction pills directly under the bubble
        if (message.reactions.isNotEmpty() && !message.isDeleted) {
            Row(
                modifier = Modifier.padding(top = 2.dp, start = 6.dp, end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                message.reactions.forEach { reaction ->
                    Surface(
                        shape = CircleShape,
                        color = if (reaction.isMine) cs.primaryContainer else cs.surfaceContainerHigh,
                        tonalElevation = 1.dp,
                        modifier = Modifier
                            .clip(CircleShape)
                            .border(
                                width = if (reaction.isMine) 1.dp else 0.dp,
                                color = if (reaction.isMine) cs.primary else Color.Transparent,
                                shape = CircleShape
                            )
                            .clickable { onReactionClick(reaction.emoji) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(reaction.emoji, fontSize = 13.sp)
                            if (reaction.count > 1) {
                                Text(
                                    reaction.count.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = cs.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------
// Composer (with Reply & Edit banner bars)
// ---------------------------------------------------------------------------------------

@Composable
private fun MessageComposer(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onAttach: () -> Unit,
    replyingTo: ChatMessage?,
    onCancelReply: () -> Unit,
    editingMessage: ChatMessage?,
    onCancelEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val hasText = draft.isNotBlank()
    val sendScale by animateFloatAsState(if (hasText) 1f else 0.88f, label = "sendScale")
    var lastBanner by remember { mutableStateOf<Pair<Boolean, ChatMessage>?>(null) }
    when {
        editingMessage != null -> lastBanner = true to editingMessage
        replyingTo != null -> lastBanner = false to replyingTo
    }

    Column(
        Modifier
            .fillMaxWidth()
            .background(cs.background)
            .then(modifier)
    ) {
        AnimatedVisibility(
            visible = replyingTo != null || editingMessage != null,
            enter = expandVertically(tween(160, easing = FastOutSlowInEasing)) + fadeIn(tween(140)),
            exit = shrinkVertically(tween(150, easing = FastOutSlowInEasing)) + fadeOut(tween(120))
        ) {
            val banner = when {
                editingMessage != null -> true to editingMessage
                replyingTo != null -> false to replyingTo
                else -> lastBanner
            }
            val isEditing = banner?.first == true
            val bannerMsg = banner?.second
            val title = if (isEditing) "Editing message"
            else "Replying to ${bannerMsg?.let { if (it.isMine) "yourself" else it.senderName.trim().substringBefore(' ') } ?: ""}"
            val preview = if (isEditing) bannerMsg?.body.orEmpty()
            else bannerMsg?.body?.ifBlank { "📎 Attachment" }.orEmpty()
            Surface(
                color = cs.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (isEditing) Icons.Default.Edit else Icons.AutoMirrored.Filled.Reply,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            title,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            preview,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = if (isEditing) onCancelEdit else onCancelReply,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Default.Close, "Cancel", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            TextField(
                value = draft,
                onValueChange = onDraftChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text(if (editingMessage != null) "Edit message" else "Message") },
                leadingIcon = {
                    IconButton(onClick = onAttach, enabled = editingMessage == null) {
                        Icon(Icons.Default.AttachFile, "Attach")
                    }
                },
                maxLines = 5,
                shape = RoundedCornerShape(26.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = cs.surfaceContainerHigh,
                    unfocusedContainerColor = cs.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                )
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = onSend,
                enabled = hasText,
                modifier = Modifier.size(52.dp).scale(sendScale)
            ) {
                Icon(
                    if (editingMessage != null) Icons.Default.Check else Icons.AutoMirrored.Filled.Send,
                    contentDescription = if (editingMessage != null) "Save edit" else "Send"
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------
// Shared UI pieces & helpers
// ---------------------------------------------------------------------------------------

@Composable
private fun SelectedMessageTopBar(
    message: ChatMessage,
    isLeft: Boolean,
    onClear: () -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onForward: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.surface, shadowElevation = 3.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClear) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Cancel selection")
            }
            Text(
                "1",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 4.dp)
            )
            Spacer(Modifier.weight(1f))
            if (!message.isDeleted && !isLeft) {
                IconButton(onClick = onReply) {
                    Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = "Reply")
                }
            }
            if (!message.isDeleted && message.body.isNotBlank()) {
                IconButton(onClick = onCopy) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy")
                }
            }
            if (!message.isDeleted) {
                IconButton(onClick = onForward) {
                    Icon(Icons.AutoMirrored.Filled.Forward, contentDescription = "Forward")
                }
            }
            if (!isLeft && message.canEdit()) {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit")
                }
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Delete")
            }
        }
    }
}

@Composable
private fun ConversationTopBar(
    chat: Chat,
    status: String,
    peerPic: String?,
    onBack: () -> Unit,
    isGroup: Boolean,
    onAddMembers: () -> Unit,
    onGroupInfo: () -> Unit,
    isLeft: Boolean,
    onTitleClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val highlight = chat.isTyping || chat.isOnline
    val startCall = rememberCallStarter()
    Surface(color = cs.surface, shadowElevation = 3.dp) {
        Row(
            Modifier.statusBarsPadding().padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Avatar(
                name = chat.name,
                imageFile = peerPic,
                kind = if (isGroup) AvatarKind.GROUP else AvatarKind.PROFILE,
                size = 42.dp,
                isOnline = chat.isOnline,
                modifier = Modifier.clickable(onClick = onTitleClick)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).clickable(onClick = onTitleClick)) {
                Text(
                    chat.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Crossfade(targetState = status to highlight, label = "presence") { (text, active) ->
                    Text(
                        text,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) cs.primary else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (isGroup) {
                if (!isLeft) {
                    IconButton(onClick = onAddMembers) { Icon(Icons.Default.PersonAdd, "Add members") }
                    IconButton(onClick = onGroupInfo) { Icon(Icons.Default.Info, "Group info") }
                }
            } else {
                IconButton(onClick = { startCall(chat.id, chat.name, peerPic, false) }) { Icon(Icons.Default.Call, "Voice call") }
                IconButton(onClick = { startCall(chat.id, chat.name, peerPic, true) }) { Icon(Icons.Default.Videocam, "Video call") }
            }
        }
    }
}

@Composable
private fun DateChip(label: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer) {
            Text(
                label,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DummyMessageBubble(message: Message, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val bubbleColor = if (message.isMine) cs.primary else cs.surfaceContainerHigh
    val textColor = if (message.isMine) cs.onPrimary else cs.onSurface

    Box(
        modifier.fillMaxWidth(),
        contentAlignment = if (message.isMine) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Surface(
            color = bubbleColor,
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Text(message.text, color = textColor, style = MaterialTheme.typography.bodyLarge)
                Row(
                    Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        message.time,
                        style = MaterialTheme.typography.labelSmall,
                        color = textColor.copy(alpha = 0.7f)
                    )
                    if (message.isMine) {
                        MessageTicks(
                            status = message.status,
                            defaultTint = textColor.copy(alpha = 0.7f),
                            seenTint = Color(0xFF67E8F9)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TypingBubble(
    typers: List<AvatarInfo>,
    isGroup: Boolean,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "typing")
    val bouncePx = with(LocalDensity.current) { 2.5.dp.toPx() }
    val shown = if (isGroup) typers.take(3) else emptyList()
    val avatarSize = 20.dp
    val step = 13.dp

    Box(modifier.fillMaxWidth().padding(top = 2.dp), contentAlignment = Alignment.CenterStart) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (shown.isNotEmpty()) {
                Box(Modifier.width(avatarSize + step * (shown.size - 1))) {
                    shown.forEachIndexed { index, user ->
                        Avatar(
                            name = user.name,
                            imageFile = user.pic,
                            size = avatarSize,
                            modifier = Modifier
                                .offset(x = step * index)
                                .border(1.5.dp, cs.background, CircleShape)
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
            Surface(color = cs.surfaceContainerHigh, shape = RoundedCornerShape(16.dp)) {
                Row(
                    Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    repeat(3) { index ->
                        val pulse by transition.animateFloat(
                            initialValue = 0f,
                            targetValue = 1f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(460, easing = FastOutSlowInEasing),
                                repeatMode = RepeatMode.Reverse,
                                initialStartOffset = StartOffset(index * 140)
                            ),
                            label = "dot$index"
                        )
                        Box(
                            Modifier
                                .size(5.dp)
                                .graphicsLayer {
                                    alpha = 0.35f + 0.65f * pulse
                                    translationY = -bouncePx * pulse
                                }
                                .clip(CircleShape)
                                .background(cs.onSurfaceVariant)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LeftGroupBar() {
    val cs = MaterialTheme.colorScheme
    Surface(color = cs.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
            "You can't send messages to this group because you are no longer a member.",
            modifier = Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

private fun lastSeenLabel(millis: Long?): String {
    if (millis == null) return "last seen recently"
    val locale = Locale.getDefault()
    val time = SimpleDateFormat("h:mm a", locale).format(Date(millis))
    return when {
        DateUtils.isToday(millis) -> "last seen today at $time"
        DateUtils.isToday(millis + DateUtils.DAY_IN_MILLIS) -> "last seen yesterday at $time"
        else -> "last seen ${SimpleDateFormat("MMM d", locale).format(Date(millis))} at $time"
    }
}

private fun formatMessageTime(millis: Long): String =
    SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))

private fun isSameDay(a: Long, b: Long): Boolean {
    val calA = Calendar.getInstance().apply { timeInMillis = a }
    val calB = Calendar.getInstance().apply { timeInMillis = b }
    return calA.get(Calendar.YEAR) == calB.get(Calendar.YEAR) &&
            calA.get(Calendar.DAY_OF_YEAR) == calB.get(Calendar.DAY_OF_YEAR)
}

private fun dateSeparatorLabel(millis: Long): String = when {
    DateUtils.isToday(millis) -> "Today"
    DateUtils.isToday(millis + DateUtils.DAY_IN_MILLIS) -> "Yesterday"
    else -> SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(millis))
}

private data class ViewportBottomState(
    val height: Int,
    val nearBottom: Boolean,
    val totalCount: Int,
    val ready: Boolean,
)

@Composable
private fun MessageAppearAnimation(
    animate: Boolean,
    isMine: Boolean,
    content: @Composable () -> Unit,
) {
    if (!animate) {
        content()
        return
    }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 210, easing = FastOutSlowInEasing)
        )
    }
    val slideOffsetPx = with(LocalDensity.current) { 16.dp.toPx() }
    Box(
        modifier = Modifier.graphicsLayer {
            val p = progress.value
            alpha = p
            translationY = (1f - p) * slideOffsetPx
            val scale = 0.94f + 0.06f * p
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(if (isMine) 1f else 0f, 1f)
        }
    ) {
        content()
    }
}

private suspend fun LazyListState.smoothScrollToBottom(targetIndex: Int) {
    if (targetIndex < 0) return
    val initialLastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
    if (initialLastVisible >= 0 && targetIndex - initialLastVisible > 12) {
        scrollToItem((targetIndex - 8).coerceAtLeast(0))
        withFrameNanos { }
    } else if (initialLastVisible < 0) {
        scrollToItem(targetIndex)
        return
    }

    var startNanos = 0L
    var lastNanos = 0L
    scroll {
        while (currentCoroutineContext().isActive) {
            val done = withFrameNanos { now ->
                if (startNanos == 0L) {
                    startNanos = now
                    lastNanos = now - 16_000_000L
                }
                val dt = ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.033f)
                val elapsed = (now - startNanos) / 1_000_000_000f
                lastNanos = now

                val info = layoutInfo
                if (info.totalItemsCount == 0 || !canScrollForward) return@withFrameNanos true
                val clampedTarget = targetIndex.coerceAtMost(info.totalItemsCount - 1)
                val visible = info.visibleItemsInfo
                if (visible.isEmpty()) return@withFrameNanos true

                val targetItem = visible.firstOrNull { it.index == clampedTarget }
                val remaining = if (targetItem != null) {
                    (targetItem.offset + targetItem.size - (info.viewportEndOffset - info.afterContentPadding)).toFloat()
                } else {
                    val lastItem = visible.last()
                    if (lastItem.index >= clampedTarget) return@withFrameNanos true
                    val avgSize = (visible.sumOf { it.size } / visible.size.coerceAtLeast(1)).coerceAtLeast(1)
                    val overhang = (lastItem.offset + lastItem.size) - (info.viewportEndOffset - info.afterContentPadding)
                    (overhang + (clampedTarget - lastItem.index) * (avgSize + info.mainAxisItemSpacing)).toFloat()
                }

                if (remaining <= 1f) {
                    if (remaining > 0f) scrollBy(remaining)
                    return@withFrameNanos true
                }

                val ramp = (elapsed / 0.045f).coerceIn(0.25f, 1f)
                val factor = (1f - exp(-16f * dt)) * ramp
                val step = (remaining * factor).coerceAtLeast(1.5f.coerceAtMost(remaining))
                val consumed = scrollBy(step)
                consumed <= 0.1f && step > 0.5f
            }
            if (done) break
        }
    }
}
