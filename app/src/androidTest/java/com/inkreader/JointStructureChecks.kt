package com.inkreader

import android.content.Context
import android.net.Uri
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import org.json.JSONObject
import java.io.File

/** Mixed file roles, independent expected source/body/volume tuples, both resplit paths and undo. */
object JointStructureChecks {
    private data class Expected(val title: String, val body: String, val volume: String, val source: String)
    suspend fun run(context: Context): JSONObject {
        val root = File(context.cacheDir, "joint-structure").apply { mkdirs() }
        val repo = BookRepository(context)
        var checks = 0
        fun body(id: String) = "$id\n\n" + "人物沿着河岸前行，记下旅途中的见闻，原文必须完整保留。".repeat(60)
        fun raw(titles: List<String>, id: String) = titles.mapIndexed { i, title -> "$title\n\n${body("$id-$i")}" }.joinToString("\n\n")
        fun file(name: String, text: String) = File(root, name).apply { writeText(text) }
        val v1heads = listOf("一", "二", "三")
        val v2heads = listOf("第一章 归来", "第二章 远望")
        val rangeHeads = listOf("四", "五", "六")
        val v1 = file("第一卷.txt", raw(v1heads, "V1"))
        val v2 = file("第二卷.txt", raw(v2heads, "V2"))
        val chapter = file("第3章 附章.txt", raw(v1heads, "CH"))
        val range = file("第4-6章.txt", raw(rangeHeads, "RANGE"))
        val extra = file("后日谈.txt", raw(v1heads, "EXTRA"))
        val input = listOf(chapter, v2, v1, range, extra)
        val automatic = listOf(v1, v2, chapter, range, extra)
        fun expected(files: List<File>): List<Expected> = files.flatMap { f -> when (f) {
            v1 -> v1heads.mapIndexed { i, t -> Expected(t, body("V1-$i"), "第一卷", f.name) }
            v2 -> v2heads.mapIndexed { i, t -> Expected(t, body("V2-$i"), "第二卷", f.name) }
            range -> rangeHeads.mapIndexed { i, t -> Expected(t, body("RANGE-$i"), "", f.name) }
            else -> listOf(Expected(f.nameWithoutExtension, f.readText(), "", f.name))
        } }
        suspend fun verify(id: Long, values: List<Expected>, stage: String) {
            val actual = repo.chapters(id).map { Expected(it.title, repo.chapterText(it), it.volume, it.sourceName) }
            check(actual == values) { "Mixed file structure mismatch at $stage: actual=${actual.map { it.title to it.volume }}, expected=${values.map { it.title to it.volume }}" }
        }
        try {
            for (order in ImportOrder.entries) for (resumable in listOf(false, true)) {
                val options = SplitOptions(cleanWatermark = false)
                val uris = input.map(Uri::fromFile)
                val values = expected(if (order == ImportOrder.AUTO) automatic else input)
                val result = if (resumable) repo.importResumable(uris, ImportMode.MERGE, "Mixed library", options, order) { _, _ -> }
                    else repo.importDocuments(uris, ImportMode.MERGE, "Mixed library", splitOptions = options, fileOrder = order) { _, _ -> }
                check(result.failed.isEmpty())
                val id = result.bookIds.single(); verify(id, values, "import/$order/$resumable")
                val preview = repo.previewImport(uris, ImportMode.MERGE, options, order)
                check(preview.estimatedChapters == values.size)
                check(preview.sampleTitles == values.take(4).map { if (it.volume.isNotEmpty()) "[${it.volume}] ${it.title}" else it.title })
                repo.addMark(Mark(bookId = id, chapterIndex = 4, startOffset = 5, endOffset = 10))
                repo.updateProgress(id, 4, 5, .4f)
                val marks = repo.marks(id)
                repo.resplitBook(id, options); verify(id, values, "memory resplit")
                check(repo.marks(id) == marks && repo.book(id)!!.lastCharOffset == 5)
                repo.prepareResplitSource(id, options).use { source ->
                    val resplitPreview = repo.previewImport(listOf(source.uri), ImportMode.SEPARATE, source.options, ImportOrder.SELECTION)
                    check(resplitPreview.estimatedChapters == values.size)
                    check(resplitPreview.volumeCount == values.map { it.volume }.filter { it.isNotEmpty() }.distinct().size)
                    repo.resplitBook(id, source.options)
                }
                verify(id, values, "streaming resplit")
                check(repo.marks(id) == marks && repo.book(id)!!.lastCharOffset == 5)
                check(repo.undoBookChange(id) == 1); verify(id, values, "undo")
                repo.resplitBook(id, options); verify(id, values, "repeat resplit")
                repo.deleteBook(id); checks++
            }
            for (f in listOf(v1, range, chapter)) {
                val options = SplitOptions(cleanWatermark = false)
                val uri = Uri.fromFile(f)
                val result = repo.importResumable(listOf(uri), ImportMode.SEPARATE, null, options, ImportOrder.AUTO) { _, _ -> }
                check(result.failed.isEmpty())
                val id = result.bookIds.single()
                verify(id, expected(listOf(f)), "single filename role")
                check(repo.previewImport(listOf(uri), ImportMode.SEPARATE, options).estimatedChapters == expected(listOf(f)).size)
                check(repo.recognitionPage(uri, options, "", 0, false).chapters == expected(listOf(f)).size)
                repo.deleteBook(id); checks++
            }
            val large = file("#1 Large.txt", "LARGE\n\n" + "保持整章正文与空行处的原始坐标。".repeat(10000))
            val last = file("#2 Last.txt", body("LAST"))
            val largeResult = repo.importResumable(listOf(large, last).map(Uri::fromFile), ImportMode.MERGE,
                "Large identity", SplitOptions(cleanWatermark = false), ImportOrder.SELECTION) { _, _ -> }
            check(largeResult.failed.isEmpty())
            val largeId = largeResult.bookIds.single()
            val before = repo.chapters(largeId)
            check(before.size == 2 && before.first().charCount > 120000)
            repo.addMark(Mark(bookId = largeId, chapterIndex = 0, startOffset = 6, endOffset = 10))
            repo.updateProgress(largeId, 0, 6, .1f)
            val marks = repo.marks(largeId)
            repo.prepareResplitSource(largeId, SplitOptions(cleanWatermark = false)).use { source -> repo.resplitBook(largeId, source.options) }
            val after = repo.chapters(largeId)
            check(before.map { it.fileName } == after.map { it.fileName }) { "Unchanged large chapters were rewritten" }
            check(after.map { repo.chapterText(it) } == listOf(large.readText(), last.readText()))
            check(repo.marks(largeId) == marks && repo.book(largeId)!!.lastCharOffset == 6)
            repo.deleteBook(largeId); checks++
        } finally { repo.db.close() }
        return JSONObject().put("passed", checks).put("failed", 0).put("mixedChapters", 10)
    }
}
