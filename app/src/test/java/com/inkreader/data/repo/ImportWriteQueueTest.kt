package com.inkreader.data.repo

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ImportWriteQueueTest {
    @Test fun writesEveryChapterWithAtMostFourConcurrentWriters() {
        val active = AtomicInteger(); val peak = AtomicInteger(); val written = java.util.concurrent.ConcurrentHashMap<String, String>()
        ImportWriteQueue({ name, body ->
            val n = active.incrementAndGet(); peak.accumulateAndGet(n, ::maxOf)
            try { Thread.sleep(2); written[name] = body } finally { active.decrementAndGet() }
        }, {}).use { queue -> repeat(60) { queue.submit("$it", "body:$it") }; queue.finish() }
        assertEquals(60, written.size); assertTrue(peak.get() in 1..4); assertEquals(0, active.get())
        repeat(60) { assertEquals("body:$it", written["$it"]) }
    }
    @Test fun failurePropagatesAndAllRemainingWritersFinishBeforeClose() {
        val started = CountDownLatch(2); val release = CountDownLatch(1); val completed = AtomicInteger()
        val cause = java.io.IOException("injected write failure")
        val queue = ImportWriteQueue({ name, _ ->
            started.countDown(); check(started.await(3, TimeUnit.SECONDS))
            if (name == "bad") { release.countDown(); throw cause }
            check(release.await(3, TimeUnit.SECONDS)); Thread.sleep(20); completed.incrementAndGet()
        }, {})
        try {
            queue.use { it.submit("bad", "x"); it.submit("good", "x"); it.finish() }
            fail("failure swallowed")
        } catch (e: java.io.IOException) { assertSame(cause, e) }
        assertEquals(1, completed.get())
    }
    @Test fun interruptedCoordinatorStillJoinsWritersBeforeRollback() {
        val writing = CountDownLatch(1); val release = CountDownLatch(1); val closed = CountDownLatch(1)
        val completed = AtomicInteger(); val failure = AtomicReference<Throwable>()
        val coordinator = Thread {
            try {
                ImportWriteQueue({ _, _ -> writing.countDown(); check(release.await(3, TimeUnit.SECONDS)); completed.incrementAndGet() }, {}).use {
                    it.submit("chapter", "body"); it.finish()
                }
            } catch (t: Throwable) { failure.set(t) } finally { closed.countDown() }
        }
        coordinator.start(); assertTrue(writing.await(3, TimeUnit.SECONDS)); coordinator.interrupt()
        assertFalse(closed.await(50, TimeUnit.MILLISECONDS)); release.countDown()
        assertTrue(closed.await(3, TimeUnit.SECONDS)); coordinator.join()
        assertEquals(1, completed.get()); assertTrue(failure.get() is InterruptedException)
    }
    @Test fun cancellationDuringSubmissionDoesNotLeaveWritesRunning() {
        val done = AtomicInteger(); var checks = 0
        val queue = ImportWriteQueue({ _, _ -> Thread.sleep(10); done.incrementAndGet() }, {
            synchronized(done) { if (++checks >= 5) throw java.util.concurrent.CancellationException("pause") }
        })
        try { queue.use { repeat(20) { n -> it.submit("$n", "x") }; it.finish() }; fail("not cancelled") }
        catch (_: java.util.concurrent.CancellationException) { }
        val count = done.get(); Thread.sleep(30); assertEquals(count, done.get())
    }
}
