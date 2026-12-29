package com.myclivebot.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SingleFlightTest {
    @Test
    fun concurrentRequestsForSameKeyShareOneOperation() {
        val singleFlight = SingleFlight<String, String>()
        val executor = Executors.newFixedThreadPool(8)
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        val operationStarted = CountDownLatch(1)
        val calls = AtomicInteger()

        try {
            val results = (1..8).map {
                executor.submit<String> {
                    ready.countDown()
                    check(start.await(3, TimeUnit.SECONDS))
                    singleFlight.execute("creator") {
                        calls.incrementAndGet()
                        operationStarted.countDown()
                        Thread.sleep(180)
                        "shared-result"
                    }
                }
            }
            check(ready.await(3, TimeUnit.SECONDS))
            start.countDown()
            check(operationStarted.await(3, TimeUnit.SECONDS))
            assertEquals(List(8) { "shared-result" }, results.map { it.get(3, TimeUnit.SECONDS) })
            assertEquals(1, calls.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun differentKeysCanRunAtTheSameTime() {
        val singleFlight = SingleFlight<String, String>()
        val executor = Executors.newFixedThreadPool(2)
        val bothStarted = CountDownLatch(2)
        val release = CountDownLatch(1)

        try {
            val first = executor.submit<String> {
                singleFlight.execute("profile-a") {
                    bothStarted.countDown()
                    check(release.await(3, TimeUnit.SECONDS))
                    "a"
                }
            }
            val second = executor.submit<String> {
                singleFlight.execute("profile-b") {
                    bothStarted.countDown()
                    check(release.await(3, TimeUnit.SECONDS))
                    "b"
                }
            }
            assertEquals(true, bothStarted.await(3, TimeUnit.SECONDS))
            release.countDown()
            assertEquals("a", first.get(3, TimeUnit.SECONDS))
            assertEquals("b", second.get(3, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }
    @Test
    fun failedOperationIsNotCachedAndCanBeRetried() {
        val singleFlight = SingleFlight<String, String>()
        var attempts = 0

        runCatching {
            singleFlight.execute("profile") {
                attempts++
                throw java.io.IOException("temporary failure")
            }
        }

        assertEquals("recovered", singleFlight.execute("profile") {
            attempts++
            "recovered"
        })
        assertEquals(2, attempts)
    }

}
