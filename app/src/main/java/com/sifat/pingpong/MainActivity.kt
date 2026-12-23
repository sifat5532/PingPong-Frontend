package com.sifat.pingpong

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.call.CallManager
import com.sifat.pingpong.data.call.CallStage
import com.sifat.pingpong.data.chat.ConversationSession
import com.sifat.pingpong.data.chat.ConversationSync   // <-- ADD
import com.sifat.pingpong.data.chat.ConversationInfoRepository   // <-- ADD
import com.sifat.pingpong.data.chat.GroupEvents
import com.sifat.pingpong.data.chat.MessageRepository
import com.sifat.pingpong.data.crypto.CryptoManager
import com.sifat.pingpong.data.device.DeviceRepository
import com.sifat.pingpong.data.history.HistoryTransferManager
import com.sifat.pingpong.data.local.LocalDatabase
import com.sifat.pingpong.data.settings.ThemePreference
import com.sifat.pingpong.data.ws.WebSocketManager
import com.sifat.pingpong.notifications.AppNotifications
import com.sifat.pingpong.notifications.CallNotifications
import com.sifat.pingpong.notifications.MessageNotifications
import com.sifat.pingpong.ui.auth.AuthFlow
import com.sifat.pingpong.ui.PingPongApp
import com.sifat.pingpong.ui.theme.PingPongTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    // One launcher for all runtime permissions, so two requests never collide.
    private val permissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { /* nothing to do yet */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestRuntimePermissionsIfNeeded()
        AuthRepository.init(applicationContext)

        // ===== ADD FROM HERE =====
        LocalDatabase.init(applicationContext)
        // Warm native libsodium + keystore off the main thread; prepare local DB when logged in.
        lifecycleScope.launch(Dispatchers.IO) {
            CryptoManager.warmUp()
            AuthRepository.session.value?.let { s ->
                try {
                    LocalDatabase.ensureForUser(s.userId, s.deviceId)
                    ConversationInfoRepository.retryPending()      // <-- ADD
                } catch (e: Exception) {
                    Log.e("PingPongDb", "Couldn't prepare the local database", e)
                }
            }
        }
        // ===== ADD UNTIL HERE =====

        ConversationSession.start()   // must come BEFORE WebSocketManager.start()
        GroupEvents.start()           // also BEFORE WebSocketManager.start()
        ConversationInfoRepository.start(applicationContext)   // <-- ADD (also BEFORE WebSocketManager.start())
        DeviceRepository.start()                               // <-- ADD
        MessageRepository.start(applicationContext)            // <-- ADD (also BEFORE WebSocketManager.start())
        HistoryTransferManager.start(applicationContext)       // also BEFORE WebSocketManager.start()
        CallManager.start(applicationContext)                  // also BEFORE WebSocketManager.start()
        WebSocketManager.start()

        // show the call above the lock screen, only while there is a call
        lifecycleScope.launch {
            CallManager.state.collect { call ->
                val inCall = call != null && call.stage != CallStage.ENDED
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    setShowWhenLocked(inCall)
                    setTurnScreenOn(inCall)
                }
                // video call: don't let the screen sleep
                if (inCall && call?.isVideo == true) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        handleNotificationIntent(intent)

        setContent {
            val systemDark = isSystemInDarkTheme()
            // First launch: follow the system theme. After that: the saved choice from the Profile tab.
            var darkTheme by rememberSaveable {
                mutableStateOf(ThemePreference.load(this@MainActivity) ?: systemDark)
            }

            // Keeps status/navigation bar icon colors in sync with the manual toggle
            DisposableEffect(darkTheme) {
                this@MainActivity.enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                        detectDarkMode = { darkTheme }
                    ),
                    navigationBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                        detectDarkMode = { darkTheme }
                    )
                )
                onDispose { }
            }

            PingPongTheme(darkTheme = darkTheme) {
                val session by AuthRepository.session.collectAsState()
                if (session == null) {
                    AuthFlow() // not logged in: only login / register
                } else {
                    PingPongApp(
                        darkTheme = darkTheme,
                        onDarkThemeChange = {
                            darkTheme = it
                            ThemePreference.save(this@MainActivity, it)
                        }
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
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: android.content.Intent?) {
        val convId = intent?.getIntExtra(AppNotifications.EXTRA_CONVERSATION_ID, -1) ?: -1
        if (convId > 0) {
            MessageNotifications.requestOpenConversation(convId)
            intent?.removeExtra(AppNotifications.EXTRA_CONVERSATION_ID)
        }
        handleCallIntent(intent)
    }

    // opened from the ringing notification (tap, full screen or "Answer")
    private fun handleCallIntent(intent: android.content.Intent?) {
        val callId = intent?.getStringExtra(CallNotifications.EXTRA_CALL_ID) ?: return
        // reopening from recents gives the old intent again, ignore it
        if (intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return

        CallManager.onIncoming(
            callId = callId,
            conversationId = intent.getIntExtra(CallNotifications.EXTRA_CALL_CONVERSATION, -1),
            callerId = null,
            callerName = intent.getStringExtra(CallNotifications.EXTRA_CALL_NAME) ?: "PingPong",
            callerPic = null,
            isVideo = intent.getBooleanExtra(CallNotifications.EXTRA_CALL_VIDEO, false),
            sdp = null, // comes over the websocket (call:pending)
        )
        if (intent.getBooleanExtra(CallNotifications.EXTRA_CALL_ANSWER, false)) CallManager.requestAnswer()
        intent.removeExtra(CallNotifications.EXTRA_CALL_ID)
    }

    override fun onStart() {
        super.onStart()
        WebSocketManager.onAppForeground()
        ConversationSession.onAppForeground()   // re-opens the conversation that is still showing

        // GET /conversations on every app open (cold start and coming back from recents).
        // Login does its own sync in AuthRepository.doLogin.
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                ConversationSync.syncOnAppOpen()
            } catch (e: Exception) {
                Log.e("PingPongSync", "Conversation sync on app open failed", e)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        WebSocketManager.onAppBackground()
        ConversationSession.onAppBackground()   // typing end + exit right away (Home / recents / screen off)
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val needed = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (Build.VERSION.SDK_INT >= 36 &&
            ContextCompat.checkSelfPermission(this, LOCAL_NETWORK_PERMISSION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(LOCAL_NETWORK_PERMISSION)
        }

        if (needed.isNotEmpty()) {
            permissionsLauncher.launch(needed.toTypedArray())
        }
    }

    private companion object {
        const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}