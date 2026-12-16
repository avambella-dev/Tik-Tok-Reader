package com.myclivebot.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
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
    private val executor = ThreadPoolExecutor(
        4,
        8,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(32),
        { runnable -> Thread(runnable, "TikTokReader-LocalBridge-HTTP").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    )
    private val timeoutExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "TikTokReader-LocalBridge-HTTP-Timeout").apply { isDaemon = true }
    }
    private var server: HttpServer? = null
    private var rateWindowStartedAt = System.nanoTime()
    private var pairRequestsInWindow = 0

    @Synchronized
    fun start() {
        check(!closed.get()) { "Pairing HTTP server is closed" }
        check(server == null) { "Pairing HTTP server already started" }
        val instance = HttpServer.create(InetSocketAddress(InetAddress.getByName(HOST), PORT), 0)
        try {
            instance.executor = executor
            instance.createContext("/") { exchange -> handle(exchange) }
            // Publish ownership before start so close()/startup rollback can always
            // release the bound socket if HttpServer.start() fails.
            server = instance
            instance.start()
        } catch (error: Exception) {
            if (server === instance) server = null
            runCatching { instance.stop(0) }
            throw error
        }
    }

    private fun handle(exchange: HttpExchange) {
        val requestTimeout = timeoutExecutor.schedule(
            { runCatching { exchange.close() } },
            5,
            TimeUnit.SECONDS
        )
        try {
            if (closed.get() || !exchange.remoteAddress.address.isLoopbackAddress ||
                !hasExactlyOneHeader(exchange, "Host") ||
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
            requestTimeout.cancel(false)
            runCatching { exchange.close() }
        }
    }

    private fun handlePair(exchange: HttpExchange) {
        if (!hasExactlyOneHeader(exchange, "Origin") ||
            !hasExactlyOneHeader(exchange, "Content-Type") ||
            exchange.requestHeaders.getFirst("Origin") != ORIGIN ||
            exchange.requestHeaders.getFirst("Content-Type")
                ?.substringBefore(';')?.trim()
                ?.equals("application/json", ignoreCase = true) != true ||
            exchange.requestHeaders.getFirst("Transfer-Encoding") != null
        ) {
            respond(exchange, 403, "{\"error\":\"forbidden\"}")
            return
        }

        if (!hasExactlyOneHeader(exchange, "Content-Length")) {
            respond(exchange, 411, "{\"error\":\"content_length_required\"}")
            return
        }
        val contentLength = exchange.requestHeaders.getFirst("Content-Length")?.toLongOrNull()
        if (contentLength == null || contentLength <= 0L) {
            respond(exchange, 411, "{\"error\":\"content_length_required\"}")
            return
        }
        if (contentLength > MAX_BODY_BYTES) {
            respond(exchange, 413, "{\"error\":\"invalid_request\"}")
            return
        }
        if (!allowPairRequest()) {
            respond(exchange, 429, "{\"error\":\"rate_limited\"}")
            return
        }

        val body = exchange.requestBody.use { it.readNBytes(contentLength.toInt() + 1) }
        if (body.size != contentLength.toInt()) {
            respond(exchange, 400, "{\"error\":\"invalid_request\"}")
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

    private fun hasExactlyOneHeader(exchange: HttpExchange, name: String): Boolean =
        exchange.requestHeaders[name]?.size == 1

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
              <title>Tik Tok Reader · OBS</title>
              <style>
                *{box-sizing:border-box}
                body{font-family:Segoe UI,Arial,sans-serif;background:transparent;color:#f5f5f5;margin:0;min-height:100vh}
                main{width:min(420px,calc(100% - 40px));margin:24px auto;background:#24262b;border:1px solid #41434a;border-radius:18px;padding:24px}
                h1{font-size:22px;margin:0 0 10px}p{color:#b8bac2;line-height:1.5}
                input,button{width:100%;padding:13px;border-radius:10px;font-size:15px}
                input{background:#17181b;border:1px solid #555862;color:white;margin:12px 0}
                button{border:0;background:#8b5cf6;color:white;font-weight:700;cursor:pointer}
                #status{min-height:24px;margin-top:14px;color:#c4b5fd}
                #overlay{display:none;position:fixed;top:20px;left:20px;width:min(640px,calc(100vw - 40px));flex-direction:column;gap:9px}
                #overlay-status{align-self:flex-start;background:rgba(28,29,34,.82);border:1px solid rgba(255,255,255,.12);border-radius:9px;padding:6px 10px;color:#c4b5fd;font-size:11px}
                .comment{display:flex;flex-direction:column;gap:4px;background:rgba(25,26,31,.92);border:1px solid rgba(255,255,255,.15);border-left:3px solid #8b5cf6;border-radius:12px;padding:12px 15px;box-shadow:0 6px 22px rgba(0,0,0,.22);animation:appear .18s ease-out}
                .comment strong{font-size:14px;color:#c4b5fd}.comment span{font-size:16px;line-height:1.35;overflow-wrap:anywhere}
                @keyframes appear{from{opacity:0;transform:translateY(8px)}to{opacity:1;transform:translateY(0)}}
              </style>
            </head><body>
              <main id="pair-panel">
                <h1>Tik Tok Reader · OBS</h1>
                <p>Introduce el código temporal que muestra Tik Tok Reader para emparejar esta fuente local.</p>
                <form id="pair-form">
                  <input id="pair-code" name="code" autocomplete="one-time-code" maxlength="22" minlength="22" required aria-label="Código de emparejamiento">
                  <button id="pair-button" type="submit">Emparejar esta fuente</button>
                </form>
                <p id="status" role="status">El código caduca en dos minutos y solo se puede usar una vez.</p>
              </main>
              <section id="overlay" aria-live="polite">
                <div id="overlay-status">Conectado a Tik Tok Reader</div>
                <div id="comments"></div>
              </section>
              <script nonce="$nonce">
                const panel=document.getElementById('pair-panel');
                const form=document.getElementById('pair-form');
                const status=document.getElementById('status');
                const overlay=document.getElementById('overlay');
                const comments=document.getElementById('comments');
                let socket=null;
                let connected=false;
                let reconnectAttempts=0;
                let reconnecting=false;
                function showConnected(){
                  connected=true;
                  reconnectAttempts=0;
                  reconnecting=false;
                  panel.style.display='none';
                  overlay.style.display='flex';
                }
                function showPairing(message){
                  connected=false;
                  overlay.style.display='none';
                  panel.style.display='block';
                  status.textContent=message;
                  document.getElementById('pair-button').disabled=false;
                }
                function addComment(data){
                  const card=document.createElement('article');
                  card.className='comment';
                  const name=document.createElement('strong');
                  name.textContent=data.username||'Usuario';
                  const message=document.createElement('span');
                  message.textContent=data.text||'';
                  if(!message.textContent)return;
                  card.append(name,message);
                  comments.prepend(card);
                  while(comments.children.length>6)comments.lastElementChild.remove();
                }
                function connectWithCookie(){
                  if(socket && socket.readyState<2)return;
                  const current=new WebSocket('ws://127.0.0.1:8765/ws');
                  socket=current;
                  current.onopen=()=>showConnected();
                  current.onmessage=event=>{
                    try{
                      const data=JSON.parse(event.data);
                      if(data.type==='comment')addComment(data);
                    }catch(_){}
                  };
                  current.onerror=()=>{
                    if(!connected){
                      showPairing('No hay una sesión válida. Introduce el código generado en Tik Tok Reader.');
                      if(socket===current)socket=null;
                    }
                  };
                  current.onclose=()=>{
                    const shouldReconnect=connected||reconnecting;
                    if(socket===current)socket=null;
                    if(shouldReconnect){
                      reconnecting=true;
                      showPairing('Conexión interrumpida. Intentando recuperar la sesión…');
                      if(reconnectAttempts<10){
                        reconnectAttempts++;
                        setTimeout(connectWithCookie,3000);
                      }else{
                        reconnecting=false;
                        status.textContent='No se pudo recuperar la sesión. Genera un nuevo código en Tik Tok Reader.';
                      }
                    }
                  };
                }
                form.addEventListener('submit',async event=>{
                  event.preventDefault();
                  status.textContent='Verificando código…';
                  document.getElementById('pair-button').disabled=true;
                  try{
                    const response=await fetch('/pair',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({code:document.getElementById('pair-code').value.trim()})});
                    if(!response.ok)throw new Error('Código inválido, caducado o bloqueado.');
                    status.textContent='Fuente emparejada. Conectando…';
                    const pendingSocket=socket;
                    if(pendingSocket && pendingSocket.readyState===WebSocket.CONNECTING){
                      // The initial unauthenticated handshake may still be closing.
                      // Retry only after it closes so the newly issued cookie is used.
                      pendingSocket.addEventListener('close',()=>{
                        if(socket===pendingSocket)socket=null;
                        connectWithCookie();
                      },{once:true});
                    }else{
                      connectWithCookie();
                    }
                  }catch(error){
                    status.textContent=error.message||'No se pudo emparejar.';
                    document.getElementById('pair-button').disabled=false;
                  }
                });
                // A valid HttpOnly cookie is sent by the browser automatically after OBS refreshes.
                connectWithCookie();
              </script>
            </body></html>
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
        timeoutExecutor.shutdownNow()
    }
}
