package com.myclivebot.membership

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

/**
 * Wire-format helpers shared with backend device-registration and signed-request
 * verification. This class deliberately contains no network or UI behavior.
 */
object DeviceSignatureProtocol {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun base64Url(bytes: ByteArray): String = encoder.encodeToString(bytes)

    fun decodeBase64Url(value: String): ByteArray {
        require(value.isNotEmpty() && value.matches(Regex("^[A-Za-z0-9_-]+$")))
        val decoded = decoder.decode(value)
        require(base64Url(decoded) == value) { "Non-canonical base64url" }
        return decoded
    }

    fun sha256Base64Url(bytes: ByteArray): String =
        base64Url(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** RFC 7638 thumbprint for the exact P-256 public JWK fields. */
    fun p256JwkThumbprint(x: String, y: String): String {
        val xb = decodeBase64Url(x)
        val yb = decodeBase64Url(y)
        require(xb.size == 32 && yb.size == 32)
        val canonical = """{"crv":"P-256","kty":"EC","x":"$x","y":"$y"}"""
        return sha256Base64Url(canonical.toByteArray(StandardCharsets.UTF_8))
    }

    /**
     * Exact JSON.stringify array contract used by device-registration-service.ts.
     * Inputs are escaped using JSON string rules; numeric timestamp is unquoted.
     */
    fun registrationPayload(
        challengeId: String,
        challenge: String,
        keyThumbprint: String,
        platform: String,
        label: String,
        appVersion: String,
        timestamp: Long,
        idempotencyKey: String
    ): ByteArray {
        require(timestamp > 0)
        val fields = listOf(
            "TikTokReader device registration v1", challengeId, challenge,
            keyThumbprint, platform, label, appVersion
        )
        val json = fields.joinToString(separator = ",", prefix = "[", postfix = ",$timestamp,${quote(idempotencyKey)}]") { quote(it) }
        return json.toByteArray(StandardCharsets.UTF_8)
    }

    /** METHOD\nPATH_AND_QUERY\nBASE64URL(SHA256(BODY))\nTIMESTAMP\nNONCE\nREQUEST_ID\nDEVICE_ID */
    fun signedRequestPayload(
        method: String,
        pathAndQuery: String,
        body: ByteArray,
        timestamp: Long,
        nonce: String,
        requestId: String,
        deviceId: String
    ): ByteArray {
        require(method.matches(Regex("^[A-Z]{3,10}$")))
        require(pathAndQuery.startsWith("/") && !pathAndQuery.startsWith("//"))
        require(!pathAndQuery.contains('#') && !pathAndQuery.contains('\n') && !pathAndQuery.contains('\r'))
        require(timestamp > 0)
        val bodyDigest = sha256Base64Url(body)
        return listOf(method, pathAndQuery, bodyDigest, timestamp.toString(), nonce, requestId, deviceId)
            .joinToString("\n").toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * Android's Signature("SHA256withECDSA") commonly emits ASN.1 DER.
     * The Worker expects IEEE-P1363 r||s, exactly 32 bytes each.
     */
    fun derEcdsaToP1363(der: ByteArray): ByteArray {
        require(der.size in 8..80 && der[0] == 0x30.toByte())
        var offset = 1
        val sequenceLength = readLength(der, offset).also { offset = it.second }.first
        require(sequenceLength == der.size - offset)
        require(der[offset++] == 0x02.toByte())
        val rLength = readLength(der, offset).also { offset = it.second }.first
        val rStart = offset
        offset += rLength
        require(offset < der.size && der[offset++] == 0x02.toByte())
        val sLength = readLength(der, offset).also { offset = it.second }.first
        val sStart = offset
        offset += sLength
        require(offset == der.size)
        val r = normalizeInteger(der.copyOfRange(rStart, rStart + rLength))
        val s = normalizeInteger(der.copyOfRange(sStart, sStart + sLength))
        return r + s
    }

    private fun readLength(bytes: ByteArray, start: Int): Pair<Int, Int> {
        require(start < bytes.size)
        val first = bytes[start].toInt() and 0xff
        if (first < 0x80) return first to start + 1
        val count = first and 0x7f
        require(count in 1..2 && start + count < bytes.size)
        require(bytes[start + 1] != 0.toByte())
        var value = 0
        for (i in 0 until count) value = (value shl 8) or (bytes[start + 1 + i].toInt() and 0xff)
        require(value >= 0x80)
        return value to start + 1 + count
    }

    private fun normalizeInteger(value: ByteArray): ByteArray {
        require(value.isNotEmpty() && (value[0].toInt() and 0x80) == 0)
        var first = 0
        while (first < value.size - 1 && value[first] == 0.toByte()) first++
        val magnitude = value.copyOfRange(first, value.size)
        require(magnitude.size <= 32)
        return ByteArray(32 - magnitude.size) + magnitude
    }

    private fun quote(value: String): String = buildString {
        append('"')
        value.forEach { c ->
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }
}
