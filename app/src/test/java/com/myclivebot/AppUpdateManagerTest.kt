package com.myclivebot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerTest {
    private val currentBody = """
        <strong>Android Mobile</strong>
        <br />
        <code>v0.13.16</code> · <code>VersionCode: 33</code>
    """.trimIndent()

    @Test
    fun detectsUpdateOnlyWhenBothVersionNameAndCodeIncrease() {
        assertTrue(isNewerAppVersion("0.13.16", 33L, "0.13.17", 34L))
    }

    @Test
    fun rejectsUpdateWhenOnlyVersionNameIncreases() {
        assertFalse(isNewerAppVersion("0.13.16", 34L, "0.13.17", 34L))
    }

    @Test
    fun rejectsUpdateWhenOnlyVersionCodeIncreases() {
        assertFalse(isNewerAppVersion("0.13.16", 33L, "0.13.16", 34L))
    }

    @Test
    fun rejectsSameOrOlderVersions() {
        assertFalse(isNewerAppVersion("0.13.16", 33L, "0.13.16", 33L))
        assertFalse(isNewerAppVersion("0.13.17", 35L, "0.13.16", 34L))
        assertFalse(isNewerAppVersion("0.13.17", 33L, "0.13.18", 32L))
    }

    @Test
    fun comparesNumericVersionParts() {
        assertEquals(1, compareVersionNames("0.13.10", "0.13.9"))
        assertEquals(-1, compareVersionNames("0.13.9", "0.13.10"))
    }

    @Test
    fun parsesVersionIndicatorsFromAndroidCard() {
        val parsed = parsePublishedAndroidVersion(currentBody)
        assertEquals("0.13.16", parsed?.versionName)
        assertEquals(33L, parsed?.versionCode)
    }


    @Test
    fun parsesAndroidCardWhenSameIndicatorsAreRepeatedInImportantAndInstallGuide() {
        val simulatedReleaseBody = """
            <strong>Android Mobile</strong><br />
            <code>v0.13.17</code> · <code>VersionCode: 34</code>
            <strong>Windows Desktop</strong><br />
            <code>WindowsVersionName: 0.13.17</code>
            <!--
            VersionName: 0.13.17
            VersionCode: 34
            WindowsVersionName: 0.13.17
            -->
            **Actualización oficial (Android v0.13.17 · VersionCode: 34 | Windows v0.13.17).**
            Android (v0.13.17 · VersionCode: 34)
            Windows (WindowsVersionName: 0.13.17)
        """.trimIndent()

        val parsed = parsePublishedAndroidVersion(simulatedReleaseBody)
        assertEquals(PublishedAndroidVersion("0.13.17", 34L), parsed)
        assertTrue(isNewerAppVersion("0.13.16", 33L, parsed!!.versionName, parsed.versionCode))
        assertFalse(isNewerAppVersion("0.13.17", 34L, parsed.versionName, parsed.versionCode))
    }

    @Test
    fun rejectsMissingOrMalformedAndroidCard() {
        assertNull(parsePublishedAndroidVersion("<strong>Windows Desktop</strong><code>WindowsVersionName: 0.13.17</code>"))
        assertNull(parsePublishedAndroidVersion("<strong>Android Mobile</strong><code>v0.13.17</code>"))
        assertNull(parsePublishedAndroidVersion("<strong>Android Mobile</strong><br /><code>v0.13.17</code> · <code>VersionCode: nope</code>"))
    }

    @Test
    fun acceptsOnlyOfficialTikTokReaderReleaseAssetUrls() {
        assertTrue(isOfficialReleaseAssetUrl("https://github.com/avambella-dev/TikTokReader-Releases/releases/download/Official/TikTokReader-latest.apk"))
        assertTrue(isOfficialReleaseAssetUrl("https://github.com/avambella-dev/TikTokReader-Releases/releases/download/Official/TikTokReader-latest.apk.sha256"))
        assertFalse(isOfficialReleaseAssetUrl("https://github.com/avambella-dev/Tik-Tok-Reader/releases/download/Official/TikTokReader-latest.apk"))
        assertFalse(isOfficialReleaseAssetUrl("https://example.com/TikTokReader-Windows-Setup.exe"))
        assertFalse(isOfficialReleaseAssetUrl("https://github.com/attacker/TikTokReader-Releases/releases/download/Official/app.apk"))
    }
}
