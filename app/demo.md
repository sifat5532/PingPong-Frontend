Registration and login are done below, with no new dependencies. The only edits to existing files are in `MainActivity.kt`, `ProfileScreen.kt` and two backup XML files.

## What I took from the backend

- `POST /auth/register` takes `{username, name, email, password}` and returns `201` with `{success, data:{id,name,username,email,createdAt}}`. **There are no tokens**, so after registering the user still has to log in.
- `POST /auth/login` takes `{identity, password, device_name, platform, fcm_token, public_key}` and returns `{success, data:{accessToken, accessTokenExpiresInSeconds, refreshToken, device_id, user_id, username, user_name, user_profile_picture}}`.
- Errors come back as `{success:false, error:{message, details}}`. Validation failures are `400` with `details = {field: [msgs]}`. A wrong password is `401`, and too many devices is `403`.
- Login needs a **real FCM token**. An empty one would break the `devices_fcm_token_not_blank` DB constraint. Logging in again from the same phone also frees its old device slot, because the backend revokes devices with the same `fcm_token`.
- `public_key` is required (max 64 chars), but libsodium isn't in the app yet. I send a **temporary random 32-byte hex placeholder** with a TODO to replace it. Messages can't be encrypted for this device until you swap in the real crypto_box key.
- Usernames and emails are stored lowercase, so the app lowercases the login identity before sending.

## Design

- Tokens are stored as one JSON blob, encrypted with **AES-256-GCM using a non-exportable Android Keystore key**, inside a private SharedPreferences file. If decryption ever fails, the user is treated as logged out.
- Networking uses `HttpURLConnection` and `org.json`, both built into Android. `INTERNET` and cleartext HTTP are already in your manifest.
- `AuthRepository.session` is a `StateFlow<Session?>`. `MainActivity` shows the auth screens when it is `null` and the real app when it isn't. The session survives app restarts.
- I added a small **Log out** row in Profile. Without it you couldn't get back to the login screen to test.

---

## 1. New files

Create the two new packages first: in Android Studio, right-click `com.sifat.pingpong` → **New → Package** → `data.auth`, then again for `ui.auth`.

### 1.1 NEW FILE `app/src/main/java/com/sifat/pingpong/data/auth/SessionStore.kt`

```kotlin
package com.sifat.pingpong.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Everything we keep about the logged-in user/device. */
data class Session(
    val accessToken: String,
    val refreshToken: String,
    val accessTokenExpiresAtMillis: Long,
    val deviceId: Int,
    val userId: Int,
    val username: String,
    val name: String,
    val profilePicture: String?,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("accessToken", accessToken)
        .put("refreshToken", refreshToken)
        .put("accessTokenExpiresAtMillis", accessTokenExpiresAtMillis)
        .put("deviceId", deviceId)
        .put("userId", userId)
        .put("username", username)
        .put("name", name)
        .put("profilePicture", profilePicture ?: JSONObject.NULL)

    /** Never print the tokens by accident (logs, crash reports). */
    override fun toString() = "Session(userId=$userId, deviceId=$deviceId)"

    companion object {
        fun fromJson(json: JSONObject) = Session(
            accessToken = json.getString("accessToken"),
            refreshToken = json.getString("refreshToken"),
            accessTokenExpiresAtMillis = json.getLong("accessTokenExpiresAtMillis"),
            deviceId = json.getInt("deviceId"),
            userId = json.getInt("userId"),
            username = json.getString("username"),
            name = json.getString("name"),
            profilePicture = if (json.isNull("profilePicture")) null else json.getString("profilePicture"),
        )
    }
}

/**
 * Stores the [Session] encrypted (AES-256-GCM). The key lives in the Android Keystore and can't be
 * exported, so the file in SharedPreferences is useless without this device's hardware/OS keystore.
 */
class SessionStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Returns null when nothing is stored or it can't be decrypted (then it is wiped). */
    fun load(): Session? {
        val blob = prefs.getString(KEY_SESSION, null) ?: return null
        return try {
            Session.fromJson(JSONObject(decrypt(blob)))
        } catch (e: Exception) {
            // Keystore key lost/invalidated, corrupted data, etc. -> treat as logged out.
            clear()
            null
        }
    }

    fun save(session: Session) {
        val blob = encrypt(session.toJson().toString())
        prefs.edit().putString(KEY_SESSION, blob).commit()
    }

    fun clear() {
        prefs.edit().remove(KEY_SESSION).commit()
    }

    // ---------- crypto ----------

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv // 12 random bytes generated by the Keystore
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(blob: String): String {
        val all = Base64.decode(blob, Base64.NO_WRAP)
        val iv = all.copyOfRange(0, IV_SIZE)
        val encrypted = all.copyOfRange(IV_SIZE, all.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private companion object {
        const val PREFS_NAME = "pingpong_secure" // file = pingpong_secure.xml (excluded from backups, see backup_rules.xml)
        const val KEY_SESSION = "session"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "pingpong_session_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}
```

### 1.2 NEW FILE `app/src/main/java/com/sifat/pingpong/data/auth/AuthApi.kt`

```kotlin
package com.sifat.pingpong.data.auth

import com.sifat.pingpong.config.AppConfig
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Raw HTTP result. [body] is null when the server sent something that isn't JSON. */
internal class ApiResponse(val status: Int, val body: JSONObject?) {
    val isSuccess: Boolean get() = status in 200..299
}

/** Thin wrappers around the backend's /auth routes. Blocking: call from Dispatchers.IO only. */
internal object AuthApi {

    @Throws(IOException::class)
    fun register(username: String, name: String, email: String, password: String): ApiResponse =
        post(
            "/auth/register",
            JSONObject()
                .put("username", username)
                .put("name", name)
                .put("email", email)
                .put("password", password)
        )

    @Throws(IOException::class)
    fun login(
        identity: String,
        password: String,
        deviceName: String,
        platform: String,
        fcmToken: String,
        publicKey: String,
    ): ApiResponse =
        post(
            "/auth/login",
            JSONObject()
                .put("identity", identity)
                .put("password", password)
                .put("device_name", deviceName)
                .put("platform", platform)
                .put("fcm_token", fcmToken)
                .put("public_key", publicKey)
        )

    @Throws(IOException::class)
    fun logout(refreshToken: String, accessToken: String): ApiResponse =
        post("/auth/logout", JSONObject().put("refresh_token", refreshToken), bearer = accessToken)

    @Throws(IOException::class)
    private fun post(path: String, body: JSONObject, bearer: String? = null): ApiResponse {
        val conn = URL(AppConfig.BASE_URL + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            if (bearer != null) conn.setRequestProperty("Authorization", "Bearer $bearer")

            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = try {
                JSONObject(text)
            } catch (e: JSONException) {
                null
            }
            return ApiResponse(status, json)
        } finally {
            conn.disconnect()
        }
    }
}
```

### 1.3 NEW FILE `app/src/main/java/com/sifat/pingpong/data/auth/AuthRepository.kt`

```kotlin
package com.sifat.pingpong.data.auth

import android.content.Context
import android.os.Build
import com.sifat.pingpong.firebase.FcmTokenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import kotlin.coroutines.resume

sealed interface AuthResult {
    data object Success : AuthResult

    /**
     * [fieldErrors] maps a backend field name ("username", "password"...) to its first message.
     */
    data class Failure(
        val message: String,
        val fieldErrors: Map<String, String> = emptyMap(),
    ) : AuthResult {
        /** Text for the red banner: anything that isn't shown under a field on the current screen. */
        fun bannerFor(shownFields: Set<String>): String? {
            val unshown = fieldErrors.filterKeys { it !in shownFields }
            return when {
                unshown.isNotEmpty() -> unshown.values.first()
                fieldErrors.isEmpty() -> message
                else -> null
            }
        }
    }
}

/**
 * Single place that talks to /auth and owns the logged-in [Session].
 * Call [init] once (MainActivity.onCreate) before reading [session].
 */
object AuthRepository {

    // Own scope: a request keeps running (and the session still gets saved) even if the screen
    // that started it is destroyed by a rotation.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var store: SessionStore
    private val _session = MutableStateFlow<Session?>(null)

    /** null = logged out. */
    val session: StateFlow<Session?> = _session.asStateFlow()

    fun init(context: Context) {
        if (::store.isInitialized) return
        store = SessionStore(context.applicationContext)
        _session.value = store.load()
    }

    suspend fun register(username: String, name: String, email: String, password: String): AuthResult =
        scope.async { doRegister(username, name, email, password) }.await()

    suspend fun login(identity: String, password: String): AuthResult =
        scope.async { doLogin(identity, password) }.await()

    /** Best-effort server logout, then always wipes the local session. */
    suspend fun logout() {
        scope.async {
            val current = _session.value
            if (current != null) {
                try {
                    // TODO(auth): once token refresh exists, refresh an expired access token first.
                    AuthApi.logout(refreshToken = current.refreshToken, accessToken = current.accessToken)
                } catch (_: IOException) {
                    // offline: still log out locally
                }
            }
            store.clear()
            _session.value = null
        }.await()
    }

    // ---------------------------------------------------------------------------------------

    private fun doRegister(username: String, name: String, email: String, password: String): AuthResult {
        val response = try {
            AuthApi.register(username, name, email, password)
        } catch (e: IOException) {
            return networkFailure()
        }
        return if (response.isSuccess) AuthResult.Success else response.toFailure()
    }

    private suspend fun doLogin(identity: String, password: String): AuthResult {
        val fcmToken = awaitFcmToken()?.trim()
        if (fcmToken.isNullOrEmpty()) {
            return AuthResult.Failure(
                "Couldn't get a push-notification token. Check your internet connection and " +
                        "Google Play services, then try again."
            )
        }

        val response = try {
            AuthApi.login(
                identity = identity,
                password = password,
                deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(100),
                platform = "android",
                fcmToken = fcmToken,
                publicKey = newDevicePublicKey(),
            )
        } catch (e: IOException) {
            return networkFailure()
        }
        if (!response.isSuccess) return response.toFailure()

        val parsed = try {
            response.body?.optJSONObject("data")?.toSession()
        } catch (e: JSONException) {
            null
        }
        val session = parsed ?: return AuthResult.Failure("The server sent an unexpected response.")

        try {
            store.save(session)
        } catch (e: Exception) {
            return AuthResult.Failure("Couldn't store your login securely on this device.")
        }
        _session.value = session
        return AuthResult.Success
    }

    private suspend fun awaitFcmToken(): String? = suspendCancellableCoroutine { cont ->
        FcmTokenHelper.fetchToken { token -> cont.resume(token) }
    }

    /**
     * TODO(libsodium): PLACEHOLDER. The backend requires a device public key (max 64 chars), but the
     * app has no libsodium yet. Replace this with the real crypto_box public key of a keypair
     * generated once per device (keep the private key in the Keystore). Until then this value is
     * random and can NOT be used to encrypt messages for this device.
     */
    private fun newDevicePublicKey(): String {
        val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) } // 64 hex chars
    }

    private fun networkFailure() = AuthResult.Failure(
        "Can't reach the server. Check your internet connection and the API_BASE_URL in env.properties."
    )

    private fun ApiResponse.toFailure(): AuthResult.Failure {
        val error = body?.optJSONObject("error")
        val message = error?.optString("message")?.takeIf { it.isNotBlank() }
            ?: body?.optString("message")?.takeIf { it.isNotBlank() }
            ?: "Something went wrong (error $status). Please try again."

        val fields = mutableMapOf<String, String>()
        val details = error?.optJSONObject("details")
        details?.keys()?.forEach { key ->
            val first = details.optJSONArray(key)?.optString(0)?.takeIf { it.isNotBlank() }
            if (first != null) fields[key] = first
        }
        return AuthResult.Failure(message, fields)
    }

    private fun JSONObject.toSession() = Session(
        accessToken = getString("accessToken"),
        refreshToken = getString("refreshToken"),
        accessTokenExpiresAtMillis = System.currentTimeMillis() + getLong("accessTokenExpiresInSeconds") * 1000,
        deviceId = getInt("device_id"),
        userId = getInt("user_id"),
        username = getString("username"),
        name = getString("user_name"),
        profilePicture = if (isNull("user_profile_picture")) null else getString("user_profile_picture"),
    )
}
```

### 1.4 NEW FILE `app/src/main/java/com/sifat/pingpong/ui/auth/AuthComponents.kt`

```kotlin
package com.sifat.pingpong.ui.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.ui.theme.PingPongOrange

/** Shared page layout for the login/register screens: themed background, brand header, scrolling. */
@Composable
internal fun AuthScaffold(
    title: String,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .background(cs.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
    ) {
        Spacer(Modifier.height(48.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(PingPongOrange)) // the "ping-pong ball"
            Spacer(Modifier.width(10.dp))
            Text(
                "PingPong",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = cs.primary
            )
        }
        Spacer(Modifier.height(32.dp))
        Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
        Spacer(Modifier.height(28.dp))
        content()
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
internal fun AuthTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    helper: String? = null,
    enabled: Boolean = true,
    isPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
    imeAction: ImeAction = ImeAction.Next,
    onDone: () -> Unit = {},
) {
    var passwordVisible by remember { mutableStateOf(false) }
    val supporting = error ?: helper

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = error != null,
        supportingText = if (supporting != null) {
            { Text(supporting) }
        } else null,
        visualTransformation =
            if (isPassword && !passwordVisible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (isPassword) {
            {
                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                    Icon(
                        imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (passwordVisible) "Hide password" else "Show password"
                    )
                }
            }
        } else null,
        shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (isPassword) KeyboardType.Password else keyboardType,
            capitalization = capitalization,
            imeAction = imeAction
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() })
    )
}

@Composable
internal fun MessageBanner(text: String, isError: Boolean) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (isError) cs.errorContainer else cs.primaryContainer
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = if (isError) cs.onErrorContainer else cs.onPrimaryContainer
        )
    }
}

@Composable
internal fun SubmitButton(text: String, loading: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = !loading,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(26.dp)
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary
            )
        } else {
            Text(text, fontWeight = FontWeight.SemiBold)
        }
    }
}
```

### 1.5 NEW FILE `app/src/main/java/com/sifat/pingpong/ui/auth/LoginScreen.kt`

```kotlin
package com.sifat.pingpong.ui.auth

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.auth.AuthResult
import kotlinx.coroutines.launch

@Composable
fun LoginScreen(
    initialIdentity: String,
    notice: String?,
    onGoToRegister: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var identity by rememberSaveable(initialIdentity) { mutableStateOf(initialIdentity) }
    var password by remember { mutableStateOf("") } // deliberately not saved across rotation
    var loading by remember { mutableStateOf(false) }
    var identityError by remember { mutableStateOf<String?>(null) }
    var passwordError by remember { mutableStateOf<String?>(null) }
    var banner by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (loading) return
        // usernames and emails are stored lowercase on the backend
        val id = identity.trim().removePrefix("@").lowercase()
        identityError = when {
            id.isEmpty() -> "Enter your email or username"
            id.length > 254 -> "That's too long"
            else -> null
        }
        passwordError = when {
            password.isEmpty() -> "Enter your password"
            password.length > 50 -> "Password is too long"
            else -> null
        }
        banner = null
        if (identityError != null || passwordError != null) return

        focus.clearFocus()
        loading = true
        scope.launch {
            when (val result = AuthRepository.login(id, password)) {
                AuthResult.Success -> Unit // session flips -> MainActivity switches to the main app
                is AuthResult.Failure -> {
                    identityError = result.fieldErrors["identity"]
                    passwordError = result.fieldErrors["password"]
                    banner = result.bannerFor(setOf("identity", "password"))
                }
            }
            loading = false
        }
    }

    AuthScaffold(title = "Welcome back", subtitle = "Log in to continue chatting.") {
        if (notice != null && banner == null) {
            MessageBanner(notice, isError = false)
            Spacer(Modifier.height(16.dp))
        }
        banner?.let {
            MessageBanner(it, isError = true)
            Spacer(Modifier.height(16.dp))
        }

        AuthTextField(
            value = identity,
            onValueChange = { identity = it; identityError = null },
            label = "Email or username",
            error = identityError,
            enabled = !loading,
            keyboardType = KeyboardType.Email,
        )
        Spacer(Modifier.height(12.dp))
        AuthTextField(
            value = password,
            onValueChange = { password = it; passwordError = null },
            label = "Password",
            error = passwordError,
            enabled = !loading,
            isPassword = true,
            imeAction = ImeAction.Done,
            onDone = { submit() },
        )
        Spacer(Modifier.height(24.dp))
        SubmitButton(text = "Log in", loading = loading, onClick = { submit() })

        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("New here?", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onGoToRegister, enabled = !loading) { Text("Create an account") }
        }
    }
}
```

### 1.6 NEW FILE `app/src/main/java/com/sifat/pingpong/ui/auth/RegisterScreen.kt`

```kotlin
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
```

### 1.7 NEW FILE `app/src/main/java/com/sifat/pingpong/ui/auth/AuthFlow.kt`

```kotlin
package com.sifat.pingpong.ui.auth

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/** What a logged-out user sees: login <-> register. */
@Composable
fun AuthFlow() {
    var showRegister by rememberSaveable { mutableStateOf(false) }
    var prefillIdentity by rememberSaveable { mutableStateOf("") }
    var notice by rememberSaveable { mutableStateOf<String?>(null) }

    BackHandler(enabled = showRegister) { showRegister = false }

    // themed background behind the cross-fade (same trick as PingPongApp)
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        AnimatedContent(
            targetState = showRegister,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
            label = "auth"
        ) { registering ->
            if (registering) {
                RegisterScreen(
                    onBackToLogin = { showRegister = false },
                    onRegistered = { username ->
                        prefillIdentity = username
                        notice = "Account created. Log in to continue."
                        showRegister = false
                    }
                )
            } else {
                LoginScreen(
                    initialIdentity = prefillIdentity,
                    notice = notice,
                    onGoToRegister = {
                        notice = null
                        showRegister = true
                    }
                )
            }
        }
    }
}
```

---

## 2. Edit existing files

### 2.1 EDIT `app/src/main/java/com/sifat/pingpong/MainActivity.kt`

**Edit A, imports.** In the import block (lines 3-20), add these three lines anywhere, for example right after `import androidx.compose.runtime.DisposableEffect` (line 13) and right before `import com.sifat.pingpong.ui.PingPongApp` (line 19):

```kotlin
import androidx.compose.runtime.collectAsState
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.ui.auth.AuthFlow
```

**Edit B, initialise the session.** Inside `onCreate`, around line 29:

```kotlin
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        AuthRepository.init(applicationContext)   // <-- ADD this line

        setContent {
```

**Edit C, gate the app.** Around lines 53-58, replace this block:

```kotlin
            PingPongTheme(darkTheme = darkTheme) {
                PingPongApp(
                    darkTheme = darkTheme,
                    onDarkThemeChange = { darkTheme = it }
                )
            }
```

with:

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

(`getValue` is already imported, so `by` works.)

### 2.2 EDIT `app/src/main/java/com/sifat/pingpong/ui/profile/ProfileScreen.kt`

**Edit A, imports.** Add:

```kotlin
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.runtime.rememberCoroutineScope
import com.sifat.pingpong.data.auth.AuthRepository
import kotlinx.coroutines.launch
```

Put the first two next to the existing `...automirrored.filled.KeyboardArrowRight` and `androidx.compose.runtime.remember` imports. Put the last two next to `import com.sifat.pingpong.firebase.FcmTokenHelper`.

**Edit B, scope.** Directly under `val context = LocalContext.current` at the top of `ProfileScreen`:

```kotlin
    val context = LocalContext.current
    val scope = rememberCoroutineScope()   // <-- ADD this line
    val cs = MaterialTheme.colorScheme
```

**Edit C, log out row.** Find the end of the Appearance card and the start of the debug block. Insert the new block between them:

```kotlin
                trailing = { Switch(checked = darkTheme, onCheckedChange = onDarkThemeChange) }
            )
        }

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

        if (isDebuggable) {
            Spacer(Modifier.height(20.dp))
            SectionLabel("Developer")
```

### 2.3 EDIT `app/src/main/res/xml/backup_rules.xml`

Replace the whole file with the version below. It keeps the encrypted session file out of Auto Backup, because the Keystore key is never restored, so a restored file would be useless anyway.

```xml
<?xml version="1.0" encoding="utf-8"?>
<full-backup-content>
    <exclude domain="sharedpref" path="pingpong_secure.xml" />
</full-backup-content>
```

### 2.4 EDIT `app/src/main/res/xml/data_extraction_rules.xml`

Replace the whole file with:

```xml
<?xml version="1.0" encoding="utf-8"?>
<data-extraction-rules>
    <cloud-backup>
        <exclude domain="sharedpref" path="pingpong_secure.xml" />
    </cloud-backup>
    <device-transfer>
        <exclude domain="sharedpref" path="pingpong_secure.xml" />
    </device-transfer>
</data-extraction-rules>
```

No changes are needed to `AndroidManifest.xml` (it already has `INTERNET` and cleartext traffic), `libs.versions.toml` or `build.gradle.kts`.

---

## 3. How to test

1. Start the backend and check `env.properties` (for the emulator, `API_BASE_URL=http://10.0.2.2:3000`).
2. Run the app. You should see only the **Login** screen. Tap **Create an account** and register. You are sent back to Login with the username pre-filled.
3. Log in. You land in the normal app with the dummy data. Kill and reopen the app, and you should still be logged in.
4. Profile → **Log out** returns you to Login.
5. In Device Explorer, `data/data/com.sifat.pingpong/shared_prefs/pingpong_secure.xml` should hold only an unreadable Base64 blob.

## 4. Things to know

- **FCM token:** the emulator must be a *Google Play* image, and `app/google-services.json` must exist. Otherwise login shows "Couldn't get a push-notification token". Also, the backend's zod schema caps `fcm_token` at 170 characters. Real tokens are around 163, so this is fine, but it's tight.
- **Placeholder `public_key`:** replace `newDevicePublicKey()` in `AuthRepository.kt` when you add libsodium.
- **Not done yet:** the 15-minute access token isn't refreshed automatically. The session stores `refreshToken` and `accessTokenExpiresAtMillis`, so a refresh helper for `POST /auth/refresh-token` can slot in next. The best-effort logout call may fail with 401 after the access token expires, but it still logs out locally.
- **Profile screen:** it still shows the dummy "Your Name" and "@username". I left it alone as requested, but `AuthRepository.session.value` already holds the real name and username when you want to wire them in.
- **Build error:** if you see `Unresolved reference: kotlinx.coroutines`, add `org.jetbrains.kotlinx:kotlinx-coroutines-android` to the catalog. I expect it to resolve through Compose and lifecycle already.