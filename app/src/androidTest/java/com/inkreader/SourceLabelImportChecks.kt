package com.inkreader

import android.content.Context
import android.net.Uri
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.parse.ChapterSplitter
import org.json.JSONObject
import java.io.File
import java.nio.charset.Charset

/** Optional local export fixture, kept outside the APK and read without changing its bytes. */
object SourceLabelImportChecks {
    suspend fun run(context: Context, source: File): JSONObject {
        val normalized = ChapterSplitter.normalize(source.readText(Charset.forName("GB18030")))
        val lines = normalized.lines()
        val starts = lines.indices.filter { lines[it].trim().startsWith("章节目录 ") }
        check(starts.size >= 3)
        val titles = starts.map { lines[it].trim() }
        val bodies = starts.indices.map { i ->
            val body = lines.subList(starts[i] + 1, starts.getOrNull(i + 1) ?: lines.size).joinToString("\n").trim()
            if (i == 0) (lines.subList(0, starts[0]).joinToString("\n").trim() + "\n\n" + body).trim() else body
        }
        val repo = BookRepository(context)
        try {
            for (mode in listOf(SplitMode.SMART, SplitMode.STRICT_CHAP)) {
                val options = SplitOptions(mode = mode, cleanWatermark = false)
                val uri = Uri.fromFile(source)
                val result = repo.importResumable(listOf(uri), ImportMode.SEPARATE, null, options, ImportOrder.AUTO) { _, _ -> }
                check(result.failed.isEmpty())
                val id = result.bookIds.single()
                suspend fun verify() {
                    val chapters = repo.chapters(id)
                    check(chapters.map { it.title } == titles) { "Source label chapter mismatch: $mode, count=${chapters.size}, expected=${titles.size}" }
                    check(chapters.map { repo.chapterText(it) } == bodies) { "Source label body assignment mismatch: $mode" }
                }
                verify()
                check(repo.previewImport(listOf(uri), ImportMode.SEPARATE, options, ImportOrder.AUTO).estimatedChapters == titles.size)
                repo.resplitBook(id, options); verify()
                check(repo.undoBookChange(id) == 1); verify()
                repo.deleteBook(id)
            }
        } finally { repo.db.close() }
        return JSONObject().put("passed", 2).put("failed", 0).put("chapters", titles.size)
    }
}
