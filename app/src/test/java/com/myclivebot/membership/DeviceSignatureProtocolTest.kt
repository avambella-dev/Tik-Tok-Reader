package com.myclivebot.membership

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.charset.StandardCharsets

class DeviceSignatureProtocolTest {
    @Test fun requestPayloadUsesExactBackendFieldOrderAndBodyDigest() {
        val body = """{"refreshToken":"abc","idempotencyKey":"xyz"}""".toByteArray()
        val payload = String(
            DeviceSignatureProtocol.signedRequestPayload(
                "POST", "/v1/sessions/refresh", body, 1_800_000_000L,
                "abcdefghijklmnopqrstuv", "123e4567-e89b-42d3-a456-426614174000", "device_1"
            ), StandardCharsets.UTF_8
        )
        val expectedDigest = DeviceSignatureProtocol.sha256Base64Url(body)
        assertEquals(
            "POST\n/v1/sessions/refresh\n$expectedDigest\n1800000000\nabcdefghijklmnopqrstuv\n" +
                "123e4567-e89b-42d3-a456-426614174000\ndevice_1",
            payload
        )
    }

    @Test fun registrationPayloadMatchesBackendJsonArrayContract() {
        val payload = String(
            DeviceSignatureProtocol.registrationPayload(
                "123e4567-e89b-42d3-a456-426614174000", "challenge", "thumb",
                "ANDROID", "Pixel \"test\"", "0.13.22", 1_800_000_000L, "abcdefghijklmnopqrstuv"
            ), StandardCharsets.UTF_8
        )
        assertEquals(
            """["TikTokReader device registration v1","123e4567-e89b-42d3-a456-426614174000","challenge","thumb","ANDROID","Pixel \"test\"","0.13.22",1800000000,"abcdefghijklmnopqrstuv"]""",
            payload
        )
    }

    @Test fun derSignatureConvertsToFixedWidthP1363() {
        val der = byteArrayOf(
            0x30, 0x07, 0x02, 0x02, 0x00, 0x7f, 0x02, 0x01, 0x01
        )
        val expected = ByteArray(64).also { it[31] = 0x7f; it[63] = 0x01 }
        assertArrayEquals(expected, DeviceSignatureProtocol.derEcdsaToP1363(der))
    }

    @Test fun rejectsMalformedDerSignature() {
        assertThrows(IllegalArgumentException::class.java) {
            DeviceSignatureProtocol.derEcdsaToP1363(byteArrayOf(0x30, 0x01, 0x00))
        }
    }

    @Test fun rejectsNonCanonicalBase64Url() {
        assertThrows(IllegalArgumentException::class.java) {
            DeviceSignatureProtocol.decodeBase64Url("abc=")
        }
    }
    @Test fun p256CoordinatesAreUnsignedAndExactly32Bytes() {
        val encoded = AndroidDeviceKeyStore.fixedWidthUnsigned(java.math.BigInteger("127"))
        assertEquals(32, encoded.size)
        assertEquals(127, encoded.last().toInt() and 0xff)
        assertEquals(31, encoded.dropLast(1).count { it == 0.toByte() })
    }

    @Test fun p256CoordinateRejectsValuesWiderThan32Bytes() {
        assertThrows(IllegalArgumentException::class.java) {
            AndroidDeviceKeyStore.fixedWidthUnsigned(java.math.BigInteger.ONE.shiftLeft(256))
        }
    }

}
