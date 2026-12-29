package com.myclivebot.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * Resilient, read-only client for public TikTok profile avatars.
 *
 * Profile HTML and the public user-detail endpoint are independent sources:
 * failure of one source must never prevent trying the other.
 */
object TikTokPublicProfileApi {
    private data class CachedAvatar(val url: String, val storedAt: Long)
    private data class LookupResult(val url: String?)

    private val cache = ConcurrentHashMap<String, CachedAvatar>()
    private val singleFlight = SingleFlight<String, LookupResult>()

    suspend fun fetchAvatarUrl(username: String): String? = withContext(Dispatchers.IO) {
        val clean = normalizeUsername(username) ?: return@withContext null
        val key = clean.lowercase()
        val now = System.currentTimeMillis()
        cache[key]?.takeIf { now - it.storedAt < CACHE_TTL_MS }?.let {
            return@withContext it.url
        }

        try {
            singleFlight.execute(key) {
                val cached = cache[key]
                if (cached != null && System.currentTimeMillis() - cached.storedAt < CACHE_TTL_MS) {
                    LookupResult(cached.url)
                } else {
                    val avatar = fetchFromPublicSources(clean)
                    if (!avatar.isNullOrBlank()) {
                        cache[key] = CachedAvatar(avatar, System.currentTimeMillis())
                    }
                    LookupResult(avatar)
                }
            }.url
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromPublicSources(username: String): String? {
        val profileUrl = "https://www.tiktok.com/@$username"
        val profileRequest = baseRequest(profileUrl)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .build()

        // Do not let a profile-page exception short-circuit the API fallback.
        fetchWithRetry(profileRequest)?.let { body ->
            TikTokProfileLookup.extractAvatarUrl(body)?.let { return it }
        }

        val detailUrl = HttpUrl.Builder()
            .scheme("https")
            .host("www.tiktok.com")
            .addPathSegments("api/user/detail/")
            .addQueryParameter("aid", "1988")
            .addQueryParameter("app_name", "tiktok_web")
            .addQueryParameter("device_platform", "web_pc")
            .addQueryParameter("channel", "google")
            .addQueryParameter("uniqueId", username)
            .build()
        val detailRequest = baseRequest(detailUrl.toString())
            .header("Accept", "application/json, text/plain, */*")
            .header("Referer", profileUrl)
            .header("Origin", "https://www.tiktok.com")
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", "same-origin")
            .build()

        fetchWithRetry(detailRequest)?.let { body ->
            TikTokProfileLookup.extractAvatarUrl(body)?.let { return it }
        }
        return null
    }

    /**
     * Returns a response body only for successful HTTP responses. Transient
     * throttling/server errors get one bounded retry; other failures return null
     * so the caller can continue with the next public source.
     */
    private fun fetchWithRetry(request: Request): String? {
        repeat(MAX_ATTEMPTS) { attempt ->
            val result = runCatching {
                TikTokRequestCoordinator.execute(request) { response ->
                    val retryAfter = response.header("Retry-After")
                    val body = if (response.isSuccessful) response.body?.string() else null
                    Triple(response.code, retryAfter, body)
                }
            }.getOrNull() ?: return null

            if (!result.third.isNullOrBlank()) return result.third
            val transient = result.first == 403 || result.first == 429 ||
                result.first in 500..599
            if (!transient || attempt == MAX_ATTEMPTS - 1) return null

            val retryAfterMs = result.second?.toLongOrNull()
                ?.coerceIn(0L, MAX_RETRY_AFTER_SECONDS)?.times(1_000L)
            try {
                Thread.sleep(retryAfterMs ?: RETRY_DELAY_MS)
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
        return null
    }

    private fun baseRequest(url: String): Request.Builder = Request.Builder()
        .url(url)
        .header("User-Agent", USER_AGENT)
        .header("Accept-Language", "es-MX,es;q=0.9,en;q=0.8")
        .header("Cache-Control", "no-cache")
        .header("Pragma", "no-cache")

    private fun normalizeUsername(username: String): String? {
        val clean = username.trim().removePrefix("@").substringBefore("/").trim()
        return clean.takeIf { it.matches(USERNAME_REGEX) }
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    private val USERNAME_REGEX = Regex("[A-Za-z0-9._]{1,24}")
    private const val CACHE_TTL_MS = 30 * 60 * 1_000L
    private const val MAX_ATTEMPTS = 2
    private const val RETRY_DELAY_MS = 1_200L
    private const val MAX_RETRY_AFTER_SECONDS = 4L
}
