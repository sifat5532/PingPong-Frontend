package com.sifat.pingpong.data.profile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import com.sifat.pingpong.data.auth.AuthRepository
import com.sifat.pingpong.data.local.LocalChatStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.io.ByteArrayOutputStream
import java.io.IOException

sealed interface DpResult {
    data class Success(val fileName: String) : DpResult
    data class Failure(val message: String) : DpResult
}

/** Profile picture upload (backend: POST /profile/uploadDP). Independent of name / bio. */
object ProfileRepository {

    private const val TAG = "PingPongProfile"
    private const val MAX_SIDE = 1024   // the server makes a 256x256 square anyway
    private const val JPEG_QUALITY = 85

    // Own scope: the upload keeps running (and the session still gets updated) even if the
    // screen that started it is closed meanwhile.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun uploadDp(context: Context, uri: Uri): DpResult {
        val appContext = context.applicationContext
        return scope.async { doUpload(appContext, uri) }.await()
    }

    private suspend fun doUpload(context: Context, uri: Uri): DpResult {
        val jpeg = try {
            prepareJpeg(context, uri)
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't read the picked image", e)
            null
        }
        if (jpeg == null) return DpResult.Failure("Couldn't read that image. Please pick another one.")

        // refreshes an expired access token and retries once (see AuthRepository.callWithAuth)
        val response = try {
            AuthRepository.callWithAuth { session -> ProfileApi.uploadDp(jpeg, session.accessToken) }
        } catch (e: IOException) {
            Log.e(TAG, "DP upload failed (network)", e)
            return DpResult.Failure("Can't reach the server. Check your internet connection.")
        }
        if (response == null) return DpResult.Failure("You are logged out. Please log in again.")

        if (!response.isSuccess) {
            val message = response.body?.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: response.body?.optString("message")?.takeIf { it.isNotBlank() }
                ?: "Couldn't upload the photo (error ${response.status})."
            return DpResult.Failure(message)
        }

        val fileName = response.body?.optJSONObject("data")?.optString("filename")?.takeIf { it.isNotBlank() }
            ?: return DpResult.Failure("The server sent an unexpected response.")

        AuthRepository.updateProfilePicture(fileName)
        return DpResult.Success(fileName)
    }

    /** Group photo upload (backend: POST /groups/:conversationId/picture). Any member of the group may do it. */
    suspend fun uploadGroupPicture(context: Context, conversationId: Int, uri: Uri): DpResult {
        val appContext = context.applicationContext
        return scope.async { doUploadGroupPicture(appContext, conversationId, uri) }.await()
    }

    private suspend fun doUploadGroupPicture(context: Context, conversationId: Int, uri: Uri): DpResult {
        val jpeg = try {
            prepareJpeg(context, uri)
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't read the picked image", e)
            null
        }
        if (jpeg == null) return DpResult.Failure("Couldn't read that image. Please pick another one.")

        val response = try {
            AuthRepository.callWithAuth { session ->
                ProfileApi.uploadGroupPicture(conversationId, jpeg, session.accessToken)
            }
        } catch (e: IOException) {
            Log.e(TAG, "Group picture upload failed (network)", e)
            return DpResult.Failure("Can't reach the server. Check your internet connection.")
        }
        if (response == null) return DpResult.Failure("You are logged out. Please log in again.")

        if (!response.isSuccess) {
            val message = response.body?.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: response.body?.optString("message")?.takeIf { it.isNotBlank() }
                ?: "Couldn't upload the photo (error ${response.status})."
            return DpResult.Failure(message)
        }

        val pictureUrl = response.body?.optJSONObject("data")?.optString("picture_url")?.takeIf { it.isNotBlank() }
            ?: return DpResult.Failure("The server sent an unexpected response.")

        LocalChatStore.setGroupPicture(conversationId, pictureUrl) // the screens reload from the database
        return DpResult.Success(pictureUrl)
    }

    /** Decodes (memory-safe), applies the EXIF rotation, shrinks to [MAX_SIDE] and encodes as JPEG. */
    private fun prepareJpeg(context: Context, uri: Uri): ByteArray? {
        val resolver = context.contentResolver

        // 1) size only
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        // 2) decode at a power-of-two reduction, so a 50 MP photo doesn't blow the memory
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_SIDE && bounds.outHeight / (sample * 2) >= MAX_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: return null

        // 3) EXIF orientation (re-encoding drops it, so apply it to the pixels)
        val orientation = try {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
        }

        // 4) shrink so the longest side is at most MAX_SIDE
        val longest = maxOf(decoded.width, decoded.height)
        if (longest > MAX_SIDE) {
            val scale = MAX_SIDE.toFloat() / longest
            matrix.postScale(scale, scale)
        }

        val finished = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        val out = ByteArrayOutputStream()
        finished.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        if (finished !== decoded) finished.recycle()
        decoded.recycle()
        return out.toByteArray()
    }
}
