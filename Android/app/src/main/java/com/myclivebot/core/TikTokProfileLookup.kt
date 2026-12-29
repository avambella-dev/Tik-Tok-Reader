package com.myclivebot.core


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


}
