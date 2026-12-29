package com.myclivebot.core

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Central gate for TikTok HTTP requests.
 *
 * Keeps request concurrency and pacing consistent across profile discovery,
 * LIVE discovery and anonymous-cookie preparation. WebSocket traffic uses
 * the same OkHttp connection pool but is not queued as an HTTP request.
 */
object TikTokRequestCoordinator {
    private val permits = Semaphore(MAX_CONCURRENT_HTTP_REQUESTS, true)
    private val pacingLock = Any()
    @Volatile private var lastRequestStartedAt = 0L

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(12, TimeUnit.SECONDS)
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(9, TimeUnit.SECONDS)
        .followRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    fun <T> execute(request: Request, consume: (Response) -> T): T {
        try {
            permits.acquire()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw java.io.IOException("La solicitud de TikTok fue cancelada antes de comenzar.", error)
        }
        try {
            paceRequestStart()
            if (Thread.currentThread().isInterrupted) {
                throw java.io.IOException("La solicitud de TikTok fue cancelada.")
            }
            return httpClient.newCall(request).execute().use(consume)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw java.io.IOException("La solicitud de TikTok fue cancelada durante la espera.", error)
        } finally {
            permits.release()
        }
    }

    /** Builds a WebSocket-capable client sharing this coordinator's pool and dispatcher. */
    fun webSocketClient(): OkHttpClient = httpClient.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(HEARTBEAT_SECONDS, TimeUnit.SECONDS)
        .build()

    private fun paceRequestStart() {
        synchronized(pacingLock) {
            val now = System.currentTimeMillis()
            val waitMs = (MIN_REQUEST_INTERVAL_MS - (now - lastRequestStartedAt)).coerceAtLeast(0L)
            if (waitMs > 0L) Thread.sleep(waitMs)
            lastRequestStartedAt = System.currentTimeMillis()
        }
    }

    private const val MAX_CONCURRENT_HTTP_REQUESTS = 2
    private const val MIN_REQUEST_INTERVAL_MS = 350L
    private const val HEARTBEAT_SECONDS = 10L
}
