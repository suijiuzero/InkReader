package com.inkreader

import android.content.Context
import android.net.Uri
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ImportWriteRollbackChecks {
    suspend fun run(context: Context): JSONObject {
        val repo = BookRepository(context)
        val body = "用于验证导入回滚的完整正文。".repeat(200)
        val txt = File(context.cacheDir, "rollback.txt").apply {
            writeText((1..48).joinToString("\n\n") { "第${it}章 旅途\n\n$body" })
        }
        val epub = File(context.cacheDir, "rollback.epub")
        ZipOutputStream(epub.outputStream()).use { zip ->
            fun add(name: String, value: String) { zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry() }
            add("META-INF/container.xml", "<container><rootfiles><rootfile full-path='book.opf'/></rootfiles></container>")
            add("book.opf", "<package><manifest>" + (1..48).joinToString("") { "<item id='c$it' href='$it.xhtml' media-type='application/xhtml+xml'/>" } +
                "</manifest><spine>" + (1..48).joinToString("") { "<itemref idref='c$it'/>" } + "</spine></package>")
            (1..48).forEach { add("$it.xhtml", "<html><body><h1>第${it}章 旅途</h1><p>$body</p></body></html>") }
        }
        try {
            for (file in listOf(txt, epub)) {
                val stored = File(context.filesDir, "chapters").list().orEmpty().toSet()
                repo.db.writableDatabase.execSQL("CREATE TRIGGER fail_import BEFORE INSERT ON chapters WHEN NEW.idx=17 BEGIN SELECT RAISE(ABORT,'Injected chapter insertion failure'); END")
                val failed = try {
                    repo.importResumable(listOf(Uri.fromFile(file)), ImportMode.SEPARATE, null,
                        SplitOptions(cleanWatermark = false), ImportOrder.SELECTION) { _, _ -> }
                } finally { repo.db.writableDatabase.execSQL("DROP TRIGGER fail_import") }
                check(failed.bookIds.isEmpty() && failed.failed.isNotEmpty())
                check(repo.books(ShelfSort.ADDED).isEmpty())
                check(File(context.filesDir, "chapters").list().orEmpty().toSet() == stored) { "Files survived failed import" }
                val resumed = repo.resumeImport { _, _ -> }
                check(resumed.failed.isEmpty() && resumed.bookIds.size == 1)
                val chapters = repo.chapters(resumed.bookIds.single()); check(chapters.size == 48)
                chapters.forEachIndexed { i, chapter ->
                    check(chapter.title == "第${i + 1}章 旅途" && repo.chapterText(chapter) == body)
                }
                repo.deleteBook(resumed.bookIds.single())
            }
            return JSONObject().put("passed", true).put("formats", 2).put("chaptersPerFormat", 48)
                .put("writeFailureRollbackAndResume", true)
        } finally { repo.db.close() }
    }
}
