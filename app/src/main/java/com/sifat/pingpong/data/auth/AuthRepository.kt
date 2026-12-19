package com.sifat.pingpong.data.auth

import android.content.Context
import android.os.Build
import android.util.Log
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

    private const val TAG = "PingPongAuth"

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
            Log.e(TAG, "register failed", e)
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
            Log.e(TAG, "login failed", e)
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