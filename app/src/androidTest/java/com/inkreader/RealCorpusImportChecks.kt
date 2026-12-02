package com.inkreader

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Local, read-only corpus. No titles or body text are included in reports. */
object RealCorpusImportChecks {
    suspend fun run(context: Context, source: File, expected: JSONObject?, batch: Boolean,
        withoutPreview: Boolean = false, profile: Boolean = false): JSONObject {
        val inputs = JSONArray(File(source, "manifest.json").readText())
        val repo = BookRepository(context); val results = JSONArray()
        val options = SplitOptions()
        fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        suspend fun snapshot(id: Long): JSONObject {
            val hash = MessageDigest.getInstance("SHA-256")
            var chars = 0L
            val chapters = repo.chapters(id)
            for (chapter in chapters) {
                val body = repo.chapterText(chapter); chars += body.length
                for (value in listOf(chapter.title, chapter.volume, body)) {
                    val bytes = value.toByteArray()
                    hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array()); hash.update(bytes)
                }
            }
            return JSONObject().put("chapters", chapters.size).put("characters", chars)
                .put("digest", hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
        }
        try {
            val uris = (0 until inputs.length()).map { i ->
                val item = inputs.getJSONObject(i); val file = File(source, "corpus-${item.getInt("id")}.txt")
                check(file.isFile && digest(file.readBytes()) == item.getString("sha256")) { "Corpus source mismatch: index=$i" }
                Uri.fromFile(file)
            }
            if (batch) {
                val startPreview = SystemClock.elapsedRealtime()
                if (!withoutPreview) repo.previewImport(uris, ImportMode.SEPARATE, options, ImportOrder.SELECTION)
                val previewMs = SystemClock.elapsedRealtime() - startPreview
                val started = SystemClock.elapsedRealtime()
                val imported = repo.importResumable(uris, ImportMode.SEPARATE, null, options, ImportOrder.SELECTION) { _, _ -> }
                val elapsed = SystemClock.elapsedRealtime() - started
                check(imported.failed.isEmpty() && imported.bookIds.size == uris.size)
                for (i in imported.bookIds.indices) {
                    val value = snapshot(imported.bookIds[i]).put("id", inputs.getJSONObject(i).getInt("id"))
                    expected?.optJSONObject(value.getInt("id").toString())?.let { before ->
                        check(before.getString("digest") == value.getString("digest")) { "Batch corpus result changed: id=${value.getInt("id")}" }
                    }
                    results.put(value)
                }
                if (withoutPreview) check(repo.recognitionCacheHits == 0) { "Cold import unexpectedly reused a preview" }
                return JSONObject().put("passed", true).put("batch", true).put("withoutPreview", withoutPreview).put("previewMs", previewMs).put("importMs", elapsed)
                    .put("cacheHits", repo.recognitionCacheHits).put("books", results)
            }
            for (i in uris.indices) {
                val item = inputs.getJSONObject(i); val startPreview = SystemClock.elapsedRealtime()
                val preview = if (withoutPreview) null else repo.previewImport(listOf(uris[i]), ImportMode.SEPARATE, options, ImportOrder.SELECTION)
                val previewMs = SystemClock.elapsedRealtime() - startPreview
                val sampler = if (profile) ImportSampler() else null
                val start = SystemClock.elapsedRealtime(); val cpu = android.os.Process.getElapsedCpuTime()
                val imported = try { repo.importResumable(listOf(uris[i]), ImportMode.SEPARATE, null, options, ImportOrder.SELECTION) { _, _ -> } }
                    finally { sampler?.close() }
                val elapsed = SystemClock.elapsedRealtime() - start; val cpuMs = android.os.Process.getElapsedCpuTime() - cpu
                check(imported.failed.isEmpty() && imported.bookIds.size == 1) { "Corpus import failed: id=${item.getInt("id")}" }
                val value = snapshot(imported.bookIds.single()).put("id", item.getInt("id"))
                    .put("bytes", item.getLong("bytes")).put("previewMs", previewMs).put("importMs", elapsed).put("cpuMs", cpuMs)
                    .put("encoding", preview?.encoding?.charset?.name())
                if (preview != null) check(preview.estimatedChapters == value.getInt("chapters"))
                if (withoutPreview) check(repo.recognitionCacheHits == 0) { "Cold import unexpectedly reused a preview" }
                sampler?.let { value.put("samples", it.report()) }
                expected?.optJSONObject(item.getInt("id").toString())?.let { before ->
                    check(before.getString("digest") == value.getString("digest")) { "Corpus output changed: id=${item.getInt("id")}" }
                }
                results.put(value); repo.deleteBook(imported.bookIds.single())
            }
            return JSONObject().put("passed", true).put("batch", false).put("withoutPreview", withoutPreview).put("books", results)
        } finally { repo.db.close() }
    }

    /** Diagnostic run only; never enabled for before/after timings. No book data is recorded. */
    private class ImportSampler : java.io.Closeable {
        private val running = java.util.concurrent.atomic.AtomicBoolean(true)
        private val samples = HashMap<String, Int>()
        private val worker = kotlin.concurrent.thread(name = "import-test-sampler", isDaemon = true) {
            while (running.get()) {
                Thread.getAllStackTraces().values.forEach { frames ->
                    if (frames.any { it.className.startsWith("com.inkreader.parse.") && !it.className.contains("RealCorpus") }) {
                        frames.take(14).forEach { frame ->
                            val key = "${frame.className}.${frame.methodName}"
                            samples[key] = (samples[key] ?: 0) + 1
                        }
                    }
                }
                Thread.sleep(20)
            }
        }
        override fun close() { running.set(false); worker.join() }
        fun report() = JSONArray().also { out -> samples.entries.sortedByDescending { it.value }.take(45).forEach {
            out.put(JSONObject().put("method", it.key).put("samples", it.value))
        } }
    }
}
