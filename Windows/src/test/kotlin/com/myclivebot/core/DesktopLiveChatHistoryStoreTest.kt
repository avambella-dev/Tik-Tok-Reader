package com.myclivebot.core

import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class DesktopLiveChatHistoryStoreTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun storesReadsAndClearsCommentsWithoutLosingFollowerUnknownState() {
        val store = DesktopLiveChatHistoryStore(tempDir.resolve("history.db"))
        try {
            val comment = LiveComment(
                userId = "user-1",
                displayName = "Ana",
                text = "Hola LIVE",
                avatarUrl = "https://example.com/avatar.jpg",
                isModerator = true,
                isFollower = null,
                receivedAt = 1234L,
                id = "comment-1",
                replyToDisplayName = "Host",
                contentLanguage = "es",
                profileUsername = "ana_01",
                replyToProfileUsername = "host"
            )
            assertTrue(store.addAsync(comment))
            val loaded = store.getAll()
            assertEquals(1, loaded.size)
            assertEquals("comment-1", loaded.single().id)
            assertEquals("Ana", loaded.single().displayName)
            assertEquals("Hola LIVE", loaded.single().text)
            assertEquals("user-1", loaded.single().userId)
            assertEquals("ana_01", loaded.single().profileUsername)
            assertTrue(loaded.single().isModerator)
            assertNull(loaded.single().isFollower)

            store.clear()
            assertEquals(0, store.count())
            assertFalse(store.getAll().isNotEmpty())
        } finally {
            store.close()
        }
    }
    @Test
    fun recentHistoryReturnsOnlyNewestRowsInChronologicalOrder() {
        val store = DesktopLiveChatHistoryStore(tempDir.resolve("recent.db"))
        try {
            repeat(100) { index ->
                assertTrue(store.addAsync(
                    LiveComment(
                        userId = "user-$index",
                        displayName = "User $index",
                        text = "Message $index",
                        receivedAt = index.toLong(),
                        id = "comment-$index"
                    )
                ))
            }
            val recent = store.getRecent(7)
            assertEquals(7, recent.size)
            assertEquals((93..99).map { "comment-$it" }, recent.map { it.id })
        } finally {
            store.close()
        }
    }

    @Test
    fun closeRacingWithAdmissionsCompletesWithoutStrandedTasks() {
        val store = DesktopLiveChatHistoryStore(tempDir.resolve("close-race.db"))
        val pool = Executors.newFixedThreadPool(5)
        val start = CountDownLatch(1)
        try {
            val producers = (0 until 4).map { producer ->
                pool.submit {
                    start.await()
                    repeat(250) { index ->
                        store.addAsync(
                            LiveComment(
                                userId = "user-$producer",
                                displayName = "User $producer",
                                text = "Message $index",
                                receivedAt = index.toLong(),
                                id = "$producer-$index"
                            )
                        )
                    }
                }
            }
            val closer = pool.submit {
                start.await()
                store.close()
            }
            start.countDown()
            producers.forEach { it.get(10, TimeUnit.SECONDS) }
            closer.get(10, TimeUnit.SECONDS)
            assertFalse(store.addAsync(
                LiveComment(userId = "late", displayName = "Late", text = "ignored", id = "late")
            ))
        } finally {
            runCatching { store.close() }
            pool.shutdownNow()
            pool.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

}
