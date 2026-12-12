package com.myclivebot.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalBridgeAuthTest {
    @Test
    fun pairingCodeIsOneUseAndIssuesOpaqueSession() {
        var now = 1_000L
        val auth = LocalBridgeAuth(nanoTime = { now })
        val code = auth.createPairingCode()

        assertEquals(22, code.length) // 128 bits, URL-safe Base64 without padding.
        val session = assertNotNull(auth.consumePairingCode(code))
        assertEquals(43, session.length) // 256-bit session token.
        assertTrue(auth.isSessionValid(session))
        assertNull(auth.consumePairingCode(code))
        assertFalse(auth.isSessionValid(code))
    }

    @Test
    fun pairingCodeExpiresAfterTwoMinutes() {
        var now = 10_000L
        val auth = LocalBridgeAuth(nanoTime = { now })
        val code = auth.createPairingCode()

        now += LocalBridgeAuth.PAIRING_TTL_NANOS
        assertNull(auth.consumePairingCode(code))
    }

    @Test
    fun pairingWindowClosesAfterMaximumFailedAttempts() {
        val auth = LocalBridgeAuth()
        val validCode = auth.createPairingCode()

        repeat(LocalBridgeAuth.MAX_PAIRING_ATTEMPTS) {
            assertNull(auth.consumePairingCode("invalid-$it"))
        }
        assertNull(auth.consumePairingCode(validCode))
    }

    @Test
    fun sessionExpiresAndCanBeRevokedIndividually() {
        var now = 50_000L
        val auth = LocalBridgeAuth(nanoTime = { now })
        val first = assertNotNull(auth.consumePairingCode(auth.createPairingCode()))
        assertTrue(auth.revokeSession(first))
        assertFalse(auth.isSessionValid(first))

        val second = assertNotNull(auth.consumePairingCode(auth.createPairingCode()))
        assertTrue(auth.isSessionValid(second))
        now += LocalBridgeAuth.SESSION_TTL_NANOS
        assertFalse(auth.isSessionValid(second))
    }

    @Test
    fun sessionRemainingLifetimeTracksExpiryWithoutExtendingTheSession() {
        var now = 25_000L
        val auth = LocalBridgeAuth(nanoTime = { now })
        val session = assertNotNull(auth.consumePairingCode(auth.createPairingCode()))

        assertEquals(LocalBridgeAuth.SESSION_TTL_NANOS, auth.sessionRemainingNanos(session))
        now += 5_000_000_000L
        assertEquals(
            LocalBridgeAuth.SESSION_TTL_NANOS - 5_000_000_000L,
            auth.sessionRemainingNanos(session)
        )
        now += LocalBridgeAuth.SESSION_TTL_NANOS
        assertNull(auth.sessionRemainingNanos(session))
        assertFalse(auth.isSessionValid(session))
    }

    @Test
    fun activeSessionsAreBoundedAndExpiredSessionsArePruned() {
        var now = 100_000L
        val auth = LocalBridgeAuth(nanoTime = { now })
        repeat(LocalBridgeAuth.MAX_SESSIONS) {
            assertNotNull(auth.consumePairingCode(auth.createPairingCode()))
        }

        assertNull(auth.consumePairingCode(auth.createPairingCode()))
        now += LocalBridgeAuth.SESSION_TTL_NANOS
        assertNotNull(auth.consumePairingCode(auth.createPairingCode()))
    }

    @Test
    fun revokeAllSessionsInvalidatesEverySessionAndPendingPairingCode() {
        val auth = LocalBridgeAuth()
        val first = assertNotNull(auth.consumePairingCode(auth.createPairingCode()))
        val second = assertNotNull(auth.consumePairingCode(auth.createPairingCode()))
        val pendingCode = auth.createPairingCode()

        assertEquals(2, auth.revokeAllSessions())
        assertFalse(auth.isSessionValid(first))
        assertFalse(auth.isSessionValid(second))
        assertNull(auth.consumePairingCode(pendingCode))
    }

    @Test
    fun clearInvalidatesPairingAndAllSessions() {
        val auth = LocalBridgeAuth()
        val code = auth.createPairingCode()
        val session = assertNotNull(auth.consumePairingCode(code))
        val nextCode = auth.createPairingCode()

        auth.clear()

        assertFalse(auth.isSessionValid(session))
        assertNull(auth.consumePairingCode(nextCode))
    }
}
