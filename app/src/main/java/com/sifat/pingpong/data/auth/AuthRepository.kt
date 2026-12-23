package com.sifat.pingpong.data.auth

import android.content.Context
import android.os.Build
import android.util.Log
import com.sifat.pingpong.data.local.LocalDatabase
import com.sifat.pingpong.data.chat.ConversationSync   // <-- ADD
import com.sifat.pingpong.data.chat.ConversationInfoParser
import com.sifat.pingpong.data.chat.MessageRepository
import com.sifat.pingpong.data.crypto.CryptoManager
import com.sifat.pingpong.data.device.DeviceRepository
import com.sifat.pingpong.firebase.FcmTokenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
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

// ===== ADD FROM HERE =====
/** Outcome of [AuthRepository.refreshAccessToken]. */
internal enum class RefreshResult {
    REFRESHED,      // the session now holds a fresh access token
    SESSION_ENDED,  // refresh token rejected (or no session): user was logged out locally
    FAILED,         // network / server problem: session kept, try again later
}
// ===== ADD UNTIL HERE =====

/**
 * Single place that talks to /auth and owns the logged-in [Session].
 * Call [init] once (MainActivity.onCreate) before reading [session].
 */
object AuthRepository {

    private const val TAG = "PingPongAuth"

    // Own scope: a request keeps running (and the session still gets saved) even if the screen
    // that started it is destroyed by a rotation.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var store: SessionStore
    private val _session = MutableStateFlow<Session?>(null)

    /** null = logged out. */
    val session: StateFlow<Session?> = _session.asStateFlow()

    // Only ONE refresh at a time: the backend revokes the device if a refresh token is used twice.
    private val refreshMutex = Mutex()

    // ===== ADD FROM HERE =====
    private val _sessionEnded = MutableStateFlow(false)

    /** true = the server rejected our refresh token; the UI must tell the user, then call [acknowledgeSessionEnded]. */
    val sessionEnded: StateFlow<Boolean> = _sessionEnded.asStateFlow()

    /** Called when the user taps OK on the "Session ended" dialog: now the real local logout happens. */
    fun acknowledgeSessionEnded() {
        CryptoManager.clearKeys()
        _session.value = null          // MainActivity switches to the login screen, the websocket disconnects
        _sessionEnded.value = false
    }
    // ===== ADD UNTIL HERE =====

    fun init(context: Context) {
        if (::store.isInitialized) return
        val app = context.applicationContext
        store = SessionStore(app)
        CryptoManager.init(app)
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
                    // refreshes an expired access token first and retries once (see callWithAuth)
                    callWithAuth { s ->
                        AuthApi.logout(refreshToken = s.refreshToken, accessToken = s.accessToken)
                    }
                } catch (_: IOException) {
                    // offline: still log out locally
                }
            }
            store.clear()
            CryptoManager.clearKeys()
            _session.value = null
        }.await()
    }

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

    // ===== ADD FROM HERE =====

    /**
     * Runs an authenticated HTTP call. If the server answers 401 (access token expired), the token
     * is refreshed once and the call is repeated with the new session.
     *
     * [call] is blocking and may be invoked twice, so read tokens from the [Session] it receives
     * (never from outside variables). Returns null when nobody is logged in.
     * Throws IOException like the underlying call.
     */
    internal suspend fun callWithAuth(call: (Session) -> ApiResponse): ApiResponse? {
        val first = _session.value ?: return null
        val response = withContext(Dispatchers.IO) { call(first) }
        if (response.status != 401) return response

        if (refreshAccessToken(first.accessToken) != RefreshResult.REFRESHED) return response
        val second = _session.value ?: return response
        return withContext(Dispatchers.IO) { call(second) }
    }

    /**
     * Exchanges the refresh token for a new access + refresh token and saves them.
     *
     * [staleAccessToken] = the access token that just failed/expired. If the session already holds
     * a different one, someone else refreshed while we waited, so nothing more is needed.
     */
    internal suspend fun refreshAccessToken(staleAccessToken: String?): RefreshResult =
        refreshMutex.withLock {
            withContext(Dispatchers.IO) { doRefresh(staleAccessToken) }
        }

    /** Blocking. Only called while holding [refreshMutex], on Dispatchers.IO. */
    private fun doRefresh(staleAccessToken: String?): RefreshResult {
        // the refresh token is already dead and the dialog is showing: never send it again
        if (_sessionEnded.value) return RefreshResult.SESSION_ENDED
        val current = _session.value ?: return RefreshResult.SESSION_ENDED
        if (staleAccessToken != null && current.accessToken != staleAccessToken) {
            return RefreshResult.REFRESHED
        }

        val response = try {
            AuthApi.refreshToken(current.refreshToken)
        } catch (e: IOException) {
            Log.w(TAG, "Token refresh failed (network)", e)
            return RefreshResult.FAILED
        }

        if (response.isSuccess) {
            val data = response.body?.optJSONObject("data")
            val newAccess = data?.optString("accessToken")?.takeIf { it.isNotBlank() }
            val newRefresh = data?.optString("refreshToken")?.takeIf { it.isNotBlank() }
            val expiresIn = data?.optLong("accessTokenExpiresInSeconds", 0L) ?: 0L
            if (newAccess == null || newRefresh == null || expiresIn <= 0L) {
                Log.w(TAG, "Token refresh: unexpected response")
                return RefreshResult.FAILED
            }
            val updated = current.copy(
                accessToken = newAccess,
                refreshToken = newRefresh,
                accessTokenExpiresAtMillis = System.currentTimeMillis() + expiresIn * 1000,
            )
            try {
                store.save(updated)
            } catch (e: Exception) {
                // The old refresh token is already used up on the server, so keep the new one in
                // memory at least. Worst case the user logs in again after the app is killed.
                Log.e(TAG, "Couldn't store the refreshed session", e)
            }
            _session.value = updated
            Log.d(TAG, "Access token refreshed")
            return RefreshResult.REFRESHED
        }

        if (response.status == 401) {
            // refresh token invalid / expired / reused, or this device was logged out.
            // The saved session is useless now, so wipe it from disk, but keep the in-memory one until
            // the user has seen the "Session ended" dialog (see acknowledgeSessionEnded).
            Log.w(TAG, "Refresh token rejected (401): session ended")
            store.clear()
            _sessionEnded.value = true
            return RefreshResult.SESSION_ENDED
        }

        Log.w(TAG, "Token refresh failed (status ${response.status})")
        return RefreshResult.FAILED
    }

    // ===== ADD UNTIL HERE =====

    // ---------------------------------------------------------------------------------------

    private fun doRegister(username: String, name: String, email: String, password: String): AuthResult {
        val response = try {
            AuthApi.register(username, name, email, password)
        } catch (e: IOException) {
            Log.e(TAG, "register failed", e)
            return networkFailure()
        }
        return if (response.isSuccess) AuthResult.Success else response.toFailure()
    }

    private suspend fun doLogin(identity: String, password: String): AuthResult {
        // Fetch FCM token (bounded) in parallel with native libsodium loading + keypair generation.
        val (fcmToken, keyPair) = coroutineScope {
            val tokenDeferred = async { withTimeoutOrNull(10_000L) { awaitFcmToken() }?.trim() }
            val keyPairDeferred = async { CryptoManager.generateKeyPair() }
            tokenDeferred.await() to keyPairDeferred.await()
        }
        if (fcmToken.isNullOrEmpty()) {
            keyPair.clear()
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
                publicKey = keyPair.publicKeyBase64,
            )
        } catch (e: IOException) {
            keyPair.clear()
            Log.e(TAG, "login failed", e)
            return networkFailure()
        }
        if (!response.isSuccess) {
            keyPair.clear()
            return response.toFailure()
        }

        val parsed = try {
            response.body?.optJSONObject("data")?.toSession()
        } catch (e: JSONException) {
            null
        }
        val session = parsed ?: run {
            keyPair.clear()
            return AuthResult.Failure("The server sent an unexpected response.")
        }

        try {
            CryptoManager.persistKeyPair(keyPair)
            store.save(session)
        } catch (e: Exception) {
            return AuthResult.Failure("Couldn't store your login securely on this device.")
        } finally {
            keyPair.clear()
        }

        // ===== ADD FROM HERE =====
        // Local database: kept for the same account, wiped and recreated for a different one.
        // It runs BEFORE the session flips, so the database is ready when the main app appears.
        try {
            LocalDatabase.ensureForUser(session.userId, session.deviceId)
        } catch (e: Exception) {
            // Not fatal (the server login worked). It is retried when the database is needed next.
            Log.e(TAG, "Couldn't prepare the local database", e)
        }
        // ===== ADD UNTIL HERE =====

        // devices of my contacts + my other devices (from login response)
        try {
            val data = response.body?.optJSONObject("data")
            val contacts = data?.optJSONArray("conversationParticipantsDevices")
            val own = data?.optJSONArray("otherDevices")
            if (contacts != null && own != null) {
                DeviceRepository.saveSnapshot(
                    ConversationInfoParser.devices(contacts) + ConversationInfoParser.devices(own)
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't save the devices", e)
        }

        _session.value = session

        // Sync all conversations + members + user profiles asynchronously after switching to the
        // main app so login navigation is immediate.
        scope.launch {
            if (ConversationSync.syncAfterLogin(session)) {
                MessageRepository.syncAllPending()
            } else {
                Log.w(TAG, "Conversations were not synced at login")
            }
        }
        return AuthResult.Success
    }

    /**
     * Saves and activates a session created by history transfer (Connect Device), after the
     * transferred SQLite database has already been validated and installed.
     * Triggers conversation sync, pending message sync, and profile refresh in the background.
     */
    internal suspend fun installTransferredSession(session: Session) {
        refreshMutex.withLock {
            store.save(session)
            _sessionEnded.value = false
            _session.value = session
        }
        com.sifat.pingpong.data.local.LocalChatStore.notifyChanged()
        scope.launch {
            try {
                com.sifat.pingpong.data.profile.UserProfileRepository.load(session.userId)
            } catch (e: Exception) {
                Log.w(TAG, "Profile refresh after history transfer failed", e)
            }
            if (ConversationSync.syncAfterLogin(session)) {
                MessageRepository.syncAllPending()
            } else {
                Log.w(TAG, "Conversations were not synced after history transfer")
            }
        }
    }

    internal suspend fun fetchFcmToken(timeoutMs: Long = 10_000L): String? =
        withTimeoutOrNull(timeoutMs) { awaitFcmToken() }?.trim()

    private suspend fun awaitFcmToken(): String? = suspendCancellableCoroutine { cont ->
        FcmTokenHelper.fetchToken { token -> cont.resume(token) }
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