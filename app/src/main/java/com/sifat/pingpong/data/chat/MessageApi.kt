package com.sifat.pingpong.data.chat

import com.sifat.pingpong.config.AppConfig
import com.sifat.pingpong.data.auth.ApiResponse
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Thin wrappers around backend /chat HTTP routes:
 *  - GET  /chat/pending-msgs/:conversationId
 *  - POST /chat/delete-received-msgs
 * Blocking: call from Dispatchers.IO only.
 */
internal object MessageApi {

    @Throws(IOException::class)
    fun getPendingMessages(accessToken: String, conversationId: Int): ApiResponse =
        request("GET", "/chat/pending-msgs/$conversationId", accessToken, body = null)

    @Throws(IOException::class)
    fun deleteReceivedMessages(
        accessToken: String,
        conversationId: Int,
        lastSeqNum: Long,
    ): ApiResponse =
        request(
            "POST",
            "/chat/delete-received-msgs",
            accessToken,
            JSONObject()
                .put("conversation_id", conversationId)
                .put("last_seq_num", lastSeqNum)
        )

    @Throws(IOException::class)
    private fun request(
        method: String,
        path: String,
        accessToken: String,
        body: JSONObject?,
    ): ApiResponse {
        val conn = URL(AppConfig.BASE_URL + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $accessToken")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }

            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = try {
                JSONObject(text)
            } catch (_: JSONException) {
                null
            }
            return ApiResponse(status, json)
        } finally {
            conn.disconnect()
        }
    }
}
