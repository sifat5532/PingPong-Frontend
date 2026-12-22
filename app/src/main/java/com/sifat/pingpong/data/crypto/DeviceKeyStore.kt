package com.sifat.pingpong.data.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Raw Curve25519 (X25519) keypair for this device (32-byte public key + 32-byte secret key).
 * Never log [secretKey] or convert it to a plain string outside [DeviceKeyStore].
 */
class DeviceKeyPair(
    val publicKey: ByteArray,
    val secretKey: ByteArray,
) {
    /** Base64 (NO_WRAP) encoding of [publicKey] (44 chars; fits backend's 64-char limit). */
    val publicKeyBase64: String
        get() = Base64.encodeToString(publicKey, Base64.NO_WRAP)

    /** Zeroes sensitive key bytes in memory once no longer needed. */
    fun clear() {
        secretKey.fill(0)
    }

    override fun toString() = "DeviceKeyPair(publicKeyLen=${publicKey.size})"
}

/**
 * Stores this device's libsodium X25519 keypair encrypted with AES-256-GCM.
 * The wrapping key lives in Android Keystore (non-exportable, hardware-backed where available).
 * Stored inside `pingpong_secure.xml`, which is excluded from cloud backups and device transfers
 * (see res/xml/backup_rules.xml and res/xml/data_extraction_rules.xml).
 */
class DeviceKeyStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    @Volatile private var cachedKey: SecretKey? = null

    /** Returns the stored keypair, or null when missing / unreadable. */
    fun load(): DeviceKeyPair? {
        val blob = prefs.getString(KEY_DEVICE_KEYPAIR, null) ?: return null
        return try {
            val json = JSONObject(decrypt(blob))
            val pub = Base64.decode(json.getString("pk"), Base64.NO_WRAP)
            val sec = Base64.decode(json.getString("sk"), Base64.NO_WRAP)
            if (pub.size != KEY_SIZE || sec.size != KEY_SIZE) {
                sec.fill(0)
                null
            } else {
                DeviceKeyPair(pub, sec)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Saves [keyPair] encrypted in Keystore-backed preferences. */
    fun save(keyPair: DeviceKeyPair) {
        val json = JSONObject()
            .put("pk", Base64.encodeToString(keyPair.publicKey, Base64.NO_WRAP))
            .put("sk", Base64.encodeToString(keyPair.secretKey, Base64.NO_WRAP))
        val blob = encrypt(json.toString())
        prefs.edit().putString(KEY_DEVICE_KEYPAIR, blob).commit()
    }

    /** Removes the stored keypair (e.g. on logout). */
    fun clear() {
        prefs.edit().remove(KEY_DEVICE_KEYPAIR).commit()
    }

    // ---------- Android Keystore AES-256-GCM wrapper ----------

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        synchronized(this) {
            cachedKey?.let { return it }
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let {
                cachedKey = it
                return it
            }

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            return generator.generateKey().also { cachedKey = it }
        }
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(blob: String): String {
        val all = Base64.decode(blob, Base64.NO_WRAP)
        val iv = all.copyOfRange(0, IV_SIZE)
        val encrypted = all.copyOfRange(IV_SIZE, all.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private companion object {
        const val PREFS_NAME = "pingpong_secure"
        const val KEY_DEVICE_KEYPAIR = "device_box_keypair"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "pingpong_device_crypto_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val KEY_SIZE = 32
    }
}
