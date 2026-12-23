package com.sifat.pingpong

import com.sifat.pingpong.data.history.HistoryApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.StringReader
import java.util.Base64
import java.util.Random

class HistoryTransferUnitTest {

    @Test
    fun parseGetDataJsonStream_decodesLargePayloadAcrossChunks() {
        val raw = ByteArray(200_000)
        Random(42L).nextBytes(raw)
        val b64 = Base64.getEncoder().encodeToString(raw)

        val json = """
            {
              "success": true,
              "data": {
                "accessToken": "tok-abc",
                "accessTokenExpiresInSeconds": 900,
                "history_data": "$b64",
                "refreshToken": "ref-xyz",
                "device_id": 12,
                "user_id": 34,
                "sender_public_key": "pk123=="
              }
            }
        """.trimIndent()

        val out = ByteArrayOutputStream()
        val fields = HistoryApi.parseGetDataJsonStream(StringReader(json), out)

        assertArrayEquals(raw, out.toByteArray())
        assertEquals("tok-abc", fields["accessToken"])
        assertEquals("900", fields["accessTokenExpiresInSeconds"])
        assertEquals("ref-xyz", fields["refreshToken"])
        assertEquals("12", fields["device_id"])
        assertEquals("34", fields["user_id"])
        assertEquals("pk123==", fields["sender_public_key"])
    }

    @Test
    fun parseGetDataJsonStream_handlesEscapedSlashesAndWhitespaceAndExtraFields() {
        val raw = ByteArray(512) { it.toByte() }
        val b64WithEscapedSlashes = Base64.getEncoder().encodeToString(raw).replace("/", "\\/")

        val json = """
            {
              "success": true,
              "meta": { "nested": [1, 2, {"a": "b"}] },
              "data": {
                "history_data": "$b64WithEscapedSlashes",
                "user_id": 7,
                "device_id": 9,
                "nullable": null
              }
            }
        """.trimIndent()

        val out = ByteArrayOutputStream()
        val fields = HistoryApi.parseGetDataJsonStream(StringReader(json), out)

        assertArrayEquals(raw, out.toByteArray())
        assertEquals("7", fields["user_id"])
        assertEquals("9", fields["device_id"])
    }

    @Test(expected = IOException::class)
    fun parseGetDataJsonStream_throwsOnMalformedJson() {
        val out = ByteArrayOutputStream()
        HistoryApi.parseGetDataJsonStream(StringReader("{ \"data\": { \"history_data\": \"abc"), out)
    }
}
