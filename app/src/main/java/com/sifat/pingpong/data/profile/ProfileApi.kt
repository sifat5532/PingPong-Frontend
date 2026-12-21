package com.sifat.pingpong.data.profile

import com.sifat.pingpong.config.AppConfig
import com.sifat.pingpong.data.auth.ApiResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Thin wrapper around the backend's /profile routes. Blocking: call from Dispatchers.IO only. */
internal object ProfileApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** POST /profile/uploadDP, multipart, field name "dp" (profile.router.js). */
    @Throws(IOException::class)
    fun uploadDp(jpegBytes: ByteArray, accessToken: String): ApiResponse {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("dp", "dp.jpg", jpegBytes.toRequestBody("image/jpeg".toMediaType()))
            .build()
        val request = Request.Builder()
            .url(AppConfig.BASE_URL + "/profile/uploadDP")
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(body)
            .build()

        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = try {
                JSONObject(text)
            } catch (e: JSONException) {
                null
            }
            return ApiResponse(response.code, json)
        }
    }

    /** POST /groups/:conversationId/picture, multipart, field name "pic" (group.routes.js). */
    @Throws(IOException::class)
    fun uploadGroupPicture(conversationId: Int, jpegBytes: ByteArray, accessToken: String): ApiResponse {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("pic", "group.jpg", jpegBytes.toRequestBody("image/jpeg".toMediaType()))
            .build()
        val request = Request.Builder()
            .url(AppConfig.BASE_URL + "/groups/$conversationId/picture")
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(body)
            .build()

        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = try {
                JSONObject(text)
            } catch (e: JSONException) {
                null
            }
            return ApiResponse(response.code, json)
        }
    }
}
