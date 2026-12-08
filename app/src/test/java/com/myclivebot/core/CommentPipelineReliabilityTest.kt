package com.myclivebot.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentPipelineReliabilityTest {
    @Test fun consecutiveCommentsFromSameUserAreBothQueuedEvenWhenTextRepeats() {
        val spoken = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) { spoken += text }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 5)
        val pipeline = CommentPipeline(CommentFilter(), queue, ReaderSettings(readUsername = false))
        try {
            val first = LiveComment("same-user", "Ana", "hola", id = "comment-1")
            val second = LiveComment("same-user", "Ana", "hola", id = "comment-2")
            assertEquals(CommentHandlingResult.ACCEPTED, pipeline.onComment(first))
            assertEquals(CommentHandlingResult.ACCEPTED, pipeline.onComment(second))
            assertEquals(listOf("hola", "hola"), spoken)
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun distinctPayloadsWithTheSameTransportIdHaveDifferentDeduplicationKeys() {
        val first = webcastMessageDeduplicationKey(42L, "WebcastChatMessage", "hola".toByteArray())
        val retransmission = webcastMessageDeduplicationKey(42L, "WebcastChatMessage", "hola".toByteArray())
        val secondComment = webcastMessageDeduplicationKey(42L, "WebcastChatMessage", "buenas".toByteArray())
        assertEquals(first, retransmission)
        assertNotEquals(first, secondComment)
    }

    @Test fun joinAlertReturnsRetryWhenPriorityQueueIsFullAndCanBeAcceptedLater() {
        val gate = CompletableDeferred<Unit>()
        val spoken = mutableListOf<String>()
        val started = java.util.concurrent.CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                if (text == "bloqueo") {
                    started.countDown()
                    gate.await()
                }
                spoken += text
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 4, priorityCapacity = 1)
        val pipeline = CommentPipeline(CommentFilter(), queue, ReaderSettings(readJoins = true))
        val join = LiveEvent(LiveEventType.JOIN, "Ana", userId = "join-ana")
        try {
            assertTrue(queue.enqueue("bloqueo", priority = true))
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(queue.enqueue("ocupado", priority = true))
            assertEquals(CommentHandlingResult.RETRY, pipeline.handleEvent(join))
            gate.complete(Unit)
            assertEquals(CommentHandlingResult.ACCEPTED, pipeline.handleEvent(join))
            assertTrue(spoken.contains("@Ana se ha unido al live"))
        } finally {
            gate.complete(Unit)
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    private fun engine(blockFirst: CompletableDeferred<Unit>? = null) = object : SpeechEngine {
        private var first = true
        override suspend fun initialize() = Unit
        override suspend fun speak(text: String) {
            if (first) {
                first = false
                blockFirst?.await()
            }
        }
        override suspend fun stop() = Unit
    }

    @Test fun distinguishesFilteredAcceptedAndRetryOutcomes() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gate = CompletableDeferred<Unit>()
        val queue = SpeechQueueWorker(engine(gate), scope, capacity = 5)
        val pipeline = CommentPipeline(
            CommentFilter(),
            queue,
            ReaderSettings(blockedWords = setOf("blocked"))
        )

        try {
            assertEquals(
                CommentHandlingResult.FILTERED,
                pipeline.onComment(LiveComment("filtered", "Filtered", "blocked word"))
            )
            assertEquals(
                CommentHandlingResult.ACCEPTED,
                pipeline.onComment(LiveComment("accepted-1", "One", "first comment"))
            )
            repeat(5) { index ->
                assertEquals(
                    CommentHandlingResult.ACCEPTED,
                    pipeline.onComment(LiveComment("accepted-$index", "User$index", "comment $index"))
                )
            }
            assertEquals(
                CommentHandlingResult.RETRY,
                pipeline.onComment(LiveComment("overflow", "Overflow", "must be retried"))
            )
            gate.complete(Unit)
        } finally {
            gate.complete(Unit)
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun closedPipelineRejectsLateCommentsAndEvents() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val queue = SpeechQueueWorker(engine(), scope, capacity = 5)
        val pipeline = CommentPipeline(CommentFilter(), queue, ReaderSettings())
        pipeline.close()

        assertEquals(
            CommentHandlingResult.RETRY,
            pipeline.onComment(LiveComment("late", "Late", "too late"))
        )
        assertFalse(pipeline.onEvent(LiveEvent(LiveEventType.FOLLOW, "Late", userId = "late")))
        assertEquals(0, queue.queuedCount())
        queue.close()
        scope.cancel()
    }

    @Test fun followerBatchLimitDoesNotCountUntrackedDuplicateOverflowUsers() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val queue = SpeechQueueWorker(engine(), scope, capacity = 5)
        val pipeline = CommentPipeline(
            CommentFilter(),
            queue,
            ReaderSettings(readFollows = true),
            followBatchWindowMs = 60_000L
        )

        try {
            repeat(1_000) { index ->
                assertTrue(
                    pipeline.onEvent(
                        LiveEvent(LiveEventType.FOLLOW, "User$index", userId = "user-$index")
                    )
                )
            }
            assertFalse(
                pipeline.onEvent(LiveEvent(LiveEventType.FOLLOW, "Overflow", userId = "overflow-user"))
            )
            assertFalse(
                pipeline.onEvent(LiveEvent(LiveEventType.FOLLOW, "Overflow", userId = "overflow-user"))
            )
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

    @Test fun commentSanitizedToEmptyIsFilteredAndDoesNotRequestFrameRetry() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val queue = SpeechQueueWorker(engine(), scope, capacity = 5)
        val pipeline = CommentPipeline(
            CommentFilter(),
            queue,
            ReaderSettings(readUsername = false, ignoreEmojis = true)
        )

        try {
            assertEquals(
                CommentHandlingResult.FILTERED,
                pipeline.onComment(LiveComment("emoji-only", "Emoji", "😍🔥"))
            )
            assertEquals(0, queue.queuedCount())
        } finally {
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }


    @Test fun rejectedCommentCanRetryWithoutBeingMistakenForDuplicate() {
        val gate = CompletableDeferred<Unit>()
        val spoken = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = object : SpeechEngine {
            private var first = true
            override suspend fun initialize() = Unit
            override suspend fun speak(text: String) {
                spoken += text
                if (first) {
                    first = false
                    gate.await()
                }
            }
            override suspend fun stop() = Unit
        }
        val queue = SpeechQueueWorker(engine, scope, capacity = 1)
        val pipeline = CommentPipeline(CommentFilter(), queue, ReaderSettings())
        val retryable = LiveComment(
            userId = "retry-user",
            displayName = "RetryUser",
            text = "same comment",
            id = "retry-id",
            receivedAt = 123_456L
        )

        try {
            assertEquals(
                CommentHandlingResult.ACCEPTED,
                pipeline.onComment(LiveComment("first-user", "First", "hold"))
            )
            assertEquals(
                CommentHandlingResult.ACCEPTED,
                pipeline.onComment(LiveComment("other-user", "Other", "occupy the queue"))
            )
            assertEquals(CommentHandlingResult.RETRY, pipeline.onComment(retryable))
            assertEquals(1, queue.clearPendingComments())
            assertEquals(CommentHandlingResult.ACCEPTED, pipeline.onComment(retryable))
            gate.complete(Unit)
            assertEquals(listOf("First dice: hold", "RetryUser dice: same comment"), spoken)
        } finally {
            gate.complete(Unit)
            pipeline.close()
            queue.close()
            scope.cancel()
        }
    }

}
