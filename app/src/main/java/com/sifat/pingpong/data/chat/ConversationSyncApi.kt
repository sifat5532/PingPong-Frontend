package com.sifat.pingpong.data.chat

import com.sifat.pingpong.config.AppConfig
import com.sifat.pingpong.data.auth.ApiResponse
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** GET /conversations. Blocking: call from Dispatchers.IO only. */
internal object ConversationSyncApi {

    @Throws(IOException::class)
    fun getAll(accessToken: String): ApiResponse {
        val conn = URL(AppConfig.BASE_URL + "/conversations").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $accessToken")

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
