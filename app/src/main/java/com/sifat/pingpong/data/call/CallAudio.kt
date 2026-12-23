package com.sifat.pingpong.data.call

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.PowerManager

/** Loudspeaker / earpiece, audio focus, the "ringing" tone of the caller and the proximity sensor. */
object CallAudio {

    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var tone: ToneGenerator? = null
    private var proximityLock: PowerManager.WakeLock? = null

    fun start(context: Context, speaker: Boolean, isVideo: Boolean) {
        val manager = context.getSystemService(AudioManager::class.java)
        audioManager = manager

        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
        manager.requestAudioFocus(request)
        focusRequest = request
        manager.mode = AudioManager.MODE_IN_COMMUNICATION

        val power = context.getSystemService(PowerManager::class.java)
        if (power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            proximityLock = power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "pingpong:call")
        }
        setSpeaker(speaker, isVideo)
    }

    @Suppress("DEPRECATION")
    @SuppressLint("WakelockTimeout") // released when the call ends
    fun setSpeaker(on: Boolean, isVideo: Boolean) {
        val manager = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (on) {
                for (device in manager.availableCommunicationDevices) {
                    if (device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                        manager.setCommunicationDevice(device)
                        break
                    }
                }
            } else {
                manager.clearCommunicationDevice() // earpiece, or the headset if one is plugged in
            }
        } else {
            manager.isSpeakerphoneOn = on
        }

        // screen off at the ear, only for voice calls on the earpiece
        val lock = proximityLock ?: return
        if (!on && !isVideo) {
            if (!lock.isHeld) lock.acquire()
        } else if (lock.isHeld) {
            lock.release()
        }
    }

    fun startRingback() {
        stopRingback()
        tone = runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 80) }.getOrNull()
        tone?.startTone(ToneGenerator.TONE_SUP_RINGTONE)
    }

    fun stopRingback() {
        tone?.stopTone()
        tone?.release()
        tone = null
    }

    @Suppress("DEPRECATION")
    fun stop() {
        stopRingback()
        proximityLock?.let { if (it.isHeld) it.release() }
        proximityLock = null

        val manager = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) manager.clearCommunicationDevice()
        else manager.isSpeakerphoneOn = false
        manager.mode = AudioManager.MODE_NORMAL
        focusRequest?.let { manager.abandonAudioFocusRequest(it) }
        focusRequest = null
        audioManager = null
    }
}
