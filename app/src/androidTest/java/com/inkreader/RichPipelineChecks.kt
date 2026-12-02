package com.inkreader

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.parse.*
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

object RichPipelineChecks {
    suspend fun run(context: Context): JSONObject {
        val repo = BookRepository(context)
        data class Expected(val text: String, val rich: RichChapter)
        try {
            val picture = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLUE) }
            val bytes = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(); picture.recycle()
            val image = checkNotNull(DocumentImages.fromBytes(bytes)); repo.files.writeImage(image)
            val expected = ArrayList<Expected>()
            val id = repo.db.inTransaction {
                val book = repo.db.insertBook(Book(title = "Generated rich performance", sourceType = SourceType.MANUAL))
                var total = 0
                repeat(1320) { chapter ->
                    val paragraphs = listOf("\uFFFC") + (0 until 12).map { p -> "正文${chapter}的段落${p}，人物继续赶路，并在天亮前阅读来信。".repeat(3) }
                    var cursor = 0
                    val blocks = paragraphs.mapIndexed { i, text ->
                        val start = cursor; cursor += text.length + 2
                        RichBlock(if (i == 0) RichKind.IMAGE else RichKind.BODY, 0,
                            if (i == 0) ImageReference(image.key, image.width, image.height).marker else "", start, start + text.length)
                    }
                    val text = paragraphs.joinToString("\n\n")
                    val rich = RichChapter(text.length, blocks, listOf(
                        InlineStyle(blocks[1].start + 2, blocks[1].start + 12, bold = true),
                        InlineStyle(blocks[3].start + 3, blocks[3].start + 15, italic = true)),
                        listOf(LinkSpan(blocks[5].start + 2, blocks[5].start + 14, "https://example.invalid/$chapter")))
                    val file = repo.files.newFileName(); repo.files.write(file, text); repo.files.writeRich(file, rich.encode())
                    check(repo.db.insertChapter(Chapter(bookId = book, indexInBook = chapter, title = "第${chapter + 1}章 样式测速",
                        fileName = file, charCount = text.length)) > 0)
                    expected += Expected(text, rich); total += text.length
                }
                repo.db.updateBookStats(book, 1320, total); book
            }
            repo.addMark(Mark(bookId = id, chapterIndex = 661, startOffset = 150, endOffset = 170))
            repo.updateProgress(id, 661, 150, .5f)
            val mark = repo.marks(id).single()
            suspend fun verify() {
                val chapters = repo.chapters(id); check(chapters.size == expected.size)
                chapters.forEachIndexed { index, chapter ->
                    val text = repo.chapterText(chapter); check(text == expected[index].text) { "Rich body differs at $index" }
                    check(repo.chapterRich(chapter, text.length) == expected[index].rich) { "Image/styles/links differ at $index" }
                }
                check(repo.marks(id).single() == mark)
                check(repo.book(id)!!.let { it.lastChapterIndex == 661 && it.lastCharOffset == 150 })
                check(repo.files.imageFile(image.key).readBytes().contentEquals(bytes))
            }
            val originalNames = repo.chapters(id).map { it.fileName }
            val optimized = repo.javaClass.methods.any { it.name == "getChapterPlanCacheHits" }
            val started = SystemClock.elapsedRealtime(); val cpu = android.os.Process.getElapsedCpuTime()
            val stages = JSONObject()
            check(repo.resplitBook(id, SplitOptions(cleanWatermark = false)) { progress ->
                val point = when (progress) { .16f -> "planned"; .24f -> "aligned"; .3f -> "undoReady"; .85f -> "filesStaged"; else -> null }
                if (point != null && !stages.has(point)) stages.put(point, SystemClock.elapsedRealtime() - started)
            } == 1320)
            val elapsed = SystemClock.elapsedRealtime() - started; val cpuTime = android.os.Process.getElapsedCpuTime() - cpu
            val reused = repo.chapters(id).count { it.fileName in originalNames }
            if (optimized) check(reused == 1320) { "Unchanged rich chapters were rewritten: $reused reused" }
            verify()
            check(repo.undoBookChange(id) == 1); verify()
            val streamNames = repo.chapters(id).map { it.fileName }.toHashSet()
            var streamingElapsed: Long
            repo.prepareResplitSource(id, SplitOptions(cleanWatermark = false)).use { prepared ->
                val begin = SystemClock.elapsedRealtime()
                check(repo.resplitBook(id, prepared.options) == 1320)
                streamingElapsed = SystemClock.elapsedRealtime() - begin
            }
            val streamingReused = repo.chapters(id).count { it.fileName in streamNames }
            if (optimized) check(streamingReused == 1320) { "Streaming rich chapters were rewritten: $streamingReused reused" }
            verify(); check(repo.undoBookChange(id) == 1); verify()
            val stride = expected.first().text.count { it == '\n' } + 4
            val mergedOptions = SplitOptions(cleanWatermark = false,
                ignoredHeadingLines = (1 until 1320 step 2).mapTo(HashSet()) { 1 + it * stride })
            check(repo.resplitBook(id, mergedOptions) == 660)
            val merged = repo.chapters(id)
            merged.forEachIndexed { i, chapter ->
                val a = expected[i * 2]; val b = expected[i * 2 + 1]
                val heading = "第${i * 2 + 2}章 样式测速"
                val shift = a.text.length + heading.length + 4
                val text = a.text + "\n\n" + heading + "\n\n" + b.text
                val rich = RichChapter(text.length,
                    a.rich.blocks + RichBlock(RichKind.BODY, 0, "", a.text.length + 2, a.text.length + 2 + heading.length) +
                        b.rich.blocks.map { it.copy(start = it.start + shift, end = it.end + shift) },
                    a.rich.spans + b.rich.spans.map { it.copy(start = it.start + shift, end = it.end + shift) },
                    a.rich.links + b.rich.links.map { it.copy(start = it.start + shift, end = it.end + shift) })
                check(repo.chapterText(chapter) == text)
                check(repo.chapterRich(chapter, text.length) == rich) { "Merged rich data differs at $i" }
            }
            val offset = expected[660].text.length + "\n\n第662章 样式测速\n\n".length + 150
            check(repo.marks(id).single() == mark.copy(chapterIndex = 330, startOffset = offset, endOffset = offset + 20))
            check(repo.book(id)!!.let { it.lastChapterIndex == 330 && it.lastCharOffset == offset })
            check(repo.undoBookChange(id) == 1); verify()
            val original = repo.chapters(id)
            val stored = File(context.filesDir, "chapters").list().orEmpty().toSet()
            var cancelled = false
            try { repo.resplitBook(id, SplitOptions(cleanWatermark = false)) { if (it > .55f) throw CancellationException("Generated rich cancellation") } }
            catch (_: CancellationException) { cancelled = true }
            check(cancelled && repo.chapters(id) == original && !repo.undoAvailable(id))
            check(File(context.filesDir, "chapters").list().orEmpty().toSet() == stored); verify()
            return JSONObject().put("passed", true).put("chaptersVerified", 1320).put("elapsedMs", elapsed)
                .put("cpuMs", cpuTime).put("stages", stages).put("mergedRichChaptersVerified", 660)
                .put("reusedFiles", reused).put("streamingElapsedMs", streamingElapsed).put("streamingReusedFiles", streamingReused)
                .put("imagesStylesLinksMarksProgressUndoAndCancellation", true)
        } finally { repo.db.close() }
    }
}
