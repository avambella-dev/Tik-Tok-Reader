package com.myclivebot.core

import okhttp3.Request
import java.net.URI

/**
 * Reads public TikTok profile data for the Home avatar and LIVE indicator.
 * It is independent from LIVE connection, authentication and reader services.
 */
object TikTokProfileLookup {
    private const val LIVE_ROOM_CACHE_TTL_MS = 6_000L
    private const val LIVE_ROOM_OFFLINE_CACHE_TTL_MS = 2_000L
    private const val LIVE_ROOM_REQUEST_INTERVAL_MS = 900L
    private const val LIVE_ROOM_TRANSIENT_RETRIES = 2
    private const val LIVE_ROOM_RETRY_BASE_MS = 900L

    suspend fun fetchAvatarUrl(username: String): String? =
        TikTokPublicProfileApi.fetchAvatarUrl(username)

    suspend fun fetchLiveStatus(username: String): Boolean? =
        TikTokLiveDiscovery.fetchLiveStatus(username)

    internal fun resolveLiveRoomIdBlocking(username: String): String =
        TikTokLiveDiscovery.resolveLiveRoomIdBlocking(username)

    internal fun parseLiveStatus(body: String): Boolean? =
        TikTokLiveDiscovery.parseLiveStatus(body)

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
