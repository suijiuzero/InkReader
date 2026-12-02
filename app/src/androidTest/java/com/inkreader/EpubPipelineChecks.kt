package com.inkreader

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Synthetic books only; identical fixture and assertions run against both APKs. */
object EpubPipelineChecks {
    suspend fun run(context: Context): JSONObject {
        val repo = BookRepository(context); val times = JSONObject()
        val options = SplitOptions(); val body = "这一段是用于导入性能验证的正文。人物整理行李，在清晨继续向前赶路，约定抵达后给朋友寄信。".repeat(72)
        fun fixture(file: File, count: Int, content: String) {
            ZipOutputStream(file.outputStream()).use { zip ->
                fun add(name: String, value: String) { zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry() }
                add("META-INF/container.xml", "<container><rootfiles><rootfile full-path='book.opf'/></rootfiles></container>")
                add("book.opf", "<package><metadata><title>Pipeline EPUB</title></metadata><manifest>" +
                    (0 until count).joinToString("") { "<item id='c$it' href='$it.xhtml' media-type='application/xhtml+xml'/>" } +
                    "</manifest><spine>" + (0 until count).joinToString("") { "<itemref idref='c$it'/>" } + "</spine></package>")
                repeat(count) { i -> add("$i.xhtml", "<html><head><title>Generic</title></head><body><h2><div>第${i.toString().padStart(4, '0')}章<br/>测试章名</div></h2>" +
                    content.split("\n\n").joinToString("") { "<p>$it</p>" } + "</body></html>") }
            }
        }
        fun hits() = runCatching { repo.javaClass.getMethod("getPreparedDocumentCacheHits").invoke(repo) as Int }.getOrElse {
            runCatching { repo.javaClass.getMethod("getPreparedEpubCacheHits").invoke(repo) as Int }.getOrDefault(-1)
        }
        suspend fun <T> measure(name: String, work: suspend () -> T): T {
            val start = SystemClock.elapsedRealtime(); val cpu = android.os.Process.getElapsedCpuTime()
            return try { work() } finally { times.put(name, JSONObject().put("elapsedMs", SystemClock.elapsedRealtime() - start)
                .put("cpuMs", android.os.Process.getElapsedCpuTime() - cpu)) }
        }
        try {
            val file = File(context.cacheDir, "pipeline.epub"); fixture(file, 1320, body)
            val uri = Uri.fromFile(file)
            val preview = measure("previewCold") { repo.previewImport(listOf(uri), ImportMode.SEPARATE, options) }
            check(preview.estimatedChapters == 1320)
            val warm = measure("previewWarm") { repo.previewImport(listOf(uri), ImportMode.SEPARATE, options) }
            check(warm == preview)
            val result = measure("importWarm") {
                repo.importResumable(listOf(uri), ImportMode.SEPARATE, null, options, ImportOrder.SELECTION) { _, _ -> }
            }
            check(result.failed.isEmpty() && result.bookIds.size == 1)
            val chapters = repo.chapters(result.bookIds.single()); check(chapters.size == 1320)
            chapters.forEachIndexed { i, chapter ->
                check(chapter.title == "第${i.toString().padStart(4, '0')}章 测试章名")
                check(repo.chapterText(chapter) == body)
            }
            val warmHits = hits(); if (warmHits >= 0) check(warmHits >= 2)
            repo.deleteBook(result.bookIds.single())

            // Provider timestamps are not sufficient: changing bytes must invalidate a preview.
            val changedFile = File(context.cacheDir, "changed.epub")
            fixture(changedFile, 2, "原来的完整正文。")
            val changedUri = Uri.fromFile(changedFile); val before = changedFile.lastModified()
            repo.previewImport(listOf(changedUri), ImportMode.SEPARATE, options)
            val priorHits = hits()
            fixture(changedFile, 2, "修改后的完整正文。"); changedFile.setLastModified(before)
            val modified = repo.importResumable(listOf(changedUri), ImportMode.SEPARATE, null, options, ImportOrder.SELECTION) { _, _ -> }
            check(modified.failed.isEmpty())
            check(repo.chapters(modified.bookIds.single()).all { repo.chapterText(it) == "修改后的完整正文。" })
            if (priorHits >= 0) check(hits() == priorHits)
            repo.deleteBook(modified.bookIds.single())

            val watermark = "手机阅读请访问 https://example.com"
            fixture(changedFile, 2, "开头正文。\n\n$watermark\n\n末尾正文。")
            repo.previewImport(listOf(changedUri), ImportMode.SEPARATE, options)
            val changedOptions = repo.importResumable(listOf(changedUri), ImportMode.SEPARATE, null,
                options.copy(cleanWatermark = false), ImportOrder.SELECTION) { _, _ -> }
            check(changedOptions.failed.isEmpty())
            check(repo.chapters(changedOptions.bookIds.single()).all { repo.chapterText(it).contains(watermark) })
            repo.deleteBook(changedOptions.bookIds.single())
            val html = File(context.cacheDir, "changed.html")
            html.writeText("<html><h1>第一章 验证</h1><p>甲的正文。</p></html>")
            val htmlUri = Uri.fromFile(html)
            repo.previewImport(listOf(htmlUri), ImportMode.SEPARATE, options)
            val htmlHits = hits()
            repo.previewImport(listOf(htmlUri), ImportMode.SEPARATE, options)
            if (htmlHits >= 0) check(hits() == htmlHits + 1)
            val stamp = html.lastModified()
            html.writeText("<html><h1>第一章 验证</h1><p>乙的正文。</p></html>"); html.setLastModified(stamp)
            val updatedHtml = repo.importResumable(listOf(htmlUri), ImportMode.SEPARATE, null, options, ImportOrder.SELECTION) { _, _ -> }
            check(updatedHtml.failed.isEmpty() && repo.chapterText(repo.chapters(updatedHtml.bookIds.single()).single()) == "乙的正文。")
            repo.deleteBook(updatedHtml.bookIds.single())
            check(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("epub-import-") })
            return JSONObject().put("passed", true).put("chaptersVerified", 1320).put("times", times)
                .put("warmCacheHits", warmHits).put("changedSourceAndOptions", true).put("htmlSameSizeEdit", true).put("temporaryArchivesCleaned", true)
        } finally { repo.db.close() }
    }
}
