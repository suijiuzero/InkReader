package com.inkreader

import android.content.Context
import android.net.Uri
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.Charset

/** Independently specified headings/body through cold import, preview, resplit and undo. */
object ZeroChapterImportChecks {
    suspend fun run(context: Context): JSONObject {
        var repo = BookRepository(context)
        val rows = JSONArray()
        try {
            for (encoding in listOf("UTF-8", "GB18030", "UTF-16LE")) for (mode in listOf(SplitMode.SMART, SplitMode.STRICT_CHAP)) {
                val titles = (0..4).map { "第%03d章 章节题名".format(java.util.Locale.ROOT, it) }
                val bodies = (0..4).map { "ZERO_BODY_$it\n\n" + "人物收起书卷，沿着山路前行，原文段落顺序应当完整保留。".repeat(30) }
                val contents = "目录\n" + titles.mapIndexed { i, h -> "$h …… ${i + 1}" }.joinToString("\n")
                // Leading contents remain readable text in chapter 0 under the existing lossless import contract.
                val expectedBodies = bodies.mapIndexed { i, body -> if (i == 0) "$contents\n\n$body" else body }
                val raw = contents + "\n\n" + titles.indices.joinToString("\n\n") { "${titles[it]}\n\n${titles[it]}\n\n${bodies[it]}" }
                val file = File(context.cacheDir, "zero-$encoding-$mode.txt")
                val payload = raw.toByteArray(Charset.forName(encoding))
                file.writeBytes(if (encoding == "UTF-16LE") byteArrayOf(0xff.toByte(), 0xfe.toByte()) + payload else payload)
                repo.db.close()
                repo = BookRepository(context)
                val options = SplitOptions(mode = mode, cleanWatermark = false)
                val uri = Uri.fromFile(file)
                val result = repo.importResumable(listOf(uri), ImportMode.SEPARATE, null, options, ImportOrder.AUTO) { _, _ -> }
                check(result.failed.isEmpty() && result.bookIds.size == 1)
                check(repo.recognitionCacheHits == 0) { "Cold import used a preview" }
                val id = result.bookIds.single()
                var stage = "cold import"
                suspend fun verify() {
                    val chapters = repo.chapters(id)
                    check(chapters.map { it.title } == titles) { "Zero heading count/order mismatch: $encoding/$mode/$stage, got=${chapters.size}" }
                    val actualBodies = chapters.map { repo.chapterText(it) }
                    check(actualBodies == expectedBodies) { "Body/title assignment changed: $encoding/$mode/$stage, lengths=${actualBodies.map { it.length }}, expected=${expectedBodies.map { it.length }}" }
                    check(chapters.map { it.charCount } == expectedBodies.map { it.length })
                }
                verify()
                val mark = Mark(bookId = id, chapterIndex = 2, startOffset = 10, endOffset = 10)
                repo.addMark(mark); repo.updateProgress(id, 2, 10, .5f)
                val beforeMarks = repo.marks(id)
                val preview = repo.previewImport(listOf(uri), ImportMode.SEPARATE, options, ImportOrder.AUTO)
                check(preview.estimatedChapters == titles.size)
                stage = "resplit"
                repo.resplitBook(id, options); verify()
                check(repo.marks(id) == beforeMarks)
                check(repo.book(id)!!.let { it.lastChapterIndex == 2 && it.lastCharOffset == 10 })
                stage = "undo"
                check(repo.undoBookChange(id) == 1); verify()
                check(repo.marks(id) == beforeMarks)
                check(repo.book(id)!!.let { it.lastChapterIndex == 2 && it.lastCharOffset == 10 })
                repo.deleteBook(id)
                rows.put(JSONObject().put("encoding", encoding).put("mode", mode.name).put("chapters", 5).put("passed", true))
            }
        } finally { repo.db.close() }
        return JSONObject().put("cases", rows).put("passed", rows.length()).put("failed", 0)
    }
}
