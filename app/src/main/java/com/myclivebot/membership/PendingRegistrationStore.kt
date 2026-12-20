package com.myclivebot.membership

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Short-lived encrypted recovery for an in-flight device registration.
 *
 * The exact JSON request (including its idempotency key and signature) is
 * retained so a retry can ask the backend for the exact same result. The
 * request is never written to plaintext preferences or logs.
 */
class PendingRegistrationStore(context: Context) {
    data class PendingRequest(val body: String, val savedAt: Long)

    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    @Synchronized
    fun save(body: String, nowSeconds: Long = System.currentTimeMillis() / 1000): Boolean {
        if (body.isBlank() || body.length > MAX_BODY_CHARS || nowSeconds <= 0) return false
        return try {
            val iv = ByteArray(IV_BYTES).also(random::nextBytes)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
            val payload = JSONObject().put("body", body).put("savedAt", nowSeconds).toString()
            val ciphertext = cipher.doFinal(payload.toByteArray(Charsets.UTF_8))
            preferences.edit()
                .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString(KEY_CIPHERTEXT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .commit()
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun read(nowSeconds: Long = System.currentTimeMillis() / 1000): PendingRequest? {
        val ivText = preferences.getString(KEY_IV, null)
        val ciphertextText = preferences.getString(KEY_CIPHERTEXT, null)
        if (ivText == null && ciphertextText == null) return null
        if (ivText == null || ciphertextText == null) {
            clear()
            return null
        }
        return try {
            val iv = Base64.decode(ivText, Base64.NO_WRAP)
            val ciphertext = Base64.decode(ciphertextText, Base64.NO_WRAP)
            require(iv.size == IV_BYTES && ciphertext.size >= TAG_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getExistingKey(), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
            val json = JSONObject(cipher.doFinal(ciphertext).toString(Charsets.UTF_8))
            require(json.length() == 2)
            val body = json.getString("body")
            val savedAt = json.getLong("savedAt")
            require(body.isNotBlank() && body.length <= MAX_BODY_CHARS && savedAt > 0)
            if (nowSeconds < savedAt || nowSeconds - savedAt > RETRY_WINDOW_SECONDS) {
                clear()
                null
            } else {
                PendingRequest(body, savedAt)
            }
        } catch (_: Exception) {
            clear()
            null
        }
    }

    @Synchronized
    fun hasPendingRecord(): Boolean =
        preferences.contains(KEY_IV) || preferences.contains(KEY_CIPHERTEXT)

    @Synchronized
    fun clear() {
        preferences.edit().clear().commit()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = loadKeyStore()
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun getExistingKey(): SecretKey =
        (loadKeyStore().getKey(KEY_ALIAS, null) as? SecretKey)
            ?: throw IllegalStateException("Pending registration encryption key is unavailable")

    private fun loadKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }

    companion object {
        private const val PREFERENCES_NAME = "ttr_pending_registration_v1"
        private const val KEY_ALIAS = "com.tiktokreader.pending-registration-encryption.v1"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = 16
        private const val MAX_BODY_CHARS = 16_384
        // Backend stores encrypted idempotent responses for 120 seconds.
        // Keep a safety margin for clock skew and request processing time.
        private const val RETRY_WINDOW_SECONDS = 90L
        private const val AAD = "TikTokReader pending registration v1"
        private const val KEY_IV = "iv"
        private const val KEY_CIPHERTEXT = "ciphertext"
        private val random = SecureRandom()
    }
}
