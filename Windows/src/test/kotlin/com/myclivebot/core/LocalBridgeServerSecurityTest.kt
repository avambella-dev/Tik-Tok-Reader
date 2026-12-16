package com.myclivebot.core

import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CountDownLatch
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
        val readyLatch = CountDownLatch(1)
        val commentLatch = CountDownLatch(1)
        val closeLatch = CountDownLatch(1)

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
                    if (message.contains("\"type\":\"bridge_ready\"")) readyLatch.countDown()
                    if (message.contains("\"type\":\"comment\"") && message.contains("\"text\":\"test-comment\"")) commentLatch.countDown()
                }

                override fun onClose(code: Int, reason: String, remote: Boolean) {
                    if (opened.get()) closeLatch.countDown()
                }
                override fun onError(ex: Exception) = Unit
            }

        try {
            bridge.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!bridge.isRunning() && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue(bridge.isRunning(), "WebSocket bridge did not start")

            val missingCookie = client("http://127.0.0.1:8766")
            assertFalse(missingCookie.connectBlocking(5, TimeUnit.SECONDS))
            assertFalse(opened.get(), "A correct Origin without a cookie must not reach onOpen")

            val malformedCookie = client("http://127.0.0.1:8766", "TTR_BRIDGE_SESSION=malformed")
            assertFalse(malformedCookie.connectBlocking(5, TimeUnit.SECONDS))
            assertFalse(opened.get(), "A malformed cookie must not reach onOpen")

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

            val wrongOriginWithValidCookie = client("https://attacker.example", cookiePair)
            assertFalse(wrongOriginWithValidCookie.connectBlocking(5, TimeUnit.SECONDS))
            assertFalse(opened.get(), "A valid cookie with a foreign Origin must not reach onOpen")

            val accepted = client("http://127.0.0.1:8766", cookiePair)
            assertTrue(accepted.connectBlocking(5, TimeUnit.SECONDS))
            assertTrue(opened.get(), "Authenticated connection should reach onOpen")
            assertTrue(readyLatch.await(2, TimeUnit.SECONDS), "Authenticated peer should receive bridge_ready")
            bridge.publish("comment", org.json.JSONObject().put("text", "test-comment"))
            assertTrue(commentLatch.await(2, TimeUnit.SECONDS), "Authenticated peer should receive the existing comment event")
            assertEquals(1, bridge.revokeAllSessions())
            assertTrue(closeLatch.await(2, TimeUnit.SECONDS), "Revocation must close the authenticated OBS peer")
            assertFalse(auth.isSessionValid(session), "Revocation must invalidate the session immediately")
            bridge.stop()
        } finally {
            bridge.stop()
            auth.clear()
        }
    }


    @Test
    fun authenticatedPeerIsDisconnectedWhenItsSessionExpires() {
        val shortSessionTtl = TimeUnit.MILLISECONDS.toNanos(350)
        val auth = LocalBridgeAuth(sessionTtlNanos = shortSessionTtl)
        val bridge = LocalBridgeServer(auth = auth)
        val opened = AtomicBoolean(false)
        val readyLatch = CountDownLatch(1)
        val closeLatch = CountDownLatch(1)

        val client = object : WebSocketClient(URI("ws://127.0.0.1:8765/ws")) {
            init {
                addHeader("Origin", "http://127.0.0.1:8766")
            }

            override fun onOpen(handshakedata: ServerHandshake) {
                opened.set(true)
            }

            override fun onMessage(message: String) {
                    if (message.contains("\"type\":\"bridge_ready\"")) readyLatch.countDown()
            }

            override fun onClose(code: Int, reason: String, remote: Boolean) {
                if (opened.get()) closeLatch.countDown()
            }

            override fun onError(ex: Exception) = Unit
        }

        try {
            bridge.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!bridge.isRunning() && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue(bridge.isRunning(), "WebSocket bridge did not start")

            val code = bridge.createPairingCode()
            val pairRequest = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/pair"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin", "http://127.0.0.1:8766")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"$code"}"""))
                .build()
            val pairResponse = httpClient.send(pairRequest, HttpResponse.BodyHandlers.ofString())
            assertEquals(200, pairResponse.statusCode())
            val cookie = pairResponse.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';')
            val session = cookie.substringAfter('=', "")
            assertTrue(auth.isSessionValid(session))

            client.addHeader("Cookie", cookie)
            assertTrue(client.connectBlocking(5, TimeUnit.SECONDS))
            assertTrue(readyLatch.await(2, TimeUnit.SECONDS), "Authenticated peer should receive bridge_ready")
            assertTrue(
                closeLatch.await(3, TimeUnit.SECONDS),
                "An authenticated OBS peer must be disconnected automatically at session expiry"
            )
            assertFalse(auth.isSessionValid(session), "Expired session must no longer authenticate")
        } finally {
            runCatching { client.closeBlocking() }
            bridge.stop()
            auth.clear()
        }
    }


    @Test
    fun oneSessionCannotOpenMoreThanEightAuthenticatedPeers() {
        val auth = LocalBridgeAuth()
        val bridge = LocalBridgeServer(auth = auth)
        val readyLatch = CountDownLatch(LocalBridgeAuth.MAX_SESSIONS)
        val rejectedCloseLatch = CountDownLatch(1)
        val overflowReceivedReady = AtomicBoolean(false)
        val clients = mutableListOf<WebSocketClient>()

        try {
            bridge.start()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!bridge.isRunning() && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue(bridge.isRunning(), "WebSocket bridge did not start")

            val code = bridge.createPairingCode()
            val pairRequest = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/pair"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin", "http://127.0.0.1:8766")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"$code"}"""))
                .build()
            val pairResponse = httpClient.send(pairRequest, HttpResponse.BodyHandlers.ofString())
            assertEquals(200, pairResponse.statusCode())
            val cookie = pairResponse.headers().firstValue("Set-Cookie").orElseThrow().substringBefore(';')

            repeat(LocalBridgeAuth.MAX_SESSIONS) {
                val peer = object : WebSocketClient(URI("ws://127.0.0.1:8765/ws")) {
                    init {
                        addHeader("Origin", "http://127.0.0.1:8766")
                        addHeader("Cookie", cookie)
                    }
                    override fun onOpen(handshakedata: ServerHandshake) = Unit
                    override fun onMessage(message: String) {
                        if (message.contains("\"type\":\"bridge_ready\"")) readyLatch.countDown()
                    }
                    override fun onClose(code: Int, reason: String, remote: Boolean) = Unit
                    override fun onError(ex: Exception) = Unit
                }
                clients += peer
                assertTrue(peer.connectBlocking(5, TimeUnit.SECONDS))
            }
            assertTrue(readyLatch.await(3, TimeUnit.SECONDS), "All eight authenticated peers should be admitted")

            val overflowPeer = object : WebSocketClient(URI("ws://127.0.0.1:8765/ws")) {
                init {
                    addHeader("Origin", "http://127.0.0.1:8766")
                    addHeader("Cookie", cookie)
                }
                override fun onOpen(handshakedata: ServerHandshake) = Unit
                override fun onMessage(message: String) {
                    if (message.contains("\"type\":\"bridge_ready\"")) {
                        overflowReceivedReady.set(true)
                    }
                }
                override fun onClose(code: Int, reason: String, remote: Boolean) {
                    rejectedCloseLatch.countDown()
                }
                override fun onError(ex: Exception) = Unit
            }
            clients += overflowPeer
            assertTrue(overflowPeer.connectBlocking(5, TimeUnit.SECONDS))
            assertTrue(
                rejectedCloseLatch.await(3, TimeUnit.SECONDS),
                "The ninth connection using the same session must be closed"
            )
            assertFalse(
                overflowReceivedReady.get(),
                "Peer above the connection cap must not receive bridge_ready"
            )
        } finally {
            clients.forEach { runCatching { it.closeBlocking() } }
            bridge.stop()
            auth.clear()
        }
    }

    @Test
    fun pairingEndpointRejectsForeignOriginAndNeverExposesSessionCookieInPage() {
        val auth = LocalBridgeAuth()
        val pairingServer = LocalBridgePairingHttpServer(auth)

        try {
            pairingServer.start()
            val pageRequest = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/"))
                .timeout(Duration.ofSeconds(3))
                .GET()
                .build()
            val pageResponse = httpClient.send(pageRequest, HttpResponse.BodyHandlers.ofString())

            assertEquals(200, pageResponse.statusCode())
            assertFalse(pageResponse.body().contains(LocalBridgePairingHttpServer.SESSION_COOKIE))
            assertFalse(pageResponse.headers().firstValue("Set-Cookie").isPresent)
            val csp = pageResponse.headers().firstValue("Content-Security-Policy").orElse("")
            assertTrue(csp.contains("script-src 'nonce-"))
            assertTrue(Regex("""<script nonce="[A-Za-z0-9_-]+">""").containsMatchIn(pageResponse.body()))

            val code = auth.createPairingCode()
            val emptyRequest = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/pair"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin", "http://127.0.0.1:8766")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build()
            val emptyResponse = httpClient.send(emptyRequest, HttpResponse.BodyHandlers.ofString())
            assertEquals(411, emptyResponse.statusCode())

            val oversizedRequest = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/pair"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin", "http://127.0.0.1:8766")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("x".repeat(1025)))
                .build()
            val oversizedResponse = httpClient.send(oversizedRequest, HttpResponse.BodyHandlers.ofString())
            assertEquals(413, oversizedResponse.statusCode())

            val deniedRequest = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/pair"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin", "https://attacker.example")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"$code"}"""))
                .build()
            val deniedResponse = httpClient.send(deniedRequest, HttpResponse.BodyHandlers.ofString())

            assertEquals(403, deniedResponse.statusCode())
            assertNotNull(auth.consumePairingCode(code), "Foreign Origin must not consume the pairing code")
        } finally {
            pairingServer.close()
            auth.clear()
        }
    }


    @Test
    fun pairingEndpointEnforcesTwelveRequestsPerMinute() {
        val auth = LocalBridgeAuth()
        val pairingServer = LocalBridgePairingHttpServer(auth)

        fun request(): HttpResponse<String> {
            val request = HttpRequest.newBuilder(URI("http://127.0.0.1:8766/pair"))
                .timeout(Duration.ofSeconds(3))
                .header("Origin", "http://127.0.0.1:8766")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"AAAAAAAAAAAAAAAAAAAAAA"}"""))
                .build()
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        }

        try {
            pairingServer.start()
            repeat(12) {
                assertEquals(401, request().statusCode(), "Requests below the rate limit should reach pairing validation")
            }
            assertEquals(429, request().statusCode(), "The thirteenth pairing request in the window must be rate-limited")
        } finally {
            pairingServer.close()
            auth.clear()
        }
    }

    @Test
    fun bridgeCanStartAgainAfterStopAndIgnoresDelayedOldServerCleanup() {
        val auth = LocalBridgeAuth()
        val bridge = LocalBridgeServer(auth = auth)

        fun awaitRunning(expected: Boolean): Boolean {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadline) {
                if (bridge.isRunning() == expected) return true
                Thread.sleep(20)
            }
            return bridge.isRunning() == expected
        }

        try {
            bridge.start()
            assertTrue(awaitRunning(true), "Initial bridge instance should start")

            bridge.stop()
            assertTrue(awaitRunning(false), "Stopped bridge should report unavailable")

            var restarted = false
            val retryDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!restarted && System.nanoTime() < retryDeadline) {
                runCatching { bridge.start() }
                restarted = awaitRunning(true)
                if (!restarted) Thread.sleep(100)
            }
            assertTrue(restarted, "Bridge should recover after stop without stale callbacks clearing the new instance")
        } finally {
            bridge.stop()
            auth.clear()
        }
    }

}
