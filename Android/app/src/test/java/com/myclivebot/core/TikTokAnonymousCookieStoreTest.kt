package com.myclivebot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TikTokAnonymousCookieStoreTest {
    @Test
    fun sharesOnlyValidatedAnonymousTtwid() {
        TikTokAnonymousCookieStore.clearForTests()
        assertNull(TikTokAnonymousCookieStore.get())
        assertNull(TikTokAnonymousCookieStore.remember("invalid cookie; session=secret"))
        assertNull(TikTokAnonymousCookieStore.get())

        val cookie = "0123456789abcdef0123456789abcdef"
        assertEquals(cookie, TikTokAnonymousCookieStore.remember(cookie))
        assertEquals(cookie, TikTokAnonymousCookieStore.get())
        TikTokAnonymousCookieStore.clearForTests()
    }
}
