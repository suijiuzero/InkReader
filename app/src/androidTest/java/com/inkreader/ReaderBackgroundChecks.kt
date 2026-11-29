package com.inkreader

import android.app.Instrumentation
import android.content.*
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.inkreader.data.model.*
import com.inkreader.data.repo.*
import com.inkreader.ui.reader.*
import com.inkreader.ui.theme.InkTheme
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.util.zip.*

/** Real reader + disposable storage. Only synthesized text/images, no user library or network. */
object ReaderBackgroundChecks {
    fun run(runner: Instrumentation, context: Context, includeAuto: Boolean): JSONObject = runBlocking {
        val report = JSONArray()
        suspend fun test(name: String, body: suspend () -> Unit) {
            try { body(); report.put(JSONObject().put("name", name).put("passed", true)) }
            catch (error: Exception) { report.put(JSONObject().put("name", name).put("passed", false).put("error", error.stackTraceToString().take(3500))) }
        }
        lateinit var container: AppContainer
        runner.runOnMainSync { container = AppContainer(context) }
        val repo = container.repo; val assets = repo.readerBackgrounds
        val a = repo.createManualBook("BACKGROUND_A", "")
        val b = repo.createManualBook("BACKGROUND_B", "")
        val c = repo.createManualBook("BACKGROUND_C", "")
        val source = File(context.cacheDir, "background-selection.png")
        val bitmap = Bitmap.createBitmap(128, 256, Bitmap.Config.ARGB_8888)
        for (y in 0 until 256) for (x in 0 until 128) bitmap.setPixel(x, y,
            if ((x / 4 + y / 4) % 2 == 0) Color.rgb(220, 70, 40) else Color.rgb(20, 130, 220))
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        val imageKey = assets.import(Uri.fromFile(source))
        val custom = ReaderBackground("custom:$imageKey", .35f, 0, .7f, .3f, 1.8f)
        val archive = LibraryArchive(context, repo.db, repo.files)
        val archiveBytes = ByteArrayOutputStream()
        fun child(name: String): Context = object : ContextWrapper(context) {
            val base = File(context.cacheDir, name).apply { mkdirs() }
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(base, "files").apply { mkdirs() }
            override fun getCacheDir() = File(base, "cache").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(base, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) = SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
                SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        }
        fun rewrite(bytes: ByteArray, change: (JSONObject, MutableMap<String, ByteArray>) -> Unit): ByteArray {
            val members = linkedMapOf<String, ByteArray>()
            ZipInputStream(bytes.inputStream()).use { input -> while (true) {
                val entry = input.nextEntry ?: break; members[entry.name] = input.readBytes()
            } }
            val manifest = JSONObject(members.getValue("library.json").toString(Charsets.UTF_8)); change(manifest, members)
            members["library.json"] = manifest.toString().toByteArray()
            return ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { zip -> members.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(data); zip.closeEntry()
            } } }.toByteArray()
        }
        try {
            test("fresh and migrated libraries keep old theme prefs, with no background by default") {
                check(assets.load(a).background == ReaderBackground() && assets.load(a).inherited)
                SQLiteDatabase.openOrCreateDatabase(File(context.cacheDir, "v6-background.db"), null).use { old ->
                    old.execSQL("CREATE TABLE books(id INTEGER PRIMARY KEY,title TEXT)"); old.execSQL("INSERT INTO books VALUES(1,'fixture')")
                    repo.db.onUpgrade(old, 6, 7)
                    old.rawQuery("SELECT title,reader_background FROM books", null).use { check(it.moveToFirst() && it.getString(0) == "fixture" && it.isNull(1)) }
                    check(old.rawQuery("SELECT count(*) FROM reader_background_default", null).use { it.moveToFirst(); it.getInt(0) } == 0)
                }
                check(runCatching { ReaderBackground("../../file").validated() }.isFailure)
                check(runCatching { ReaderBackground(opacity = Float.NaN).validated() }.isFailure)
                check(runCatching { ReaderBackground(blur = 100).validated() }.isFailure)
            }
            test("private image remains after original deletion; scope settings are independent of theme") {
                check(source.delete() && assets.assetFile(imageKey).isFile)
                assets.save(a, custom)
                check(assets.load(a).background == custom && !assets.load(a).inherited)
                check(assets.load(b).background.id == "none")
                val theme = container.prefs.load()
                assets.save(b, null, ReaderBackground("bamboo", .6f))
                check(assets.load(b).inherited && assets.load(b).background.id == "bamboo")
                check(assets.load(a).background == custom && container.prefs.load() == theme)
                assets.save(c, ReaderBackground("paper"))
                assets.save(b, null, custom)
                archive.write(archiveBytes)
            }
            test("interrupted asset writes recover and corrupt assets cannot produce an unusable backup") {
                val payload = assets.readAsset(imageKey); val file = assets.assetFile(imageKey)
                check(file.renameTo(File(file.path + ".bak")))
                assets.save(a, custom)
                check(file.isFile && assets.readAsset(imageKey).contentEquals(payload))
                file.writeText("corrupt fixture")
                check(runCatching { archive.write(ByteArrayOutputStream()) }.isFailure)
                assets.writeAsset(imageKey, payload)
                check(assets.readAsset(imageKey).contentEquals(payload))
            }
            test("full v4 backup restores background bytes, global setting and remapped book overrides") {
                val destination = child("background-restore"); val target = BookRepository(destination)
                try {
                    target.createManualBook("DUMMY", "")
                    val count = LibraryArchive(destination, target.db, target.files).restore(archiveBytes.toByteArray().inputStream())
                    check(count == 3)
                    val books = target.books(ShelfSort.ADDED)
                    val restoredA = books.single { it.title == "BACKGROUND_A" }
                    val restoredB = books.single { it.title == "BACKGROUND_B" }
                    check(restoredA.id != a && target.readerBackgrounds.load(restoredA.id).background == custom)
                    check(target.readerBackgrounds.load(restoredB.id).inherited && target.readerBackgrounds.global() == custom)
                    check(target.readerBackgrounds.assetFile(imageKey).readBytes().contentEquals(assets.assetFile(imageKey).readBytes()))
                } finally { target.db.close() }
            }
            test("missing assets and injected late failure roll back books, defaults and new background files") {
                val destination = child("background-rollback"); val target = BookRepository(destination)
                try {
                    target.createManualBook("KEEP", ""); target.readerBackgrounds.setGlobal(ReaderBackground("paper"))
                    val invalid = rewrite(archiveBytes.toByteArray()) { manifest, members ->
                        val path = "backgrounds/$imageKey.img"; members.remove(path); manifest.getJSONObject("files").remove(path)
                    }
                    val targetArchive = LibraryArchive(destination, target.db, target.files)
                    check(runCatching { targetArchive.restore(invalid.inputStream()) }.isFailure)
                    target.db.writableDatabase.execSQL("CREATE TRIGGER fail_background BEFORE INSERT ON reader_background_default BEGIN SELECT RAISE(ABORT,'injected'); END")
                    check(runCatching { targetArchive.restore(archiveBytes.toByteArray().inputStream()) }.isFailure)
                    check(target.books(ShelfSort.ADDED).size == 1 && target.readerBackgrounds.global().id == "paper")
                    check(target.readerBackgrounds.favoriteKeys().isEmpty() && !target.readerBackgrounds.assetFile(imageKey).exists())
                } finally { target.db.close() }
            }
            test("v3 archives without the new fields retain plain backgrounds in a fresh library") {
                val old = rewrite(archiveBytes.toByteArray()) { manifest, members ->
                    manifest.put("version", 3); manifest.remove("reader_background_global")
                    val books = manifest.getJSONArray("books"); for (i in 0 until books.length()) books.getJSONObject(i).remove("reader_background")
                    members.keys.filter { it.startsWith("backgrounds/") }.toList().forEach { members.remove(it); manifest.getJSONObject("files").remove(it) }
                }
                val destination = child("background-legacy"); val target = BookRepository(destination)
                try {
                    LibraryArchive(destination, target.db, target.files).restore(old.inputStream())
                    check(target.books(ShelfSort.ADDED).all { target.readerBackgrounds.load(it.id).background.id == "none" })
                } finally { target.db.close() }
            }
            test("eight tinted textures and immutable custom colors reuse cache for opacity/crop changes") {
                val fingerprints = hashSetOf<Int>()
                for (id in ReaderBackground.builtins.drop(1)) {
                    val texture = ReaderBackgroundImages.load(ReaderBackground(id), assets, Color.DKGRAY)!!
                    val pixels = IntArray(texture.width * texture.height); texture.getPixels(pixels, 0, texture.width, 0, 0, texture.width, texture.height)
                    check(pixels.any { it ushr 24 > 0 }); fingerprints += pixels.contentHashCode()
                }
                check(fingerprints.size == 8)
                val first = ReaderBackgroundImages.load(custom, assets, Color.RED)!!
                val before = ReaderBackgroundImages.renders to ReaderBackgroundImages.decodes
                val second = ReaderBackgroundImages.load(custom.copy(opacity = .9f, zoom = 2.5f, focusX = 0f), assets, Color.BLUE)
                check(first === second && before == (ReaderBackgroundImages.renders to ReaderBackgroundImages.decodes))
                val blurred = ReaderBackgroundImages.load(custom.copy(blur = 16), assets, Color.RED)!!
                check(!first.sameAs(blurred))
                check(!ReaderBackgroundImages.load(ReaderBackground("bamboo"), assets, Color.WHITE)!!.sameAs(
                    ReaderBackgroundImages.load(ReaderBackground("bamboo"), assets, Color.BLACK)!!))
            }
            test("cropping stays inside source at portrait, landscape, tablet ratios and all zoom/pan extremes") {
                for ((w, h) in listOf(1 to 1, 128 to 256, 400 to 60)) for ((vw, vh) in listOf(400f to 900f, 900f to 400f, 700f to 1000f)) {
                    for (zoom in listOf(1f, 3f)) for (focus in listOf(0f, .5f, 1f)) {
                        val config = custom.copy(zoom = zoom, focusX = focus, focusY = focus)
                        val crop = backgroundCrop(w, h, vw, vh, config)
                        check(crop.left >= 0 && crop.top >= 0 && crop.right <= w && crop.bottom <= h && crop.width() > 0 && crop.height() > 0)
                        moveBackgroundCrop(config, w, h, vw, vh, 10000f, -10000f, 3f, vw / 2, vh / 2).validated()
                    }
                }
            }
            test("deleting an image resets all uses, preserves other overrides, and rejects stale writes") {
                assets.delete(imageKey)
                check(assets.load(a).background.id == "none" && assets.load(b).background.id == "none")
                check(assets.load(c).background.id == "paper" && assets.global().id == "none")
                check(!assets.assetFile(imageKey).exists() && imageKey !in assets.favoriteKeys())
                check(runCatching { assets.save(a, custom) }.isFailure)
            }

            // Full reader with real controls and unchanged pagination objects.
            val activity = runner.startActivitySync(Intent(runner.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            val book = repo.createManualBook("BACKGROUND_READER", "")
            repo.saveChapterText(repo.chapters(book).single(), (1..100).joinToString("\n\n") { "背景测试锚点 $it。山间清风徐来，翻阅书卷，验证阅读位置与文字保留。" })
            val secondChapter = repo.addEmptyChapter(book, "Next chapter")
            repo.saveChapterText(repo.chapters(book).single { it.id == secondChapter }, "第二章背景锚点。".repeat(500))
            fun nodes(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (node == null) emptyList()
                else listOf(node) + (0 until node.childCount).flatMap { nodes(node.getChild(it)) }
            fun visible(): List<AccessibilityNodeInfo> {
                if (android.os.Build.VERSION.SDK_INT >= 33) runner.uiAutomation.clearCache()
                return nodes(runner.uiAutomation.rootInActiveWindow).filter { it.isVisibleToUser }
            }
            fun await(message: String, condition: () -> Boolean) {
                val until = SystemClock.elapsedRealtime() + 20000
                while (!condition()) { check(SystemClock.elapsedRealtime() < until) { message }; Thread.sleep(80) }
            }
            fun find(label: String) = visible().firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }
            fun click(label: String) {
                await("Missing control: $label") {
                    var node = find(label)
                    if (node == null) visible().firstOrNull { it.isScrollable && it.className?.toString() == "android.widget.ScrollView" }
                        ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    while (node != null && !node.isClickable) node = node.parent
                    node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                }; Thread.sleep(250)
            }
            fun touch(action: Int, x: Float, y: Float, down: Long) {
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { this.source = InputDevice.SOURCE_TOUCHSCREEN }
                runner.uiAutomation.injectInputEvent(e, true); e.recycle()
            }
            fun tapBody() {
                await("Reader window unavailable") { runner.uiAutomation.rootInActiveWindow != null }
                val area = Rect().also { runner.uiAutomation.rootInActiveWindow.getBoundsInScreen(it) }
                val now = SystemClock.uptimeMillis(); touch(MotionEvent.ACTION_DOWN, area.exactCenterX(), area.height() * .35f, now)
                touch(MotionEvent.ACTION_UP, area.exactCenterX(), area.height() * .35f, now); Thread.sleep(250)
            }
            fun active(): ReaderSession? {
                var session: ReaderSession? = null
                runner.runOnMainSync {
                    val handler = container.readerKeyHandler
                    session = handler?.javaClass?.declaredFields?.firstOrNull { it.type == ReaderSession::class.java }
                        ?.apply { isAccessible = true }?.get(handler) as? ReaderSession
                }; return session
            }
            fun marginPixels(): List<Int> {
                val image = runner.uiAutomation.takeScreenshot() ?: error("Frame unavailable")
                return try { (image.height / 4 until image.height * 4 / 5 step 7).map { image.getPixel(image.width - 3, it) } }
                    finally { image.recycle() }
            }
            fun screenshot(name: String) {
                runner.waitForIdleSync(); Thread.sleep(200)
                val image = runner.uiAutomation.takeScreenshot()!!
                File(runner.targetContext.cacheDir, "reader-background-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }; image.recycle()
            }
            fun mount(theme: ReaderTheme, animation: PageAnimation = PageAnimation.NONE, mode: PageMode = PageMode.PAGE, large: Boolean = false) {
                runner.runOnMainSync {
                    activity.setContent { androidx.compose.material3.Text("prepare") }
                    container.prefs.save(ReaderPrefs(theme = theme, pageAnimation = animation, pageMode = mode, chapterFlash = false))
                    activity.setContent { key(theme, animation, mode, large) { InkTheme(readerTheme = theme) {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 1.5f else 1f)) {
                            ReaderScreen(container, book, 0, 0, {}, { _, _ -> }, { _, _ -> }, {}, {})
                        }
                    } } }
                }
                await("Reader not ready") { active()?.let { it.pages.isNotEmpty() && it.prefs.theme == theme &&
                    it.prefs.pageMode == mode && it.prefs.pageAnimation == animation } == true }; Thread.sleep(800)
            }
            test("embedded theme controls keep footer actions fixed and do not repaginate or move text") {
                mount(ReaderTheme.PAPER)
                val session = active()!!; val pages = session.pages; val offset = session.currentOffset()
                tapBody(); await("Toolbar missing") { find(context.getString(R.string.reader_theme)) != null }
                val oldBounds = Rect().also { find(context.getString(R.string.action_settings))!!.getBoundsInScreen(it) }
                click(context.getString(R.string.reader_theme))
                check(find(context.getString(R.string.background_custom)) != null) { "Custom import is hidden offscreen" }
                click(context.getString(R.string.background_bamboo))
                val value = Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, .65f) }
                val slider = visible().single { it.contentDescription?.toString() == context.getString(R.string.background_opacity) && it.rangeInfo != null }
                check(slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id, value))
                click(context.getString(R.string.sheets_theme_green))
                Thread.sleep(700)
                check(session.pages === pages && session.currentOffset() == offset && session.background.id == "bamboo")
                check(session.background.opacity > .6f && container.prefs.load().theme == ReaderTheme.GREEN)
                val currentBounds = Rect().also { find(context.getString(R.string.action_settings))!!.getBoundsInScreen(it) }
                check(currentBounds == oldBounds)
                screenshot("embedded-panel")
                click(context.getString(R.string.background_collapse))
                tapBody(); Thread.sleep(400)
                check(session.pages === pages && session.currentOffset() == offset)
                session.flushBackground()
                check(assets.load(book).background.id == "bamboo")
            }
            test("custom editor cancels safely, saves normalized focal position, and supports blur controls") {
                val selection = File(context.cacheDir, "custom-again.png")
                ZipInputStream(archiveBytes.toByteArray().inputStream()).use { input -> while (true) {
                    val entry = input.nextEntry ?: error("Missing fixture")
                    if (entry.name == "backgrounds/$imageKey.img") { selection.writeBytes(input.readBytes()); break }
                } }
                val session = active()!!
                withContext(Dispatchers.Main) {
                    val key = session.importBackground(Uri.fromFile(selection))
                    session.updateBackground(ReaderBackground("custom:$key", .45f))
                }
                tapBody(); click(context.getString(R.string.reader_theme))
                val slider = visible().single { it.contentDescription?.toString() == context.getString(R.string.background_blur) && it.rangeInfo != null }
                check(slider.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                    Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 14f) }))
                check(session.background.blur == 14)
                val before = session.background
                fun dragPosition() {
                    val area = Rect().also { runner.uiAutomation.rootInActiveWindow.getBoundsInScreen(it) }
                    val down = SystemClock.uptimeMillis(); val y = area.height() * .5f
                    touch(MotionEvent.ACTION_DOWN, area.width() * .7f, y, down)
                    repeat(5) { i -> Thread.sleep(25); touch(MotionEvent.ACTION_MOVE, area.width() * (.7f - (i + 1) * .08f), y, down) }
                    touch(MotionEvent.ACTION_UP, area.width() * .3f, y, down)
                }
                click(context.getString(R.string.background_position)); Thread.sleep(500); dragPosition()
                click(context.getString(R.string.action_cancel)); check(session.background == before)
                click(context.getString(R.string.background_position)); Thread.sleep(500); dragPosition()
                screenshot("custom-position")
                click(context.getString(R.string.action_save))
                check(session.background.focusX != before.focusX)
                session.flushBackground(); check(assets.load(book).background == session.background)
                screenshot("custom-blurred-panel")
            }
            test("eight backgrounds render in reader, headers/footers included, with five themes and large text") {
                for ((index, id) in ReaderBackground.builtins.drop(1).withIndex()) {
                    assets.save(book, ReaderBackground(id, .6f))
                    mount(ReaderTheme.entries[index % ReaderTheme.entries.size], large = index == 7)
                    screenshot("style-$id")
                }
            }
            test("slide, cover, fold, no-animation and scrolling reuse textures and preserve functioning turns") {
                assets.save(book, ReaderBackground("bamboo", .7f))
                for (animation in PageAnimation.entries) {
                    mount(ReaderTheme.PAPER, animation)
                    val session = active()!!; val before = session.currentOffset(); val renders = ReaderBackgroundImages.renders
                    val backgroundBefore = if (animation == PageAnimation.NONE) marginPixels() else emptyList()
                    val area = Rect().also { runner.uiAutomation.rootInActiveWindow.getBoundsInScreen(it) }
                    val down = SystemClock.uptimeMillis(); val y = area.height() * .45f
                    touch(MotionEvent.ACTION_DOWN, area.width() * .88f, y, down)
                    repeat(6) { i -> Thread.sleep(25); touch(MotionEvent.ACTION_MOVE, area.width() * (.88f - (i + 1) * .095f), y, down) }
                    screenshot("turn-${animation.name.lowercase()}")
                    val backgroundDuring = if (animation == PageAnimation.NONE) marginPixels() else emptyList()
                    touch(MotionEvent.ACTION_UP, area.width() * .2f, y, down)
                    if (animation == PageAnimation.NONE) {
                        // Moving text from the adjacent page crosses the screen gutter.
                        // Compare textured, light pixels only; foreground glyphs are not backdrop motion.
                        fun light(pixel: Int) = (Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)) / 3
                        val markers = backgroundBefore.zip(backgroundDuring).filter {
                            light(it.first) in 200..237 && light(it.second) >= 200
                        }
                        check(markers.size >= 12 && markers.count { it.first == it.second } >= markers.size * .75f) {
                            "Static backdrop markers changed: ${markers.count { it.first == it.second }}/${markers.size}"
                        }
                    }
                    await("Turn did not settle: $animation") { session.currentOffset() > before }
                    check(ReaderBackgroundImages.renders == renders)
                }
                mount(ReaderTheme.PAPER, mode = PageMode.SCROLL)
                val session = active()!!; val renders = ReaderBackgroundImages.renders
                val backgroundBefore = marginPixels()
                val area = Rect().also { runner.uiAutomation.rootInActiveWindow.getBoundsInScreen(it) }
                val down = SystemClock.uptimeMillis()
                touch(MotionEvent.ACTION_DOWN, area.exactCenterX(), area.height() * .78f, down)
                repeat(8) { i -> Thread.sleep(20); touch(MotionEvent.ACTION_MOVE, area.exactCenterX(), area.height() * (.78f - (i + 1) * .06f), down) }
                touch(MotionEvent.ACTION_UP, area.exactCenterX(), area.height() * .3f, down)
                await("Scroll did not advance") { session.currentOffset() > 0 }
                check(ReaderBackgroundImages.renders == renders)
                check(marginPixels() == backgroundBefore) { "Scroll moved the background" }; screenshot("scroll-fixed")
            }
            if (includeAuto) test("automatic turning with backgrounds, all page animations and scroll mode") {
                assets.setGlobal(ReaderBackground("bamboo", .6f))
                check(ReaderUiChecks.run(runner, activity, container, autoTurnOnly = true).isNotEmpty())
            }
            runner.runOnMainSync { activity.setContent {} }
        } finally {
            runner.runOnMainSync { container.scope.cancel() }; repo.db.close()
        }
        JSONObject().put("checks", report).put("passed", (0 until report.length()).count { report.getJSONObject(it).getBoolean("passed") })
            .put("failed", (0 until report.length()).count { !report.getJSONObject(it).getBoolean("passed") })
    }
}
