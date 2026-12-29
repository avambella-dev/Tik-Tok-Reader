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

    /**
     * Extracts profile images from TikTok's HTML metadata and embedded user JSON.
     * Handles direct strings and avatar objects containing urlList/url_list/uri/url.
     */
    internal fun extractAvatarUrls(payload: String): List<String> {
        if (payload.isBlank()) return emptyList()
        val normalizedPayload = payload
            .replace("\\\"", "\"", false)
            .replace("&quot;", "\"", true)
            .replace("&#34;", "\"", true)
        val candidates = mutableListOf<String>()

        // Public profile HTML can expose a usable image even when TikTok changes
        // the shape or location of its embedded hydration JSON.
        META_TAG.findAll(normalizedPayload).forEach { match ->
            val attributes = META_ATTRIBUTE.findAll(match.value).associate { attr ->
                val value = attr.groups[2]?.value ?: attr.groups[3]?.value
                    ?: attr.groups[4]?.value.orEmpty()
                attr.groups[1]?.value.orEmpty().lowercase() to decodeTransportEscapes(value)
            }
            val key = (attributes["property"] ?: attributes["name"]).orEmpty().lowercase()
            if (key in META_IMAGE_KEYS) attributes["content"]?.let(candidates::add)
        }

        AVATAR_FIELDS.forEach { field ->
            AVATAR_FIELD.findAll(normalizedPayload).filter { it.groupValues[1].equals(field, true) }.forEach { match ->
                var index = match.range.last + 1
                while (index < normalizedPayload.length && normalizedPayload[index].isWhitespace()) index++
                when (normalizedPayload.getOrNull(index)) {
                    '"' -> readJsonString(normalizedPayload, index)?.let(candidates::add)
                    '{' -> {
                        val objectEnd = findJsonObjectEnd(normalizedPayload, index)
                        if (objectEnd > index) {
                            val avatarObject = normalizedPayload.substring(index, objectEnd + 1)
                            URL_LIST.findAll(avatarObject).forEach { listMatch ->
                                QUOTED_VALUE.findAll(listMatch.groupValues[1]).forEach { value ->
                                    candidates.add(decodeTransportEscapes(value.groupValues[1]))
                                }
                            }
                            OBJECT_URL.findAll(avatarObject).forEach { value ->
                                candidates.add(decodeTransportEscapes(value.groupValues[1]))
                            }
                        }
                    }
                }
            }
        }

        return candidates.mapNotNull(::trustedAvatarUrl).distinct()
    }

    private fun readJsonString(source: String, quoteIndex: Int): String? {
        if (source.getOrNull(quoteIndex) != '"') return null
        val result = StringBuilder()
        var escaped = false
        for (index in quoteIndex + 1 until source.length) {
            val char = source[index]
            if (escaped) {
                result.append('\\').append(char)
                escaped = false
            } else when (char) {
                '\\' -> escaped = true
                '"' -> return decodeTransportEscapes(result.toString())
                else -> result.append(char)
            }
        }
        return null
    }

    /** Returns the closing brace while respecting quoted strings and escapes. */
    private fun findJsonObjectEnd(source: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until source.length) {
            val char = source[index]
            if (inString) {
                if (escaped) escaped = false
                else when (char) {
                    '\\' -> escaped = true
                    '"' -> inString = false
                }
            } else when (char) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
        }
        return -1
    }

    private fun decodeTransportEscapes(value: String): String =
        value.replace("\\\\u002F", "/", true)
            .replace("\\u002F", "/", true)
            .replace("\\\\u0026", "&", true)
            .replace("\\u0026", "&", true)
            .replace("\\\\u003D", "=", true)
            .replace("\\u003D", "=", true)
            .replace("\\\\u003F", "?", true)
            .replace("\\u003F", "?", true)
            .replace("\\\\/", "/")
            .replace("\\/", "/")
            .replace("\\\"", "\"")
            .replace("&amp;", "&", true)

    private fun trustedAvatarUrl(raw: String): String? {
        val url = decodeTransportEscapes(raw).trim()
        val parsed = runCatching { URI(url) }.getOrNull() ?: return null
        val host = parsed.host.orEmpty().lowercase()
        return url.takeIf {
            parsed.scheme.equals("https", true) &&
                ALLOWED_AVATAR_DOMAINS.any { domain -> host == domain || host.endsWith(".$domain") }
        }
    }

    private val AVATAR_FIELDS = listOf(
        "avatarLarger", "avatarMedium", "avatarThumb",
        "avatar_larger", "avatar_medium", "avatar_thumb",
        "avatarUrl", "avatar_url", "avatar"
    )
    private val META_IMAGE_KEYS = setOf("og:image", "twitter:image", "twitter:image:src")
    private val META_TAG = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val META_ATTRIBUTE = Regex(
        """([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))"""
    )
    private val AVATAR_FIELD = Regex(
        """["'](avatarLarger|avatarMedium|avatarThumb|avatar_larger|avatar_medium|avatar_thumb|avatarUrl|avatar_url|avatar)["']\s*:""",
        RegexOption.IGNORE_CASE
    )
    private val URL_LIST = Regex(
        """["'](?:urlList|url_list)["']\s*:\s*\[([^\]]*)\]""",
        RegexOption.IGNORE_CASE
    )
    private val OBJECT_URL = Regex(
        """["'](?:uri|url)["']\s*:\s*["']((?:\\.|[^"'])*)["']""",
        RegexOption.IGNORE_CASE
    )
    private val QUOTED_VALUE = Regex(""""((?:\\.|[^"])*)"""")
    private val ALLOWED_AVATAR_DOMAINS = listOf(
        "tiktokcdn.com", "tiktokcdn-us.com", "tiktokcdn-eu.com",
        "tiktokcdn-in.com", "byteoversea.com", "ibytedtos.com",
        "byteimg.com", "muscdn.com"
    )
}
