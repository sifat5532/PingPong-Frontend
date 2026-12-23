package com.sifat.pingpong.data.history

import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid
import com.goterl.lazysodium.interfaces.Box
import com.goterl.lazysodium.interfaces.SecretStream
import com.sifat.pingpong.data.crypto.CryptoManager
import com.sifat.pingpong.data.crypto.DeviceKeyPair
import java.io.DataInputStream
import java.io.File
import java.io.IOException

/**
 * End-to-end encrypted streaming file format for SQLite history transfer between devices A and B.
 *
 * Wire format:
 *   MAGIC[4] ("PPH1")
 *   || box_nonce[24]
 *   || crypto_box_easy(stream_key[32] || stream_header[24])[72]
 *   || secretstream_xchacha20poly1305_chunks[...]
 *
 * Uses libsodium `crypto_box_easy` for X25519 mutual authentication (using Device A's registered
 * keypair and Device B's public key from the `history:send` trigger / `sender_public_key` returned
 * by `/history/get-data/:transfer_code`) plus `secretstream` in 64 KiB chunks so large databases
 * never have to sit in memory.
 */
internal object HistoryCrypto {

    private val MAGIC = byteArrayOf('P'.code.toByte(), 'P'.code.toByte(), 'H'.code.toByte(), '1'.code.toByte())
    private const val CHUNK = 64 * 1024
    private const val PACKED_KEY_HEADER_LEN = SecretStream.KEYBYTES + SecretStream.HEADERBYTES
    private const val BOXED_LEN = Box.NONCEBYTES + PACKED_KEY_HEADER_LEN + Box.MACBYTES

    private val sodium: LazySodiumAndroid by lazy { LazySodiumAndroid(SodiumAndroid()) }
    private val stream: SecretStream.Native get() = sodium

    /** Encrypts [source] SQLite file for [recipientPublicKeyBase64] using this device's keypair. */
    @Throws(IOException::class)
    fun encryptFile(source: File, target: File, recipientPublicKeyBase64: String) {
        if (!source.exists() || source.length() == 0L) {
            throw IOException("Database snapshot is missing or empty")
        }
        val key = sodium.randomBytesBuf(SecretStream.KEYBYTES)
        val header = ByteArray(SecretStream.HEADERBYTES)
        val packed = ByteArray(PACKED_KEY_HEADER_LEN)
        try {
            val state = SecretStream.State()
            if (!stream.cryptoSecretStreamInitPush(state, header, key)) {
                throw IOException("Couldn't initialize encryption stream")
            }
            System.arraycopy(key, 0, packed, 0, SecretStream.KEYBYTES)
            System.arraycopy(header, 0, packed, SecretStream.KEYBYTES, SecretStream.HEADERBYTES)

            val boxed = CryptoManager.boxSeal(packed, recipientPublicKeyBase64)
                ?: throw IOException("Couldn't encrypt transfer key for the target device")
            if (boxed.size != BOXED_LEN) {
                throw IOException("Unexpected sealed header length")
            }

            target.parentFile?.mkdirs()
            val plain = ByteArray(CHUNK)
            val cipher = ByteArray(CHUNK + SecretStream.ABYTES)
            var remaining = source.length()
            DataInputStream(source.inputStream().buffered()).use { input ->
                target.outputStream().buffered().use { output ->
                    output.write(MAGIC)
                    output.write(boxed)
                    while (remaining > 0L) {
                        val n = minOf(remaining, CHUNK.toLong()).toInt()
                        input.readFully(plain, 0, n)
                        remaining -= n
                        val tag = if (remaining == 0L) SecretStream.TAG_FINAL else SecretStream.TAG_MESSAGE
                        if (!stream.cryptoSecretStreamPush(state, cipher, plain, n.toLong(), tag)) {
                            throw IOException("History encryption failed")
                        }
                        output.write(cipher, 0, n + SecretStream.ABYTES)
                    }
                }
            }
            plain.fill(0)
        } finally {
            key.fill(0)
            packed.fill(0)
        }
    }

    /**
     * Decrypts and authenticates [source] from [senderPublicKeyBase64] into [target] using
     * [recipientKeyPair] (Device B's freshly generated keypair).
     */
    @Throws(IOException::class)
    fun decryptFile(
        source: File,
        target: File,
        senderPublicKeyBase64: String,
        recipientKeyPair: DeviceKeyPair,
    ) {
        val headerSize = MAGIC.size + BOXED_LEN
        if (!source.exists() || source.length() <= headerSize + SecretStream.ABYTES) {
            throw IOException("Encrypted history file is missing or incomplete")
        }

        val magic = ByteArray(MAGIC.size)
        val boxed = ByteArray(BOXED_LEN)
        var packed: ByteArray? = null
        val key = ByteArray(SecretStream.KEYBYTES)
        val streamHeader = ByteArray(SecretStream.HEADERBYTES)

        try {
            target.parentFile?.mkdirs()
            DataInputStream(source.inputStream().buffered()).use { input ->
                input.readFully(magic)
                if (!magic.contentEquals(MAGIC)) {
                    throw IOException("Unsupported encrypted history format")
                }
                input.readFully(boxed)

                packed = CryptoManager.boxOpen(boxed, senderPublicKeyBase64, recipientKeyPair)
                    ?: throw IOException("Couldn't decrypt or verify history from the other device")
                if (packed!!.size != PACKED_KEY_HEADER_LEN) {
                    throw IOException("Invalid history decryption header")
                }
                System.arraycopy(packed!!, 0, key, 0, SecretStream.KEYBYTES)
                System.arraycopy(packed!!, SecretStream.KEYBYTES, streamHeader, 0, SecretStream.HEADERBYTES)

                val state = SecretStream.State()
                if (!stream.cryptoSecretStreamInitPull(state, streamHeader, key)) {
                    throw IOException("Couldn't initialize decryption stream")
                }

                val cipher = ByteArray(CHUNK + SecretStream.ABYTES)
                val plain = ByteArray(CHUNK)
                val tag = ByteArray(1)
                var remaining = source.length() - headerSize
                target.outputStream().buffered().use { output ->
                    while (remaining > 0L) {
                        val n = minOf(remaining, cipher.size.toLong()).toInt()
                        if (n <= SecretStream.ABYTES) {
                            throw IOException("Encrypted history file is damaged")
                        }
                        input.readFully(cipher, 0, n)
                        remaining -= n
                        if (!stream.cryptoSecretStreamPull(state, plain, tag, cipher, n.toLong())) {
                            throw IOException("Encrypted history authentication failed")
                        }
                        if ((remaining == 0L) != (tag[0] == SecretStream.TAG_FINAL)) {
                            throw IOException("Encrypted history file is truncated")
                        }
                        output.write(plain, 0, n - SecretStream.ABYTES)
                    }
                }
                plain.fill(0)
            }
        } finally {
            packed?.fill(0)
            key.fill(0)
        }
    }
}
