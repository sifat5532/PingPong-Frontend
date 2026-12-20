Your last change (the "Your session has expired" banner on the login screen) is replaced by this one, so **don't apply it**. If you already applied part of it, revert it. The new flow works like this:

- **Logout:** tapping "Log out" opens a confirmation dialog, and the logout only happens if the user confirms.
- **Refresh token rejected (401):** the app does **not** log out immediately. It sets a "session ended" flag and shows a dialog over the current screen: "Session ended. Please log in again." The session is wiped only when the user taps the dialog's button, and then the login screen appears.

No new files are needed. There are three edits, in `AuthRepository.kt`, `MainActivity.kt` and `ProfileScreen.kt`.

---

## 1. Edit `AuthRepository.kt`

File: `app/src/main/java/com/sifat/pingpong/data/auth/AuthRepository.kt`

### 1.1 Add the flag (inside `object AuthRepository`, about line 70)

Add these lines right after the `refreshMutex` line:

```kotlin
    // Only ONE refresh at a time: the backend revokes the device if a refresh token is used twice.
    private val refreshMutex = Mutex()

    // ===== ADD FROM HERE =====
    private val _sessionEnded = MutableStateFlow(false)

    /** true = the server rejected our refresh token; the UI must tell the user, then call [acknowledgeSessionEnded]. */
    val sessionEnded: StateFlow<Boolean> = _sessionEnded.asStateFlow()

    /** Called when the user taps OK on the "Session ended" dialog: now the real local logout happens. */
    fun acknowledgeSessionEnded() {
        _session.value = null          // MainActivity switches to the login screen, the websocket disconnects
        _sessionEnded.value = false
    }
    // ===== ADD UNTIL HERE =====
```

### 1.2 Guard at the start of `doRefresh` (about line 160)

Current:

```kotlin
    private fun doRefresh(staleAccessToken: String?): RefreshResult {
        val current = _session.value ?: return RefreshResult.SESSION_ENDED
```

New:

```kotlin
    private fun doRefresh(staleAccessToken: String?): RefreshResult {
        // the refresh token is already dead and the dialog is showing: never send it again
        if (_sessionEnded.value) return RefreshResult.SESSION_ENDED        // <-- ADD this line
        val current = _session.value ?: return RefreshResult.SESSION_ENDED
```

### 1.3 Replace the 401 block in `doRefresh` (about line 190)

Current:

```kotlin
        if (response.status == 401) {
            // refresh token invalid / expired / reused, or this device was logged out
            Log.w(TAG, "Refresh token rejected (401): logging out locally")
            store.clear()
            _session.value = null
            return RefreshResult.SESSION_ENDED
        }
```

New:

```kotlin
        if (response.status == 401) {
            // refresh token invalid / expired / reused, or this device was logged out.
            // The saved session is useless now, so wipe it from disk, but keep the in-memory one until
            // the user has seen the "Session ended" dialog (see acknowledgeSessionEnded).
            Log.w(TAG, "Refresh token rejected (401): session ended")
            store.clear()
            _sessionEnded.value = true
            return RefreshResult.SESSION_ENDED
        }
```

---

## 2. Edit `MainActivity.kt`

File: `app/src/main/java/com/sifat/pingpong/MainActivity.kt`

### 2.1 Imports (about line 13)

Add these after `import androidx.compose.foundation.isSystemInDarkTheme`:

```kotlin
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog          // <-- ADD
import androidx.compose.material3.Text                 // <-- ADD
import androidx.compose.material3.TextButton           // <-- ADD
import androidx.compose.runtime.DisposableEffect
```

### 2.2 Show the dialog (inside `setContent`, about line 62)

Inside `PingPongTheme(darkTheme = darkTheme) { ... }`, add the dialog right after the existing `if (session == null) { ... } else { ... }` block.

Current:

```kotlin
            PingPongTheme(darkTheme = darkTheme) {
                val session by AuthRepository.session.collectAsState()
                if (session == null) {
                    AuthFlow() // not logged in: only login / register
                } else {
                    PingPongApp(
                        darkTheme = darkTheme,
                        onDarkThemeChange = { darkTheme = it }
                    )
                }
            }
```

New:

```kotlin
            PingPongTheme(darkTheme = darkTheme) {
                val session by AuthRepository.session.collectAsState()
                if (session == null) {
                    AuthFlow() // not logged in: only login / register
                } else {
                    PingPongApp(
                        darkTheme = darkTheme,
                        onDarkThemeChange = { darkTheme = it }
                    )
                }

                // ===== ADD FROM HERE =====
                // The server rejected our refresh token (expired / reused / device logged out).
                // The user can't dismiss this: tapping the button performs the logout.
                val sessionEnded by AuthRepository.sessionEnded.collectAsState()
                if (sessionEnded) {
                    AlertDialog(
                        onDismissRequest = { },
                        title = { Text("Session ended") },
                        text = { Text("Please log in again.") },
                        confirmButton = {
                            TextButton(onClick = { AuthRepository.acknowledgeSessionEnded() }) {
                                Text("Log in")
                            }
                        }
                    )
                }
                // ===== ADD UNTIL HERE =====
            }
```

---

## 3. Edit `ProfileScreen.kt`

File: `app/src/main/java/com/sifat/pingpong/ui/profile/ProfileScreen.kt`

### 3.1 Imports (about line 24 and 29)

Add two Material 3 imports in the alphabetical block:

```kotlin
import androidx.compose.material3.AlertDialog          // <-- ADD (before Icon)
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton           // <-- ADD (after Text)
```

Add three runtime imports around the existing `remember` imports:

```kotlin
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue               // <-- ADD
import androidx.compose.runtime.mutableStateOf         // <-- ADD
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue               // <-- ADD
```

### 3.2 Add the state (inside `ProfileScreen`, about line 52)

Add this right after `val cs = MaterialTheme.colorScheme`:

```kotlin
    val cs = MaterialTheme.colorScheme
    var showLogoutConfirm by remember { mutableStateOf(false) }        // <-- ADD this line
    val isDebuggable = remember {
```

### 3.3 Replace the Session block (about line 100)

Current (the block you marked with `ADD FROM HERE` / `ADD UNTIL HERE`):

```kotlin
        // ===== ADD FROM HERE =====
        Spacer(Modifier.height(20.dp))
        SectionLabel("Session")
        SettingsCard {
            SettingsRow(
                icon = Icons.AutoMirrored.Filled.Logout,
                title = "Log out",
                subtitle = "Sign out of this device",
                onClick = { scope.launch { AuthRepository.logout() } }
            )
        }
        // ===== ADD UNTIL HERE =====
```

New:

```kotlin
        Spacer(Modifier.height(20.dp))
        SectionLabel("Session")
        SettingsCard {
            SettingsRow(
                icon = Icons.AutoMirrored.Filled.Logout,
                title = "Log out",
                subtitle = "Sign out of this device",
                onClick = { showLogoutConfirm = true }          // <-- CHANGED: only opens the dialog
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
```

---

## How to test

1. **Logout confirmation:** open Profile and tap **Log out**. The dialog "Log out?" appears. **Cancel** closes it and you stay logged in. **Log out** signs you out and shows the login screen.
2. **Session ended dialog:**
    - In the backend `.env`, set `ACCESS_TOKEN_EXP_SECONDS=30` and restart the backend, then log in.
    - In the database, set `revoked_at = now()` on that device's row.
    - Wait more than 40s, then press Home and reopen the app, or tap **Log out** and confirm.
    - You should see the "Session ended" dialog on top of the app. Tapping outside or pressing Back does nothing. Tapping **Log in** shows the login screen.
3. **Normal flow:** with a valid session, nothing changes. Tokens refresh silently and no dialog appears.

## Things to know

- While the "Session ended" dialog is open, the app will not send the dead refresh token again, which is what the guard in 1.2 does. That avoids a second reuse detection.
- The saved session is wiped from disk as soon as the 401 arrives. If Android kills the app while the dialog is showing, the user simply lands on the login screen next time, without the message.
- If you log out manually while the access token is expired, the logout call refreshes first. If that refresh gets a 401, the "Session ended" dialog appears instead, which is correct because the session was dead anyway.