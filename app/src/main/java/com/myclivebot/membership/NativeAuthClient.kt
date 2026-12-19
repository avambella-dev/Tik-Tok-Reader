package com.myclivebot.membership

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Staging-only native Discord OAuth handoff.
 * Secrets remain in this in-memory attempt object; callers must never log them.
 * This client does not launch a browser or persist credentials/tokens.
 */
class NativeAuthClient(
    private val http: OkHttpClient = DEFAULT_HTTP,
) {
    data class LoginAttempt internal constructor(
        val attemptId: String,
        val authorizationUrl: String,
        val expiresAt: Long,
        internal val pollingSecret: String,
        internal val pkceVerifier: String,
    )

    data class FinalizedLogin(val bootstrapCredential: String, val expiresAt: Long)

    enum class AttemptStatus { PENDING, VERIFIED, CONSUMED, CANCELLED, EXPIRED }

    sealed class Result<out T> {
        data class Success<T>(val value: T) : Result<T>()
        data class Failure(val code: String, val httpStatus: Int) : Result<Nothing>()
    }

    suspend fun start(): Result<LoginAttempt> = withContext(Dispatchers.IO) {
        val pollingSecret = randomToken()
        val verifier = randomVerifier()
        val challenge = sha256Base64Url(verifier)
        val body = JSONObject().put("pollingSecret", pollingSecret)
            .put("pkceChallenge", challenge).toString()
        execute("/v1/auth/native/start", body) { json ->
            val id = json.getString("attemptId")
            val authorizationUrl = json.getString("authorizationUrl")
            val expiresAt = json.getLong("expiresAt")
            require(id.matches(UUID))
            require(authorizationUrl.startsWith(STAGING_ORIGIN + "/"))
            require(expiresAt > 0)
            LoginAttempt(id, authorizationUrl, expiresAt, pollingSecret, verifier)
        }
    }

    suspend fun status(attempt: LoginAttempt): Result<AttemptStatus> =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("attemptId", attempt.attemptId)
                .put("pollingSecret", attempt.pollingSecret).toString()
            execute("/v1/auth/native/status", body) { AttemptStatus.valueOf(it.getString("status")) }
        }

    suspend fun finalize(attempt: LoginAttempt): Result<FinalizedLogin> =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("attemptId", attempt.attemptId)
                .put("pollingSecret", attempt.pollingSecret)
                .put("pkceVerifier", attempt.pkceVerifier).toString()
            execute("/v1/auth/native/finalize", body) { json ->
                val credential = json.getString("bootstrapCredential")
                val expiresAt = json.getLong("expiresAt")
                require(credential.matches(TOKEN) && expiresAt > 0)
                FinalizedLogin(credential, expiresAt)
            }
        }

    suspend fun cancel(attempt: LoginAttempt): Result<Boolean> =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("attemptId", attempt.attemptId)
                .put("pollingSecret", attempt.pollingSecret).toString()
            execute("/v1/auth/native/cancel", body) { it.getString("status") == "CANCELLED" }
        }

    private fun <T> execute(path: String, body: String, parse: (JSONObject) -> T): Result<T> {
        val request = Request.Builder().url(STAGING_ORIGIN + path)
            .post(body.toRequestBody(JSON)).header("Accept", "application/json").build()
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

    private fun randomToken(): String = ByteArray(32).also(random::nextBytes).let(::base64Url)
    private fun randomVerifier(): String = ByteArray(48).also(random::nextBytes).let(::base64Url)
    private fun sha256Base64Url(value: String): String =
        base64Url(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.US_ASCII)))
    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    companion object {
        const val STAGING_ORIGIN = "https://tik-tok-reader-membership-staging.rxxsk8.workers.dev"
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val random = SecureRandom()
        private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)
        private val TOKEN = Regex("^[A-Za-z0-9_-]{43}$")
        private val DEFAULT_HTTP = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS).followRedirects(false)
            .followSslRedirects(false).build()
    }
}
