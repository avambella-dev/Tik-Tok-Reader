package com.myclivebot.membership

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceRegistrationCoordinatorTest {
    @Test
    fun pendingRequestForSameAccountCanBeRetried() {
        val credential = "A".repeat(43)
        val body = JSONObject()
            .put("bootstrapCredential", credential)
            .put("idempotencyKey", "same-request-key")
            .toString()

        assertEquals(
            PendingRegistrationAccountCheck.MATCH,
            classifyPendingRegistrationAccount(body, credential),
        )
    }

    @Test
    fun pendingRequestForDifferentAccountIsRejected() {
        val previousAccountCredential = "A".repeat(43)
        val currentAccountCredential = "B".repeat(43)
        val body = JSONObject()
            .put("bootstrapCredential", previousAccountCredential)
            .put("idempotencyKey", "same-request-key")
            .toString()

        assertEquals(
            PendingRegistrationAccountCheck.MISMATCH,
            classifyPendingRegistrationAccount(body, currentAccountCredential),
        )
    }

    @Test
    fun malformedPendingRequestIsNotTreatedAsSameAccount() {
        assertEquals(
            PendingRegistrationAccountCheck.MALFORMED,
            classifyPendingRegistrationAccount(
                """{"idempotencyKey":"missing-bootstrap"}""",
                "A".repeat(43),
            ),
        )
        assertEquals(
            PendingRegistrationAccountCheck.MALFORMED,
            classifyPendingRegistrationAccount("not-json", "A".repeat(43)),
        )
    }
}
