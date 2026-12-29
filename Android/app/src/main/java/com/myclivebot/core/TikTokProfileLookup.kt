package com.myclivebot.core

import java.net.URI

/**
 * Reads public TikTok profile data for the Home avatar and LIVE indicator.
 * It is independent from LIVE connection, authentication and reader services.
 */
object TikTokProfileLookup {
    suspend fun fetchAvatarUrl(username: String): String? =
        TikTokPublicProfileApi.fetchAvatarUrl(username)

    suspend fun fetchLiveStatus(username: String): Boolean? =
        TikTokLiveDiscovery.fetchLiveStatus(username)

    internal fun resolveLiveRoomIdBlocking(username: String): String =
        TikTokLiveDiscovery.resolveLiveRoomIdBlocking(username)

    internal fun parseLiveStatus(body: String): Boolean? =
        TikTokLiveDiscovery.parseLiveStatus(body)

    internal fun extractAvatarUrl(payload: String): String? = extractAvatarUrls(payload).firstOrNull()

    /** Returns every trusted avatar candidate in TikTok's preferred field order. */
    internal fun extractAvatarUrls(payload: String): List<String> {
        // TikTok may return HTML-embedded JSON, escaped JSON, or nested user
        // objects. Normalize transport escaping before examining avatar fields.
        val normalized = payload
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

        val avatarFields = listOf(
            "avatarLarger", "avatarMedium", "avatarThumb",
            "avatar_larger", "avatar_medium", "avatar_thumb",
            "avatarUrl", "avatar_url", "avatar"
        )
        val candidates = mutableListOf<String>()
        avatarFields.forEach { field ->
            val quotedValue = Regex(
                "\"$field\"\\s*:\\s*\"((?:\\\\.|[^\"])*)\"",
                RegexOption.IGNORE_CASE
            ).findAll(normalized).forEach { match ->
                match.groupValues.getOrNull(1)?.let(candidates::add)
            }
            val listValue = Regex(
                "\"$field\"\\s*:\\s*\\{[\\s\\S]{0,3000}?\"(?:urlList|url_list)\"\\s*:\\s*\\[\\s*\"((?:\\\\.|[^\"])*)\"",
                RegexOption.IGNORE_CASE
            ).findAll(normalized).forEach { match ->
                match.groupValues.getOrNull(1)?.let(candidates::add)
            }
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
        return candidates.mapNotNull { raw ->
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
            val parsed = runCatching { URI(url) }.getOrNull() ?: return@mapNotNull null
            val host = parsed.host.orEmpty().lowercase()
            url.takeIf {
                parsed.scheme.equals("https", true) &&
                    allowedDomains.any { domain -> host == domain || host.endsWith(".$domain") }
            }
        }.distinct()
    }
}
