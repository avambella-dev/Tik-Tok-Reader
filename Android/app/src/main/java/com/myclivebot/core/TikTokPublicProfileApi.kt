package com.myclivebot.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Request

/**
 * Internal API for reading public TikTok profile information.
 *
 * This is deliberately separate from LIVE discovery and the WebSocket session.
 * It uses public profile responses only; it does not authenticate or modify accounts.
 */
object TikTokPublicProfileApi {
    suspend fun fetchAvatarUrl(username: String): String? = withContext(Dispatchers.IO) {
        val clean = username.trim().removePrefix("@").substringBefore("/").takeIf {
            it.matches(Regex("[A-Za-z0-9._]{1,24}"))
        } ?: return@withContext null

        runCatching {
            val userAgent = USER_AGENT
            val profileRequest = Request.Builder()
                .url("https://www.tiktok.com/@$clean")
                .header("User-Agent", userAgent)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "es-MX,es;q=0.9,en;q=0.7")
                .build()
            val profileAvatar = TikTokRequestCoordinator.execute(profileRequest).use { response ->
                if (!response.isSuccessful) null
                else response.body?.string()?.let(TikTokProfileLookup::extractAvatarUrl)
            }
            if (!profileAvatar.isNullOrBlank()) return@runCatching profileAvatar

            val detailUrl = HttpUrl.Builder()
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
            TikTokRequestCoordinator.execute(detailRequest).use { response ->
                if (!response.isSuccessful) null
                else response.body?.string()?.let(TikTokProfileLookup::extractAvatarUrl)
            }
        }.getOrNull()
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36"
}
