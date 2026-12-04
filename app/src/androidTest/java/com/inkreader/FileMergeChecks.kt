package com.inkreader

import android.content.Context
import android.net.Uri
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.parse.ChapterSplitter
import com.inkreader.parse.CharsetDetector
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object FileMergeChecks {
    suspend fun run(context: Context, localPacks: List<File>): JSONObject {
        val repo = BookRepository(context)
        var cases = 0
        val body = "独立散文正文，完整保留文件与段落的对应关系。".repeat(1200)
        val folder = File(context.cacheDir, "file-hint-fixtures").apply { mkdirs() }
        fun fixture(name: String) = File(folder, name).apply { writeText(body) }
        val hashes = listOf("#3 Last.txt", "#1 First.txt", "#2 Middle.txt", "Extra.txt").map(::fixture)
        val suffixes = listOf("Series3.txt", "Series.txt", "Series2.txt", "后日谈.txt", "后日谈2.txt", "后日谈3.txt").map(::fixture)
        // Existing trailing special/unnumbered files remain at the scope's trailing edge.
        val inputs = mutableListOf(hashes to listOf(hashes[1], hashes[2], hashes[0], hashes[3]),
            suffixes to listOf(suffixes[1], suffixes[2], suffixes[0], suffixes[3], suffixes[4], suffixes[5]))
        for (pack in localPacks) {
            val manifest = JSONArray(File(pack, "manifest.json").readText())
            val files = (0 until manifest.length()).map { File(pack, manifest.getJSONObject(it).getString("name")) }
            check(files.all { it.isFile })
            inputs += files to files
        }
        try {
            for ((files, automatic) in inputs) for (order in ImportOrder.entries) for (resumable in listOf(false, true)) {
                val options = SplitOptions(cleanWatermark = false)
                val uris = files.map(Uri::fromFile)
                val expected = if (order == ImportOrder.AUTO) automatic else files
                val result = if (resumable) repo.importResumable(uris, ImportMode.MERGE, "File hints", options, order) { _, _ -> }
                    else repo.importDocuments(uris, ImportMode.MERGE, "File hints", splitOptions = options, fileOrder = order) { _, _ -> }
                check(result.failed.isEmpty())
                val id = result.bookIds.single()
                val chapters = repo.chapters(id)
                check(chapters.map { it.sourceName } == expected.map { it.name }) {
                    "File assignment/count mismatch: pack=${inputs.indexOfFirst { it.first == files }}, order=$order, resumable=$resumable, " +
                        "got=${chapters.map { c -> files.indexOfFirst { it.name == c.sourceName } }}, expected=${expected.map { files.indexOf(it) }}"
                }
                check(chapters.map { it.title } == expected.map { ChapterSplitter.titleFromFileName(it.name) }) { "Filename titles were lost" }
                for ((i, file) in expected.withIndex()) {
                    val bytes = file.readBytes()
                    val normalized = ChapterSplitter.normalize(CharsetDetector.decode(bytes, CharsetDetector.inspect(bytes)))
                    val actual = repo.chapterText(chapters[i])
                    // An original first-line heading may already be represented by the chapter title.
                    val headingInTitle = normalized.substringBefore('\n').trim() == chapters[i].title &&
                        '\n' in normalized && actual == normalized.substringAfter('\n').trim()
                    check(actual == normalized || headingInTitle) { "Filename fallback lost source text: index=$i" }
                }
                val preview = repo.previewImport(uris, ImportMode.MERGE, options, order)
                check(preview.estimatedChapters == chapters.size)
                check(preview.sampleTitles == chapters.take(preview.sampleTitles.size).map { it.title })
                if (resumable) {
                    suspend fun snapshot() = repo.chapters(id).map {
                        listOf(it.title, repo.chapterText(it), it.volume, it.sourceName)
                    }
                    val before = snapshot()
                    repo.resplitBook(id, options)
                    check(snapshot() == before) { "File boundaries changed during smart resplit" }
                    repo.prepareResplitSource(id, options).use { source -> repo.resplitBook(id, source.options) }
                    check(snapshot() == before) { "File boundaries changed during streaming smart resplit" }
                    check(repo.undoBookChange(id) == 1 && snapshot() == before)
                }
                repo.deleteBook(id); cases++
            }
        } finally { repo.db.close() }
        return JSONObject().put("passed", cases).put("failed", 0).put("localPacks", localPacks.size)
    }
}
