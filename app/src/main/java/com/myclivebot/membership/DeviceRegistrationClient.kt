package com.myclivebot.membership

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Staging-only device enrollment. Uses the non-exportable Android Keystore key
 * and never logs or persists bootstrap/session credentials.
 */
class DeviceRegistrationClient(
    private val keyStore: AndroidDeviceKeyStore = AndroidDeviceKeyStore(),
    private val http: OkHttpClient = DEFAULT_HTTP,
) {
    data class RegisteredDevice(
        val deviceId: String,
        val familyId: String,
        val sessionId: String,
        val accessToken: String,
        val refreshToken: String,
        val accessExpiresAt: Long,
        val refreshIdleExpiresAt: Long,
        val absoluteExpiresAt: Long,
    )

    sealed class Result<out T> {
        data class Success<T>(val value: T) : Result<T>()
        data class Failure(val code: String, val httpStatus: Int) : Result<Nothing>()
    }

    suspend fun register(
        login: NativeAuthClient.FinalizedLogin,
        label: String,
        appVersion: String,
        pendingStore: PendingRegistrationStore,
    ): Result<RegisteredDevice> = withContext(Dispatchers.IO) {
        if (!label.matches(DEVICE_LABEL) || !appVersion.matches(APP_VERSION)) {
            return@withContext Result.Failure("INVALID_LOCAL_INPUT", 0)
        }
        try {
            val jwk = keyStore.getOrCreatePublicJwk()
            val thumbprint = DeviceSignatureProtocol.p256JwkThumbprint(jwk.x, jwk.y)
            val challengeBody = JSONObject().put("bootstrapCredential", login.bootstrapCredential).toString()
            val challengeResult = execute("/v1/devices/register/challenge", challengeBody) { json ->
                RegistrationChallenge(
                    challengeId = json.getString("challengeId"),
                    challenge = json.getString("challenge"),
                    expiresAt = json.getLong("expiresAt"),
                )
            }
            if (challengeResult !is Result.Success) return@withContext challengeResult.castFailure()
            val challenge = challengeResult.value
            val now = System.currentTimeMillis() / 1000
            if (!challenge.challengeId.matches(UUID) || !challenge.challenge.matches(TOKEN) ||
                challenge.expiresAt <= now || challenge.expiresAt > now + 180 ||
                login.expiresAt <= now) {
                return@withContext Result.Failure("CHALLENGE_NOT_AVAILABLE", 0)
            }

            val idempotencyKey = randomBase64Url(24)
            val payload = DeviceSignatureProtocol.registrationPayload(
                challenge.challengeId, challenge.challenge, thumbprint,
                "ANDROID", label, appVersion, now, idempotencyKey,
            )
            val signature = keyStore.signRegistration(payload)
            val publicKey = JSONObject()
                .put("kty", jwk.kty).put("crv", jwk.crv)
                .put("x", jwk.x).put("y", jwk.y)
            val registrationBody = JSONObject()
                .put("bootstrapCredential", login.bootstrapCredential)
                .put("challengeId", challenge.challengeId)
                .put("challenge", challenge.challenge)
                .put("publicKey", publicKey)
                .put("platform", "ANDROID")
                .put("label", label)
                .put("appVersion", appVersion)
                .put("timestamp", now)
                .put("idempotencyKey", idempotencyKey)
                .put("signature", signature)
                .toString()

            if (!pendingStore.save(registrationBody)) {
                return@withContext Result.Failure("PENDING_REGISTRATION_STORAGE_FAILED", 0)
            }
            val result = execute("/v1/devices/register/complete", registrationBody) { json ->
                parseRegisteredDevice(json, now)
            }
            if (result is Result.Success) pendingStore.clear()
            result
        } catch (_: Exception) {
            Result.Failure("LOCAL_PROTOCOL_OR_KEY_ERROR", 0)
        }
    }

    /**
     * Replays the exact encrypted request after process death or a lost response.
     * The backend idempotency cache is short-lived, so expired pending requests
     * are discarded by PendingRegistrationStore rather than regenerated.
     */
    suspend fun retryPending(
        pendingStore: PendingRegistrationStore,
    ): Result<RegisteredDevice>? = withContext(Dispatchers.IO) {
        val pending = pendingStore.read() ?: return@withContext null
        val result = execute("/v1/devices/register/complete", pending.body) { json ->
            parseRegisteredDevice(json, System.currentTimeMillis() / 1000)
        }
        if (result is Result.Success) pendingStore.clear()
        result
    }

    private fun parseRegisteredDevice(json: JSONObject, now: Long): RegisteredDevice =
        RegisteredDevice(
            deviceId = json.getString("deviceId"),
            familyId = json.getString("familyId"),
            sessionId = json.getString("sessionId"),
            accessToken = json.getString("accessToken"),
            refreshToken = json.getString("refreshToken"),
            accessExpiresAt = json.getLong("accessExpiresAt"),
            refreshIdleExpiresAt = json.getLong("refreshIdleExpiresAt"),
            absoluteExpiresAt = json.getLong("absoluteExpiresAt"),
        ).also {
            require(it.deviceId.matches(UUID) && it.familyId.matches(UUID) &&
                it.sessionId.matches(UUID) && it.accessToken.matches(TOKEN) &&
                it.refreshToken.matches(TOKEN) && it.accessExpiresAt > now &&
                it.refreshIdleExpiresAt > it.accessExpiresAt &&
                it.absoluteExpiresAt >= it.refreshIdleExpiresAt)
        }

    private data class RegistrationChallenge(
        val challengeId: String,
        val challenge: String,
        val expiresAt: Long,
    )

    private fun <T> execute(path: String, body: String, parse: (JSONObject) -> T): Result<T> {
        val request = Request.Builder().url(STAGING_ORIGIN + path)
            .post(body.toRequestBody(JSON))
            .header("Accept", "application/json")
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val code = runCatching {
                        JSONObject(text).getJSONObject("error").getString("code")
                    }.getOrDefault("HTTP_${response.code}")
                    Result.Failure(code, response.code)
                } else {
                    Result.Success(parse(JSONObject(text)))
                }
            }
        } catch (_: Exception) {
            Result.Failure("NETWORK_OR_RESPONSE_ERROR", 0)
        }
    }

    private fun randomBase64Url(size: Int): String =
        ByteArray(size).also(random::nextBytes).let(DeviceSignatureProtocol::base64Url)

    private fun <T> Result<T>.castFailure(): Result.Failure =
        (this as Result.Failure)

    companion object {
        const val STAGING_ORIGIN = NativeAuthClient.STAGING_ORIGIN
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val random = SecureRandom()
        private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
        private val TOKEN = Regex("^[A-Za-z0-9_-]{43}$")
        private val DEVICE_LABEL = Regex("^[A-Za-z0-9][A-Za-z0-9 ._-]{0,47}$")
        private val APP_VERSION = Regex("^[A-Za-z0-9][A-Za-z0-9.+_-]{0,31}$")
        private val DEFAULT_HTTP = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
