package com.myclivebot.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TikTokAvatarFailureRegistryTest {
    @Test
    fun failedCandidateIsSuppressedOnlyForItsProfileAndTtl() {
        TikTokAvatarFailureRegistry.clearForTests()
        val url = "https://p16-sign.tiktokcdn-us.com/avatar.jpeg"
        TikTokAvatarFailureRegistry.markFailed("creator", url, 1_000L)

        assertTrue(TikTokAvatarFailureRegistry.isFailed("creator", url, 2_000L))
        assertFalse(TikTokAvatarFailureRegistry.isFailed("another", url, 2_000L))
        assertFalse(TikTokAvatarFailureRegistry.isFailed("creator", url, 1_000L + 30 * 60 * 1_000L))
        TikTokAvatarFailureRegistry.clearForTests()
    }

    @Test
    fun invalidUrlsAreNotAddedToFailureRegistry() {
        TikTokAvatarFailureRegistry.clearForTests()
        TikTokAvatarFailureRegistry.markFailed("creator", "http://example.com/avatar.png", 1_000L)
        assertFalse(TikTokAvatarFailureRegistry.isFailed("creator", "http://example.com/avatar.png", 2_000L))
    }
}
