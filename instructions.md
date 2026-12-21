# Profile feature

Line numbers refer to your current files. Within each file, apply the edits **from the bottom up** so the numbers stay correct.
Paths are under `app/src/main/java/com/sifat/pingpong/`. The base URL comes from `AppConfig.BASE_URL` (env.properties).

## 1. NEW FILE: `data/profile/UserProfileRepository.kt`

```kotlin
package com.sifat.pingpong.data.profile

import com.sifat.pingpong.data.auth.ApiResponse
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.local.LocalDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

data class UserProfile(
    val userId: Int,
    val username: String,
    val name: String,
    val bio: String,
    val picture: String?,
)

sealed interface ProfileResult {
    data class Success(val profile: UserProfile) : ProfileResult
    data class Failure(val message: String) : ProfileResult
}

object UserProfileRepository {

    private val _me = MutableStateFlow<UserProfile?>(null)
    val me = _me.asStateFlow()

    suspend fun load(userId: Int): ProfileResult {
        val response = try {
            AuthRepository.callWithAuth { ProfileApi.getUser(userId, it.accessToken) }
        } catch (e: IOException) {
            return ProfileResult.Failure("Can't reach the server. Check your internet connection.")
        } ?: return ProfileResult.Failure("You are logged out. Please log in again.")

        val data = response.body?.optJSONObject("data")
        if (!response.isSuccess || data == null) {
            return ProfileResult.Failure(errorOf(response, "Couldn't load the profile."))
        }
        fun text(key: String) = if (data.isNull(key)) "" else data.optString(key)
        val profile = UserProfile(
            userId = data.optInt("id", userId),
            username = text("username"),
            name = text("name"),
            bio = text("bio"),
            picture = text("profile_pic_url").ifBlank { null },
        )
        if (profile.userId == AuthRepository.session.value?.userId) {
            _me.value = profile
            AuthRepository.updateNames(profile.name, profile.username)
        }
        return ProfileResult.Success(profile)
    }

    /** Sends only the changed fields (null = unchanged). Returns an error message, or null on success. */
    suspend fun save(name: String?, username: String?, bio: String?): String? {
        val body = JSONObject()
        name?.let { body.put("name", it) }
        username?.let { body.put("username", it) }
        bio?.let { body.put("bio", it) }

        val response = try {
            AuthRepository.callWithAuth { ProfileApi.updateProfile(body, it.accessToken) }
        } catch (e: IOException) {
            return "Can't reach the server. Check your internet connection."
        } ?: return "You are logged out. Please log in again."
        if (!response.isSuccess) return errorOf(response, "Couldn't save your profile.")

        val session = AuthRepository.session.value ?: return null
        AuthRepository.updateNames(name ?: session.name, username ?: session.username)
        _me.value = _me.value?.let {
            it.copy(name = name ?: it.name, username = username ?: it.username, bio = bio ?: it.bio)
        }
        return null
    }

    /** The other person in a direct chat, from the local database. */
    suspend fun peerOf(conversationId: Int): Int? = withContext(Dispatchers.IO) {
        synchronized(LocalDatabase) {
            LocalDatabase.database().rawQuery(
                "SELECT peer_user_id FROM conversations WHERE conversation_id = ?",
                arrayOf(conversationId.toString())
            ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null }
        }
    }

    private fun errorOf(response: ApiResponse, fallback: String): String {
        val error = response.body?.optJSONObject("error")
        val details = error?.optJSONObject("details")
        val field = details?.keys()?.asSequence()?.firstOrNull()
        return field?.let { details.optJSONArray(it)?.optString(0) }
            ?: error?.optString("message")?.takeIf { it.isNotBlank() }
            ?: fallback
    }
}
```

## 2. NEW FILE: `ui/profile/UserProfileScreen.kt`

```kotlin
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
```

## 3. `data/profile/ProfileApi.kt`

Inside `object ProfileApi`, directly **above** the KDoc comment of `fun uploadDp` (above line 26 and its comment):

```kotlin
    /** GET /profile/getUser/:userId */
    @Throws(IOException::class)
    fun getUser(userId: Int, accessToken: String): ApiResponse =
        send(Request.Builder().url(AppConfig.BASE_URL + "/profile/getUser/$userId"), accessToken)

    /** POST /profile/updateprofile */
    @Throws(IOException::class)
    fun updateProfile(json: JSONObject, accessToken: String): ApiResponse =
        send(
            Request.Builder()
                .url(AppConfig.BASE_URL + "/profile/updateprofile")
                .post(json.toString().toRequestBody("application/json".toMediaType())),
            accessToken
        )

    private fun send(builder: Request.Builder, accessToken: String): ApiResponse =
        client.newCall(builder.header("Authorization", "Bearer $accessToken").build()).execute().use {
            val text = it.body?.string().orEmpty()
            ApiResponse(it.code, try { JSONObject(text) } catch (e: JSONException) { null })
        }
```

## 4. `data/auth/AuthRepository.kt`

Directly **above** the KDoc comment of `suspend fun updateProfilePicture` (comment starts at line 124):

```kotlin
    suspend fun updateNames(name: String, username: String) {
        refreshMutex.withLock {
            val current = _session.value ?: return
            val updated = current.copy(name = name, username = username)
            if (updated == current) return
            try {
                store.save(updated)
            } catch (e: Exception) {
                Log.e(TAG, "Couldn't store the new name", e)
            }
            _session.value = updated
        }
    }

```

## 5. `ui/profile/ProfileScreen.kt`

Line 74, replace `Text("@username",` with:

```kotlin
        Text("@${session?.username.orEmpty()}",
```
Keep the rest of that line (`style = ...`).

## 6. `ui/profile/EditProfileScreen.kt` (bottom up)

**a. Lines 192–201** (the whole read-only username `OutlinedTextField`), replace with:

```kotlin
            OutlinedTextField(
                value = draftUsername,
                onValueChange = { if (it.length <= 50) draftUsername = it.lowercase() },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Username") },
                prefix = { Text("@") },
                singleLine = true,
                isError = !usernameOk,
                supportingText = { if (!usernameOk) Text("Start with a letter; use a-z, 0-9 and _") }
            )
```

**b. Lines 105–108** (the Save `TextButton`), replace with:

```kotlin
                TextButton(
                    onClick = {
                        saving = true
                        saveError = null
                        scope.launch {
                            saveError = UserProfileRepository.save(
                                name = draftName.trim().takeIf { it != name },
                                username = draftUsername.takeIf { it != username },
                                bio = draftBio.trim().takeIf { it != bio },
                            )
                            saving = false
                            if (saveError == null) onSaved()
                        }
                    },
                    enabled = canSave
                ) { Text(if (saving) "Saving…" else "Save") }
```

**c. Below line 176** (after the closing `}` of `dpError?.let`, which is line 177):

```kotlin
            saveError?.let {
                Spacer(Modifier.height(12.dp))
                MessageBanner(it, isError = true)
            }
```

**d. Lines 63–66** (`draftName` to the end of `canSave`), replace with:

```kotlin
    var draftName by rememberSaveable(name) { mutableStateOf(name) }
    var draftUsername by rememberSaveable(username) { mutableStateOf(username) }
    var draftBio by rememberSaveable(bio) { mutableStateOf(bio) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val usernameOk = Regex("^[a-z][a-z0-9_]{0,49}$").matches(draftUsername)
    val canSave = !saving && usernameOk && draftName.isNotBlank() &&
            (draftName.trim() != name || draftUsername != username || draftBio.trim() != bio)
```

**e. Line 55**, replace `onSave: (name: String, bio: String) -> Unit,` with `onSaved: () -> Unit,`

**f. Line 47**: `private const val MAX_BIO = 200` (the backend rejects more than 200).

**g. Add import:** `import com.sifat.pingpong.data.profile.UserProfileRepository`

## 7. `ui/PingPongApp.kt` (bottom up)

**a. Above line 325** (`// ===== ADD UNTIL HERE =====`, after the `AddMembersScreen` block):

```kotlin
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
```

**b. Lines 282 and 296.** Below `onGroupInfo = { showGroupInfo = true }` (line 282), add a comma to that line, then:

```kotlin
                onViewProfile = { viewedUserId = it }
```
Below `onAddMembers = { showAddMembers = true },` in `GroupInfoScreen(` (line 296):

```kotlin
                onViewProfile = { viewedUserId = it },
```

**c. Lines 209–219** (the `EditProfileScreen(...)` call), replace with:

```kotlin
            EditProfileScreen(
                name = profileName,
                username = session?.username.orEmpty(),
                bio = profileBio,
                onBack = { showEditProfile = false },
                onSaved = { showEditProfile = false }
            )
```

**d. Below line 160** (`BackHandler(enabled = showAddMembers)...`):

```kotlin
    BackHandler(enabled = viewedUserId != 0) { viewedUserId = 0 }
```

**e. Lines 72–75** (comment, `showEditProfile`, `profileName`, `profileBio`), replace with:

```kotlin
    var showEditProfile by rememberSaveable { mutableStateOf(false) }
    var viewedUserId by rememberSaveable { mutableIntStateOf(0) }
    val session by AuthRepository.session.collectAsState()
    val myProfile by UserProfileRepository.me.collectAsState()
    val profileName = session?.name.orEmpty()
    val profileBio = myProfile?.takeIf { it.userId == session?.userId }?.bio.orEmpty()

    // refresh my profile each time the Profile tab is opened
    LaunchedEffect(session?.userId, selectedTab) {
        val id = session?.userId
        if (id != null && selectedTab == 2) UserProfileRepository.load(id)
    }
```

**f. Add imports:**

```kotlin
import androidx.compose.runtime.collectAsState
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.profile.UserProfileRepository
import com.sifat.pingpong.ui.profile.UserProfileScreen
```

## 8. `ui/group/GroupInfoScreen.kt`: tap a member

- **Line 367:** `Column(Modifier.weight(1f)) {` becomes `Column(Modifier.weight(1f).clickable(onClick = onClick)) {`
- **Line 365:** `Avatar(name = name, imageFile = member.profilePic, size = 44.dp, modifier = Modifier.clickable(onClick = onClick))`
- **Line 356:** below `onRemove: () -> Unit,` add `onClick: () -> Unit,`
- **Line 244:** below `onRemove = { confirm = Confirm.Remove(member) },` add `onClick = { onViewProfile(member.userId) },`
- **Line 61:** below `onGroupGone: () -> Unit,` add `onViewProfile: (Int) -> Unit,`

## 9. `ui/conversation/ConversationScreen.kt`: tap the header of a direct chat

- **Line 219:** `Column(Modifier.weight(1f).clickable(onClick = onTitleClick)) {`
- **Line 216:** `isOnline = chat.isOnline,` and below it `modifier = Modifier.clickable(onClick = onTitleClick)`
- **Line 201:** below it (still inside the parameter list) add `onTitleClick: () -> Unit,`
- **Line 155:** after `isLeft = isLeft` add:

```kotlin
,
            onTitleClick = {
                if (!isGroup) scope.launch { UserProfileRepository.peerOf(chatId)?.let(onViewProfile) }
            }
```

- **Line 79:** below `val listState = ...` add `val scope = rememberCoroutineScope()`
- **Line 64:** below `isLeft: Boolean = false,` add `onViewProfile: (Int) -> Unit = {},`
- **Add imports** (skip any you already have):

```kotlin
import androidx.compose.foundation.clickable
import androidx.compose.runtime.rememberCoroutineScope
import com.sifat.pingpong.data.profile.UserProfileRepository
import kotlinx.coroutines.launch
```

## 10. Backend (recommended): `src/profile/profile.service.js`

Without this, a taken username returns "Internal server error". In `updateUserProfile`, replace the line `await profileRepo.updateUserProfile(...)` with:

```js
    try {
        await profileRepo.updateUserProfile(userId, { username, name , email , bio });
    } catch (err) {
        if (err.code === '23505') throw new AppError(409, 'That username or email is already taken');
        throw err;
    }
```