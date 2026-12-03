package com.inkreader

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/** Optional benchmark instrumentation: sampled managed heap, not RSS or an allocation counter. */
class HeapSample : java.io.Closeable {
    private fun used() = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
    val initial = used()
    private val peak = AtomicLong(initial)
    private val running = AtomicBoolean(true)
    private val samples = AtomicLong()
    private val worker = kotlin.concurrent.thread(name = "test-heap-sampler", isDaemon = true) {
        while (running.get()) {
            peak.updateAndGet { maxOf(it, used()) }; samples.incrementAndGet()
            Thread.sleep(5)
        }
    }
    override fun close() {
        running.set(false); worker.join()
        peak.updateAndGet { maxOf(it, used()) }
    }
    fun report() = JSONObject().put("initialHeapBytes", initial).put("sampledPeakHeapBytes", peak.get())
        .put("heapSamples", samples.get()).put("heapSampleIntervalMs", 5)
}
