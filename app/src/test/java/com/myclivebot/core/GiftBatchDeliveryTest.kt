package com.myclivebot.core

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GiftBatchDeliveryTest {
    @Test fun largeMultiUserGiftBurstSpeaksEveryUserAndCount() {
        val expectedUsers = (1..20).map { "GiftUser$it" }
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val allSpoken = CountDownLatch(expectedUsers.size)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                allSpoken.countDown()
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 30, priorityCapacity = 16)
        val pipeline = CommentPipeline(
            CommentFilter(),
            queue,
            ReaderSettings(readGifts = true),
            giftBatchWindowMs = 100L,
            alertRetryDelayMs = 100L
        )

        try {
            expectedUsers.forEachIndexed { index, name ->
                val result = pipeline.handleEvent(
                    LiveEvent(
                        type = LiveEventType.GIFT,
                        displayName = name,
                        detail = "x7",
                        userId = "gift-user-$index",
                        giftGroupId = "group-$index",
                        giftName = "Rose"
                    )
                )
                assertEquals(CommentHandlingResult.ACCEPTED, result)
            }

            assertTrue("Not every user's gift was spoken", allSpoken.await(8, TimeUnit.SECONDS))
            expectedUsers.forEach { name ->
                assertTrue("Missing gift announcement for $name", spoken.any {
                    it.contains(name) && it.contains("7 Rositas")
                })
            }
            assertTrue("An utterance exceeded the safe TTS length", spoken.all { it.length <= 280 })
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun continuingComboAnnouncesItsNewCumulativeTotalNotOnlyTheDifference() {
        val spoken = Collections.synchronizedList(mutableListOf<String>())
        val firstSpoken = CountDownLatch(1)
        val secondSpoken = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                if (spoken.size == 1) firstSpoken.countDown()
                if (spoken.size == 2) secondSpoken.countDown()
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 30, priorityCapacity = 16)
        val pipeline = CommentPipeline(
            CommentFilter(),
            queue,
            ReaderSettings(readGifts = true),
            giftBatchWindowMs = 80L,
            alertRetryDelayMs = 100L
        )

        try {
            val first = LiveEvent(
                LiveEventType.GIFT, "Erika", detail = "x3",
                userId = "erika-id", giftGroupId = "combo-77", giftName = "Rose"
            )
            assertEquals(CommentHandlingResult.ACCEPTED, pipeline.handleEvent(first))
            assertTrue("Initial combo was not announced", firstSpoken.await(3, TimeUnit.SECONDS))

            val update = first.copy(detail = "x7")
            assertEquals(CommentHandlingResult.ACCEPTED, pipeline.handleEvent(update))
            assertTrue("Updated combo was not announced", secondSpoken.await(3, TimeUnit.SECONDS))

            assertTrue(spoken[0].contains("3 Rositas"))
            assertTrue(spoken[1].contains("7 Rositas"))
            assertTrue("The update was incorrectly announced as only the difference", !spoken[1].contains("4 Rositas"))
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }
    @Test fun ongoingGiftTrafficDoesNotPostponeTheFirstBatchFlush() {
        val spoken = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) { spoken.countDown() }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 30, priorityCapacity = 16)
        val pipeline = CommentPipeline(
            CommentFilter(),
            queue,
            ReaderSettings(readGifts = true),
            giftBatchWindowMs = 600L,
            alertRetryDelayMs = 100L
        )

        try {
            val first = LiveEvent(
                LiveEventType.GIFT, "Roxi", detail = "x1",
                userId = "roxi-id", giftGroupId = "ongoing-combo", giftName = "Rose"
            )
            assertEquals(CommentHandlingResult.ACCEPTED, pipeline.handleEvent(first))
            Thread.sleep(350L)
            assertEquals(CommentHandlingResult.ACCEPTED, pipeline.handleEvent(first.copy(detail = "x2")))

            // The first event's 600ms window is already close to expiry. A debounce
            // reset would wait another full 600ms after the second update.
            assertTrue("New gifts postponed the batch indefinitely", spoken.await(450L, TimeUnit.MILLISECONDS))
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

}
