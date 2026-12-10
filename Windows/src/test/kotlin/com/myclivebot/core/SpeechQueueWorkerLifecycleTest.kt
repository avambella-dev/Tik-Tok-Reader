package com.myclivebot.core

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

class SpeechQueueWorkerLifecycleTest {
    @Test
    fun closeAndJoinWaitsForActiveSpeechAndDropsPendingItems() = runBlocking {
        val started = CountDownLatch(1)
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                started.countDown()
                delay(250)
                spoken += text
            }
            override suspend fun stop() = Unit
        }
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val worker = SpeechQueueWorker(engine, workerScope, capacity = 4)
        try {
            assertTrue(worker.enqueue("first utterance"))
            assertTrue(worker.enqueue("pending utterance"))
            assertTrue(started.await(2, TimeUnit.SECONDS))

            assertTrue(worker.closeAndJoin(2_000))
            assertEquals(listOf("first utterance"), spoken)
            assertEquals(0, worker.queuedCount())
        } finally {
            worker.close()
            workerScope.cancel()
        }
    }
}
