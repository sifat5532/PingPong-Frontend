package com.sifat.pingpong.data.media

import com.sifat.pingpong.config.AppConfig
import com.sifat.pingpong.data.auth.ApiResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Backend /mediaSend routes. Blocking: call from Dispatchers.IO only. */
internal object MediaApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    /** POST /mediaSend/:conversationId/media, multipart field "files" (max 5, 25 MB each). */
    @Throws(IOException::class)
    fun upload(conversationId: Int, encrypted: List<File>, accessToken: String): ApiResponse {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        val octet = "application/octet-stream".toMediaType()
        encrypted.forEach { body.addFormDataPart("files", "blob", it.asRequestBody(octet)) }
        val request = Request.Builder()
            .url(AppConfig.BASE_URL + "/mediaSend/$conversationId/media")
            .header("Authorization", "Bearer $accessToken")
            .post(body.build())
            .build()
        client.newCall(request).execute().use { response ->
            val json = try {
                JSONObject(response.body?.string().orEmpty())
            } catch (_: JSONException) {
                null
            }
            return ApiResponse(response.code, json)
        }
    }

    /** GET /mediaSend/media/:mediaId. Writes the still-encrypted bytes into [target]. */
    @Throws(IOException::class)
    fun download(mediaId: String, target: File, accessToken: String): ApiResponse {
        val request = Request.Builder()
            .url(AppConfig.BASE_URL + "/mediaSend/media/$mediaId")
            .header("Authorization", "Bearer $accessToken")
            .build()
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) {
                val source = response.body?.byteStream() ?: throw IOException("Empty response")
                target.outputStream().use { source.copyTo(it) }
            }
            return ApiResponse(response.code, null)
        }
    }

    /** DELETE /mediaSend/media, body {"media_ids": [...]}. The server removes only the uploader's files. */
    @Throws(IOException::class)
    fun delete(mediaIds: List<String>, accessToken: String): ApiResponse {
        val body = JSONObject().put("media_ids", JSONArray(mediaIds)).toString()
            .toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(AppConfig.BASE_URL + "/mediaSend/media")
            .header("Authorization", "Bearer $accessToken")
            .delete(body)
            .build()
        client.newCall(request).execute().use { return ApiResponse(it.code, null) }
    }
}
