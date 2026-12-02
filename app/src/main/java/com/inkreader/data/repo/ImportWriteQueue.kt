package com.inkreader.data.repo

import java.io.Closeable
import java.util.ArrayDeque
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Two durable writes at a time; callers retain DB ordering and own rollback file names. */
internal class ImportWriteQueue(private val write: (String, String) -> Unit, private val checkpoint: () -> Unit) : Closeable {
    private val workers = lazy { Executors.newFixedThreadPool(2) }
    private val pending = ArrayDeque<Future<*>>()
    fun submit(name: String, body: String) {
        checkpoint()
        if (pending.size >= 3) awaitFirst()
        pending.addLast(workers.value.submit { checkpoint(); write(name, body); checkpoint() })
    }
    private fun awaitFirst() {
        try { pending.first.get() }
        catch (error: ExecutionException) { throw error.cause ?: error }
        pending.removeFirst()
    }
    fun finish() { while (pending.isNotEmpty()) awaitFirst(); checkpoint() }
    override fun close() {
        // A cancelled coordinator must join every writer before rollback deletes files.
        var interrupted = Thread.interrupted()
        while (pending.isNotEmpty()) {
            try { pending.first.get(); pending.removeFirst() }
            catch (_: InterruptedException) { interrupted = true }
            catch (_: ExecutionException) { pending.removeFirst() }
        }
        if (workers.isInitialized()) workers.value.shutdown()
        if (interrupted) Thread.currentThread().interrupt()
    }
}
