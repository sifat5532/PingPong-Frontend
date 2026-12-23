package com.sifat.pingpong.data.history

import android.content.Context
import android.os.Build
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.auth.Session
import com.sifat.pingpong.data.crypto.CryptoManager
import com.sifat.pingpong.data.local.LocalDatabase
import com.sifat.pingpong.data.ws.WebSocketManager
import com.sifat.pingpong.data.ws.WsEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.IOException

sealed interface ConnectDeviceState {
    data object Idle : ConnectDeviceState
    data object GeneratingCode : ConnectDeviceState
    data class CodeReady(val transferCode: String, val generatedAtMillis: Long) : ConnectDeviceState
    data object Sending : ConnectDeviceState
    data class Error(val message: String) : ConnectDeviceState
}

sealed interface HistoryReceiveResult {
    data object Success : HistoryReceiveResult
    data class Failure(val message: String) : HistoryReceiveResult
}

/**
 * Coordinates both sides of device linking / encrypted SQLite history transfer:
 *  - Device A (logged in): requests `/history/get-transfer-code`, listens for WebSocket triggers
 *    `history:send` and `history:sendSuccessful`, snapshots + encrypts + uploads the SQLite DB to
 *    `/history/upload-data/:uploadId`, and raises [showSuccessModal].
 *  - Device B (logged out): posts to `/history/get-data/:transfer_code`, decrypts and validates
 *    the transferred SQLite DB, installs it, persists the new keypair + session, and enters the app.
 */
object HistoryTransferManager {

    private const val TAG = "PingPongHistory"
    const val EVENT_SEND = "history:send"
    const val EVENT_SEND_SUCCESSFUL = "history:sendSuccessful"
    const val CODE_COOLDOWN_MS = 2 * 60 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendMutex = Mutex()

    private lateinit var appContext: Context
    private var started = false

    private val _state = MutableStateFlow<ConnectDeviceState>(ConnectDeviceState.Idle)
    val state: StateFlow<ConnectDeviceState> = _state.asStateFlow()

    private val _showSuccessModal = MutableStateFlow(false)
    val showSuccessModal: StateFlow<Boolean> = _showSuccessModal.asStateFlow()

    private val _lastCodeGeneratedAt = MutableStateFlow(0L)
    val lastCodeGeneratedAt: StateFlow<Long> = _lastCodeGeneratedAt.asStateFlow()

    /** Call once in MainActivity.onCreate, BEFORE WebSocketManager.start(). */
    fun start(context: Context) {
        synchronized(this) {
            appContext = context.applicationContext
            if (started) return
            started = true
        }
        scope.launch {
            WebSocketManager.events.collect { handleWsEvent(it) }
        }
        scope.launch {
            AuthRepository.session.collect { session ->
                if (session == null) resetState()
            }
        }
    }

    fun dismissSuccessModal() {
        _showSuccessModal.value = false
        _state.value = ConnectDeviceState.Idle
    }

    fun clearError() {
        if (_state.value is ConnectDeviceState.Error) {
            _state.value = ConnectDeviceState.Idle
        }
    }

    private fun resetState() {
        _state.value = ConnectDeviceState.Idle
        _showSuccessModal.value = false
        _lastCodeGeneratedAt.value = 0L
    }

    // ---------------------------------------------------------------------------------------
    // Device A: Generate transfer code & handle upload trigger
    // ---------------------------------------------------------------------------------------

    /** Calls POST /history/get-transfer-code and updates [state]. */
    fun requestTransferCode() {
        if (_state.value is ConnectDeviceState.GeneratingCode || _state.value is ConnectDeviceState.Sending) {
            return
        }
        _state.value = ConnectDeviceState.GeneratingCode
        scope.launch {
            val response = try {
                AuthRepository.callWithAuth { HistoryApi.getTransferCode(it.accessToken) }
            } catch (e: IOException) {
                Log.e(TAG, "get-transfer-code failed (network)", e)
                _state.value = ConnectDeviceState.Error(
                    "Can't reach the server. Check your internet connection and try again."
                )
                return@launch
            }

            if (response == null) {
                _state.value = ConnectDeviceState.Error("You are logged out. Please log in again.")
                return@launch
            }

            if (!response.isSuccess) {
                _state.value = ConnectDeviceState.Error(
                    HistoryApi.extractErrorMessage(response.body, response.status)
                )
                return@launch
            }

            // Backend returns { user_id, device_id, transfer_code } at the top level.
            val code = response.body?.optString("transfer_code")?.takeIf { it.isNotBlank() }
                ?: response.body?.optJSONObject("data")?.optString("transfer_code")?.takeIf { it.isNotBlank() }
            if (code == null) {
                _state.value = ConnectDeviceState.Error("The server didn't return a transfer code.")
                return@launch
            }

            val now = System.currentTimeMillis()
            _lastCodeGeneratedAt.value = now
            _state.value = ConnectDeviceState.CodeReady(transferCode = code, generatedAtMillis = now)
        }
    }

    private suspend fun handleWsEvent(event: WsEvent) {
        when (event.event) {
            EVENT_SEND -> {
                val data = event.data ?: return
                val uploadId = data.optString("uploadId").takeIf { it.isNotBlank() } ?: return
                val publicKey = data.optString("public_key").takeIf { it.isNotBlank() } ?: return
                Log.d(TAG, "Received $EVENT_SEND trigger")
                scope.launch {
                    sendHistorySnapshot(uploadId, publicKey)
                    if (event.ackId != null) WebSocketManager.ack(event.ackId)
                }
            }
            EVENT_SEND_SUCCESSFUL -> {
                Log.d(TAG, "Received $EVENT_SEND_SUCCESSFUL trigger")
                _state.value = ConnectDeviceState.Idle
                _showSuccessModal.value = true
                if (event.ackId != null) WebSocketManager.ack(event.ackId)
            }
        }
    }

    private suspend fun sendHistorySnapshot(uploadId: String, recipientPublicKey: String) {
        sendMutex.withLock {
            if (AuthRepository.session.value == null) return
            _state.value = ConnectDeviceState.Sending

            val dir = File(appContext.cacheDir, "history_transfer").apply { mkdirs() }
            val plainFile = File(dir, "snapshot_$uploadId.db")
            val encryptedFile = File(dir, "snapshot_$uploadId.enc")
            try {
                LocalDatabase.exportSnapshot(plainFile)
                HistoryCrypto.encryptFile(plainFile, encryptedFile, recipientPublicKey)

                val response = AuthRepository.callWithAuth { session ->
                    HistoryApi.uploadData(uploadId, encryptedFile, session.accessToken)
                }
                if (response == null) {
                    _state.value = ConnectDeviceState.Error("You were logged out before the transfer completed.")
                    return
                }
                if (!response.isSuccess) {
                    val msg = HistoryApi.extractErrorMessage(response.body, response.status)
                    Log.e(TAG, "History upload failed (${response.status}): $msg")
                    _state.value = ConnectDeviceState.Error("Failed to upload chat history: $msg")
                    return
                }
                Log.d(TAG, "History uploaded successfully for uploadId=$uploadId; waiting for confirmation")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to prepare/upload history snapshot", e)
                _state.value = ConnectDeviceState.Error(
                    e.message?.takeIf { it.isNotBlank() } ?: "Couldn't transfer chat history."
                )
            } finally {
                plainFile.delete()
                encryptedFile.delete()
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Device B: Scan QR code, download, decrypt, install DB & sign in
    // ---------------------------------------------------------------------------------------

    /** Runs in [scope] so configuration changes don't abort a transfer in progress. */
    suspend fun receiveAndConnect(rawTransferCode: String): HistoryReceiveResult =
        scope.async { doReceiveAndConnect(rawTransferCode) }.await()

    private suspend fun doReceiveAndConnect(rawTransferCode: String): HistoryReceiveResult {
        val transferCode = rawTransferCode.trim()
        if (transferCode.isEmpty()) {
            return HistoryReceiveResult.Failure("Invalid QR code.")
        }

        val (fcmToken, keyPair) = coroutineScope {
            val tokenDeferred = async { AuthRepository.fetchFcmToken() }
            val keyPairDeferred = async { CryptoManager.generateKeyPair() }
            tokenDeferred.await() to keyPairDeferred.await()
        }
        if (fcmToken.isNullOrEmpty()) {
            keyPair.clear()
            return HistoryReceiveResult.Failure(
                "Couldn't get a push-notification token. Check your internet connection and Google Play services, then try again."
            )
        }

        val dir = File(appContext.cacheDir, "history_transfer").apply { mkdirs() }
        val tag = System.currentTimeMillis()
        val encryptedFile = File(dir, "incoming_$tag.enc")
        val decryptedDbFile = File(dir, "incoming_$tag.db")

        return try {
            val body = JSONObject()
                .put("device_name", "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(100))
                .put("platform", "android")
                .put("fcm_token", fcmToken)
                .put("public_key", keyPair.publicKeyBase64)

            val download = try {
                HistoryApi.getDataStreamed(transferCode, body, encryptedFile)
            } catch (e: IOException) {
                Log.e(TAG, "get-data failed (network)", e)
                return HistoryReceiveResult.Failure(
                    "Can't reach the server. Check your internet connection and try again."
                )
            }

            val meta = when (download) {
                is HistoryDownloadResult.Failure -> return HistoryReceiveResult.Failure(download.message)
                is HistoryDownloadResult.Success -> download.metadata
            }

            try {
                HistoryCrypto.decryptFile(
                    source = encryptedFile,
                    target = decryptedDbFile,
                    senderPublicKeyBase64 = meta.senderPublicKey,
                    recipientKeyPair = keyPair,
                )
            } catch (e: IOException) {
                Log.e(TAG, "History decryption failed", e)
                return HistoryReceiveResult.Failure(
                    e.message ?: "Couldn't decrypt the transferred history."
                )
            }

            val accountInfo = try {
                LocalDatabase.validateAndInstallSnapshot(
                    source = decryptedDbFile,
                    expectedUserId = meta.userId,
                    newDeviceId = meta.deviceId,
                )
            } catch (e: IOException) {
                Log.e(TAG, "Installing transferred database failed", e)
                return HistoryReceiveResult.Failure(
                    e.message ?: "Couldn't restore the transferred database."
                )
            }

            val session = Session(
                accessToken = meta.accessToken,
                refreshToken = meta.refreshToken,
                accessTokenExpiresAtMillis = System.currentTimeMillis() + meta.accessTokenExpiresInSeconds * 1000L,
                deviceId = meta.deviceId,
                userId = meta.userId,
                username = accountInfo.username,
                name = accountInfo.name,
                profilePicture = accountInfo.profilePicture,
            )

            try {
                CryptoManager.persistKeyPair(keyPair)
                AuthRepository.installTransferredSession(session)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to persist transferred session", e)
                return HistoryReceiveResult.Failure("Couldn't save your login securely on this device.")
            }

            HistoryReceiveResult.Success
        } finally {
            keyPair.clear()
            encryptedFile.delete()
            decryptedDbFile.delete()
        }
    }
}
