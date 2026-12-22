package com.sifat.pingpong.data.media

import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid
import com.goterl.lazysodium.interfaces.SecretStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException

/**
 * Per-file encryption with libsodium secretstream (XChaCha20-Poly1305), done in 64 KiB chunks
 * so a 25 MB file never has to sit in memory. The key and header travel inside the E2EE message.
 */
internal object MediaCrypto {

    private const val CHUNK = 64 * 1024

    private val sodium: LazySodiumAndroid by lazy { LazySodiumAndroid(SodiumAndroid()) }
    private val stream: SecretStream.Native get() = sodium

    class Sealed(val key: ByteArray, val header: ByteArray)

    @Throws(IOException::class)
    fun encrypt(source: File, target: File): Sealed {
        val key = sodium.randomBytesBuf(SecretStream.KEYBYTES)
        val header = ByteArray(SecretStream.HEADERBYTES)
        val state = SecretStream.State()
        if (!stream.cryptoSecretStreamInitPush(state, header, key)) throw IOException("Encryption failed")

        val plain = ByteArray(CHUNK)
        val cipher = ByteArray(CHUNK + SecretStream.ABYTES)
        var remaining = source.length()
        DataInputStream(source.inputStream().buffered()).use { input ->
            target.outputStream().buffered().use { output ->
                while (remaining > 0) {
                    val n = minOf(remaining, CHUNK.toLong()).toInt()
                    input.readFully(plain, 0, n)
                    remaining -= n
                    val tag = if (remaining == 0L) SecretStream.TAG_FINAL else SecretStream.TAG_MESSAGE
                    if (!stream.cryptoSecretStreamPush(state, cipher, plain, n.toLong(), tag)) {
                        throw IOException("Encryption failed")
                    }
                    output.write(cipher, 0, n + SecretStream.ABYTES)
                }
            }
        }
        return Sealed(key, header)
    }

    /** Fails on a wrong key, a modified file, or a truncated file. */
    @Throws(IOException::class)
    fun decrypt(source: File, target: File, key: ByteArray, header: ByteArray) {
        if (key.size != SecretStream.KEYBYTES || header.size != SecretStream.HEADERBYTES) {
            throw IOException("Bad file key")
        }
        val state = SecretStream.State()
        if (!stream.cryptoSecretStreamInitPull(state, header, key)) throw IOException("Bad file key")

        val cipher = ByteArray(CHUNK + SecretStream.ABYTES)
        val plain = ByteArray(CHUNK)
        val tag = ByteArray(1)
        var remaining = source.length()
        DataInputStream(source.inputStream().buffered()).use { input ->
            target.outputStream().buffered().use { output ->
                while (remaining > 0) {
                    val n = minOf(remaining, cipher.size.toLong()).toInt()
                    if (n <= SecretStream.ABYTES) throw IOException("File is damaged")
                    input.readFully(cipher, 0, n)
                    remaining -= n
                    if (!stream.cryptoSecretStreamPull(state, plain, tag, cipher, n.toLong())) {
                        throw IOException("File is damaged")
                    }
                    if ((remaining == 0L) != (tag[0] == SecretStream.TAG_FINAL)) {
                        throw IOException("File is incomplete")
                    }
                    output.write(plain, 0, n - SecretStream.ABYTES)
                }
            }
        }
    }
}
