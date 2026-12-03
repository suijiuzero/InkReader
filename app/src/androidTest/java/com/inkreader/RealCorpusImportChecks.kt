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
        withoutPreview: Boolean = false, profile: Boolean = false, measureHeap: Boolean = false,
        automatic: Boolean = false): JSONObject {
        val inputs = JSONArray(File(source, "manifest.json").readText())
        val repo = BookRepository(context); val results = JSONArray()
        val options = SplitOptions()
        val order = if (automatic) ImportOrder.AUTO else ImportOrder.SELECTION
        fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        suspend fun snapshot(id: Long): JSONObject {
            val hash = MessageDigest.getInstance("SHA-256")
            val imageHash = MessageDigest.getInstance("SHA-256")
            val contentHashes = ArrayList<String>()
            val images = HashSet<String>()
            var chars = 0L
            val chapters = repo.chapters(id)
            for (chapter in chapters) {
                val body = repo.chapterText(chapter); chars += body.length
                val contentHash = MessageDigest.getInstance("SHA-256")
                for (value in listOf(chapter.title, chapter.volume, body)) {
                    val bytes = value.toByteArray()
                    val size = java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array()
                    hash.update(size); hash.update(bytes); contentHash.update(size); contentHash.update(bytes)
                }
                contentHashes += contentHash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                val rich = repo.chapterRich(chapter, body.length)
                for (block in rich?.blocks.orEmpty()) if (block.kind == com.inkreader.parse.RichKind.IMAGE) {
                    val reference = com.inkreader.parse.DocumentImages.reference(block.marker) ?: continue
                    images += reference.key
                    imageHash.update("${chapter.indexInBook}:${block.start}:${block.end}:${reference.marker}\n".toByteArray())
                }
            }
            for (key in images) {
                val file = repo.files.imageFile(key)
                check(file.isFile) { "Corpus image missing" }
                val checksum = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { input ->
                    val buffer = ByteArray(32768)
                    while (true) { val n = input.read(buffer); if (n < 0) break; checksum.update(buffer, 0, n) }
                }
                check(checksum.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == key) { "Corpus image changed" }
            }
            return JSONObject().put("chapters", chapters.size).put("characters", chars)
                .put("contentDigest", digest(contentHashes.sorted().joinToString("").toByteArray()))
                .put("images", images.size).put("imageDigest", imageHash.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
                .put("digest", hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
        }
        try {
            val uris = (0 until inputs.length()).map { i ->
                val item = inputs.getJSONObject(i)
                val extension = item.optString("extension", "txt").lowercase(java.util.Locale.ROOT)
                require(extension in setOf("txt", "epub", "pdf"))
                val file = File(source, "corpus-${item.getInt("id")}.$extension")
                check(file.isFile && digest(file.readBytes()) == item.getString("sha256")) { "Corpus source mismatch: index=$i" }
                Uri.fromFile(file)
            }
            if (batch) {
                val startPreview = SystemClock.elapsedRealtime()
                if (!withoutPreview) repo.previewImport(uris, ImportMode.SEPARATE, options, order)
                val previewMs = SystemClock.elapsedRealtime() - startPreview
                val started = SystemClock.elapsedRealtime()
                val imported = repo.importResumable(uris, ImportMode.SEPARATE, null, options, order) { _, _ -> }
                val elapsed = SystemClock.elapsedRealtime() - started
                check(imported.failed.isEmpty() && imported.bookIds.size == uris.size)
                for (i in imported.bookIds.indices) {
                    val value = snapshot(imported.bookIds[i]).put("id", inputs.getJSONObject(i).getInt("id"))
                    expected?.optJSONObject(value.getInt("id").toString())?.let { before ->
                        val field = if (automatic && before.has("contentDigest")) "contentDigest" else "digest"
                        check(before.getString(field) == value.getString(field)) { "Batch corpus result changed: id=${value.getInt("id")}" }
                        if (before.has("imageDigest")) check(before.getString("imageDigest") == value.getString("imageDigest") && before.getInt("images") == value.getInt("images")) { "Batch corpus images changed" }
                    }
                    results.put(value)
                }
                if (withoutPreview) check(repo.recognitionCacheHits == 0) { "Cold import unexpectedly reused a preview" }
                return JSONObject().put("passed", true).put("batch", true).put("withoutPreview", withoutPreview).put("previewMs", previewMs).put("importMs", elapsed)
                    .put("cacheHits", repo.recognitionCacheHits).put("books", results)
            }
            for (i in uris.indices) {
                val item = inputs.getJSONObject(i); val startPreview = SystemClock.elapsedRealtime()
                val preview = if (withoutPreview) null else repo.previewImport(listOf(uris[i]), ImportMode.SEPARATE, options, order)
                val previewMs = SystemClock.elapsedRealtime() - startPreview
                val sampler = if (profile) ImportSampler() else null
                val heap = if (measureHeap) HeapSample() else null
                val allocatedBefore = android.os.Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()
                val start = SystemClock.elapsedRealtime(); val cpu = android.os.Process.getElapsedCpuTime()
                var finished = start; var finishedCpu = cpu
                val imported = try { repo.importResumable(listOf(uris[i]), ImportMode.SEPARATE, null, options, order) { _, _ -> }.also {
                    finished = SystemClock.elapsedRealtime(); finishedCpu = android.os.Process.getElapsedCpuTime()
                } } finally { sampler?.close(); heap?.close() }
                val elapsed = finished - start; val cpuMs = finishedCpu - cpu
                val allocatedAfter = android.os.Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()
                check(imported.failed.isEmpty() && imported.bookIds.size == 1) { "Corpus import failed: id=${item.getInt("id")}" }
                val value = snapshot(imported.bookIds.single()).put("id", item.getInt("id"))
                    .put("bytes", item.getLong("bytes")).put("previewMs", previewMs).put("importMs", elapsed).put("cpuMs", cpuMs)
                    .put("encoding", preview?.encoding?.charset?.name())
                if (allocatedBefore != null && allocatedAfter != null && allocatedAfter >= allocatedBefore)
                    value.put("allocatedBytes", allocatedAfter - allocatedBefore)
                heap?.let { value.put("heap", it.report()) }
                if (preview != null) check(preview.estimatedChapters == value.getInt("chapters"))
                if (withoutPreview) check(repo.recognitionCacheHits == 0) { "Cold import unexpectedly reused a preview" }
                sampler?.let { value.put("samples", it.report()) }
                expected?.optJSONObject(item.getInt("id").toString())?.let { before ->
                    val field = if (automatic && before.has("contentDigest")) "contentDigest" else "digest"
                    check(before.getString(field) == value.getString(field)) { "Corpus output changed: id=${item.getInt("id")}" }
                    if (before.has("imageDigest")) check(before.getString("imageDigest") == value.getString("imageDigest") && before.getInt("images") == value.getInt("images")) { "Corpus images changed" }
                }
                val deletionHeap = if (measureHeap) HeapSample() else null
                val deletionAllocated = android.os.Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()
                val deletionStart = SystemClock.elapsedRealtime(); val deletionCpu = android.os.Process.getElapsedCpuTime()
                var deletionMs = 0L; var deletionCpuMs = 0L
                try {
                    repo.deleteBook(imported.bookIds.single())
                    deletionMs = SystemClock.elapsedRealtime() - deletionStart
                    deletionCpuMs = android.os.Process.getElapsedCpuTime() - deletionCpu
                } finally { deletionHeap?.close() }
                check(repo.book(imported.bookIds.single()) == null && repo.chapters(imported.bookIds.single()).isEmpty())
                value.put("deleteMs", deletionMs).put("deleteCpuMs", deletionCpuMs)
                deletionHeap?.let { value.put("deleteHeap", it.report()) }
                val deletionAfter = android.os.Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()
                if (deletionAllocated != null && deletionAfter != null) value.put("deleteAllocatedBytes", deletionAfter - deletionAllocated)
                results.put(value)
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
