package com.myclivebot.core

import org.java_websocket.WebSocket
import org.java_websocket.drafts.Draft
import org.java_websocket.exceptions.InvalidDataException
import org.java_websocket.framing.CloseFrame
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.handshake.ServerHandshakeBuilder
import org.java_websocket.server.WebSocketServer
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Loopback-only WebSocket bridge for local integrations and diagnostics.
 *
 * Windows connections must first pair through the local HTTP page. The
 * WebSocket handshake is rejected unless its exact Origin, Host, path and
 * HttpOnly session cookie are valid. No peer is registered before that check.
 */
class LocalBridgeServer(
    private val onCommand: (String, String) -> Unit = { _, _ -> },
    private val auth: LocalBridgeAuth = LocalBridgeAuth()
) {
    companion object {
        const val HOST = "127.0.0.1"
        const val PORT = 8765
        const val PAIRING_HTTP_PORT = LocalBridgePairingHttpServer.PORT
        private const val SESSION_COOKIE = LocalBridgePairingHttpServer.SESSION_COOKIE
        private const val MAX_PEERS = LocalBridgeAuth.MAX_SESSIONS
    }

    private val peers = CopyOnWriteArraySet<WebSocket>()
    @Volatile private var running = false
    @Volatile private var server: WebSocketServer? = null
    @Volatile private var pairingHttp: LocalBridgePairingHttpServer? = null
    @Volatile private var expiryScheduler: ScheduledExecutorService? = null
    private val expiryTasks = ConcurrentHashMap<WebSocket, ScheduledFuture<*>>()

    /** Creates a short-lived code for the desktop UI to display to the user. */
    fun createPairingCode(): String = auth.createPairingCode()

    @Synchronized
    fun start() {
        if (running || server != null) return

        val http = LocalBridgePairingHttpServer(auth)
        val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "TikTokReader-LocalBridge-SessionExpiry").apply { isDaemon = true }
        }
        expiryScheduler = scheduler
        var startingServer: WebSocketServer? = null
        try {
            http.start()
            pairingHttp = http

            val instance = object : WebSocketServer(
                InetSocketAddress(InetAddress.getByName(HOST), PORT)
            ) {
                override fun onWebsocketHandshakeReceivedAsServer(
                    conn: WebSocket,
                    draft: Draft,
                    request: ClientHandshake
                ): ServerHandshakeBuilder {
                    val origin = request.getFieldValue("Origin")
                    val host = request.getFieldValue("Host")
                    val path = request.resourceDescriptor
                    val remoteIsLoopback =
                        (conn.remoteSocketAddress as? InetSocketAddress)?.address?.isLoopbackAddress == true
                    val session = extractSessionCookie(request.getFieldValue("Cookie"))

                    if (!remoteIsLoopback ||
                        host != "$HOST:$PORT" ||
                        origin != LocalBridgePairingHttpServer.ORIGIN ||
                        path != "/ws" ||
                        !auth.isSessionValid(session)
                    ) {
                        throw InvalidDataException(CloseFrame.POLICY_VALIDATION, "LocalBridge pairing required")
                    }

                    return super.onWebsocketHandshakeReceivedAsServer(conn, draft, request)
                }

                override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
                    // Revalidate under the same lock used by bulk revocation. This closes
                    // the handshake-to-onOpen race where a revoked cookie could otherwise
                    // register after the revocation pass had already cleared the peer set.
                    synchronized(this@LocalBridgeServer) {
                        val session = extractSessionCookie(handshake.getFieldValue("Cookie"))
                        val remainingNanos = auth.sessionRemainingNanos(session)
                        if (remainingNanos == null) {
                            conn.close(CloseFrame.POLICY_VALIDATION, "LocalBridge session revoked")
                            return
                        }
                        if (peers.size >= MAX_PEERS) {
                            conn.close(CloseFrame.POLICY_VALIDATION, "LocalBridge connection limit reached")
                            return
                        }
                        peers.add(conn)
                        expiryTasks[conn] = scheduler.schedule(
                            {
                                if (peers.contains(conn)) {
                                    conn.close(CloseFrame.POLICY_VALIDATION, "LocalBridge session expired")
                                }
                            },
                            remainingNanos,
                            TimeUnit.NANOSECONDS
                        )
                        conn.send(
                            JSONObject()
                                .put("type", "bridge_ready")
                                .put("host", HOST)
                                .put("port", PORT)
                                .toString()
                        )
                    }
                }

                override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
                    peers.remove(conn)
                    expiryTasks.remove(conn)?.cancel(false)
                }

                override fun onMessage(conn: WebSocket, message: String) {
                    if (!peers.contains(conn)) return
                    runCatching {
                        val json = JSONObject(message)
                        val type = json.optString("type")
                        val value = json.optString("value")
                        if (type.isNotBlank()) onCommand(type, value)
                    }
                }

                override fun onError(conn: WebSocket?, ex: Exception) {
                    if (conn != null) {
                        peers.remove(conn)
                        expiryTasks.remove(conn)?.cancel(false)
                    } else {
                        // Serialize terminal server cleanup with onOpen, stop and
                        // revokeAllSessions. Otherwise an onOpen callback could add a
                        // peer after peers.clear(), or schedule expiry on a shut-down
                        // executor, leaving a connection outside the cleanup lifecycle.
                        synchronized(this@LocalBridgeServer) {
                            // Ignore delayed callbacks from a server instance that has
                            // already been stopped or superseded by a later start().
                            if (server !== this) return
                            running = false
                            peers.clear()
                            server = null
                            val orphanedHttp = pairingHttp
                            pairingHttp = null
                            runCatching { orphanedHttp?.close() }
                            auth.clear()
                            expiryTasks.values.forEach { it.cancel(false) }
                            expiryTasks.clear()
                            expiryScheduler?.shutdownNow()
                            expiryScheduler = null
                        }
                    }
                }

                override fun onStart() {
                    synchronized(this@LocalBridgeServer) {
                        // A delayed callback from a stopped server must not mark a
                        // newer or already-stopped bridge instance as running.
                        if (server !== this) return
                        running = true
                        broadcast(JSONObject().put("type", "bridge_status").put("state", "started"))
                    }
                }
            }

            startingServer = instance
            server = instance
            instance.isReuseAddr = true
            instance.start()
        } catch (error: Exception) {
            // Roll back only resources owned by this failed start attempt. In
            // particular, clear the server reference so a later start() can retry.
            if (server === startingServer) {
                server = null
                running = false
            }
            if (pairingHttp === http) pairingHttp = null
            runCatching { http.close() }
            scheduler.shutdownNow()
            if (expiryScheduler === scheduler) expiryScheduler = null
            auth.clear()
            throw error
        }
    }

    fun publish(type: String, payload: JSONObject) {
        val event = JSONObject(payload.toString()).put("type", type).toString()
        peers.forEach { peer -> runCatching { if (peer.isOpen) peer.send(event) } }
    }

    @Synchronized
    fun stop() {
        running = false
        peers.forEach { runCatching { it.close() } }
        peers.clear()
        expiryTasks.values.forEach { it.cancel(false) }
        expiryTasks.clear()
        expiryScheduler?.shutdownNow()
        expiryScheduler = null
        val current = server
        server = null
        runCatching { current?.stop(1000) }
        val http = pairingHttp
        pairingHttp = null
        runCatching { http?.close() }
        auth.clear()
    }

    /** Revokes all paired OBS sessions and immediately disconnects their peers. */
    @Synchronized
    fun revokeAllSessions(): Int {
        val revoked = auth.revokeAllSessions()
        expiryTasks.values.forEach { it.cancel(false) }
        expiryTasks.clear()
        peers.forEach { peer -> runCatching { peer.close(CloseFrame.POLICY_VALIDATION, "OBS session revoked") } }
        peers.clear()
        return revoked
    }

    fun isRunning(): Boolean = running

    private fun extractSessionCookie(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val matches = header.split(';')
            .map(String::trim)
            .filter { it.startsWith("$SESSION_COOKIE=") }
        if (matches.size != 1) return null
        val value = matches.single().substringAfter('=', "")
        if (value.length != 43 || value.any { !(it.isLetterOrDigit() || it == '-' || it == '_') }) {
            return null
        }
        return value
    }

    private fun broadcast(json: JSONObject) {
        val value = json.toString()
        peers.forEach { peer -> runCatching { if (peer.isOpen) peer.send(value) } }
    }
}
