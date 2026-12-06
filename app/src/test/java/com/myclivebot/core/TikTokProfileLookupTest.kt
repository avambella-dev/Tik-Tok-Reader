package com.myclivebot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TikTokProfileLookupTest {
    @Test
    fun extractsPublicAvatarUrlAndDecodesEscapedSlashes() {
        val html = """{"user":{"avatarLarger":"https:\\u002F\\u002Fp16-sign.tiktokcdn-us.com\\u002Ftos-avt.jpeg"}}"""
        assertEquals(
            "https://p16-sign.tiktokcdn-us.com/tos-avt.jpeg",
            TikTokProfileLookup.extractAvatarUrl(html)
        )
    }

    @Test
    fun rejectsNonHttpsOrUntrustedImageHosts() {
        assertNull(TikTokProfileLookup.extractAvatarUrl("""{"avatarLarger":"http://example.com/avatar.jpg"}"""))
        assertNull(TikTokProfileLookup.extractAvatarUrl("""{"avatarLarger":"https://example.com/avatar.jpg"}"""))
    }

    @Test
    fun returnsNullWhenProfileHtmlDoesNotContainAvatar() {
        assertNull(TikTokProfileLookup.extractAvatarUrl("<html>profile unavailable</html>"))
    }

    
    @Test
    fun fallsBackToMediumAndThumbAvatarFields() {
        assertEquals(
            "https://p16-sign.tiktokcdn-us.com/medium.jpeg",
            TikTokProfileLookup.extractAvatarUrl("""{"user":{"avatarMedium":"https://p16-sign.tiktokcdn-us.com/medium.jpeg","avatarThumb":"https://p16-sign.tiktokcdn-us.com/thumb.jpeg"}}""")
        )
        assertEquals(
            "https://p16-sign.tiktokcdn-us.com/thumb.jpeg",
            TikTokProfileLookup.extractAvatarUrl("""{"user":{"avatarThumb":"https://p16-sign.tiktokcdn-us.com/thumb.jpeg"}}""")
        )
    }


    @Test
    fun skipsUntrustedLargerAvatarAndUsesTrustedMediumAvatar() {
        val profile = """{"avatarLarger":"https://evil.example/avatar.jpg","avatarMedium":"https://p16-sign.tiktokcdn-us.com/medium.jpeg"}"""
        assertEquals(
            "https://p16-sign.tiktokcdn-us.com/medium.jpeg",
            TikTokProfileLookup.extractAvatarUrl(profile)
        )
    }

}
