package com.myclivebot.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Resolves public TikTok LIVE rooms independently from public profile/avatar lookups.
 * Home indicators and the LIVE connector share this cache and request path.
 */
object TikTokLiveDiscovery {
    private const val LIVE_ROOM_CACHE_TTL_MS = 6_000L
    private const val LIVE_ROOM_OFFLINE_CACHE_TTL_MS = 2_000L
    private const val LIVE_ROOM_REQUEST_INTERVAL_MS = 900L
    private const val LIVE_ROOM_TRANSIENT_RETRIES = 2
    private const val LIVE_ROOM_RETRY_BASE_MS = 900L

    private data class LiveRoomCacheEntry(val roomId: String, val expiresAtMs: Long)

    // Concurrent lookups for one profile share a single future. Other profiles proceed independently.
    private val singleFlight = SingleFlight<String, String>()
    private val cacheLock = Any()
    private val pacingLock = Any()
    private val liveRoomCache = LinkedHashMap<String, LiveRoomCacheEntry>()
    private val avatarCandidateCache = LinkedHashMap<String, List<String>>()
    private var lastLiveRoomRequestAt = 0L
    private const val MAX_CACHED_PROFILES = 100

    /** Returns avatar candidates captured from the same identity-checked public LIVE response. */
    internal fun fetchAvatarCandidatesBlocking(username: String): List<String> {
        val clean = username.trim().removePrefix("@").substringBefore("/").takeIf {
            it.matches(Regex("[A-Za-z0-9._]{1,24}"))
        } ?: return emptyList()
        runCatching { resolveLiveRoomIdBlocking(clean) }
        return synchronized(cacheLock) { avatarCandidateCache[clean.lowercase()].orEmpty() }
    }

    /**
     * Shared LIVE-room lookup for both Home indicators and the actual connector.
     * Recent results are reused so profile checks do not race connection startup.
     */
    internal fun resolveLiveRoomIdBlocking(username: String): String {
        val clean = username.trim().removePrefix("@").substringBefore("/").takeIf {
            it.matches(Regex("[A-Za-z0-9._]{1,24}"))
        } ?: throw java.io.IOException("Escribe un usuario público de TikTok válido.")

        return singleFlight.execute(clean) {
            // Recheck after joining the keyed operation; a previous request may have filled the cache.
            cachedRoomId(clean) ?: fetchLiveRoomId(clean)
        }
    }

    private fun cachedRoomId(username: String): String? {
        val now = System.currentTimeMillis()
        return synchronized(cacheLock) {
            liveRoomCache.entries.removeAll { now >= it.value.expiresAtMs }
            liveRoomCache[username]?.roomId
        }
    }

    private fun fetchLiveRoomId(clean: String): String {
        var attempt = 0
        while (true) {
            // Pace only request starts. Never hold a global lock while waiting for TikTok's response.
            synchronized(pacingLock) {
                val requestNow = System.currentTimeMillis()
                val waitMs = (LIVE_ROOM_REQUEST_INTERVAL_MS - (requestNow - lastLiveRoomRequestAt)).coerceAtLeast(0L)
                if (waitMs > 0L) sleepInterruptibly(waitMs)
                lastLiveRoomRequestAt = System.currentTimeMillis()
            }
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

            val (httpCode, body) = TikTokRequestCoordinator.execute(request) { response ->
                response.code to response.body?.string().orEmpty()
            }
            if (httpCode == 403 || httpCode == 429) {
                if (attempt < LIVE_ROOM_TRANSIENT_RETRIES) {
                    sleepInterruptibly(LIVE_ROOM_RETRY_BASE_MS shl attempt)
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
            val returnedUsername = user.optString("uniqueId").trim()
            if (returnedUsername.equals(clean, ignoreCase = true)) {
                val avatarCandidates = listOf("avatarLarger", "avatarMedium", "avatarThumb")
                    .flatMap { key ->
                        val value = user.opt(key)
                        when (value) {
                            is org.json.JSONObject -> {
                                val urls = value.optJSONArray("urlList") ?: value.optJSONArray("url_list")
                                if (urls == null) emptyList() else (0 until urls.length()).mapNotNull { index ->
                                    urls.optString(index).takeIf { it.isNotBlank() }
                                }
                            }
                            is String -> listOf(value)
                            else -> emptyList()
                        }
                    }
                    .filter(::isTrustedAvatarUrl)
                    .distinct()
                synchronized(cacheLock) {
                    val key = clean.lowercase()
                    if (avatarCandidates.isNotEmpty()) avatarCandidateCache[key] = avatarCandidates
                    else avatarCandidateCache.remove(key)
                }
            }
            val liveRoom = data.optJSONObject("liveRoom")
            val roomId = user.optString("roomId")
                .takeIf { it.isNotBlank() && it != "0" && liveRoom?.optInt("status", 4) == 2 }
                .orEmpty()

            val ttl = if (roomId.isBlank()) LIVE_ROOM_OFFLINE_CACHE_TTL_MS else LIVE_ROOM_CACHE_TTL_MS
            synchronized(cacheLock) {
                liveRoomCache[clean] = LiveRoomCacheEntry(roomId, System.currentTimeMillis() + ttl)
                while (liveRoomCache.size > MAX_CACHED_PROFILES) {
                    val eldest = liveRoomCache.entries.iterator()
                    if (eldest.hasNext()) {
                        eldest.next()
                        eldest.remove()
                    } else break
                }
            }
            return roomId
        }
    }


    private fun isTrustedAvatarUrl(value: String): Boolean = runCatching {
        val url = value.toHttpUrlOrNull() ?: return@runCatching false
        if (url.isHttps.not()) return@runCatching false
        val host = url.host.lowercase()
        listOf("tiktokcdn.com", "tiktokcdn-us.com", "tiktokcdn-eu.com", "tiktokcdn-in.com", "byteoversea.com", "ibytedtos.com", "byteimg.com", "muscdn.com")
            .any { host == it || host.endsWith(".$it") }
    }.getOrDefault(false)

    private fun sleepInterruptibly(durationMs: Long) {
        try {
            Thread.sleep(durationMs)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw java.io.IOException("La búsqueda LIVE fue cancelada.", error)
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
}
