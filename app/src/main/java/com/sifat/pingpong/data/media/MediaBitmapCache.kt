package com.sifat.pingpong.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.max

/**
 * Two-level cache for chat image attachments:
 * 1) In-memory [LruCache] of [ImageBitmap]s so scrolling in LazyColumn renders synchronously
 *    on the first frame with zero disk I/O.
 * 2) Persistent pre-scaled, EXIF-oriented disk thumbnails under `filesDir/media_thumbs/` so
 *    re-opening a chat or restarting the app never re-decodes full multi-megabyte photos.
 */
internal object MediaBitmapCache {

    private const val THUMB_MAX_PX = 512
    private const val THUMB_DIR = "media_thumbs"

    private val memoryCache = object : LruCache<String, ImageBitmap>(
        (Runtime.getRuntime().maxMemory() / 12).toInt().coerceAtLeast(8 * 1024 * 1024)
    ) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            max(1, value.width * value.height * 4)
    }

    /** Instant memory lookup safe to call during composition. */
    fun cached(path: String?): ImageBitmap? =
        if (path.isNullOrBlank()) null else memoryCache.get(path)

    /** Evicts a deleted attachment's memory entry (and disk thumbnail if [context] is given). */
    fun evict(path: String?, context: Context? = null) {
        if (path.isNullOrBlank()) return
        memoryCache.remove(path)
        if (context != null) {
            thumbFileFor(context.applicationContext, path).delete()
        }
    }

    /** Loads from memory, then persistent disk thumbnail, or generates & saves the thumbnail once. */
    suspend fun loadThumbnail(context: Context, path: String): ImageBitmap? {
        memoryCache.get(path)?.let { return it }
        val app = context.applicationContext
        return withContext(Dispatchers.IO) {
            memoryCache.get(path)?.let { return@withContext it }
            val source = File(path)
            if (!source.exists() || source.length() == 0L) return@withContext null

            val thumbFile = thumbFileFor(app, path)
            val bitmap = if (thumbFile.exists() && thumbFile.length() > 0L) {
                BitmapFactory.decodeFile(thumbFile.absolutePath)
                    ?: generateAndSaveThumbnail(source, thumbFile)
            } else {
                generateAndSaveThumbnail(source, thumbFile)
            } ?: return@withContext null

            val imageBitmap = bitmap.asImageBitmap()
            memoryCache.put(path, imageBitmap)
            imageBitmap
        }
    }

    private fun generateAndSaveThumbnail(source: File, thumbFile: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMB_MAX_PX) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            source.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null

        val oriented = applyExifOrientation(source, decoded)
        if (oriented !== decoded) decoded.recycle()

        val scaled = scaleDownIfNeeded(oriented, THUMB_MAX_PX)
        if (scaled !== oriented) oriented.recycle()

        try {
            thumbFile.parentFile?.mkdirs()
            val temp = File(thumbFile.parentFile, "${thumbFile.name}.tmp")
            FileOutputStream(temp).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            if (!temp.renameTo(thumbFile)) {
                temp.delete()
            }
        } catch (_: Exception) {
            // Disk thumbnail cache is best-effort; still return the decoded bitmap.
        }
        return scaled
    }

    private fun applyExifOrientation(source: File, bitmap: Bitmap): Bitmap {
        val orientation = try {
            ExifInterface(source.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Exception) {
            return bitmap
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxPx: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxPx) return bitmap
        val ratio = maxPx.toFloat() / longest.toFloat()
        val w = max(1, (bitmap.width * ratio).toInt())
        val h = max(1, (bitmap.height * ratio).toInt())
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    private fun thumbFileFor(context: Context, path: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(path.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(File(context.filesDir, THUMB_DIR), "$digest.jpg")
    }
}
