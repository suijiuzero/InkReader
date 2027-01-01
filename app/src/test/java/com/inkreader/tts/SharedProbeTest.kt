package com.inkreader.tts

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class SharedProbeTest {
    @Test fun sharesOnlyConcurrentRequestsForSamePair() {
        val probes = SharedProbe<String, String?>()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val first = pool.submit<String?> {
                probes.run("A") { started.countDown(); finish.await(5, TimeUnit.SECONDS); "online" }
            }
            assertTrue(started.await(3, TimeUnit.SECONDS))
            assertEquals("other", probes.run("B") { "other" })
            val second = java.util.concurrent.FutureTask { probes.run("A") { error("duplicate probe") } }
            val waiter = Thread(second).apply { start() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (waiter.state != Thread.State.WAITING && !second.isDone && System.nanoTime() < deadline) Thread.sleep(2)
            finish.countDown()
            assertEquals("online", second.get(3, TimeUnit.SECONDS))
            assertEquals("online", first.get())
            assertNull(probes.run("A") { null })
        } finally { finish.countDown(); pool.shutdownNow() }
    }
}
