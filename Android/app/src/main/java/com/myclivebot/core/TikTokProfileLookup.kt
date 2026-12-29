package com.myclivebot.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * Reads public TikTok profile data for the Home avatar and LIVE indicator.
 * It is independent from LIVE connection, authentication and reader services.
 */
object TikTokProfileLookup {
    private val client = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private const val LIVE_ROOM_CACHE_TTL_MS = 6_000L
    private const val LIVE_ROOM_OFFLINE_CACHE_TTL_MS = 2_000L
    private const val LIVE_ROOM_REQUEST_INTERVAL_MS = 900L
    private const val LIVE_ROOM_TRANSIENT_RETRIES = 2
    private const val LIVE_ROOM_RETRY_BASE_MS = 900L

    suspend fun fetchAvatarUrl(username: String): String? = withContext(Dispatchers.IO) {
        val clean = username.trim().removePrefix("@").substringBefore("/").takeIf {
            it.matches(Regex("[A-Za-z0-9._]{1,24}"))
        } ?: return@withContext null

        runCatching {
            val userAgent = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36"
            val profileRequest = Request.Builder()
                .url("https://www.tiktok.com/@$clean")
                .header("User-Agent", userAgent)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "es-MX,es;q=0.9,en;q=0.7")
                .build()
            val profileAvatar = client.newCall(profileRequest).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.string()?.let(::extractAvatarUrl)
            }
            if (!profileAvatar.isNullOrBlank()) return@runCatching profileAvatar

            // TikTok may omit avatarLarger from the public profile HTML.
            // The public user-detail endpoint can still expose avatarMedium/avatarThumb.
            val detailUrl = okhttp3.HttpUrl.Builder()
                .scheme("https")
                .host("www.tiktok.com")
                .addPathSegments("api/user/detail/")
                .addQueryParameter("aid", "1988")
                .addQueryParameter("app_name", "tiktok_web")
                .addQueryParameter("device_platform", "web_pc")
                .addQueryParameter("uniqueId", clean)
                .build()
            val detailRequest = Request.Builder()
                .url(detailUrl)
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .header("Accept-Language", "es-MX,es;q=0.9,en;q=0.8")
                .header("Referer", "https://www.tiktok.com/@$clean")
                .build()
            client.newCall(detailRequest).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.string()?.let(::extractAvatarUrl)
            }
        }.getOrNull()
    }

    private data class LiveRoomCacheEntry(val roomId: String, val expiresAtMs: Long)

    private val liveRoomLock = Any()
    private val liveRoomCache = LinkedHashMap<String, LiveRoomCacheEntry>()
    private var lastLiveRoomRequestAt = 0L

    /**
     * Shared LIVE-room lookup for both Home indicators and the actual connector.
     * Recent results are reused so profile checks do not race connection startup.
     */
    internal fun resolveLiveRoomIdBlocking(username: String): String {
        val clean = username.trim().removePrefix("@").substringBefore("/").takeIf {
            it.matches(Regex("[A-Za-z0-9._]{1,24}"))
        } ?: throw java.io.IOException("Escribe un usuario público de TikTok válido.")

        return synchronized(liveRoomLock) {
            val now = System.currentTimeMillis()
            liveRoomCache[clean]?.takeIf { now < it.expiresAtMs }?.let { return@synchronized it.roomId }

            val waitMs = (LIVE_ROOM_REQUEST_INTERVAL_MS - (now - lastLiveRoomRequestAt)).coerceAtLeast(0L)
            if (waitMs > 0L) Thread.sleep(waitMs)

            var attempt = 0
            while (true) {
                lastLiveRoomRequestAt = System.currentTimeMillis()
                val url = okhttp3.HttpUrl.Builder()
                    .scheme("https")
                    .host("www.tiktok.com")
                    .addPathSegments("api-live/user/room/")
                    .addQueryParameter("aid", "1988")
                    .addQueryParameter("app_name", "tiktok_web")
                    .addQueryParameter("device_platform", "web_pc")
                    .addQueryParameter("uniqueId", clean)
                    .addQueryParameter("sourceType", "54")
                    .build()
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36")
                    .header("Accept", "application/json")
                    .header("Accept-Language", "es-MX,es;q=0.9,en;q=0.8")
                    .header("Referer", "https://www.tiktok.com/@$clean/live")
                    .build()

                val (httpCode, body) = client.newCall(request).execute().use { response ->
                    response.code to response.body?.string().orEmpty()
                }
                if (httpCode == 403 || httpCode == 429) {
                    if (attempt < LIVE_ROOM_TRANSIENT_RETRIES) {
                        Thread.sleep(LIVE_ROOM_RETRY_BASE_MS shl attempt)
                        attempt++
                        continue
                    }
                    throw java.io.IOException("TikTok respondió HTTP $httpCode al buscar el LIVE.")
                }
                if (httpCode !in 200..299) {
                    throw java.io.IOException("TikTok respondió HTTP $httpCode al buscar el LIVE.")
                }
                if (body.isBlank()) throw java.io.IOException("TikTok devolvió una respuesta vacía.")

                val json = org.json.JSONObject(body)
                val statusCode = json.optInt("statusCode", 0)
                if (statusCode != 0) {
                    throw java.io.IOException(json.optString("message", "TikTok rechazó la consulta."))
                }
                val data = json.optJSONObject("data")
                    ?: throw java.io.IOException("TikTok no devolvió datos del usuario.")
                val user = data.optJSONObject("user")
                    ?: throw java.io.IOException("No se encontró ese usuario o no puede transmitir.")
                val liveRoom = data.optJSONObject("liveRoom")
                val roomId = user.optString("roomId")
                    .takeIf { it.isNotBlank() && it != "0" && liveRoom?.optInt("status", 4) == 2 }
                    .orEmpty()

                val ttl = if (roomId.isBlank()) LIVE_ROOM_OFFLINE_CACHE_TTL_MS else LIVE_ROOM_CACHE_TTL_MS
                liveRoomCache[clean] = LiveRoomCacheEntry(roomId, System.currentTimeMillis() + ttl)
                return@synchronized roomId
            }
            @Suppress("UNREACHABLE_CODE")
            ""
        }
    }

    suspend fun fetchLiveStatus(username: String): Boolean? = withContext(Dispatchers.IO) {
        runCatching { resolveLiveRoomIdBlocking(username).isNotBlank() }.getOrNull()
    }

    internal fun parseLiveStatus(body: String): Boolean? = runCatching {
        val json = org.json.JSONObject(body)
        if (json.optInt("statusCode", 0) != 0) return@runCatching null
        val data = json.optJSONObject("data") ?: return@runCatching null
        val user = data.optJSONObject("user") ?: return@runCatching null
        val liveRoom = data.optJSONObject("liveRoom") ?: return@runCatching false
        val roomId = user.optString("roomId")
        roomId.isNotBlank() && roomId != "0" && liveRoom.optInt("status", 4) == 2
    }.getOrNull()

    internal fun extractAvatarUrl(html: String): String? {
        // TikTok serves avatar fields in several shapes: plain strings, escaped
        // JSON strings, or objects containing urlList. Normalize escaped HTML
        // payloads before extracting the highest-resolution available image.
        val normalized = html
            .replace("\\\\u002F", "/")
            .replace("\\u002F", "/")
            .replace("\\\\u0026", "&")
            .replace("\\u0026", "&")
            .replace("\\\\u003D", "=")
            .replace("\\u003D", "=")
            .replace("\\\\u003F", "?")
            .replace("\\u003F", "?")
            .replace("\\\\/", "/")
            .replace("\\/", "/")
            .replace("\\\\\"", "\"")
            .replace("\\\"", "\"")
            .replace("&amp;", "&")

        val fields = listOf("avatarLarger", "avatarMedium", "avatarThumb")
        val candidates = fields.flatMap { field ->
            val stringValue = Regex("\"$field\"\\s*:\\s*\"((?:\\\\.|[^\"])*)\"")
                .find(normalized)?.groupValues?.getOrNull(1)
            val urlListValue = Regex(
                "\"$field\"\\s*:\\s*\\{[\\s\\S]{0,1800}?\"(?:urlList|url_list)\"\\s*:\\s*\\[\\s*\"((?:\\\\.|[^\"])*)\""
            ).find(normalized)?.groupValues?.getOrNull(1)
            listOfNotNull(stringValue, urlListValue)
        }

        val allowedDomains = listOf(
            "tiktokcdn.com",
            "tiktokcdn-us.com",
            "tiktokcdn-eu.com",
            "tiktokcdn-in.com",
            "byteoversea.com",
            "ibytedtos.com",
            "byteimg.com",
            "muscdn.com"
        )
        return candidates.firstNotNullOfOrNull { raw ->
            val url = raw
                .replace("\\\\u002F", "/")
                .replace("\\u002F", "/")
                .replace("\\\\u0026", "&")
                .replace("\\u0026", "&")
                .replace("\\\\/", "/")
                .replace("\\/", "/")
                .replace("\\\"", "\"")
                .replace("\\\\", "")
                .replace("\\", "")
                .trim()
            val parsed = runCatching { URI(url) }.getOrNull() ?: return@firstNotNullOfOrNull null
            val host = parsed.host.orEmpty().lowercase()
            url.takeIf {
                parsed.scheme == "https" &&
                    allowedDomains.any { domain -> host == domain || host.endsWith(".$domain") }
            }
        }
    }
}
