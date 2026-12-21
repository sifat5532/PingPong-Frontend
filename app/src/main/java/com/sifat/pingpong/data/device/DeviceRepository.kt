package com.sifat.pingpong.data.device

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.chat.ConversationInfoParser
import com.sifat.pingpong.data.chat.InfoDevice
import com.sifat.pingpong.data.local.LocalDatabase
import com.sifat.pingpong.data.ws.WebSocketManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** Keeps the user_devices table in sync with 'device:new' / 'device:loggedout' (WebSocket and FCM). */
object DeviceRepository {

    const val EVENT_NEW = "device:new"
    const val EVENT_LOGGED_OUT = "device:loggedout"
    private const val TAG = "PingPongDevices"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    /** Call once in MainActivity.onCreate, BEFORE WebSocketManager.start(). */
    fun start() {
        synchronized(this) {
            if (started) return
            started = true
        }
        scope.launch {
            WebSocketManager.events.collect { event ->
                if (event.event != EVENT_NEW && event.event != EVENT_LOGGED_OUT) return@collect
                val handled = try {
                    val data = event.data
                    if (data == null) false
                    else save(event.event, ConversationInfoParser.devices(JSONArray().put(data)).first())
                } catch (e: Exception) {
                    Log.e(TAG, "Couldn't handle ${event.event}", e)
                    false
                }
                // ack only AFTER it is saved
                if (handled && event.ackId != null) WebSocketManager.ack(event.ackId)
            }
        }
    }

    /** FCM path: every value is a string, and a missing name/platform arrives as "". */
    suspend fun handlePush(type: String, data: Map<String, String>): Boolean {
        val device = InfoDevice(
            deviceId = data["device_id"]?.toIntOrNull() ?: return false,
            userId = data["user_id"]?.toIntOrNull() ?: return false,
            deviceName = data["device_name"]?.ifBlank { null },
            platform = data["platform"]?.ifBlank { null },
            publicKey = data["public_key"]?.ifBlank { null } ?: return false,
        )
        return save(type, device)
    }

    /** The login response lists every active device we care about, so it replaces the table. */
    suspend fun saveSnapshot(devices: List<InfoDevice>) {
        withContext(Dispatchers.IO) {
            synchronized(LocalDatabase) {
                val db = LocalDatabase.database()
                db.beginTransaction()
                try {
                    db.delete("user_devices", null, null)
                    devices.forEach { write(db, it, revoked = false) }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }
    }

    private suspend fun save(event: String, device: InfoDevice): Boolean = withContext(Dispatchers.IO) {
        if (AuthRepository.session.value == null) return@withContext false
        synchronized(LocalDatabase) {
            write(LocalDatabase.database(), device, revoked = event == EVENT_LOGGED_OUT)
        }
        true
    }

    // MAX(is_revoked, ?) : a late "device:new" can never bring back a logged-out device
    private fun write(db: SQLiteDatabase, d: InfoDevice, revoked: Boolean) {
        val flag = if (revoked) 1 else 0
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("device_id", d.deviceId)
            put("user_id", d.userId)
            put("public_key", d.publicKey)
            put("device_name", d.deviceName)
            put("platform", d.platform)
            put("is_revoked", flag)
            put("fetched_at", now)
        }
        db.insertWithOnConflict("user_devices", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        db.execSQL(
            "UPDATE user_devices SET user_id = ?, public_key = ?, " +
                    "device_name = COALESCE(?, device_name), platform = COALESCE(?, platform), " +
                    "is_revoked = MAX(is_revoked, ?), fetched_at = ? WHERE device_id = ?",
            arrayOf<Any?>(d.userId, d.publicKey, d.deviceName, d.platform, flag, now, d.deviceId)
        )
    }
}
