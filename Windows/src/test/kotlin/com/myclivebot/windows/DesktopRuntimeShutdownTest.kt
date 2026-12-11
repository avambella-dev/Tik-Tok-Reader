package com.myclivebot.windows

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

class DesktopRuntimeShutdownTest {
    @Test
    fun cleanupContinuesAfterEarlierStagesFailAndPreservesOrder() = runBlocking {
        val calls = mutableListOf<String>()
        val shutdown = DesktopRuntimeShutdown(
            closeConnector = { calls += "connector"; error("connector close failed") },
            closePipeline = { calls += "pipeline" },
            closeSpeechQueue = { calls += "speech"; true },
            releaseSpeechEngine = { calls += "release-engine" },
            cancelSpeechScope = { calls += "cancel-scope" },
            closeRuntimeServices = { calls += "runtime-services" }
        )

        shutdown.shutdown()

        assertEquals(
            listOf("connector", "pipeline", "speech", "release-engine", "cancel-scope", "runtime-services"),
            calls
        )
    }

    @Test
    fun engineIsNotReleasedWhenSpeechWorkerDidNotStop() = runBlocking {
        val calls = mutableListOf<String>()
        val shutdown = DesktopRuntimeShutdown(
            closeConnector = { calls += "connector" },
            closePipeline = { calls += "pipeline" },
            closeSpeechQueue = { calls += "speech"; false },
            releaseSpeechEngine = { calls += "release-engine" },
            cancelSpeechScope = { calls += "cancel-scope" },
            closeRuntimeServices = { calls += "runtime-services" }
        )

        shutdown.shutdown()

        assertEquals(
            listOf("connector", "pipeline", "speech", "cancel-scope", "runtime-services"),
            calls
        )
    }

    @Test
    fun concurrentShutdownRequestsRunCleanupOnlyOnceAndWaitForCompletion() = runBlocking {
        val calls = mutableListOf<String>()
        val speechGate = CompletableDeferred<Unit>()
        val speechStarted = CompletableDeferred<Unit>()
        val shutdown = DesktopRuntimeShutdown(
            closeConnector = { calls += "connector" },
            closePipeline = { calls += "pipeline" },
            closeSpeechQueue = {
                calls += "speech"
                speechStarted.complete(Unit)
                speechGate.await()
                true
            },
            releaseSpeechEngine = { calls += "release-engine" },
            cancelSpeechScope = { calls += "cancel-scope" },
            closeRuntimeServices = { calls += "runtime-services" }
        )

        val first = async { shutdown.shutdown() }
        speechStarted.await()
        val second = async { shutdown.shutdown() }

        speechGate.complete(Unit)
        first.await()
        second.await()

        assertEquals(
            listOf("connector", "pipeline", "speech", "release-engine", "cancel-scope", "runtime-services"),
            calls
        )
    }
}
