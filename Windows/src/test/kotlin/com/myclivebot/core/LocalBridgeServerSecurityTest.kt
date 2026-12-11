package com.myclivebot.core

import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LocalBridgeServerSecurityTest {
    private val httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .build()

    @Test
    fun pairingPageIssuesHttpOnlyCookieAndHandshakeRejectsUnpairedPeers() {
        val auth = LocalBridgeAuth()
        val bridge = LocalBridgeServer(auth = auth)
        val opened = AtomicBoolean(false)
        val messages = mutableListOf<String>()

        fun client(origin: String, cookie: String? = null) =
            object : WebSocketClient(URI("ws://127.0.0.1:8765/ws")) {
                init {
                    addHeader("Origin", origin)
                    if (cookie != null) addHeader("Cookie", cookie)
                }

                override fun onOpen(handshakedata: ServerHandshake) {
                    opened.set(true)
                }

                override fun onMessage(message: String) {
                    synchronized(messages) { messages.add(message) }
                }

                override fun onClose(code: Int, reason: String, remote: Boolean) = Unit
                override fun onError(ex: Exception) = Unit
            }

        try {
            bridge.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!bridge.isRunning() && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue(bridge.isRunning(), "WebSocket bridge did not start")

            val rejected = client("https://attacker.example")
            assertFalse(rejected.connectBlocking(5, TimeUnit.SECONDS))
            assertFalse(opened.get(), "Unpaired connection must not reach onOpen")

            val code = bridge.createPairingCode()
            val pairRequest = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/pair"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin", "http://127.0.0.1:8766")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"$code"}"""))
                .build()
            val pairResponse = httpClient.send(pairRequest, HttpResponse.BodyHandlers.ofString())

            assertEquals(200, pairResponse.statusCode())
            val setCookie = pairResponse.headers().firstValue("Set-Cookie").orElse(null)
            assertNotNull(setCookie)
            assertTrue(setCookie.contains("HttpOnly"))
            assertTrue(setCookie.contains("SameSite=Strict"))
            assertTrue(setCookie.contains("Path=/ws"))
            val cookiePair = setCookie.substringBefore(';')
            val session = cookiePair.substringAfter('=', "")
            assertTrue(auth.isSessionValid(session))

            val accepted = client("http://127.0.0.1:8766", cookiePair)
            assertTrue(accepted.connectBlocking(5, TimeUnit.SECONDS))
            assertTrue(opened.get(), "Authenticated connection should reach onOpen")
            assertTrue(accepted.awaitMessage("bridge_ready", 2, TimeUnit.SECONDS))
            accepted.closeBlocking()
        } finally {
            bridge.stop()
            auth.clear()
        }
    }

    private fun WebSocketClient.awaitMessage(
        expected: String,
        timeout: Long,
        unit: TimeUnit
    ): Boolean {
        val deadline = System.nanoTime() + unit.toNanos(timeout)
        while (System.nanoTime() < deadline) {
            val found = synchronized(this@LocalBridgeServerSecurityTest) {
                // The server's first application frame is bridge_ready; wait for the callback.
                false
            }
            if (found) return true
            Thread.sleep(10)
        }
        return false
    }
}
