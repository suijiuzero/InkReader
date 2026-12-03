package com.inkreader

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.parse.DocumentImages
import com.inkreader.parse.ChapterSplitter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Optional private inputs remain outside fixtures. Reports counts and hashes only. */
object ResplitParityChecks {
    suspend fun run(context: Context, inputs: List<File>, verify: Boolean, quickText: Boolean = false,
        measureHeap: Boolean = false): JSONObject {
        require(inputs.isNotEmpty())
        val repo = BookRepository(context); val rows = JSONArray()
        try {
            val txt = File(context.cacheDir, "parity.txt").apply {
                writeText((0..24).joinToString("\n\n") { "第${it.toString().padStart(3, '0')}章 旅途\n\n" + "人物在清晨整理行李，继续向前赶路。".repeat(40) })
            }
            val work = ArrayList(inputs + txt)
            var index = 0
            while (index < work.size) {
                val input = work[index]
                if (quickText && input == txt) { index++; continue }
                val options = SplitOptions(cleanWatermark = false)
                val imported = repo.importResumable(listOf(Uri.fromFile(input)), ImportMode.SEPARATE, null,
                    options, ImportOrder.SELECTION) { _, _ -> }
                check(imported.failed.isEmpty() && imported.bookIds.size == 1)
                val id = imported.bookIds.single()
                val originals = repo.chapters(id)
                val anchorChapter = originals.size / 2
                val anchorOffset = minOf(8, repo.chapterText(originals[anchorChapter]).length)
                if (verify) {
                    repo.addMark(Mark(bookId = id, chapterIndex = anchorChapter, startOffset = anchorOffset, endOffset = anchorOffset))
                    repo.updateProgress(id, anchorChapter, anchorOffset, .5f)
                }
                val originalMarks = repo.marks(id)
                suspend fun checkAnchors() {
                    check(repo.marks(id) == originalMarks)
                    check(repo.book(id)!!.let { it.lastChapterIndex == anchorChapter && it.lastCharOffset == anchorOffset })
                }
                if ((verify || quickText) && index < inputs.size) {
                    val exported = File(context.cacheDir, "private-extracted-$index.txt")
                    exported.bufferedWriter().use { writer ->
                        for (chapter in repo.chapters(id)) {
                            writer.append(chapter.title).append("\n\n").append(repo.chapterText(chapter)).append("\n\n")
                        }
                    }
                    work += exported
                }
                if (quickText && index < inputs.size) { repo.deleteBook(id); index++; continue }
                suspend fun snapshot() = repo.chapters(id).map {
                    val body = repo.chapterText(it)
                    Triple(it.title, DocumentImages.hash(body.toByteArray()), repo.chapterRich(it, body.length))
                }
                val before = snapshot()
                val heap = if (measureHeap) HeapSample() else null
                val start = SystemClock.elapsedRealtime()
                var elapsed = 0L
                try { repo.resplitBook(id, options); elapsed = SystemClock.elapsedRealtime() - start }
                finally { heap?.close() }
                val after = snapshot()
                val beforeTitles = before.map { it.first }.toSet()
                val extras = after.filter { it.first !in beforeTitles }
                val row = JSONObject().put("input", index).put("importedChapters", before.size)
                    .put("resplitChapters", after.size).put("elapsedMs", elapsed).put("exactMatch", before == after)
                    .put("extraTitles", extras.size).put("extraNumbered", extras.count { ChapterSplitter.chapterOrderFromTitle(it.first) != null })
                    .put("missingTitles", before.count { a -> after.none { it.first == a.first } })
                    .put("firstMismatch", before.indices.firstOrNull { after.getOrNull(it) != before[it] } ?: -1)
                    .put("extraTitleFacts", JSONArray(extras.map { extra -> JSONObject()
                        .put("characters", extra.first.length)
                        .put("chapterOrder", ChapterSplitter.chapterLevelOrderFromTitle(extra.first))
                        .put("anyOrder", ChapterSplitter.chapterOrderFromTitle(extra.first))
                        .put("fallback", ChapterSplitter.isFallbackSectionTitle(extra.first))
                        .put("volume", ChapterSplitter.extractVolumeTitle(extra.first) != null)
                        .put("contentsLabel", com.inkreader.parse.LeadingContents.isLabel(ChapterSplitter.headingText(extra.first)))
                        .put("digits", extra.first.count { it.isDigit() }) }))
                rows.put(row)
                heap?.let { row.put("heap", it.report()) }
                if (verify) check(before == after) { "Resplit differs from import: $row" }
                if (verify) {
                    checkAnchors(); check(repo.undoBookChange(id) == 1 && snapshot() == before); checkAnchors()
                    repo.prepareResplitSource(id, options).use { source ->
                        val preview = repo.previewImport(listOf(source.uri), ImportMode.SEPARATE, source.options)
                        check(preview.estimatedChapters == before.size) { "Recognition preview differs: input=$index" }
                        repo.resplitBook(id, source.options)
                        check(snapshot() == before) { "Streaming resplit differs: input=$index" }
                        checkAnchors()
                    }
                    check(repo.undoBookChange(id) == 1 && snapshot() == before); checkAnchors()
                    repo.resplitBook(id, options.copy(cleanWatermark = true))
                    val cleaned = snapshot()
                    check(cleaned.map { it.first } == before.map { it.first }) { "Cleaning changed chapter boundaries: input=$index" }
                    check(repo.undoBookChange(id) == 1 && snapshot() == before); checkAnchors()
                    row.put("streamingPreviewUndoAndCleanVerified", true)
                }
                repo.deleteBook(id)
                index++
            }
            return JSONObject().put("passed", true).put("books", rows)
        } finally { repo.db.close() }
    }
}
