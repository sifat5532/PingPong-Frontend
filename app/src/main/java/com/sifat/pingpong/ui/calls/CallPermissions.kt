package com.sifat.pingpong.ui.calls

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.sifat.pingpong.data.call.CallManager

/** Returns a function that runs [action] once the mic (and camera for video) is allowed. */
@Composable
fun rememberCallPermission(): (isVideo: Boolean, action: () -> Unit) -> Unit {
    val context = LocalContext.current
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        var allGranted = true
        for (granted in result.values) {
            if (!granted) allGranted = false
        }
        if (allGranted) waiting?.invoke()
        else Toast.makeText(context, "Permission is needed for calls", Toast.LENGTH_SHORT).show()
        waiting = null
    }

    return { isVideo, action ->
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (isVideo) needed.add(Manifest.permission.CAMERA)

        var allGranted = true
        for (permission in needed) {
            if (ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) {
                allGranted = false
            }
        }
        if (allGranted) {
            action()
        } else {
            waiting = action
            launcher.launch(needed.toTypedArray())
        }
    }
}

@Composable
fun rememberCallStarter(): (conversationId: Int, name: String, pic: String?, isVideo: Boolean) -> Unit {
    val withPermission = rememberCallPermission()
    return { conversationId, name, pic, isVideo ->
        withPermission(isVideo) { CallManager.startCall(conversationId, name, pic, isVideo) }
    }
}
