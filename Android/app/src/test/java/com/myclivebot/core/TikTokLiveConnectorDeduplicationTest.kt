package com.myclivebot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TikTokLiveConnectorDeduplicationTest {
    @Test fun missingTransportIdUsesStablePayloadDigestForStats() {
        val payload = byteArrayOf(1, 2, 3, 4)
        val first = statsEventDeduplicationKey("", "WebcastGiftMessage", payload)
        val retry = statsEventDeduplicationKey("", "WebcastGiftMessage", payload.copyOf())

        assertTrue(first.isNotBlank())
        assertEquals(first, retry)
    }

    @Test fun payloadFallbackSeparatesDifferentEventsAndKeepsTransportKeyWhenPresent() {
        val first = statsEventDeduplicationKey("", "WebcastGiftMessage", byteArrayOf(1, 2, 3))
        val second = statsEventDeduplicationKey("", "WebcastGiftMessage", byteArrayOf(1, 2, 4))

        assertNotEquals(first, second)
        assertEquals("message-42", statsEventDeduplicationKey("message-42", "WebcastGiftMessage", byteArrayOf(9)))
    }
}
