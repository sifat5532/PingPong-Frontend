

## Part A: keep the group in the chat list after leaving

### 1. `Models.kt` (edit)
**Path:** `app/src/main/java/com/sifat/pingpong/ui/model/Models.kt`

In `data class Chat(...)`, replace the last two lines:
```kotlin
    val profilePic: String? = null, // dp file name served from /dps, null = show the text avatar
    val isGroup: Boolean = false
)
```
with:
```kotlin
    val profilePic: String? = null, // dp file name served from /dps, null = show the text avatar
    val isGroup: Boolean = false,
    val hasLeft: Boolean = false // I left / was removed from this group: shown in the list, but read-only
)
```

---

### 2. `LocalChatStore.kt` (edit, 3 places)
**Path:** `app/src/main/java/com/sifat/pingpong/data/local/LocalChatStore.kt`

**2a.** In `loadChatList()`, inside the SQL string, replace these lines:
```kotlin
                           v.is_pinned,              -- 10
                           u.profile_pic             -- 11 (dp file name)
                      FROM v_chat_list v
                      LEFT JOIN users u ON u.user_id = v.peer_user_id
                     WHERE v.is_archived = 0 AND v.left_at IS NULL
```
with:
```kotlin
                           v.is_pinned,              -- 10
                           u.profile_pic,            -- 11 (dp file name)
                           v.left_at                 -- 12 (set = I left / was removed)
                      FROM v_chat_list v
                      LEFT JOIN users u ON u.user_id = v.peer_user_id
                     WHERE v.is_archived = 0
```
The only functional change is that `AND v.left_at IS NULL` is gone and column 12 is added.

**2b.** In the same function, in the `Chat(...)` constructor, replace:
```kotlin
                                isGroup = isGroup,                 // <-- ADD
```
with:
```kotlin
                                isGroup = isGroup,                 // <-- ADD
                                hasLeft = !c.isNull(12),
```

**2c. (comment only)** Replace the doc comment above `markConversationLeft`:
```kotlin
    /** I left / was removed: the chat disappears from the list (messages stay in the database). */
```
with:
```kotlin
    /** I left / was removed: the chat stays in the list as read-only (messages stay in the database). */
```

---

### 3. `ChatListScreen.kt` (edit)
**Path:** `app/src/main/java/com/sifat/pingpong/ui/chatlist/ChatListScreen.kt`

In `private fun ChatRow(...)`, inside the `else { ... }` branch that draws the last message, replace:
```kotlin
                    Text(
                        chat.lastMessage,
                        modifier = Modifier.weight(1f),
```
with:
```kotlin
                    Text(
                        if (chat.hasLeft) "You are no longer in this group" else chat.lastMessage,
                        modifier = Modifier.weight(1f),
```

---

### 4. `PingPongApp.kt` (edit, 4 places)
**Path:** `app/src/main/java/com/sifat/pingpong/ui/PingPongApp.kt`

**4a. New state.** Right after this line:
```kotlin
    var realChatIsGroup by rememberSaveable { mutableStateOf(false) }
```
add:
```kotlin
    var realChatLeft by rememberSaveable { mutableStateOf(false) } // true = open read-only (I'm not in this group)
```

**4b. Replace the whole `openExistingChat` function** (the one that starts with `fun openExistingChat(chat: Chat) {`) with:
```kotlin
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
```

**4c. Reset the flag in the two other places that open a chat.**

In `NewChatScreen(... onConversationOpened = { ... })`, replace:
```kotlin
                    realChatIsGroup = false
                    showRealChat = true
                    showNewChat = false
```
with:
```kotlin
                    realChatIsGroup = false
                    realChatLeft = false
                    showRealChat = true
                    showNewChat = false
```

In `NewGroupScreen(... onGroupCreated = { ... })`, replace:
```kotlin
                    realChatIsGroup = true
                    showRealChat = true
                    showNewGroup = false
```
with:
```kotlin
                    realChatIsGroup = true
                    realChatLeft = false
                    showRealChat = true
                    showNewGroup = false
```

**4d. Pass the flag to the screen.** In the `ConversationScreen(...)` call (the one with `isGroup = realChatIsGroup`), replace:
```kotlin
                isGroup = realChatIsGroup,
                onAddMembers = { showAddMembers = true },
                onGroupInfo = { showGroupInfo = true }
            )
```
with:
```kotlin
                isGroup = realChatIsGroup,
                isLeft = realChatLeft,
                onAddMembers = { showAddMembers = true },
                onGroupInfo = { showGroupInfo = true }
            )
```

---

### 5. `ConversationScreen.kt` (edit, 7 places)
**Path:** `app/src/main/java/com/sifat/pingpong/ui/conversation/ConversationScreen.kt`

**5a. Import.** Add next to `import androidx.compose.ui.text.style.TextOverflow`:
```kotlin
import androidx.compose.ui.text.style.TextAlign
```

**5b. Parameter.** In `fun ConversationScreen(`, right after:
```kotlin
    onGroupInfo: () -> Unit = {},          // <-- ADD
```
add:
```kotlin
    isLeft: Boolean = false,               // true = I'm not in this group any more: read-only
```

**5c. Status text.** Replace:
```kotlin
    val status = when {
        liveChat.isTyping -> "typing…"
        isGroup -> "Group chat"
```
with:
```kotlin
    val status = when {
        liveChat.isTyping -> "typing…"
        isLeft -> "You are no longer in this group"
        isGroup -> "Group chat"
```

**5d. Don't open it on the server.** Replace:
```kotlin
    DisposableEffect(chatId, isReal) {
        if (isReal) ConversationSession.attach(chatId)
        onDispose { if (isReal) ConversationSession.detach(chatId) }
    }
```
with:
```kotlin
    DisposableEffect(chatId, isReal, isLeft) {
        val track = isReal && !isLeft // a group I left can't be opened on the server
        if (track) ConversationSession.attach(chatId)
        onDispose { if (track) ConversationSession.detach(chatId) }
    }
```

**5e. No typing events.** Replace:
```kotlin
    LaunchedEffect(chatId, isReal, hasText) {
        if (isReal) ConversationSession.setComposing(chatId, hasText)
    }
```
with:
```kotlin
    LaunchedEffect(chatId, isReal, hasText) {
        if (isReal && !isLeft) ConversationSession.setComposing(chatId, hasText)
    }
```

**5f. Top bar (3 small changes).**

The call. Replace:
```kotlin
            isGroup = isGroup, onAddMembers = onAddMembers, onGroupInfo = onGroupInfo
        )
```
with:
```kotlin
            isGroup = isGroup, onAddMembers = onAddMembers, onGroupInfo = onGroupInfo, isLeft = isLeft
        )
```

The signature in `private fun ConversationTopBar(`. Replace:
```kotlin
    isGroup: Boolean, onAddMembers: () -> Unit, onGroupInfo: () -> Unit,
```
with:
```kotlin
    isGroup: Boolean, onAddMembers: () -> Unit, onGroupInfo: () -> Unit, isLeft: Boolean,
```

The icons in the same function. Replace:
```kotlin
            if (isGroup) {
                IconButton(onClick = onAddMembers) { Icon(Icons.Default.PersonAdd, "Add members") }
                IconButton(onClick = onGroupInfo) { Icon(Icons.Default.Info, "Group info") }
            } else {
```
with:
```kotlin
            if (isGroup) {
                if (!isLeft) { // the server would refuse both for a group I'm not in
                    IconButton(onClick = onAddMembers) { Icon(Icons.Default.PersonAdd, "Add members") }
                    IconButton(onClick = onGroupInfo) { Icon(Icons.Default.Info, "Group info") }
                }
            } else {
```

**5g. Replace the composer with a notice.** In `ConversationScreen`, replace:
```kotlin
        MessageComposer(
            draft = draft,
            onDraftChange = { draft = it },
            onSend = sendMessage,
            modifier = Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
        )
```
with:
```kotlin
        if (isLeft) {
            LeftGroupBar()
        } else {
            MessageComposer(
                draft = draft,
                onDraftChange = { draft = it },
                onSend = sendMessage,
                modifier = Modifier.windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            )
        }
```

**5h. New composable.** Add at the very **end of the file**, after the closing `}` of `MessageComposer`:
```kotlin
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
```

---

## Part B: independent DP update

### 6. NEW FILE: `ProfileApi.kt`
**Create:** `app/src/main/java/com/sifat/pingpong/data/profile/ProfileApi.kt`
The `profile` folder is new; create it next to `data/auth`, `data/chat`, etc.

```kotlin
package com.sifat.pingpong.data.profile

import com.sifat.pingpong.config.AppConfig
import com.sifat.pingpong.data.auth.ApiResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Thin wrapper around the backend's /profile routes. Blocking: call from Dispatchers.IO only. */
internal object ProfileApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** POST /profile/uploadDP, multipart, field name "dp" (profile.router.js). */
    @Throws(IOException::class)
    fun uploadDp(jpegBytes: ByteArray, accessToken: String): ApiResponse {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("dp", "dp.jpg", jpegBytes.toRequestBody("image/jpeg".toMediaType()))
            .build()
        val request = Request.Builder()
            .url(AppConfig.BASE_URL + "/profile/uploadDP")
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(body)
            .build()

        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = try {
                JSONObject(text)
            } catch (e: JSONException) {
                null
            }
            return ApiResponse(response.code, json)
        }
    }
}
```

---

### 7. NEW FILE: `ProfileRepository.kt`
**Create:** `app/src/main/java/com/sifat/pingpong/data/profile/ProfileRepository.kt` (same new folder)

The photo is resized to at most 1024 px, with its EXIF rotation applied, and re-encoded as JPEG. This keeps it under the server's 5 MB limit and the right way up. The server then makes its own 256×256 square. The upload runs in the repository's own scope, so it still finishes and saves if the user leaves the screen while it runs.

```kotlin
package com.sifat.pingpong.data.profile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.io.ByteArrayOutputStream
import java.io.IOException

sealed interface DpResult {
    data class Success(val fileName: String) : DpResult
    data class Failure(val message: String) : DpResult
}

/** Profile picture upload (backend: POST /profile/uploadDP). Independent of name / bio. */
object ProfileRepository {

    private const val TAG = "PingPongProfile"
    private const val MAX_SIDE = 1024   // the server makes a 256x256 square anyway
    private const val JPEG_QUALITY = 85

    // Own scope: the upload keeps running (and the session still gets updated) even if the
    // screen that started it is closed meanwhile.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun uploadDp(context: Context, uri: Uri): DpResult {
        val appContext = context.applicationContext
        return scope.async { doUpload(appContext, uri) }.await()
    }

    private suspend fun doUpload(context: Context, uri: Uri): DpResult {
        val jpeg = try {
            prepareJpeg(context, uri)
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't read the picked image", e)
            null
        }
        if (jpeg == null) return DpResult.Failure("Couldn't read that image. Please pick another one.")

        // refreshes an expired access token and retries once (see AuthRepository.callWithAuth)
        val response = try {
            AuthRepository.callWithAuth { session -> ProfileApi.uploadDp(jpeg, session.accessToken) }
        } catch (e: IOException) {
            Log.e(TAG, "DP upload failed (network)", e)
            return DpResult.Failure("Can't reach the server. Check your internet connection.")
        }
        if (response == null) return DpResult.Failure("You are logged out. Please log in again.")

        if (!response.isSuccess) {
            val message = response.body?.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: response.body?.optString("message")?.takeIf { it.isNotBlank() }
                ?: "Couldn't upload the photo (error ${response.status})."
            return DpResult.Failure(message)
        }

        val fileName = response.body?.optJSONObject("data")?.optString("filename")?.takeIf { it.isNotBlank() }
            ?: return DpResult.Failure("The server sent an unexpected response.")

        AuthRepository.updateProfilePicture(fileName)
        return DpResult.Success(fileName)
    }

    /** Decodes (memory-safe), applies the EXIF rotation, shrinks to [MAX_SIDE] and encodes as JPEG. */
    private fun prepareJpeg(context: Context, uri: Uri): ByteArray? {
        val resolver = context.contentResolver

        // 1) size only
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        // 2) decode at a power-of-two reduction, so a 50 MP photo doesn't blow the memory
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_SIDE && bounds.outHeight / (sample * 2) >= MAX_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: return null

        // 3) EXIF orientation (re-encoding drops it, so apply it to the pixels)
        val orientation = try {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
        }

        // 4) shrink so the longest side is at most MAX_SIDE
        val longest = maxOf(decoded.width, decoded.height)
        if (longest > MAX_SIDE) {
            val scale = MAX_SIDE.toFloat() / longest
            matrix.postScale(scale, scale)
        }

        val finished = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        val out = ByteArrayOutputStream()
        finished.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        if (finished !== decoded) finished.recycle()
        decoded.recycle()
        return out.toByteArray()
    }
}
```

---

### 8. `AuthRepository.kt` (edit)
**Path:** `app/src/main/java/com/sifat/pingpong/data/auth/AuthRepository.kt`

Add this function **after** the closing `}` of `suspend fun logout() { ... }` and **before** the `// ===== ADD FROM HERE =====` line that starts the `callWithAuth` block:
```kotlin
    /**
     * Saves the new dp file name (answer of POST /profile/uploadDP) into the session, so the Profile
     * and Edit profile screens show it. Takes the refresh lock so it can't overwrite a token refresh.
     */
    suspend fun updateProfilePicture(fileName: String) {
        refreshMutex.withLock {
            val current = _session.value ?: return
            val updated = current.copy(profilePicture = fileName)
            try {
                store.save(updated)
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't store the new profile picture", e) // still shown, saved at the next login
            }
            _session.value = updated
        }
    }
```

---

### 9. `EditProfileScreen.kt` (replace the whole file)
**Path:** `app/src/main/java/com/sifat/pingpong/ui/profile/EditProfileScreen.kt`

Delete everything in the file and paste this. The name and bio parts are unchanged. Only the avatar block and the new imports and state are new.

```kotlin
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
```

---

### 10. `ProfileScreen.kt` (edit, show the new dp on the Profile tab)
**Path:** `app/src/main/java/com/sifat/pingpong/ui/profile/ProfileScreen.kt`

**10a. Import.** Add next to `import androidx.compose.runtime.Composable`:
```kotlin
import androidx.compose.runtime.collectAsState
```

**10b. State.** Replace:
```kotlin
    val cs = MaterialTheme.colorScheme
    var showLogoutConfirm by remember { mutableStateOf(false) }
```
with:
```kotlin
    val cs = MaterialTheme.colorScheme
    val session by AuthRepository.session.collectAsState()
    var showLogoutConfirm by remember { mutableStateOf(false) }
```

**10c. Avatar.** Replace:
```kotlin
        Avatar(name = name, size = 96.dp)
```
with:
```kotlin
        Avatar(name = name, imageFile = session?.profilePicture, size = 96.dp)
```

---
