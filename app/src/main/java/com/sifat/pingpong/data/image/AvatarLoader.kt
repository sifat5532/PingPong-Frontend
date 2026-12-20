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

/**
 * Downloads profile pictures (dp) from API_BASE_URL/dps/<file name> and keeps them in memory.
 * The server gives every uploaded dp a new file name, so a cached file name never goes stale.
 */
object AvatarLoader {

    private const val TAG = "PingPongAvatar"
    private const val MAX_BYTES = 2 * 1024 * 1024 // the server stores 256x256 jpgs, this is just a safety limit

    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 16).toInt() // at most 1/16 of the app's memory, counted in bytes
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    // file names the server answered "not found" for: not asked again until the app restarts
    private val notFound = ConcurrentHashMap.newKeySet<String>()

    /** Instant lookup (no network), so a list row can show the picture on its very first frame. */
    fun cached(fileName: String?): Bitmap? =
        if (fileName.isNullOrBlank()) null else cache.get(fileName)

    /** The picture, or null when it can't be loaded (then the UI keeps the text avatar). */
    suspend fun load(fileName: String): Bitmap? {
        cache.get(fileName)?.let { return it }
        if (fileName in notFound) return null
        return withContext(Dispatchers.IO) { download(fileName) }
    }

    private fun download(fileName: String): Bitmap? {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(AppConfig.BASE_URL + "/dps/" + Uri.encode(fileName)).openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000

            val status = conn.responseCode
            if (status == 404) { // the dp file doesn't exist (any more)
                notFound.add(fileName)
                return null
            }
            if (status !in 200..299) return null // server problem: not remembered, so it can be retried
            if (conn.contentLength > MAX_BYTES) {
                notFound.add(fileName)
                return null
            }

            val bytes = conn.inputStream.use { it.readBytes() }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            if (bitmap == null) { // not a readable image
                notFound.add(fileName)
                return null
            }
            cache.put(fileName, bitmap)
            return bitmap
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't load dp $fileName", e) // network problem: not remembered, retried next time
            return null
        } finally {
            conn?.disconnect()
        }
    }
}
