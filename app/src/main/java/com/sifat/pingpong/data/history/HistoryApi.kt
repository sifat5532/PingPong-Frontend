package com.sifat.pingpong.data.history

import com.sifat.pingpong.config.AppConfig
import com.sifat.pingpong.data.auth.ApiResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.Reader
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit

internal class HistoryTransferMetadata(
    val accessToken: String,
    val accessTokenExpiresInSeconds: Long,
    val refreshToken: String,
    val deviceId: Int,
    val userId: Int,
    val senderPublicKey: String,
)

internal sealed interface HistoryDownloadResult {
    data class Success(val metadata: HistoryTransferMetadata) : HistoryDownloadResult
    data class Failure(val status: Int, val message: String) : HistoryDownloadResult
}

/** Thin wrapper around backend `/history` routes. Blocking: call from Dispatchers.IO only. */
internal object HistoryApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(150, TimeUnit.SECONDS)
        .readTimeout(150, TimeUnit.SECONDS)
        .build()

    /** POST /history/get-transfer-code (requires Bearer auth). */
    @Throws(IOException::class)
    fun getTransferCode(accessToken: String): ApiResponse {
        val emptyJson = "{}".toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(AppConfig.BASE_URL + "/history/get-transfer-code")
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(emptyJson)
            .build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = try {
                JSONObject(text)
            } catch (_: JSONException) {
                null
            }
            return ApiResponse(response.code, json)
        }
    }

    /** POST /history/upload-data/:uploadId (raw application/octet-stream, max 100 MB). */
    @Throws(IOException::class)
    fun uploadData(uploadId: String, encryptedFile: File, accessToken: String): ApiResponse {
        val encodedId = URLEncoder.encode(uploadId, "UTF-8")
        val body = encryptedFile.asRequestBody("application/octet-stream".toMediaType())
        val request = Request.Builder()
            .url(AppConfig.BASE_URL + "/history/upload-data/$encodedId")
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = try {
                JSONObject(text)
            } catch (_: JSONException) {
                null
            }
            return ApiResponse(response.code, json)
        }
    }

    /**
     * POST /history/get-data/:transfer_code.
     * Streams the Base64 `history_data` field straight into [encryptedOutFile] so large databases
     * never sit completely in RAM.
     */
    @Throws(IOException::class)
    fun getDataStreamed(
        transferCode: String,
        body: JSONObject,
        encryptedOutFile: File,
    ): HistoryDownloadResult {
        val encodedCode = URLEncoder.encode(transferCode, "UTF-8")
        val requestBody = body.toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(AppConfig.BASE_URL + "/history/get-data/$encodedCode")
            .header("Accept", "application/json")
            .post(requestBody)
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val text = response.body?.string().orEmpty()
                val json = try {
                    JSONObject(text)
                } catch (_: JSONException) {
                    null
                }
                return HistoryDownloadResult.Failure(
                    status = response.code,
                    message = extractErrorMessage(json, response.code),
                )
            }

            val reader = response.body?.charStream()
                ?: return HistoryDownloadResult.Failure(response.code, "Empty response from server.")

            encryptedOutFile.parentFile?.mkdirs()
            val fields = try {
                encryptedOutFile.outputStream().buffered().use { out ->
                    parseGetDataJsonStream(reader, out)
                }
            } catch (e: IOException) {
                encryptedOutFile.delete()
                throw e
            } catch (e: Exception) {
                encryptedOutFile.delete()
                return HistoryDownloadResult.Failure(response.code, "The server sent an invalid response.")
            }

            val accessToken = fields["accessToken"]?.takeIf { it.isNotBlank() }
            val expiresIn = fields["accessTokenExpiresInSeconds"]?.toLongOrNull()
            val refreshToken = fields["refreshToken"]?.takeIf { it.isNotBlank() }
            val deviceId = fields["device_id"]?.toIntOrNull()
            val userId = fields["user_id"]?.toIntOrNull()
            val senderPublicKey = fields["sender_public_key"]?.takeIf { it.isNotBlank() }

            if (accessToken == null || expiresIn == null || expiresIn <= 0L ||
                refreshToken == null || deviceId == null || userId == null ||
                senderPublicKey == null || encryptedOutFile.length() == 0L
            ) {
                encryptedOutFile.delete()
                return HistoryDownloadResult.Failure(response.code, "The server sent incomplete transfer data.")
            }

            return HistoryDownloadResult.Success(
                HistoryTransferMetadata(
                    accessToken = accessToken,
                    accessTokenExpiresInSeconds = expiresIn,
                    refreshToken = refreshToken,
                    deviceId = deviceId,
                    userId = userId,
                    senderPublicKey = senderPublicKey,
                )
            )
        }
    }

    internal fun extractErrorMessage(body: JSONObject?, status: Int): String {
        val error = body?.optJSONObject("error")
        val details = error?.optJSONObject("details")
        val firstField = details?.keys()?.asSequence()?.firstOrNull()
        val detailMsg = firstField?.let { details.optJSONArray(it)?.optString(0) }?.takeIf { it.isNotBlank() }
        return detailMsg
            ?: error?.optString("message")?.takeIf { it.isNotBlank() }
            ?: body?.optString("message")?.takeIf { it.isNotBlank() }
            ?: "Request failed (error $status). Please try again."
    }

    /**
     * Minimal streaming JSON reader tailored to `{ "success": true, "data": { ..., "history_data": "<base64>" } }`
     * (also accepts un-wrapped `{ ..., "history_data": "<base64>" }`). Decodes `history_data`
     * incrementally in 64 KiB Base64 chunks directly to [historyOut].
     */
    @Throws(IOException::class)
    internal fun parseGetDataJsonStream(reader: Reader, historyOut: OutputStream): Map<String, String> {
        val br = if (reader is BufferedReader) reader else BufferedReader(reader, 64 * 1024)
        val parser = StreamingJsonScanner(br)
        val fields = mutableMapOf<String, String>()
        parser.parseObject { key ->
            if (key == "data") {
                parser.skipWhitespace()
                if (parser.peek() == '{'.code) {
                    parser.parseObject { innerKey ->
                        readDataField(parser, innerKey, fields, historyOut)
                    }
                } else {
                    parser.skipValue()
                }
            } else {
                readDataField(parser, key, fields, historyOut)
            }
        }
        return fields
    }

    private fun readDataField(
        parser: StreamingJsonScanner,
        key: String,
        fields: MutableMap<String, String>,
        historyOut: OutputStream,
    ) {
        if (key == "history_data") {
            parser.skipWhitespace()
            if (parser.peek() == '"'.code) {
                parser.streamBase64StringTo(historyOut)
            } else {
                parser.skipValue()
            }
        } else {
            val value = parser.readScalarOrSkip()
            if (value != null) fields[key] = value
        }
    }

    private class StreamingJsonScanner(private val reader: BufferedReader) {
        private var pushback: Int = -2 // -2 = empty

        fun readChar(): Int {
            if (pushback != -2) {
                val c = pushback
                pushback = -2
                return c
            }
            return reader.read()
        }

        fun peek(): Int {
            if (pushback == -2) pushback = reader.read()
            return pushback
        }

        fun skipWhitespace() {
            while (true) {
                val c = peek()
                if (c == ' '.code || c == '\t'.code || c == '\n'.code || c == '\r'.code) {
                    readChar()
                } else {
                    return
                }
            }
        }

        fun parseObject(onEntry: (String) -> Unit) {
            skipWhitespace()
            if (readChar() != '{'.code) throw IOException("Expected '{'")
            skipWhitespace()
            if (peek() == '}'.code) {
                readChar()
                return
            }
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                if (readChar() != ':'.code) throw IOException("Expected ':'")
                onEntry(key)
                skipWhitespace()
                when (val next = readChar()) {
                    ','.code -> continue
                    '}'.code -> return
                    else -> throw IOException("Expected ',' or '}', got $next")
                }
            }
        }

        fun readString(): String {
            skipWhitespace()
            if (readChar() != '"'.code) throw IOException("Expected '\"'")
            val sb = StringBuilder()
            while (true) {
                val c = readChar()
                if (c == -1) throw IOException("Unterminated string")
                if (c == '"'.code) return sb.toString()
                if (c == '\\'.code) {
                    when (val esc = readChar()) {
                        '"'.code -> sb.append('"')
                        '\\'.code -> sb.append('\\')
                        '/'.code -> sb.append('/')
                        'b'.code -> sb.append('\b')
                        'f'.code -> sb.append('\u000C')
                        'n'.code -> sb.append('\n')
                        'r'.code -> sb.append('\r')
                        't'.code -> sb.append('\t')
                        'u'.code -> {
                            val hex = CharArray(4)
                            for (i in 0 until 4) {
                                val h = readChar()
                                if (h == -1) throw IOException("Unterminated unicode escape")
                                hex[i] = h.toChar()
                            }
                            sb.append(String(hex).toInt(16).toChar())
                        }
                        else -> throw IOException("Invalid escape: $esc")
                    }
                } else {
                    sb.append(c.toChar())
                }
            }
        }

        fun streamBase64StringTo(out: OutputStream) {
            skipWhitespace()
            if (readChar() != '"'.code) throw IOException("Expected '\"' for history_data")
            val decoder = Base64.getDecoder()
            val chunk = ByteArray(64 * 1024) // divisible by 4
            var len = 0
            while (true) {
                val raw = readChar()
                if (raw == -1) throw IOException("Unterminated history_data string")
                if (raw == '"'.code) break
                val ch = if (raw == '\\'.code) {
                    when (val esc = readChar()) {
                        '/'.code -> '/'.code
                        'n'.code, 'r'.code, 't'.code -> continue
                        else -> throw IOException("Unexpected escape in base64 data: $esc")
                    }
                } else {
                    raw
                }
                if (ch == ' '.code || ch == '\t'.code || ch == '\n'.code || ch == '\r'.code) continue
                chunk[len++] = ch.toByte()
                if (len == chunk.size) {
                    out.write(decoder.decode(chunk))
                    len = 0
                }
            }
            if (len > 0) {
                out.write(decoder.decode(chunk.copyOf(len)))
            }
            out.flush()
        }

        fun readScalarOrSkip(): String? {
            skipWhitespace()
            return when (val c = peek()) {
                '"'.code -> readString()
                '{'.code, '['.code -> {
                    skipValue()
                    null
                }
                else -> {
                    val sb = StringBuilder()
                    while (true) {
                        val ch = peek()
                        if (ch == -1 || ch == ','.code || ch == '}'.code || ch == ']'.code ||
                            ch == ' '.code || ch == '\t'.code || ch == '\n'.code || ch == '\r'.code
                        ) {
                            break
                        }
                        sb.append(readChar().toChar())
                    }
                    val token = sb.toString()
                    if (token == "null") null else token
                }
            }
        }

        fun skipValue() {
            skipWhitespace()
            when (peek()) {
                '"'.code -> readString()
                '{'.code -> {
                    readChar()
                    var depth = 1
                    while (depth > 0) {
                        when (val c = readChar()) {
                            -1 -> throw IOException("Unterminated object")
                            '"'.code -> {
                                pushback = c
                                readString()
                            }
                            '{'.code -> depth++
                            '}'.code -> depth--
                        }
                    }
                }
                '['.code -> {
                    readChar()
                    var depth = 1
                    while (depth > 0) {
                        when (val c = readChar()) {
                            -1 -> throw IOException("Unterminated array")
                            '"'.code -> {
                                pushback = c
                                readString()
                            }
                            '['.code -> depth++
                            ']'.code -> depth--
                        }
                    }
                }
                else -> {
                    while (true) {
                        val ch = peek()
                        if (ch == -1 || ch == ','.code || ch == '}'.code || ch == ']'.code) break
                        readChar()
                    }
                }
            }
        }
    }
}
