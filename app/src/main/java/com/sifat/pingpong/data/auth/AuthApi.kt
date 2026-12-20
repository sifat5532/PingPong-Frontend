package com.sifat.pingpong.data.auth

import com.sifat.pingpong.config.AppConfig
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Raw HTTP result. [body] is null when the server sent something that isn't JSON. */
internal class ApiResponse(val status: Int, val body: JSONObject?) {
    val isSuccess: Boolean get() = status in 200..299
}

/** Thin wrappers around the backend's /auth routes. Blocking: call from Dispatchers.IO only. */
internal object AuthApi {

    @Throws(IOException::class)
    fun register(username: String, name: String, email: String, password: String): ApiResponse =
        post(
            "/auth/register",
            JSONObject()
                .put("username", username)
                .put("name", name)
                .put("email", email)
                .put("password", password)
        )

    @Throws(IOException::class)
    fun login(
        identity: String,
        password: String,
        deviceName: String,
        platform: String,
        fcmToken: String,
        publicKey: String,
    ): ApiResponse =
        post(
            "/auth/login",
            JSONObject()
                .put("identity", identity)
                .put("password", password)
                .put("device_name", deviceName)
                .put("platform", platform)
                .put("fcm_token", fcmToken)
                .put("public_key", publicKey)
        )

    @Throws(IOException::class)
    fun logout(refreshToken: String, accessToken: String): ApiResponse =
        post("/auth/logout", JSONObject().put("refresh_token", refreshToken), bearer = accessToken)

    // ===== ADD FROM HERE =====
    @Throws(IOException::class)
    fun refreshToken(refreshToken: String): ApiResponse =
        post("/auth/refresh-token", JSONObject().put("refresh_token", refreshToken))
    // ===== ADD UNTIL HERE =====

    @Throws(IOException::class)
    private fun post(path: String, body: JSONObject, bearer: String? = null): ApiResponse {
        val conn = URL(AppConfig.BASE_URL + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "application/json")
            if (bearer != null) conn.setRequestProperty("Authorization", "Bearer $bearer")

            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = try {
                JSONObject(text)
            } catch (e: JSONException) {
                null
            }
            return ApiResponse(status, json)
        } finally {
            conn.disconnect()
        }
    }
}
