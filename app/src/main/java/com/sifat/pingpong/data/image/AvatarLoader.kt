package com.sifat.pingpong.data.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import android.util.LruCache
import com.sifat.pingpong.config.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/** Which server folder the picture lives in. */
enum class AvatarKind(val folder: String) {
    PROFILE("dps"),
    GROUP("groupPic"),
}

/**
 * Downloads pictures from API_BASE_URL/<folder>/<file name> and keeps them in memory.
 * Profile pictures get a new file name on every upload. Group pictures keep the same file name
 * but the stored name ends with ?v=<timestamp>, so a cached picture never goes stale either.
 */
object AvatarLoader {

    private const val TAG = "PingPongAvatar"
    private const val MAX_BYTES = 2 * 1024 * 1024 // the server stores small jpgs, this is just a safety limit

    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 16).toInt() // at most 1/16 of the app's memory, counted in bytes
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    // keys the server answered "not found" for: not asked again until the app restarts
    private val notFound = ConcurrentHashMap.newKeySet<String>()

    private fun keyOf(fileName: String, kind: AvatarKind) = "${kind.folder}/$fileName"

    /** Instant lookup (no network), so a list row can show the picture on its very first frame. */
    fun cached(fileName: String?, kind: AvatarKind = AvatarKind.PROFILE): Bitmap? =
        if (fileName.isNullOrBlank()) null else cache.get(keyOf(fileName, kind))

    /** The picture, or null when it can't be loaded (then the UI keeps the text avatar). */
    suspend fun load(fileName: String, kind: AvatarKind = AvatarKind.PROFILE): Bitmap? {
        val key = keyOf(fileName, kind)
        cache.get(key)?.let { return it }
        if (key in notFound) return null
        return withContext(Dispatchers.IO) { download(fileName, kind, key) }
    }

    private fun download(fileName: String, kind: AvatarKind, key: String): Bitmap? {
        var conn: HttpURLConnection? = null
        try {
            // "?" and "=" stay as they are, so "5.jpg?v=123" keeps its query part
            conn = URL(AppConfig.BASE_URL + "/" + kind.folder + "/" + Uri.encode(fileName, "?=")).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000

            val status = conn.responseCode
            if (status == 404) { // the file doesn't exist (any more)
                notFound.add(key)
                return null
            }
            if (status !in 200..299) return null // server problem: not remembered, so it can be retried
            if (conn.contentLength > MAX_BYTES) {
                notFound.add(key)
                return null
            }

            val bytes = conn.inputStream.use { it.readBytes() }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bitmap == null) { // not a readable image
                notFound.add(key)
                return null
            }
            cache.put(key, bitmap)
            return bitmap
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't load $key", e) // network problem: not remembered, retried next time
            return null
        } finally {
            conn?.disconnect()
        }
    }
}