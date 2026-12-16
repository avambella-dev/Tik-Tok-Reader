package com.myclivebot.core

import org.junit.jupiter.api.Test
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class LocalBridgePairingHttpValidationTest {
    @Test
    fun closedPairingServerCannotBeRestartedWithShutdownExecutors() {
        val pairingServer = LocalBridgePairingHttpServer(LocalBridgeAuth())
        pairingServer.close()

        assertFailsWith<IllegalStateException> {
            pairingServer.start()
        }
    }

    @Test
    fun pairingEndpointRejectsUnsupportedMethodContentTypeAndHost() {
        val auth = LocalBridgeAuth()
        val pairingServer = LocalBridgePairingHttpServer(auth)
        val client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build()

        try {
            pairingServer.start()
            val code = auth.createPairingCode()

            val wrongMethod = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/pair"))
                .timeout(Duration.ofSeconds(3))
                .GET()
                .build()
            assertEquals(404, client.send(wrongMethod, HttpResponse.BodyHandlers.ofString()).statusCode())

            val wrongContentType = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/pair"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin", "http://127.0.0.1:8766")
                .header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"$code"}"""))
                .build()
            assertEquals(403, client.send(wrongContentType, HttpResponse.BodyHandlers.ofString()).statusCode())

            Socket("127.0.0.1", 8766).use { socket ->
                socket.soTimeout = 3000
                val writer = socket.getOutputStream().bufferedWriter(Charsets.US_ASCII)
                writer.write("GET / HTTP/1.1" + 13.toChar() + 10.toChar())
                writer.write("Host: attacker.example" + 13.toChar() + 10.toChar())
                writer.write("Connection: close" + 13.toChar() + 10.toChar() + 13.toChar() + 10.toChar())
                writer.flush()
                val statusLine = socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine()
                assertTrue(statusLine.contains("403"), "Unexpected Host must be rejected before serving the page")
            }

            val validRequest = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/pair"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin", "http://127.0.0.1:8766")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"$code"}"""))
                .build()
            assertEquals(
                200,
                client.send(validRequest, HttpResponse.BodyHandlers.ofString()).statusCode(),
                "Rejected method, content type, and Host requests must not consume the pairing code"
            )
        } finally {
            pairingServer.close()
            auth.clear()
        }
    }

    @Test
    fun pairingEndpointRejectsDuplicateSecurityHeadersWithoutConsumingCode() {
        val auth = LocalBridgeAuth()
        val pairingServer = LocalBridgePairingHttpServer(auth)
        val code = auth.createPairingCode()
        val body = """{"code":"$code"}"""

        fun statusFor(headers: List<String>): Int {
            Socket("127.0.0.1", 8766).use { socket ->
                socket.soTimeout = 3000
                val writer = socket.getOutputStream().bufferedWriter(Charsets.US_ASCII)
                writer.write("POST /pair HTTP/1.1\r\n")
                headers.forEach { writer.write("$it\r\n") }
                writer.write("Connection: close\r\n\r\n")
                writer.write(body)
                writer.flush()
                val status = socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine()
                return status.substringAfter(' ').take(3).toInt()
            }
        }

        try {
            pairingServer.start()
            val contentLength = body.toByteArray(Charsets.UTF_8).size
            val common = listOf(
                "Host: 127.0.0.1:8766",
                "Origin: http://127.0.0.1:8766",
                "Content-Type: application/json",
                "Content-Length: $contentLength"
            )

            assertTrue(statusFor(common + "Origin: https://attacker.example") != 200)
            assertTrue(statusFor(common + "Content-Type: text/plain") != 200)
            assertTrue(statusFor(common + "Host: attacker.example") != 200)
            assertTrue(auth.consumePairingCode(code) != null, "Rejected duplicate headers must not consume the pairing code")
        } finally {
            pairingServer.close()
            auth.clear()
        }
    }

}
