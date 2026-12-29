package com.myclivebot.core

import java.util.concurrent.ConcurrentHashMap

/**
 * Short-lived per-profile suppression list for CDN URLs that Coil could not load.
 * This lets the next lookup advance to another URL candidate without persisting
 * a bad URL indefinitely or retaining account/session data.
 */
internal object TikTokAvatarFailureRegistry {
    private val failures = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()
    private const val TTL_MS = 30 * 60 * 1_000L

    fun markFailed(username: String, url: String, now: Long = System.currentTimeMillis()) {
        if (username.isBlank() || !url.startsWith("https://")) return
        val key = username.trim().removePrefix("@").lowercase()
        failures.getOrPut(key) { ConcurrentHashMap() }[url] = now
    }

    fun isFailed(username: String, url: String, now: Long = System.currentTimeMillis()): Boolean {
        val key = username.trim().removePrefix("@").lowercase()
        val profileFailures = failures[key] ?: return false
        profileFailures.entries.removeIf { now - it.value !in 0 until TTL_MS }
        if (profileFailures.isEmpty()) failures.remove(key, profileFailures)
        return profileFailures[url]?.let { now - it in 0 until TTL_MS } == true
    }

    internal fun clearForTests() {
        failures.clear()
    }
}
