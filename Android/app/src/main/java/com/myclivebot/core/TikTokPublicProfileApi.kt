package com.myclivebot.core

import android.util.Log
import android.webkit.CookieManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Public TikTok avatar lookup with validated remote candidates and a persistent local image cache. */
object TikTokPublicProfileApi {
    private data class CachedAvatar(val url: String, val storedAt: Long)
    private data class HttpResult(val code: Int, val retryAfter: String?, val body: String?, val contentType: String?, val contentLength: Long, val finalHost: String)
    private data class LookupResult(val url: String?)

    private val cache = ConcurrentHashMap<String, CachedAvatar>()
    private val singleFlight = SingleFlight<String, LookupResult>()

    suspend fun retryAvatarUrl(username: String, failedUrl: String): String? = withContext(Dispatchers.IO) {
        val clean = normalizeUsername(username) ?: return@withContext null
        TikTokAvatarFailureRegistry.markFailed(clean, failedUrl)
        cache.remove(clean.lowercase())
        log("retry", "failed_candidate_suppressed")
        fetchAvatarUrl(clean)
    }

    suspend fun fetchAvatarUrl(username: String): String? = withContext(Dispatchers.IO) {
        val clean = normalizeUsername(username) ?: run {
            log("lookup", "invalid_username")
            return@withContext null
        }
        val key = clean.lowercase()
        TikTokAvatarFileStore.existingFile(clean)?.let { file ->
            val localUri = android.net.Uri.fromFile(file).toString()
            cache[key] = CachedAvatar(localUri, System.currentTimeMillis())
            log("cache", "disk_hit")
            return@withContext localUri
        }
        cache[key]?.takeIf { System.currentTimeMillis() - it.storedAt in 0 until CACHE_TTL_MS }?.let {
            log("cache", "memory_hit")
            return@withContext it.url
        }
        try {
            singleFlight.execute(key) {
                val current = cache[key]
                if (current != null && System.currentTimeMillis() - current.storedAt in 0 until CACHE_TTL_MS) {
                    log("cache", "singleflight_hit")
                    LookupResult(current.url)
                } else {
                    val avatar = fetchFromPublicSources(clean)
                    if (!avatar.isNullOrBlank()) {
                        cache[key] = CachedAvatar(avatar, System.currentTimeMillis())
                        log("lookup", "success")
                    } else log("lookup", "not_found_or_blocked")
                    LookupResult(avatar)
                }
            }.url
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log("lookup", "exception=" + error.javaClass.simpleName)
            null
        }
    }

    private fun fetchFromPublicSources(username: String): String? {
        // The LIVE room endpoint already returns public user metadata on this app's normal lookup path.
        // Reuse only candidates whose uniqueId was checked against the requested username.
        TikTokLiveDiscovery.fetchAvatarCandidatesBlocking(username).forEach { candidate ->
            if (!TikTokAvatarFailureRegistry.isFailed(username, candidate) && validateImage(candidate)) {
                log("extract", "api_live_candidate_valid")
                return persistCandidate(username, candidate)
            }
        }

        val profileUrl = "https://www.tiktok.com/@" + username
        val profileRequest = baseRequest(profileUrl)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .build()

        val profileBody = fetchWithRetry(profileRequest, "profile_html")
        if (!profileBody.isNullOrBlank()) {
            val candidates = extractAvatarCandidates(profileBody)
            if (candidates.isNotEmpty()) {
                log("extract", "profile_html_candidates=" + candidates.size)
                candidates.forEach { candidate ->
                    if (!TikTokAvatarFailureRegistry.isFailed(username, candidate) && validateImage(candidate)) return persistCandidate(username, candidate)
                }
            } else log("extract", "profile_html_no_avatar")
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

        val detailBody = fetchWithRetry(detailRequest, "user_detail")
        if (!detailBody.isNullOrBlank()) {
            val candidates = extractAvatarCandidates(detailBody)
            if (candidates.isNotEmpty()) {
                log("extract", "user_detail_candidates=" + candidates.size)
                candidates.forEach { candidate ->
                    if (!TikTokAvatarFailureRegistry.isFailed(username, candidate) && validateImage(candidate)) return persistCandidate(username, candidate)
                }
            } else log("extract", "user_detail_no_avatar")
        }
        return null
    }

    private fun persistCandidate(username: String, candidate: String): String {
        val file = TikTokAvatarFileStore.downloadAndStore(username, candidate)
        if (file != null) return android.net.Uri.fromFile(file).toString()
        log("store", "download_failed_using_remote_candidate")
        return candidate
    }

    /** All avatar payload parsing is handled by the local Python engine. */
    private fun extractAvatarCandidates(payload: String): List<String> {
        return TikTokPythonAvatarEngine.extractAvatarUrls(payload).distinct()
    }

    private fun fetchWithRetry(request: Request, source: String): String? {
        repeat(MAX_ATTEMPTS) { attempt ->
            val result = try {
                TikTokRequestCoordinator.execute(request) { response ->
                    val body = response.body
                    HttpResult(
                        response.code,
                        response.header("Retry-After"),
                        if (response.isSuccessful) body?.string() else null,
                        response.header("Content-Type"),
                        body?.contentLength() ?: -1L,
                        response.request.url.host
                    )
                }
            } catch (error: IOException) {
                log(source, "network_error=" + error.javaClass.simpleName)
                return null
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                log(source, "interrupted")
                return null
            }
            val responseType = result.contentType?.substringBefore(';')?.lowercase() ?: "missing"
            log(
                source,
                "http=" + result.code + "_type=" + responseType +
                    "_length=" + result.contentLength + "_final_host=" + result.finalHost
            )
            if (result.code in 200..299 && !result.body.isNullOrBlank()) return result.body
            val transient = result.code == 429 || result.code in 500..599
            if (!transient || attempt == MAX_ATTEMPTS - 1) return null
            val retryAfterMs = result.retryAfter?.toLongOrNull()
                ?.coerceIn(0L, MAX_RETRY_AFTER_SECONDS)?.times(1_000L)
            try {
                Thread.sleep(retryAfterMs ?: RETRY_DELAY_MS)
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                log(source, "retry_interrupted")
                return null
            }
        }
        return null
    }

    /** Confirms the CDN response is an image and checks common file signatures. */
    private fun validateImage(url: String): Boolean {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://www.tiktok.com/")
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
            .build()
        return try {
            TikTokRequestCoordinator.execute(request) { response ->
                val mime = response.body?.contentType()?.toString()?.substringBefore(';')?.lowercase().orEmpty()
                if (!response.isSuccessful || !mime.startsWith("image/")) {
                    log("cdn", "http=" + response.code + "_mime=" + mime.ifBlank { "missing" })
                    return@execute false
                }
                val prefix = ByteArray(16)
                var count = 0
                response.body?.byteStream()?.use { input ->
                    while (count < prefix.size) {
                        val read = input.read(prefix, count, prefix.size - count)
                        if (read <= 0) break
                        count += read
                    }
                }
                val valid = isKnownImageSignature(prefix, count)
                log("cdn", if (valid) "image_signature_valid" else "invalid_image_signature")
                valid
            }
        } catch (error: IOException) {
            log("cdn", "network_error=" + error.javaClass.simpleName)
            false
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            log("cdn", "interrupted")
            false
        }
    }

    private fun isKnownImageSignature(bytes: ByteArray, count: Int): Boolean {
        if (count >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return true
        if (count >= 8 && bytes.copyOfRange(0, 8).contentEquals(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
            )) return true
        if (count >= 6 && String(bytes, 0, 6, Charsets.US_ASCII) in setOf("GIF87a", "GIF89a")) return true
        if (count >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP") return true
        if (count >= 12 && String(bytes, 4, 8, Charsets.US_ASCII).startsWith("ftypavif")) return true
        return false
    }

    private fun baseRequest(url: String): Request.Builder {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "es-MX,es;q=0.9,en;q=0.8")
            .header("Cache-Control", "no-cache")
            .header("Pragma", "no-cache")

        // Reuse only TikTok's anonymous device cookie when WebView has already
        // acquired it. Never forward account/session cookies to this lookup.
        // Prefer the shared anonymous cookie acquired by the LIVE connector.
        // Fall back to WebView's cookie jar, and share that validated value as well.
        val ttwid = TikTokAnonymousCookieStore.get()
            ?: runCatching {
                TtwidCookieParser.fromCookieHeader(
                    CookieManager.getInstance().getCookie("https://www.tiktok.com/")
                )?.let(TikTokAnonymousCookieStore::remember)
            }.getOrNull()
        if (!ttwid.isNullOrBlank()) builder.header("Cookie", "ttwid=$ttwid")
        log("request", if (ttwid.isNullOrBlank()) "anonymous_cookie=absent" else "anonymous_cookie=shared")
        return builder
    }

    private fun normalizeUsername(username: String): String? {
        val clean = username.trim().removePrefix("@").substringBefore("/").trim()
        return clean.takeIf { it.matches(USERNAME_REGEX) }
    }

    private fun log(stage: String, detail: String) {
        Log.d(TAG, "stage=" + stage + " detail=" + detail)
    }

    private const val TAG = "TikTokAvatar"
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"
    private val USERNAME_REGEX = Regex("[A-Za-z0-9._]{1,24}")
    private const val CACHE_TTL_MS = 10 * 60 * 1_000L
    private const val MAX_ATTEMPTS = 2
    private const val RETRY_DELAY_MS = 1_500L
    private const val MAX_RETRY_AFTER_SECONDS = 4L
}
