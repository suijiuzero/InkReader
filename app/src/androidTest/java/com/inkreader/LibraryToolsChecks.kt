package com.inkreader

import android.content.Context
import android.net.Uri
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.data.prefs.PrefsStore
import com.inkreader.ui.reader.*
import org.json.JSONObject
import java.io.File

object LibraryToolsChecks {
    // Generate sources outside the timed region. Verify every file after commit.
    suspend fun mergeStats(context: Context): JSONObject {
        val repo = BookRepository(context)
        val results = org.json.JSONArray()
        try {
            for (count in listOf(100, 1000)) {
                val sources = (1..count).map { n ->
                    File(context.cacheDir, "第${n}章.txt").apply {
                        writeText("第${n}章 清晨\n\n" + "河面上的雾气渐渐散去。".repeat(80) + "编号${n}。")
                    }
                }
                val uris = sources.map(Uri::fromFile)
                val start = android.os.SystemClock.elapsedRealtime()
                val merged = repo.importResumable(uris, ImportMode.MERGE, "合并测试", SplitOptions(),
                    ImportOrder.AUTO) { _, _ -> }
                val elapsed = android.os.SystemClock.elapsedRealtime() - start
                check(merged.failed.isEmpty() && !repo.hasIncompleteImport())
                val id = merged.bookIds.single()
                val book = checkNotNull(repo.book(id))
                val chapters = repo.chapters(id)
                check(chapters.size == count && book.totalChapters == count)
                check(book.totalChars == chapters.sumOf { it.charCount })
                chapters.forEachIndexed { index, chapter ->
                    val text = repo.chapterText(chapter)
                    check(chapter.indexInBook == index && chapter.sourceName == sources[index].name &&
                        text.length == chapter.charCount && "编号${index + 1}。" in text) { "Chapter mismatch at $index" }
                }
                results.put(JSONObject().put("files", count).put("elapsedMs", elapsed).put("chars", book.totalChars))
                repo.deleteBook(id)
            }
            return JSONObject().put("passed", true).put("smartMerge", results)
        } finally { repo.db.close() }
    }

    suspend fun run(context: Context): JSONObject {
        val repo = BookRepository(context)
        try {
            val file = File(context.cacheDir, "春山(云舟)(z-library.sk).txt")
            val source = (1..5).joinToString("\n\n") { "第${it}章 春光\n\n" + "山间的云朵慢慢散去。".repeat(70) }
            file.writeText(source)
            val uri = Uri.fromFile(file)
            val options = SplitOptions()
            val preview = repo.previewImport(listOf(uri), ImportMode.SEPARATE, options)
            check(preview.identity?.title == "春山" && preview.identity?.author == "云舟")
            val id = repo.importResumable(listOf(uri), ImportMode.SEPARATE, null, options, ImportOrder.AUTO) { _, _ -> }.bookIds.single()
            check(repo.book(id)?.title == "春山" && repo.book(id)?.author == "云舟")
            check(repo.compareImport(uri, options, id).first == 0)
            val ch = repo.chapters(id)[2]
            repo.saveChapterText(ch, repo.chapterText(ch) + "新增正文。")
            check(repo.compareImport(uri, options, id).first == 3)
            val second = repo.createManualBook("A", "")
            val third = repo.createManualBook("B", "")
            repo.db.saveShelfOrder(listOf(id, third, second), setOf(id))
            check(repo.books(ShelfSort.CUSTOM).map { it.id } == listOf(id, third, second))
            check(repo.books(ShelfSort.TITLE).first().id == id)
            val font = File(context.cacheDir, "Reader.ttf")
            File("/system/fonts/Roboto-Regular.ttf").copyTo(font, overwrite = true)
            val (key, _) = installFont(context, Uri.fromFile(font))
            check(File(context.filesDir, "typefaces/$key").length() == font.length())
            val before = ReaderPrefs(fontSize = 26f, customFont = key, margin = 30f)
            val after = ReaderPrefs(theme = ReaderTheme.NIGHT, pageMode = PageMode.SCROLL).withLayout(before.layoutJson())
            check(after.theme == ReaderTheme.NIGHT && after.pageMode == PageMode.SCROLL && after.customFont == key &&
                after.fontSize == 26f && after.margin == 30f)
            val store = PrefsStore(context)
            val original = store.load()
            try {
                // Minimal legacy v4 archive reproducing the chapter-end timer emitted by 1.20.3.
                val legacy = java.io.ByteArrayOutputStream()
                java.util.zip.ZipOutputStream(legacy).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry("library.json"))
                    zip.write("""{"format":"ink-reader-library","version":4,"scope":"library","files":{},"groups":[],"books":[],"preferences":{"tts_timer":{"type":"Integer","value":-1}}}""".toByteArray())
                }
                val legacyArchive = com.inkreader.data.repo.LibraryArchive(context, repo.db, repo.files)
                check(legacyArchive.restore(legacy.toByteArray().inputStream()) == 0)
                check(store.load().ttsTimerMinutes == -1)
                store.save(after)
                check(store.load() == after)
                store.saveVoice(1.5f, .8f)
                store.saveTimer(-1)
                store.save(after.copy(fontSize = 24f), after)
                check(store.load() == after.copy(fontSize = 24f, ttsRate = 1.5f, ttsPitch = .8f, ttsTimerMinutes = -1))
                val typography = context.getSharedPreferences("reader_typography", 0)
                val listening = context.getSharedPreferences("listening", 0)
                typography.edit().putString("fonts", JSONObject().put(key, "Roboto").toString())
                    .putString("presets", JSONObject().put("night", after.layoutJson()).toString()).commit()
                listening.edit().putString("paper", "PINE").commit()
                val archive = com.inkreader.data.repo.LibraryArchive(context, repo.db, repo.files)
                val bytes = java.io.ByteArrayOutputStream().also { archive.write(it) }.toByteArray()
                typography.edit().clear().commit()
                listening.edit().clear().commit()
                store.save(original)
                check(File(context.filesDir, "typefaces/$key").delete())
                check(archive.restore(bytes.inputStream()) == 3)
                check(store.load().ttsTimerMinutes == -1 && store.load().customFont == key)
                check(File(context.filesDir, "typefaces/$key").readBytes().contentEquals(font.readBytes()))
                check(JSONObject(typography.getString("presets", "{}")!!).getJSONObject("night").getString("custom") == key)
                check(listening.getString("paper", "") == "PINE")
            } finally { store.save(original) }
            return JSONObject().put("passed", true).put("firstDifference", 3).put("fontImported", true).put("legacyChapterTimer", true).put("v5RoundTrip", true)
        } finally { repo.db.close() }
    }
}
