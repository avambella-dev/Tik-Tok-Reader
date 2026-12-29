package com.myclivebot.core

import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException

/**
 * Collapses concurrent work with the same key into one operation.
 * Different keys execute independently and failures are shared only with current waiters.
 */
internal class SingleFlight<K : Any, V : Any> {
    private val inFlight = ConcurrentHashMap<K, CompletableFuture<V>>()

    fun execute(key: K, operation: () -> V): V {
        val promise = CompletableFuture<V>()
        val active = inFlight.putIfAbsent(key, promise)
        if (active != null) return await(active)

        try {
            val result = operation()
            promise.complete(result)
            return result
        } catch (error: Throwable) {
            promise.completeExceptionally(error)
            throw error
        } finally {
            inFlight.remove(key, promise)
        }
    }

    private fun await(promise: CompletableFuture<V>): V {
        try {
            return promise.get()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("La operación compartida fue interrumpida.", error)
        } catch (error: ExecutionException) {
            val cause = error.cause ?: error
            when (cause) {
                is IOException -> throw cause
                is RuntimeException -> throw cause
                else -> throw IOException("No se pudo completar la operación compartida.", cause)
            }
        }
    }
}
