package com.myclivebot.membership

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Rotates first-party sessions using the registered device's non-exportable
 * P-256 key. The exact raw JSON body and origin-form path are signed.
 */
class SessionRefreshClient(
    private val tokenStore: SessionTokenStore,
    private val keyStore: AndroidDeviceKeyStore = AndroidDeviceKeyStore(),
    private val http: OkHttpClient = DEFAULT_HTTP,
) {
    sealed class Result {
        data class Success(val credentials: SessionTokenStore.Credentials, val replayed: Boolean) : Result()
        data class Failure(val code: String, val httpStatus: Int) : Result()
    }

    suspend fun refresh(
        credentials: SessionTokenStore.Credentials,
    ): Result = refreshMutex.withLock {
        withContext(Dispatchers.IO) {
        val activeCredentials = (tokenStore.read() as? SessionTokenStore.ReadResult.Available)?.credentials
            ?: return@withContext Result.Failure("SESSION_NOT_AVAILABLE", 0)
        if (activeCredentials.deviceId != activeCredentials.deviceId ||
            activeCredentials.familyId != activeCredentials.familyId) {
            return@withContext Result.Failure("SESSION_CONTEXT_CHANGED", 0)
        }
        val now = System.currentTimeMillis() / 1000
        if (activeCredentials.refreshIdleExpiresAt <= now || activeCredentials.absoluteExpiresAt <= now) {
            tokenStore.clear()
            return@withContext Result.Failure("SESSION_EXPIRED_LOCALLY", 0)
        }
        try {
            val jwk = keyStore.getOrCreatePublicJwk()
            val thumbprint = DeviceSignatureProtocol.p256JwkThumbprint(jwk.x, jwk.y)
            val idempotencyKey = activeCredentials.pendingRefreshIdempotencyKey ?: randomBase64Url(24)
            if (activeCredentials.pendingRefreshIdempotencyKey == null) {
                check(tokenStore.save(activeCredentials.copy(pendingRefreshIdempotencyKey = idempotencyKey))) {
                    "Unable to persist refresh idempotency key"
                }
            }
            val nonce = randomBase64Url(32)
            val requestId = UUID.randomUUID().toString()
            val timestamp = System.currentTimeMillis() / 1000
            val body = JSONObject()
                .put("refreshToken", activeCredentials.refreshToken)
                .put("idempotencyKey", idempotencyKey)
                .toString()
            val bodyBytes = body.toByteArray(Charsets.UTF_8)
            val payload = DeviceSignatureProtocol.signedRequestPayload(
                method = "POST",
                pathAndQuery = ROUTE_PATH,
                body = bodyBytes,
                timestamp = timestamp,
                nonce = nonce,
                requestId = requestId,
                deviceId = activeCredentials.deviceId,
            )
            val signature = keyStore.signDeviceRequest(payload)
            val request = Request.Builder()
                .url(STAGING_ORIGIN + ROUTE_PATH)
                .post(bodyBytes.toRequestBody(JSON))
                .header("Accept", "application/json")
                .header("X-TTR-Device-Id", activeCredentials.deviceId)
                .header("X-TTR-Timestamp", timestamp.toString())
                .header("X-TTR-Nonce", nonce)
                .header("X-TTR-Request-Id", requestId)
                .header("X-TTR-Signature", signature)
                .build()

            http.newCall(request).execute().use { response ->
                val responseText = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val code = runCatching {
                        JSONObject(responseText).getJSONObject("error").getString("code")
                    }.getOrDefault("HTTP_${response.code}")
                    if (response.code == 401 &&
                        (code == "SESSION_EXPIRED" || code == "SESSION_REVOKED" ||
                            code == "REFRESH_REPLAY_DETECTED" || code == "INVALID_CREDENTIALS")) {
                        tokenStore.clear()
                    }
                    return@withContext Result.Failure(code, response.code)
                }

                val root = JSONObject(responseText)
                val session = root.getJSONObject("session")
                val updated = SessionTokenStore.Credentials(
                    deviceId = activeCredentials.deviceId,
                    familyId = activeCredentials.familyId,
                    sessionId = session.getString("sessionId"),
                    accessToken = session.getString("accessToken"),
                    refreshToken = session.getString("refreshToken"),
                    accessExpiresAt = session.getLong("accessExpiresAt"),
                    refreshIdleExpiresAt = session.getLong("refreshIdleExpiresAt"),
                    absoluteExpiresAt = session.getLong("absoluteExpiresAt"),
                    pendingRefreshIdempotencyKey = null,
                )
                require(updated.sessionId.matches(UUID_PATTERN) &&
                    updated.accessToken.matches(TOKEN_PATTERN) &&
                    updated.refreshToken.matches(TOKEN_PATTERN) &&
                    updated.accessExpiresAt > timestamp &&
                    updated.refreshIdleExpiresAt > timestamp &&
                    updated.absoluteExpiresAt >= updated.refreshIdleExpiresAt)
                check(tokenStore.save(updated)) { "Unable to persist rotated session" }
                Result.Success(updated, root.optBoolean("replayed", false))
            }
        } catch (_: Exception) {
            Result.Failure("LOCAL_PROTOCOL_OR_NETWORK_ERROR", 0)
        }
    }

    }

    private fun randomBase64Url(size: Int): String =
        ByteArray(size).also(random::nextBytes).let(DeviceSignatureProtocol::base64Url)

    companion object {
        private val refreshMutex = Mutex()
        private const val ROUTE_PATH = "/v1/sessions/refresh"
        private const val STAGING_ORIGIN = NativeAuthClient.STAGING_ORIGIN
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val random = SecureRandom()
        private val UUID_PATTERN = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
        private val TOKEN_PATTERN = Regex("^[A-Za-z0-9_-]{43}$")
        private val DEFAULT_HTTP = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
