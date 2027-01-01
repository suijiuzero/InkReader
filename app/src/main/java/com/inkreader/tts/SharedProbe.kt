package com.inkreader.tts

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/** Share only in-flight work. No cached negative result or credential retained afterwards. */
internal class SharedProbe<K : Any, V> {
    private val pending = ConcurrentHashMap<K, FutureTask<V>>()

    fun run(key: K, probe: () -> V): V {
        val task = FutureTask<V> { probe() }
        val existing = pending.putIfAbsent(key, task)
        try {
            if (existing == null) task.run()
            return (existing ?: task).get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            if (existing == null) pending.remove(key, task)
        }
    }
}
