package com.sifat.pingpong.data.crypto

import android.content.Context
import android.util.Base64
import android.util.Log
import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid
import com.goterl.lazysodium.interfaces.Box

/**
 * End-to-end encryption using libsodium `crypto_box_easy` / `crypto_box_open_easy`
 * (X25519 key agreement + XSalsa20-Poly1305 authenticated encryption).
 *
 * Sender authentication note:
 * Because the backend's `public_key` column is capped at 64 chars (fits one 32-byte Curve25519 key
 * encoded as 44 Base64 chars, not a separate Ed25519 signing key), `crypto_box_easy` provides
 * cryptographic sender authentication directly: only the holder of the sender's secret key
 * matching the server-registered `devices.public_key` for `sender_device_id` can produce a valid
 * Poly1305 MAC for the shared X25519 secret.
 *
 * Wire format for `ciphertext`: `Base64.NO_WRAP(nonce[24] || crypto_box_easy_output)`.
 */
object CryptoManager {

    private const val TAG = "PingPongCrypto"

    private lateinit var keyStore: DeviceKeyStore
    private val sodium: LazySodiumAndroid by lazy { LazySodiumAndroid(SodiumAndroid()) }

    @Volatile private var cachedKeyPair: DeviceKeyPair? = null

    /** Call once during startup (MainActivity.onCreate or PushRouter before decrypting). */
    fun init(context: Context) {
        synchronized(this) {
            if (::keyStore.isInitialized) return
            keyStore = DeviceKeyStore(context.applicationContext)
        }
    }

    /** Pre-initializes native libsodium and loads the stored keypair off the main thread. */
    fun warmUp() {
        sodium
        synchronized(this) { ensureLoaded() }
    }

    /** Generates a fresh Curve25519 keypair. Not persisted until [persistKeyPair] is called. */
    fun generateKeyPair(): DeviceKeyPair {
        val pk = ByteArray(Box.PUBLICKEYBYTES)
        val sk = ByteArray(Box.SECRETKEYBYTES)
        val ok = sodium.cryptoBoxKeypair(pk, sk)
        check(ok) { "libsodium cryptoBoxKeypair failed" }
        return DeviceKeyPair(pk, sk)
    }

    /** Persists the device keypair encrypted in Android Keystore-backed storage. */
    fun persistKeyPair(keyPair: DeviceKeyPair) {
        synchronized(this) {
            check(::keyStore.isInitialized) { "CryptoManager.init(context) was not called" }
            keyStore.save(keyPair)
            cachedKeyPair = DeviceKeyPair(
                publicKey = keyPair.publicKey.copyOf(),
                secretKey = keyPair.secretKey.copyOf(),
            )
        }
    }

    /** Clears the keypair from memory and secure storage (called on logout). */
    fun clearKeys() {
        synchronized(this) {
            cachedKeyPair?.clear()
            cachedKeyPair = null
            if (::keyStore.isInitialized) keyStore.clear()
        }
    }

    /** This device's Base64-encoded public key, or null if none is stored yet. */
    fun myPublicKeyBase64(): String? = synchronized(this) {
        ensureLoaded()?.publicKeyBase64
    }

    /** True if this device has a real libsodium keypair stored locally. */
    fun hasKeyPair(): Boolean = synchronized(this) {
        ensureLoaded() != null
    }

    /**
     * Encrypts [plaintext] (UTF-8 JSON) for a single recipient device public key.
     * Returns Base64(NO_WRAP) of `nonce[24] || ciphertext[plaintext.len + 16]`, or null if the
     * recipient key is invalid or this device has no keypair.
     */
    fun encryptForDevice(plaintext: String, recipientPublicKeyBase64: String): String? {
        val myKeys = synchronized(this) { ensureLoaded() } ?: run {
            Log.e(TAG, "No local device keypair available for encryption")
            return null
        }
        val recipientPk = decodePublicKey(recipientPublicKeyBase64) ?: run {
            Log.w(TAG, "Skipping device with invalid/legacy public key")
            return null
        }
        val messageBytes = plaintext.toByteArray(Charsets.UTF_8)
        val nonce = sodium.randomBytesBuf(Box.NONCEBYTES)
        val cipher = ByteArray(messageBytes.size + Box.MACBYTES)
        val ok = sodium.cryptoBoxEasy(
            cipher,
            messageBytes,
            messageBytes.size.toLong(),
            nonce,
            recipientPk,
            myKeys.secretKey
        )
        messageBytes.fill(0)
        if (!ok) {
            Log.e(TAG, "cryptoBoxEasy failed")
            return null
        }
        return Base64.encodeToString(nonce + cipher, Base64.NO_WRAP)
    }

    /**
     * Decrypts and authenticates a Base64(NO_WRAP) `nonce[24] || box` payload from [senderPublicKeyBase64].
     * Returns null if decryption or MAC authentication fails (wrong key, tampered payload, legacy key).
     */
    fun decryptFromDevice(ciphertextBase64: String, senderPublicKeyBase64: String): String? {
        val myKeys = synchronized(this) { ensureLoaded() } ?: run {
            Log.e(TAG, "No local device keypair available for decryption")
            return null
        }
        val senderPk = decodePublicKey(senderPublicKeyBase64) ?: run {
            Log.w(TAG, "Sender device has invalid/legacy public key")
            return null
        }
        val raw = try {
            Base64.decode(ciphertextBase64, Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            Log.w(TAG, "Malformed base64 ciphertext")
            return null
        }
        if (raw.size < Box.NONCEBYTES + Box.MACBYTES) {
            Log.w(TAG, "Ciphertext shorter than nonce + MAC")
            return null
        }
        val nonce = raw.copyOfRange(0, Box.NONCEBYTES)
        val cipher = raw.copyOfRange(Box.NONCEBYTES, raw.size)
        val plain = ByteArray(cipher.size - Box.MACBYTES)
        val ok = sodium.cryptoBoxOpenEasy(
            plain,
            cipher,
            cipher.size.toLong(),
            nonce,
            senderPk,
            myKeys.secretKey
        )
        if (!ok) {
            Log.w(TAG, "Failed to decrypt/authenticate message")
            return null
        }
        return String(plain, Charsets.UTF_8).also { plain.fill(0) }
    }

    /**
     * Encrypts and authenticates raw [plain] bytes for [recipientPublicKeyBase64].
     * Returns `nonce[24] || box_ciphertext[plain.len + 16]`, or null on failure.
     */
    internal fun boxSeal(
        plain: ByteArray,
        recipientPublicKeyBase64: String,
        senderKeyPair: DeviceKeyPair? = null,
    ): ByteArray? {
        val myKeys = senderKeyPair ?: synchronized(this) { ensureLoaded() } ?: run {
            Log.e(TAG, "No local device keypair available for boxSeal")
            return null
        }
        val recipientPk = decodePublicKey(recipientPublicKeyBase64) ?: run {
            Log.w(TAG, "Invalid recipient public key")
            return null
        }
        val nonce = sodium.randomBytesBuf(Box.NONCEBYTES)
        val cipher = ByteArray(plain.size + Box.MACBYTES)
        val ok = sodium.cryptoBoxEasy(cipher, plain, plain.size.toLong(), nonce, recipientPk, myKeys.secretKey)
        if (!ok) {
            Log.e(TAG, "cryptoBoxEasy failed")
            return null
        }
        return nonce + cipher
    }

    /**
     * Decrypts and authenticates raw `nonce[24] || box_ciphertext` bytes from [senderPublicKeyBase64].
     * Returns plaintext bytes, or null on failure / wrong key / tampered data.
     */
    internal fun boxOpen(
        nonceAndCipher: ByteArray,
        senderPublicKeyBase64: String,
        recipientKeyPair: DeviceKeyPair? = null,
    ): ByteArray? {
        val myKeys = recipientKeyPair ?: synchronized(this) { ensureLoaded() } ?: run {
            Log.e(TAG, "No local device keypair available for boxOpen")
            return null
        }
        val senderPk = decodePublicKey(senderPublicKeyBase64) ?: run {
            Log.w(TAG, "Invalid sender public key")
            return null
        }
        if (nonceAndCipher.size < Box.NONCEBYTES + Box.MACBYTES) {
            Log.w(TAG, "Box ciphertext shorter than nonce + MAC")
            return null
        }
        val nonce = nonceAndCipher.copyOfRange(0, Box.NONCEBYTES)
        val cipher = nonceAndCipher.copyOfRange(Box.NONCEBYTES, nonceAndCipher.size)
        val plain = ByteArray(cipher.size - Box.MACBYTES)
        val ok = sodium.cryptoBoxOpenEasy(plain, cipher, cipher.size.toLong(), nonce, senderPk, myKeys.secretKey)
        if (!ok) {
            Log.w(TAG, "cryptoBoxOpenEasy failed")
            return null
        }
        return plain
    }

    /** Decodes a Base64 X25519 public key into 32 bytes; returns null for invalid/placeholder keys. */
    fun decodePublicKey(encoded: String?): ByteArray? {
        if (encoded.isNullOrBlank()) return null
        return try {
            val bytes = Base64.decode(encoded.trim(), Base64.NO_WRAP)
            if (bytes.size == Box.PUBLICKEYBYTES) bytes else null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun ensureLoaded(): DeviceKeyPair? {
        cachedKeyPair?.let { return it }
        if (!::keyStore.isInitialized) return null
        return keyStore.load()?.also { cachedKeyPair = it }
    }
}
