package com.myclivebot.core

/**
 * Shares only TikTok's anonymous device cookie between independent TikTok HTTP modules.
 * Never stores account/session cookies.
 */
internal object TikTokAnonymousCookieStore {
    private const val TTL_MS = 4 * 60 * 60 * 1_000L

    @Volatile private var value: String? = null
    @Volatile private var storedAtMs: Long = 0L

    fun remember(raw: String?): String? {
        val validated = TtwidCookieParser.validate(raw) ?: return null
        value = validated
        storedAtMs = System.currentTimeMillis()
        return validated
    }

    fun get(): String? {
        val current = value ?: return null
        val age = System.currentTimeMillis() - storedAtMs
        if (age !in 0 until TTL_MS) {
            value = null
            storedAtMs = 0L
            return null
        }
        return current
    }

    internal fun clearForTests() {
        value = null
        storedAtMs = 0L
    }
}
