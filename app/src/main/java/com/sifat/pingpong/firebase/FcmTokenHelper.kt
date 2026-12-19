package com.sifat.pingpong.firebase

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.util.Log
import android.widget.Toast
import com.google.firebase.messaging.FirebaseMessaging

object FcmTokenHelper {
    private const val TAG = "FcmTokenHelper"

    /** Gets the current FCM token. Calls back on the main thread; null means it failed. */
    fun fetchToken(onResult: (String?) -> Unit) {
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!task.isSuccessful) {
                Log.w(TAG, "Fetching FCM token failed", task.exception)
                onResult(null)
            } else {
                onResult(task.result)
            }
        }
    }

    /** DEV helper: copies the FCM token to the clipboard (also prints it in Logcat). */
    fun copyToClipboard(context: Context) {
        val appContext = context.applicationContext
        fetchToken { token ->
            if (token == null) {
                Toast.makeText(
                    appContext,
                    "Could not get FCM token. Check internet and google-services.json",
                    Toast.LENGTH_LONG
                ).show()
                return@fetchToken
            }
            val clipboard =
                appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("FCM token", token))
            Log.d(TAG, "FCM token: $token")
            // Android 13+ shows its own "Copied" confirmation, older versions don't
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(appContext, "FCM token copied", Toast.LENGTH_SHORT).show()
            }
        }
    }
}