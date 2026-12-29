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
    fun returnsNullWhenProfilePayloadDoesNotContainAvatar() {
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

    @Test
    fun extractsSnakeCaseAvatarAndUrlListFromNestedApiResponse() {
        val payload = """{"userInfo":{"user":{"avatar_larger":{"url_list":["https://p16-sign.tiktokcdn-us.com/avatar.jpeg"]}}}}"""
        assertEquals(
            "https://p16-sign.tiktokcdn-us.com/avatar.jpeg",
            TikTokProfileLookup.extractAvatarUrl(payload)
        )
    }

    @Test
    fun supportsAvatarUrlFieldAndHtmlEscaping() {
        val payload = """<script>{"avatar_url":"https:\/\/p16-sign.tiktokcdn-us.com\/avatar.jpeg?x=1&amp;y=2"}</script>"""
        assertEquals(
            "https://p16-sign.tiktokcdn-us.com/avatar.jpeg?x=1&y=2",
            TikTokProfileLookup.extractAvatarUrl(payload)
        )
    }

    @Test
    fun rejectsUntrustedUrlInsideNestedAvatarObject() {
        val payload = """{"avatar":{"url_list":["https://evil.example/avatar.jpeg"]}}"""
        assertNull(TikTokProfileLookup.extractAvatarUrl(payload))
    }

    @Test
    fun rejectsAvatarUrlOnLookalikeHost() {
        assertNull(TikTokProfileLookup.extractAvatarUrl(
            """{"avatarLarger":"https://p16-sign.tiktokcdn-us.com.evil.example/avatar.jpeg"}"""
        ))
    }

    @Test
    fun extractsAvatarFromHtmlEmbeddedUserModule() {
        val payload = """<script id="__UNIVERSAL_DATA_FOR_REHYDRATION__">{"user":{"avatarMedium":{"urlList":["https://p16-sign.tiktokcdn-us.com/avatar.webp"]}}}</script>"""
        assertEquals(
            "https://p16-sign.tiktokcdn-us.com/avatar.webp",
            TikTokProfileLookup.extractAvatarUrl(payload)
        )
    }
    @Test
    fun returnsAllTrustedAvatarCandidatesInPreferredOrder() {
        val payload = """{"avatarLarger":"https://p16-sign.tiktokcdn-us.com/large.jpeg","avatarMedium":"https://p16-sign.tiktokcdn-us.com/medium.jpeg","avatarThumb":"https://evil.example/thumb.jpeg"}"""
        assertEquals(
            listOf(
                "https://p16-sign.tiktokcdn-us.com/large.jpeg",
                "https://p16-sign.tiktokcdn-us.com/medium.jpeg"
            ),
            TikTokProfileLookup.extractAvatarUrls(payload)
        )
    }

}
