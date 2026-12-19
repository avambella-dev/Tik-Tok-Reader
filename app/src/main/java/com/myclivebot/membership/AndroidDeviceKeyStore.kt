package com.myclivebot.membership

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * Non-exportable P-256 device identity backed by Android Keystore.
 *
 * This class performs local key operations only. It does not register devices,
 * persist bearer tokens, or make network/UI decisions.
 */
class AndroidDeviceKeyStore(
    private val alias: String = DEFAULT_ALIAS,
) {
    init {
        require(alias.matches(Regex("^[A-Za-z0-9_.-]{1,128}$")))
    }

    data class PublicJwk(
        val kty: String = "EC",
        val crv: String = "P-256",
        val x: String,
        val y: String,
    ) {
        fun asJsonFields(): Map<String, String> = mapOf(
            "kty" to kty,
            "crv" to crv,
            "x" to x,
            "y" to y,
        )
    }

    /** Creates the key once. An incomplete existing alias is treated as corruption. */
    @Synchronized
    fun getOrCreatePublicJwk(): PublicJwk {
        val keyStore = loadKeyStore()
        val privateKey = keyStore.getKey(alias, null)
        val certificate = keyStore.getCertificate(alias)

        if (privateKey == null && certificate == null) {
            generateKeyPair()
        } else if (privateKey == null || certificate == null) {
            throw IllegalStateException("Android Keystore device key is incomplete")
        }

        return readPublicJwk()
    }

    /** Reads the already enrolled identity without ever generating a replacement key. */
    @Synchronized
    fun getExistingPublicJwk(): PublicJwk {
        val keyStore = loadKeyStore()
        val privateKey = keyStore.getKey(alias, null)
        val certificate = keyStore.getCertificate(alias)
        if (privateKey == null || certificate == null) {
            throw IllegalStateException("Android Keystore device key is unavailable or incomplete")
        }
        return readPublicJwk()
    }

    private fun readPublicJwk(): PublicJwk {
        val publicKey = loadKeyStore().getCertificate(alias)?.publicKey as? ECPublicKey
            ?: throw IllegalStateException("Android Keystore public key is unavailable")
        return PublicJwk(
            x = DeviceSignatureProtocol.base64Url(fixedWidthUnsigned(publicKey.w.affineX)),
            y = DeviceSignatureProtocol.base64Url(fixedWidthUnsigned(publicKey.w.affineY)),
        )
    }

    /** Signs the exact UTF-8 canonical registration payload using SHA256withECDSA. */
    fun signRegistration(payload: ByteArray): String = sign(payload)

    /** Signs the exact UTF-8 canonical protected-request payload using SHA256withECDSA. */
    fun signDeviceRequest(payload: ByteArray): String = sign(payload)

    private fun sign(payload: ByteArray): String {
        require(payload.isNotEmpty())
        val keyStore = loadKeyStore()
        val privateKey = keyStore.getKey(alias, null)
            ?: throw IllegalStateException("Android Keystore device key has not been created")
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(privateKey as java.security.PrivateKey)
        signer.update(payload)
        val derSignature = signer.sign()
        val rawSignature = DeviceSignatureProtocol.derEcdsaToP1363(derSignature)
        check(rawSignature.size == 64) { "Unexpected P-256 signature length" }
        return DeviceSignatureProtocol.base64Url(rawSignature)
    }

    private fun generateKeyPair() {
        val generator = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC,
            ANDROID_KEY_STORE,
        )
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec(CURVE))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)
            .setInvalidatedByBiometricEnrollment(false)
            .build()
        generator.initialize(spec)
        generator.generateKeyPair()
    }

    private fun loadKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply {
        load(null)
    }

    companion object {
        const val DEFAULT_ALIAS = "com.tiktokreader.device-signing.v1"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val CURVE = "secp256r1"

        /** Encodes an EC coordinate as exactly 32 unsigned big-endian bytes. */
        internal fun fixedWidthUnsigned(value: BigInteger): ByteArray {
            require(value.signum() >= 0)
            val encoded = value.toByteArray()
            val magnitude = if (encoded.size > 1 && encoded[0] == 0.toByte()) {
                encoded.copyOfRange(1, encoded.size)
            } else {
                encoded
            }
            require(magnitude.size <= 32) { "P-256 coordinate exceeds 32 bytes" }
            return ByteArray(32 - magnitude.size) + magnitude
        }
    }
}
