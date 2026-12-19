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
 * Encrypted at-rest storage for first-party session credentials.
 *
 * The AES-256-GCM key is non-exportable in Android Keystore. Only the
 * ciphertext and a fresh 96-bit IV are written to app-private preferences.
 * No token is logged, placed in a URL, or stored in plaintext preferences.
 */
class SessionTokenStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    data class Credentials(
        val deviceId: String,
        val familyId: String,
        val sessionId: String,
        val accessToken: String,
        val refreshToken: String,
        val accessExpiresAt: Long,
        val refreshIdleExpiresAt: Long,
        val absoluteExpiresAt: Long,
        val pendingRefreshIdempotencyKey: String? = null,
    )

    sealed class ReadResult {
        data class Available(val credentials: Credentials) : ReadResult()
        object Empty : ReadResult()
        object Expired : ReadResult()
        object CorruptOrKeyUnavailable : ReadResult()
    }

    @Synchronized
    fun save(credentials: Credentials): Boolean {
        if (!credentials.isValid()) return false
        return try {
            val iv = ByteArray(GCM_IV_BYTES).also(random::nextBytes)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
            val encrypted = cipher.doFinal(encode(credentials).toByteArray(Charsets.UTF_8))
            preferences.edit()
                .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString(KEY_CIPHERTEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .commit()
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun read(nowSeconds: Long = System.currentTimeMillis() / 1000): ReadResult {
        val ivText = preferences.getString(KEY_IV, null)
        val ciphertextText = preferences.getString(KEY_CIPHERTEXT, null)
        if (ivText == null && ciphertextText == null) return ReadResult.Empty
        if (ivText == null || ciphertextText == null) {
            clear()
            return ReadResult.CorruptOrKeyUnavailable
        }
        return try {
            val iv = Base64.decode(ivText, Base64.NO_WRAP)
            val ciphertext = Base64.decode(ciphertextText, Base64.NO_WRAP)
            require(iv.size == GCM_IV_BYTES && ciphertext.size >= MIN_CIPHERTEXT_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getExistingKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
            val plaintext = cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
            val credentials = decode(plaintext)
            if (!credentials.isValid()) {
                clear()
                ReadResult.CorruptOrKeyUnavailable
            } else if (credentials.refreshIdleExpiresAt <= nowSeconds ||
                credentials.absoluteExpiresAt <= nowSeconds) {
                clear()
                ReadResult.Expired
            } else {
                ReadResult.Available(credentials)
            }
        } catch (_: Exception) {
            clear()
            ReadResult.CorruptOrKeyUnavailable
        }
    }

    @Synchronized
    fun clear() {
        preferences.edit().clear().commit()
    }

    private fun encode(value: Credentials): String = JSONObject()
        .put("deviceId", value.deviceId)
        .put("familyId", value.familyId)
        .put("sessionId", value.sessionId)
        .put("accessToken", value.accessToken)
        .put("refreshToken", value.refreshToken)
        .put("accessExpiresAt", value.accessExpiresAt)
        .put("refreshIdleExpiresAt", value.refreshIdleExpiresAt)
        .put("absoluteExpiresAt", value.absoluteExpiresAt)
        .put("pendingRefreshIdempotencyKey", value.pendingRefreshIdempotencyKey)
        .toString()

    private fun decode(value: String): Credentials {
        val json = JSONObject(value)
        require(json.length() == 8 || json.length() == 9)
        return Credentials(
            deviceId = json.getString("deviceId"),
            familyId = json.getString("familyId"),
            sessionId = json.getString("sessionId"),
            accessToken = json.getString("accessToken"),
            refreshToken = json.getString("refreshToken"),
            accessExpiresAt = json.getLong("accessExpiresAt"),
            refreshIdleExpiresAt = json.getLong("refreshIdleExpiresAt"),
            absoluteExpiresAt = json.getLong("absoluteExpiresAt"),
            pendingRefreshIdempotencyKey = if (json.has("pendingRefreshIdempotencyKey") &&
                !json.isNull("pendingRefreshIdempotencyKey")) {
                json.getString("pendingRefreshIdempotencyKey")
            } else null,
        )
    }

    private fun Credentials.isValid(): Boolean =
        deviceId.matches(UUID) && familyId.matches(UUID) && sessionId.matches(UUID) &&
            accessToken.matches(TOKEN) && refreshToken.matches(TOKEN) &&
            accessExpiresAt > 0 && refreshIdleExpiresAt >= accessExpiresAt &&
            absoluteExpiresAt >= refreshIdleExpiresAt &&
            (pendingRefreshIdempotencyKey == null ||
                pendingRefreshIdempotencyKey.matches(Regex("^[A-Za-z0-9_-]{22,128}$")))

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
            ?: throw IllegalStateException("Session encryption key is unavailable")

    private fun loadKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }

    companion object {
        private const val PREFERENCES_NAME = "ttr_encrypted_session_v1"
        private const val KEY_ALIAS = "com.tiktokreader.session-encryption.v1"
        private const val KEY_IV = "iv"
        private const val KEY_CIPHERTEXT = "ciphertext"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val MIN_CIPHERTEXT_BYTES = 16
        private const val AAD = "TikTokReader session credentials v1"
        private val random = SecureRandom()
        private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
        private val TOKEN = Regex("^[A-Za-z0-9_-]{43}$")
    }
}
