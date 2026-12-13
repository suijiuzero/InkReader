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
            try { store.save(after); check(store.load() == after) } finally { store.save(original) }
            return JSONObject().put("passed", true).put("firstDifference", 3).put("fontImported", true)
        } finally { repo.db.close() }
    }
}
