package com.myclivebot.membership

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceRegistrationCoordinatorTest {
    @Test
    fun pendingRequestForSameAccountCanBeRetried() {
        val credential = "A".repeat(43)
        val body = """{"bootstrapCredential":"$credential","idempotencyKey":"same-request-key"}"""

        assertEquals(
            PendingRegistrationAccountCheck.MATCH,
            classifyPendingRegistrationAccount(body, credential),
        )
    }

    @Test
    fun pendingRequestForDifferentAccountIsRejected() {
        val previousAccountCredential = "A".repeat(43)
        val currentAccountCredential = "B".repeat(43)
        val body = """{"bootstrapCredential":"$previousAccountCredential","idempotencyKey":"same-request-key"}"""

        assertEquals(
            PendingRegistrationAccountCheck.MISMATCH,
            classifyPendingRegistrationAccount(body, currentAccountCredential),
        )
    }

    @Test
    fun malformedPendingRequestIsNotTreatedAsSameAccount() {
        val credential = "A".repeat(43)
        assertEquals(
            PendingRegistrationAccountCheck.MALFORMED,
            classifyPendingRegistrationAccount(
                """{"idempotencyKey":"missing-bootstrap"}""",
                credential,
            ),
        )
        assertEquals(
            PendingRegistrationAccountCheck.MALFORMED,
            classifyPendingRegistrationAccount("not-json", credential),
        )
        assertEquals(
            PendingRegistrationAccountCheck.MALFORMED,
            classifyPendingRegistrationAccount(
                """{"bootstrapCredential":"$credential","bootstrapCredential":"$credential"}""",
                credential,
            ),
        )
        assertEquals(
            PendingRegistrationAccountCheck.MALFORMED,
            classifyPendingRegistrationAccount(
                """{"bootstrapCredential":"short"}""",
                credential,
            ),
        )
    }
}
