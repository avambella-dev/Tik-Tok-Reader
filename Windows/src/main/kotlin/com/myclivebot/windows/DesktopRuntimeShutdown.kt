package com.myclivebot.windows

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred

/**
 * Coordinates desktop shutdown exactly once and keeps cleanup ordered.
 *
 * Each cleanup stage is isolated so a failed connector/pipeline close cannot
 * prevent the speech worker from stopping or the remaining runtime resources
 * from being closed.
 */
internal class DesktopRuntimeShutdown(
    private val closeConnector: () -> Unit,
    private val closePipeline: () -> Unit,
    private val closeSpeechQueue: suspend () -> Boolean,
    private val releaseSpeechEngine: () -> Unit,
    private val cancelSpeechScope: () -> Unit,
    private val closeRuntimeServices: () -> Unit
) {
    private val started = AtomicBoolean(false)
    private val completed = CompletableDeferred<Unit>()

    suspend fun shutdown() {
        if (!started.compareAndSet(false, true)) {
            completed.await()
            return
        }

        try {
            runCatching { closeConnector() }
            runCatching { closePipeline() }
            val workerStopped = runCatching { closeSpeechQueue() }.getOrDefault(false)
            if (workerStopped) runCatching { releaseSpeechEngine() }
            runCatching { cancelSpeechScope() }
            runCatching { closeRuntimeServices() }
        } finally {
            completed.complete(Unit)
        }
    }
}
