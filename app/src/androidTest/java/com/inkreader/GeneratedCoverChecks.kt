package com.inkreader

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.*
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.data.repo.LibraryArchive
import com.inkreader.ui.component.*
import com.inkreader.ui.bookdetail.BookDetailScreen
import com.inkreader.ui.theme.InkTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancel
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.*
import org.json.JSONObject

/** Synthetic book metadata only; covers never consult body text or network services. */
object GeneratedCoverChecks {
    fun run(runner: Instrumentation, context: Context): String = runBlocking {
        val repo = BookRepository(context)
        val passed = arrayListOf<String>()
        val output = runner.targetContext.cacheDir
        fun save(bitmap: Bitmap, name: String) {
            File(output, "generated-cover-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        try {
            val id = repo.createManualBook("山海集", "示例作者")
            val original = repo.book(id)!!
            check(original.coverSeed.isNotBlank())
            repo.updateBookMeta(id, "Renamed title", "New author")
            val renamed = repo.book(id)!!
            check(renamed.coverSeed == original.coverSeed && GeneratedCover.style(original) == GeneratedCover.style(renamed)
                && GeneratedCover.palette(original) == GeneratedCover.palette(renamed))
            passed += "renaming preserves stored seed, composition and palette"
            repo.updateCoverDesign(id, original.coverSeed, 11, 2)
            val designed = repo.book(id)!!
            check(designed.coverStyle == 11 && designed.coverPalette == 2)
            val archive = LibraryArchive(context, repo.db, repo.files)
            val buffer = ByteArrayOutputStream(); archive.write(buffer, id)
            check(archive.restore(buffer.toByteArray().inputStream()) == 1)
            val restored = repo.books(ShelfSort.ADDED).maxBy { it.id }
            check(restored.id != id && restored.coverSeed == designed.coverSeed && restored.coverStyle == 11 && restored.coverPalette == 2)
            val first = GeneratedCover.render(designed); val second = GeneratedCover.render(restored)
            check(first.sameAs(second)); first.recycle(); second.recycle()
            passed += "backup restore keeps artwork byte-identical despite new database id"

            // Strip new columns to exercise old logical archives without relying on a new id.
            val legacy = ByteArrayOutputStream()
            ZipOutputStream(legacy).use { out -> ZipInputStream(buffer.toByteArray().inputStream()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    var bytes = input.readBytes()
                    if (entry.name == "library.json") {
                        val json = JSONObject(bytes.toString(Charsets.UTF_8)).put("version", 1); val book = json.getJSONArray("books").getJSONObject(0)
                        listOf("cover_seed", "cover_style", "cover_palette").forEach { book.remove(it) }
                        bytes = json.toString().toByteArray()
                    }
                    out.putNextEntry(ZipEntry(entry.name)); out.write(bytes); out.closeEntry()
                }
            } }
            archive.restore(legacy.toByteArray().inputStream())
            val oldRestore = repo.books(ShelfSort.ADDED).maxBy { it.id }
            check(oldRestore.coverSeed.startsWith("legacy:") && oldRestore.coverStyle == -1)
            archive.restore(legacy.toByteArray().inputStream())
            check(repo.books(ShelfSort.ADDED).maxBy { it.id }.coverSeed == oldRestore.coverSeed)
            passed += "old archives get a stable seed from their original identity"

            SQLiteDatabase.openOrCreateDatabase(File(context.cacheDir, "cover-v5.db"), null).use { old ->
                old.execSQL("CREATE TABLE books(id INTEGER PRIMARY KEY, title TEXT, hue INTEGER)")
                old.execSQL("INSERT INTO books VALUES(1,'fixture',42),(2,'fixture',42)")
                repo.db.onUpgrade(old, 5, 6)
                old.rawQuery("SELECT cover_seed,cover_style,cover_palette FROM books", null).use { rows ->
                    check(rows.moveToFirst()); val a = rows.getString(0)
                    check(a.length == 32 && rows.getInt(1) == -1 && rows.getInt(2) == -1)
                    check(rows.moveToNext() && rows.getString(0) != a)
                }
            }
            passed += "v5 database upgrade creates separate persisted seeds"

            check(!GeneratedCover.verticalTitle("English") && !GeneratedCover.verticalTitle("第1.5幕")
                && !GeneratedCover.verticalTitle("这是一部很长很长的中文标题") && GeneratedCover.verticalTitle("山海集"))
            val samples = listOf("山海集", "这是一部用于验证自动换行与文字缩放的超长中文书名：第一部与远方的山海", 
                "A Journey Beyond the Quiet Mountains: Collected Stories", "رحلة إلى الجبال البعيدة", "星海🌙旅人", "")
            for ((sample, title) in samples.withIndex()) {
                val sheet = Bitmap.createBitmap(630, 1380, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(sheet).apply { drawColor(Color.rgb(245, 242, 233)) }
                repeat(GeneratedCover.STYLE_COUNT) { style ->
                    val book = original.copy(title = title, coverStyle = style, coverPalette = 0)
                    val bitmap = GeneratedCover.render(book)
                    canvas.drawBitmap(bitmap, null, Rect((style % 3) * 210, (style / 3) * 345,
                        (style % 3 + 1) * 210, (style / 3) * 345 + 300), null)
                    val caption = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = 17f; textAlign = Paint.Align.CENTER }
                    canvas.drawText(listOf("古典典籍", "现代文学", "极简艺术", "幻想文学", "东方水墨", "复古藏书",
                        "月海书信", "竹影清风", "花笺拾光", "几何诗篇", "未来回廊", "雪原松影")[style],
                        (style % 3) * 210 + 105f, (style / 3) * 345 + 325f, caption)
                    val other = GeneratedCover.render(book)
                    check(bitmap.sameAs(other)); bitmap.recycle(); other.recycle()
                }
                save(sheet, "sample-$sample"); sheet.recycle()
            }
            repeat(GeneratedCover.STYLE_COUNT) { style -> repeat(4) { palette ->
                val b = original.copy(coverStyle = style, coverPalette = palette)
                check(GeneratedCover.load(b) === GeneratedCover.load(b))
                repo.updateCoverDesign(id, original.coverSeed, style, palette)
                check(repo.book(id)!!.coverStyle == style)
            } }
            check(GeneratedCover.style(original.copy(coverStyle = -1)) == Math.floorMod(original.coverSeed.hashCode(), 6))
            passed += "twelve styles × four palettes render, persist and cache; legacy automatic identities remain unchanged"

            val cover = Bitmap.createBitmap(20, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            val bytes = ByteArrayOutputStream().also { cover.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            repo.saveCover(id, bytes); cover.recycle()
            check(runCatching { repo.updateCoverDesign(id, "new-seed", 1, 1) }.isFailure)
            check(repo.files.coverFile(repo.book(id)!!.coverPath).readBytes().contentEquals(bytes))
            repo.clearCover(id); check(repo.book(id)!!.coverSeed == original.coverSeed)
            passed += "design controls cannot replace an imported image; restore default retains design"

            val activity = runner.startActivitySync(Intent(runner.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            fun nodes(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList()
                else listOf(n) + (0 until n.childCount).flatMap { nodes(n.getChild(it)) }
            fun click(label: String) {
                val deadline = SystemClock.elapsedRealtime() + 15000
                while (true) {
                    if (android.os.Build.VERSION.SDK_INT >= 33) runner.uiAutomation.clearCache()
                    var node = nodes(runner.uiAutomation.rootInActiveWindow).firstOrNull {
                        it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label)
                    }
                    while (node != null && !node.isClickable) node = node.parent
                    if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) break
                    nodes(runner.uiAutomation.rootInActiveWindow).lastOrNull {
                        it.isVisibleToUser && it.isScrollable
                    }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    check(SystemClock.elapsedRealtime() < deadline) { "Control missing: $label" }; Thread.sleep(150)
                }
                Thread.sleep(250)
            }
            lateinit var container: AppContainer
            runner.runOnMainSync {
                container = AppContainer(context)
                activity.setContent { InkTheme(readerTheme = ReaderTheme.PAPER) {
                    BookDetailScreen(container, id, {}, { _, _ -> }, { _, _ -> })
                } }
            }
            try {
                val before = repo.book(id)!!
                click(context.getString(R.string.action_more))
                click(context.getString(R.string.cover_design))
                click(context.getString(R.string.cover_style_vintage))
                click(context.getString(R.string.action_cancel))
                check(repo.book(id)!!.coverStyle == before.coverStyle)
                click(context.getString(R.string.action_more))
                click(context.getString(R.string.cover_design))
                click(context.getString(R.string.cover_style_snow))
                click(context.getString(R.string.action_save))
                val deadline = SystemClock.elapsedRealtime() + 15000
                while (repo.book(id)!!.coverStyle != 11) {
                    check(SystemClock.elapsedRealtime() < deadline); Thread.sleep(100)
                }
                click(context.getString(R.string.action_more))
                click(context.getString(R.string.cover_design))
                click(context.getString(R.string.cover_shuffle))
                click(context.getString(R.string.action_save))
                val shuffleDeadline = SystemClock.elapsedRealtime() + 15000
                while (repo.book(id)!!.coverSeed == before.coverSeed) {
                    check(SystemClock.elapsedRealtime() < shuffleDeadline); Thread.sleep(100)
                }
                passed += "chapter menu designer cancels without writing, saves choices and persists a shuffled cover"
            } finally {
                runner.runOnMainSync { activity.setContent {}; container.scope.cancel() }
                container.repo.db.close()
            }
            var saved: Book? = null
            for (theme in ReaderTheme.entries) {
                runner.runOnMainSync { activity.setContent {
                    InkTheme(readerTheme = theme) {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                            CoverDesignDialog(original, {}, { saved = it })
                        }
                    }
                } }
                Thread.sleep(1200)
                val chosenStyle = 6 + theme.ordinal % 6
                click(context.getString(listOf(R.string.cover_style_sea, R.string.cover_style_bamboo,
                    R.string.cover_style_floral, R.string.cover_style_geometry, R.string.cover_style_portal,
                    R.string.cover_style_snow)[chosenStyle - 6]))
                click(context.getString(R.string.action_save))
                check(saved?.coverStyle == chosenStyle)
                runner.waitForIdleSync()
                val shot = runner.uiAutomation.takeScreenshot()!!; save(shot, "dialog-${theme.name}"); shot.recycle()
            }
            runner.runOnMainSync { activity.finish() }
            passed += "designer choices and fixed save controls work in five themes at 150% font scale"
        } finally { repo.db.close() }
        "PASS ${passed.size} generated cover checks\n" + passed.joinToString("\n")
    }
}
