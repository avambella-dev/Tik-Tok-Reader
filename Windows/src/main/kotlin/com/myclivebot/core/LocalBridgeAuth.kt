package com.myclivebot.core

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * In-memory credential lifecycle for the Windows LocalBridge pairing flow.
 *
 * Pairing codes and session credentials are returned only to the caller and are
 * stored as SHA-256 digests. Nothing is persisted or logged by this class.
 */
class LocalBridgeAuth(
    private val random: SecureRandom = SecureRandom(),
    private val nanoTime: () -> Long = System::nanoTime,
    private val sessionTtlNanos: Long = SESSION_TTL_NANOS
) {
    companion object {
        const val PAIRING_TTL_NANOS: Long = 2 * 60 * 1_000_000_000L
        const val SESSION_TTL_NANOS: Long = 12 * 60 * 60 * 1_000_000_000L
        const val MAX_PAIRING_ATTEMPTS: Int = 5
        const val MAX_SESSIONS: Int = 8
        private const val PAIRING_BYTES = 16 // 128 bits of entropy
        private const val SESSION_BYTES = 32
    }

    private data class Pairing(
        val digest: String,
        val expiresAtNanos: Long,
        var failedAttempts: Int = 0
    )

    private val sessions = HashMap<String, Long>()
    private var pairing: Pairing? = null

    /**
     * Starts a new pairing window, replacing any previously issued code.
     * The returned 128-bit code is URL-safe and has no padding.
     */
    @Synchronized
    fun createPairingCode(): String {
        pruneExpiredSessions(nanoTime())
        val bytes = ByteArray(PAIRING_BYTES).also(random::nextBytes)
        val code = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        pairing = Pairing(
            digest = digest(code),
            expiresAtNanos = nanoTime() + PAIRING_TTL_NANOS
        )
        return code
    }

    /**
     * Consumes the one-use pairing code and returns a new opaque session token.
     * Invalid attempts are bounded; after the limit, the pairing window closes.
     */
    @Synchronized
    fun consumePairingCode(code: String): String? {
        val active = pairing ?: return null
        val now = nanoTime()
        pruneExpiredSessions(now)
        if (now >= active.expiresAtNanos) {
            pairing = null
            return null
        }
        if (sessions.size >= MAX_SESSIONS) return null

        val candidate = digest(code)
        val matches = MessageDigest.isEqual(
            candidate.toByteArray(StandardCharsets.US_ASCII),
            active.digest.toByteArray(StandardCharsets.US_ASCII)
        )
        if (!matches) {
            active.failedAttempts += 1
            if (active.failedAttempts >= MAX_PAIRING_ATTEMPTS) pairing = null
            return null
        }

        pairing = null
        val sessionBytes = ByteArray(SESSION_BYTES).also(random::nextBytes)
        val sessionToken = Base64.getUrlEncoder().withoutPadding().encodeToString(sessionBytes)
        sessions[digest(sessionToken)] = now + sessionTtlNanos
        return sessionToken
    }

    /** Returns true only for an issued, unexpired, non-revoked session token. */
    @Synchronized
    fun isSessionValid(sessionToken: String?): Boolean {
        if (sessionToken.isNullOrBlank()) return false
        val key = digest(sessionToken)
        val expiry = sessions[key] ?: return false
        if (nanoTime() >= expiry) {
            sessions.remove(key)
            return false
        }
        return true
    }

    /** Returns remaining lifetime for an issued session, or null when invalid/expired. */
    @Synchronized
    fun sessionRemainingNanos(sessionToken: String?): Long? {
        if (sessionToken.isNullOrBlank()) return null
        val key = digest(sessionToken)
        val expiry = sessions[key] ?: return null
        val remaining = expiry - nanoTime()
        if (remaining <= 0L) {
            sessions.remove(key)
            return null
        }
        return remaining
    }

    /** Revokes a single session without affecting other paired clients. */
    @Synchronized
    fun revokeSession(sessionToken: String?): Boolean {
        if (sessionToken.isNullOrBlank()) return false
        return sessions.remove(digest(sessionToken)) != null
    }

    /** Revokes every active session and invalidates any outstanding pairing code. */
    @Synchronized
    fun revokeAllSessions(): Int {
        pruneExpiredSessions(nanoTime())
        val revoked = sessions.size
        sessions.clear()
        pairing = null
        return revoked
    }

    /** Invalidates all credentials, including the active pairing window. */
    @Synchronized
    fun clear() {
        pairing = null
        sessions.clear()
    }

    private fun pruneExpiredSessions(now: Long) {
        sessions.entries.removeAll { now >= it.value }
    }

    private fun digest(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(bytes)
    }
}
