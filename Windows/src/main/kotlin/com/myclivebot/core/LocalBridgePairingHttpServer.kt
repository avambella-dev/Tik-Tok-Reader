package com.myclivebot.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Serves a loopback-only pairing page and exchanges a one-use pairing code
 * for an HttpOnly cookie scoped to the WebSocket endpoint.
 */
internal class LocalBridgePairingHttpServer(
    private val auth: LocalBridgeAuth
) : AutoCloseable {
    companion object {
        const val HOST = "127.0.0.1"
        const val PORT = 8766
        const val ORIGIN = "http://127.0.0.1:8766"
        const val SESSION_COOKIE = "TTR_BRIDGE_SESSION"
        private const val MAX_BODY_BYTES = 1024
        private const val MAX_PAIR_REQUESTS_PER_MINUTE = 12
        private const val SESSION_MAX_AGE_SECONDS = 12 * 60 * 60
    }

    private val closed = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TikTokReader-LocalBridge-HTTP").apply { isDaemon = true }
    }
    private var server: HttpServer? = null
    private var rateWindowStartedAt = System.nanoTime()
    private var pairRequestsInWindow = 0

    @Synchronized
    fun start() {
        check(server == null) { "Pairing HTTP server already started" }
        val instance = HttpServer.create(InetSocketAddress(InetAddress.getByName(HOST), PORT), 0)
        instance.executor = executor
        instance.createContext("/") { exchange -> handle(exchange) }
        instance.start()
        server = instance
    }

    private fun handle(exchange: HttpExchange) {
        try {
            if (closed.get() || !exchange.remoteAddress.address.isLoopbackAddress ||
                exchange.requestHeaders.getFirst("Host") != "$HOST:$PORT"
            ) {
                respond(exchange, 403, "{\"error\":\"forbidden\"}")
                return
            }

            when {
                exchange.requestURI.rawPath == "/" && exchange.requestMethod == "GET" ->
                    respond(exchange, 200, pairingPage(), "text/html; charset=utf-8")
                exchange.requestURI.rawPath == "/pair" && exchange.requestMethod == "POST" ->
                    handlePair(exchange)
                else -> respond(exchange, 404, "{\"error\":\"not_found\"}")
            }
        } catch (_: Exception) {
            runCatching { respond(exchange, 400, "{\"error\":\"bad_request\"}") }
        } finally {
            runCatching { exchange.close() }
        }
    }

    private fun handlePair(exchange: HttpExchange) {
        if (exchange.requestHeaders.getFirst("Origin") != ORIGIN ||
            exchange.requestHeaders.getFirst("Content-Type")
                ?.substringBefore(';')?.trim()
                ?.equals("application/json", ignoreCase = true) != true ||
            !allowPairRequest()
        ) {
            respond(exchange, 403, "{\"error\":\"forbidden\"}")
            return
        }

        val body = exchange.requestBody.use { it.readNBytes(MAX_BODY_BYTES + 1) }
        if (body.isEmpty() || body.size > MAX_BODY_BYTES) {
            respond(exchange, 413, "{\"error\":\"invalid_request\"}")
            return
        }

        val code = runCatching {
            JSONObject(String(body, StandardCharsets.UTF_8)).optString("code")
        }.getOrNull().orEmpty()

        if (code.length != 22 || code.any { !(it.isLetterOrDigit() || it == '-' || it == '_') }) {
            respond(exchange, 401, "{\"error\":\"pairing_failed\"}")
            return
        }

        val session = auth.consumePairingCode(code)
        if (session == null) {
            respond(exchange, 401, "{\"error\":\"pairing_failed\"}")
            return
        }

        exchange.responseHeaders.add(
            "Set-Cookie",
            "$SESSION_COOKIE=$session; Path=/ws; Max-Age=$SESSION_MAX_AGE_SECONDS; HttpOnly; SameSite=Strict"
        )
        respond(exchange, 200, "{\"ok\":true}")
    }

    @Synchronized
    private fun allowPairRequest(): Boolean {
        val now = System.nanoTime()
        if (now - rateWindowStartedAt >= 60_000_000_000L) {
            rateWindowStartedAt = now
            pairRequestsInWindow = 0
        }
        if (pairRequestsInWindow >= MAX_PAIR_REQUESTS_PER_MINUTE) return false
        pairRequestsInWindow += 1
        return true
    }

    private fun pairingPage(): String {
        val nonceBytes = ByteArray(18).also(SecureRandom()::nextBytes)
        val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes)
        return """
            <!doctype html>
            <html lang="es"><head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>Tik Tok Reader · Emparejar OBS</title>
              <style>
                body{font-family:Segoe UI,Arial,sans-serif;background:#17181b;color:#f5f5f5;display:grid;place-items:center;min-height:100vh;margin:0}
                main{width:min(420px,calc(100% - 40px));background:#24262b;border:1px solid #41434a;border-radius:18px;padding:24px;box-sizing:border-box}
                h1{font-size:22px;margin:0 0 10px}p{color:#b8bac2;line-height:1.5}
                input,button{box-sizing:border-box;width:100%;padding:13px;border-radius:10px;font-size:15px}
                input{background:#17181b;border:1px solid #555862;color:white;margin:12px 0}
                button{border:0;background:#8b5cf6;color:white;font-weight:700;cursor:pointer}
                #status{min-height:24px;margin-top:14px;color:#c4b5fd}
              </style>
            </head><body><main>
              <h1>Tik Tok Reader · OBS</h1>
              <p>Introduce el código temporal que muestra Tik Tok Reader para emparejar esta fuente local.</p>
              <form id="pair-form">
                <input id="pair-code" name="code" autocomplete="one-time-code" maxlength="22" minlength="22" required aria-label="Código de emparejamiento">
                <button type="submit">Emparejar esta fuente</button>
              </form>
              <p id="status" role="status">El código caduca en dos minutos y solo se puede usar una vez.</p>
            </main>
            <script nonce="$nonce">
              const form=document.getElementById('pair-form');
              const status=document.getElementById('status');
              form.addEventListener('submit',async event=>{
                event.preventDefault();
                status.textContent='Verificando código…';
                try{
                  const response=await fetch('/pair',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({code:document.getElementById('pair-code').value.trim()})});
                  if(!response.ok) throw new Error('Código inválido, caducado o bloqueado.');
                  status.textContent='Fuente emparejada. Conectando con Tik Tok Reader…';
                  const socket=new WebSocket('ws://127.0.0.1:8765/ws');
                  socket.onopen=()=>{status.textContent='Conectado de forma segura a Tik Tok Reader.';};
                  socket.onerror=()=>{status.textContent='No se pudo conectar. Comprueba que Tik Tok Reader siga abierto.';};
                  socket.onclose=()=>{status.textContent='Conexión cerrada. Puedes volver a cargar esta página.';};
                }catch(error){status.textContent=error.message||'No se pudo emparejar.';}
              });
            </script></body></html>
        """.trimIndent()
    }

    private fun respond(
        exchange: HttpExchange,
        status: Int,
        body: String,
        contentType: String = "application/json; charset=utf-8"
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val nonce = Regex("""<script nonce="([A-Za-z0-9_-]+)">""")
            .find(body)?.groupValues?.get(1)
        val headers = exchange.responseHeaders
        headers.set("Content-Type", contentType)
        headers.set("Cache-Control", "no-store, max-age=0")
        headers.set("Pragma", "no-cache")
        headers.set("X-Content-Type-Options", "nosniff")
        headers.set("Referrer-Policy", "no-referrer")
        headers.set(
            "Content-Security-Policy",
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-${nonce.orEmpty()}'; connect-src 'self' ws://127.0.0.1:8765; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"
        )
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(this) {
            server?.stop(0)
            server = null
        }
        executor.shutdownNow()
    }
}
