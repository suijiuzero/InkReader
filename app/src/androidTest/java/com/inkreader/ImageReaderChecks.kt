package com.inkreader

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import com.inkreader.data.model.PageMode
import com.inkreader.data.model.PageAnimation
import com.inkreader.data.model.ShelfSort
import com.inkreader.data.model.ShelfView
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference

object ImageReaderChecks {
    fun run(runner: Instrumentation, context: Context): JSONObject {
        val reference = AtomicReference<MainActivity>()
        val app = runner.targetContext.applicationContext as Application
        val callback = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { if (a is MainActivity) reference.set(a) }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        }
        runner.runOnMainSync { app.registerActivityLifecycleCallbacks(callback) }
        val activity = try {
            ParcelFileDescriptor.AutoCloseInputStream(runner.uiAutomation.executeShellCommand("am start --user 0 -f 0x10008000 -n ${runner.targetContext.packageName}/.MainActivity")).use { it.readBytes() }
            val deadline = SystemClock.elapsedRealtime() + 15000
            while (reference.get() == null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
            reference.get() ?: error("Image test activity did not open")
        } finally { runner.runOnMainSync { app.unregisterActivityLifecycleCallbacks(callback) } }
        lateinit var container: AppContainer
        runner.runOnMainSync { container = AppContainer(context) }
        fun nodes(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (root == null) emptyList() else listOf(root) + (0 until root.childCount).flatMap { nodes(root.getChild(it)) }
        fun visible(): List<AccessibilityNodeInfo> {
            if (android.os.Build.VERSION.SDK_INT >= 33) runner.uiAutomation.clearCache()
            return nodes(runner.uiAutomation.rootInActiveWindow).filter { it.isVisibleToUser && it.packageName?.toString() == runner.targetContext.packageName }
        }
        fun find(text: String) = visible().firstOrNull { it.text?.toString() == text || it.contentDescription?.toString() == text }
        var locationDetails = ""
        fun await(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 25000
            while (!condition()) {
                check(SystemClock.elapsedRealtime() < deadline) {
                    "$message; shelfCount=${container.library.books.size}, loading=${container.library.loading}, " +
                        "window=${runner.uiAutomation.rootInActiveWindow?.packageName}; $locationDetails"
                }
                Thread.sleep(100)
            }
        }
        fun click(text: String) {
            await("Image UI target absent: $text") {
                var node = find(text)
                while (node != null && !node.isClickable && node.parent != null) node = node.parent
                node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
            Thread.sleep(300)
        }
        fun capture(name: String): Bitmap {
            val bitmap = runner.uiAutomation.takeScreenshot() ?: error("No image UI screenshot")
            File(runner.targetContext.cacheDir, "document-images-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return bitmap
        }
        fun centerHash(bitmap: Bitmap): Long {
            var hash = 1125899906842597L
            for (y in bitmap.height / 2 - 150 until bitmap.height / 2 + 150 step 3)
                for (x in bitmap.width / 2 - 150 until bitmap.width / 2 + 150 step 3) hash = hash * 31 + bitmap.getPixel(x, y)
            return hash
        }
        fun pinch() {
            val metrics = activity.resources.displayMetrics; val x = metrics.widthPixels / 2f; val y = metrics.heightPixels / 2f
            val down = SystemClock.uptimeMillis()
            fun event(action: Int, distance: Float, pointers: Int) {
                val props = Array(pointers) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
                val coords = Array(pointers) { i -> MotionEvent.PointerCoords().apply { this.x = x + if (i == 0) -distance else distance; this.y = y; pressure = 1f; size = 1f } }
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, pointers, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
                try { check(runner.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            event(MotionEvent.ACTION_DOWN, 70f, 1)
            event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 70f, 2)
            for (i in 1..12) { Thread.sleep(25); event(MotionEvent.ACTION_MOVE, 70f + i * 15f, 2) }
            event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 250f, 2)
            event(MotionEvent.ACTION_UP, 250f, 1)
            Thread.sleep(500)
        }
        // Use physical directions explicitly: gallery swipes left to advance, right to go back.
        fun swipeLeft(left: Boolean) {
            val metrics = activity.resources.displayMetrics; val width = metrics.widthPixels.toFloat(); val y = metrics.heightPixels * .7f
            val start = if (left) width * .85f else width * .15f; val end = width - start
            val began = SystemClock.uptimeMillis()
            fun event(action: Int, x: Float) {
                val e = MotionEvent.obtain(began, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
                try { check(runner.uiAutomation.injectInputEvent(e, true)) } finally { e.recycle() }
            }
            event(MotionEvent.ACTION_DOWN, start)
            for (i in 1..12) { Thread.sleep(20); event(MotionEvent.ACTION_MOVE, start + (end - start) * i / 12) }
            event(MotionEvent.ACTION_UP, end); Thread.sleep(1000)
        }
        try {
            val data = runBlocking { DocumentImageChecks.run(runner, context, container.repo) }
            runner.runOnMainSync {
                container.prefs.save(container.prefs.load().copy(pageMode = PageMode.PAGE, pageAnimation = PageAnimation.SLIDE))
                container.library.applySort(ShelfSort.TITLE)
                container.library.applyView(ShelfView.LIST)
                container.library.refresh()
                activity.setContent {
                    androidx.compose.runtime.key(container) { InkRoot(container) }
                }
            }
            await("Image book absent from shelf") { find("Image DOCX") != null }
            click("Image DOCX")
            val image = context.getString(R.string.reader_image)
            await("Reader image did not render") { find(image) != null }
            Thread.sleep(500); capture("page").recycle()
            click(image)
            val close = context.getString(R.string.action_back)
            await("Fullscreen image did not open") { find(close) != null }
            Thread.sleep(500)
            val before = capture("fullscreen"); val beforeHash = centerHash(before); before.recycle()
            pinch()
            val after = capture("zoomed"); check(centerHash(after) != beforeHash) { "Pinch did not change visible image pixels" }; after.recycle()
            click(close)
            await("Reader did not return from image") { find(close) == null && find(image) != null }
            swipeLeft(true)
            await("Paged image did not leave on next page") { find(image) == null }
            swipeLeft(false)
            await("Image missing on previous page") { find(image) != null }
            runner.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
            await("Reader did not return to shelf") { find("Image DOCX") != null }
            runner.runOnMainSync { container.prefs.save(container.prefs.load().copy(pageMode = PageMode.SCROLL)) }
            click("Image DOCX")
            await("Image missing in scroll mode") { find(image) != null }
            capture("scroll").recycle()
            for ((title, name) in listOf("Image PDF" to "pdf", "Image Scan" to "scan", "Image Rotated" to "rotated")) {
                runner.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
                await("Image shelf did not return") { find(context.getString(R.string.shelf_toggle_view)) != null }
                // Filters scroll horizontally too. Select the tall book list and
                // rewind it, since the next fixture can sort before the previous one.
                fun shelfList() = visible().filter { it.isScrollable }.maxByOrNull { node ->
                    Rect().also(node::getBoundsInScreen).height()
                }
                for (attempt in 0 until 8) {
                    if (find(title) != null) break
                    val list = shelfList() ?: break
                    if (!list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) break
                    Thread.sleep(300)
                }
                for (attempt in 0 until 8) {
                    if (find(title) != null) break
                    val list = shelfList() ?: break
                    if (!list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break
                    Thread.sleep(500)
                }
                await("Image shelf book missing after scrolling") { find(title) != null }
                runner.runOnMainSync { container.prefs.save(container.prefs.load().copy(pageMode = PageMode.PAGE)) }
                click(title)
                await("PDF image did not render") { find(image) != null }
                val frame = capture(name)
                if (name == "rotated") {
                    val bounds = Rect(); find(image)!!.getBoundsInScreen(bounds)
                    val pixel = frame.getPixel(bounds.left + 10, bounds.top + 10)
                    check(android.graphics.Color.green(pixel) > android.graphics.Color.red(pixel)) { "JPEG EXIF rotation was not drawn" }
                }
                frame.recycle()
                click(image); await("PDF image did not expand") { find(close) != null }
                click(close); await("PDF image did not close") { find(close) == null }
            }
            fun counter(index: Int, total: Int) = context.getString(R.string.reader_image_counter, index, total)
            fun reader(): com.inkreader.ui.reader.ReaderSession? {
                val handler = container.readerKeyHandler ?: return null
                val field = handler.javaClass.declaredFields.firstOrNull {
                    it.type == com.inkreader.ui.reader.ReaderSession::class.java
                } ?: return null
                return field.apply { isAccessible = true }.get(handler) as? com.inkreader.ui.reader.ReaderSession
            }
            val galleryChapters = runBlocking { container.repo.chapters(data.galleryBook) }
            val imageOffsets = runBlocking {
                galleryChapters.map { chapter ->
                    val text = container.repo.chapterText(chapter)
                    container.repo.chapterRich(chapter, text.length)?.blocks.orEmpty()
                        .filter { it.kind == com.inkreader.parse.RichKind.IMAGE }.map { it.start }
                }
            }
            fun located(chapter: Int, index: Int): Boolean {
                var result = false
                runner.runOnMainSync {
                    val session = reader()
                    if (session != null && session.chapterIndex == chapter && !session.changingChapter) {
                        val offset = imageOffsets[chapter][index]
                        locationDetails = "target=$offset, chapter=${session.chapterIndex}, page=${session.pageIndex}, " +
                            "offset=${session.currentOffset()}, pages=${session.pages.map { it.startOffset to it.endOffset }}, " +
                            "items=${session.pages.getOrNull(session.pageIndex)?.items?.map { it.start }}"
                        result = if (session.prefs.pageMode == PageMode.SCROLL)
                            kotlin.math.abs(session.scrollOffset - offset) < 100
                        else session.pages.getOrNull(session.pageIndex)?.items?.any { it.start == offset } == true
                    }
                }
                return result
            }
            val galleryModes = PageAnimation.entries.map { PageMode.PAGE to it } + (PageMode.SCROLL to PageAnimation.SLIDE)
            for ((mode, animation) in galleryModes) {
                var previousReader: com.inkreader.ui.reader.ReaderSession? = null
                runner.runOnMainSync { previousReader = reader() }
                locationDetails = "opening $mode/$animation"
                runner.runOnMainSync {
                    container.prefs.save(container.prefs.load().copy(pageMode = mode, pageAnimation = animation))
                    activity.setContent {
                        androidx.compose.runtime.key(mode, animation) {
                            com.inkreader.ui.theme.InkTheme {
                                com.inkreader.ui.reader.ReaderScreen(container, data.galleryBook, 0, 0,
                                    {}, { _, _ -> }, { _, _ -> }, {}, {})
                            }
                        }
                    }
                }
                // Wait for the new reader, so an image from the previous screen cannot satisfy readiness.
                await("Gallery reader did not load") {
                    var ready = false
                    runner.runOnMainSync {
                        ready = reader()?.let { it !== previousReader && it.bookId == data.galleryBook && it.chapterIndex == 0 &&
                            it.currentOffset() == 0 && it.prefs.pageMode == mode && it.prefs.pageAnimation == animation &&
                            !it.loading && !it.changingChapter } == true
                    }
                    ready && find(image) != null
                }
                runner.waitForIdleSync()
                if (mode == PageMode.PAGE) check(visible().count {
                    it.text?.toString() == image || it.contentDescription?.toString() == image
                } == 1) { "Off-screen page images expose accessibility actions in $animation" }
                click(image)
                await("Per-chapter image count missing") { find(counter(1, 14)) != null }
                if (mode == PageMode.PAGE && animation == PageAnimation.SLIDE) {
                    click(context.getString(R.string.image_index))
                    await("Gallery index did not show the first illustrated chapter") { find(galleryChapters[0].title) != null }
                    click(context.getString(R.string.action_back))
                    await("Closing image index changed the selected image") { find(counter(1, 14)) != null }
                    check(find(context.getString(R.string.original_image)) != null)
                    check(find(context.getString(R.string.wide_image)) != null)
                }
                if (mode == PageMode.PAGE && animation == PageAnimation.SLIDE && android.os.Build.VERSION.SDK_INT >= 29) {
                    fun savedImages(): Set<Long> {
                        val ids = HashSet<Long>()
                        context.contentResolver.query(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            arrayOf(android.provider.MediaStore.Images.Media._ID),
                            android.provider.MediaStore.Images.Media.DISPLAY_NAME + " LIKE ?",
                            arrayOf("InkReader-%"), null)?.use { cursor ->
                            while (cursor.moveToNext()) ids += cursor.getLong(0)
                        }
                        return ids
                    }
                    val beforeSave = savedImages()
                    click(context.getString(R.string.reader_image_save))
                    var created = emptySet<Long>()
                    await("Image did not save to the media library") {
                        created = savedImages() - beforeSave
                        created.isNotEmpty()
                    }
                    check(created.size == 1)
                    val uri = android.content.ContentUris.withAppendedId(
                        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, created.single())
                    try {
                        val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                        val firstText = runBlocking { container.repo.chapterText(galleryChapters.first()) }
                        val rich = runBlocking { container.repo.chapterRich(galleryChapters.first(), firstText.length) }
                        val marker = rich!!.blocks.first { it.kind == com.inkreader.parse.RichKind.IMAGE }.marker
                        check(com.inkreader.parse.DocumentImages.hash(bytes) ==
                            com.inkreader.parse.DocumentImages.reference(marker)!!.key)
                    } finally {
                        context.contentResolver.delete(uri, null, null)
                    }
                    val fullscreen = capture("gallery-fullscreen")
                    check(fullscreen.getPixel(fullscreen.width / 2, 5) == android.graphics.Color.BLACK &&
                        fullscreen.getPixel(fullscreen.width / 2, fullscreen.height - 5) == android.graphics.Color.BLACK
                    ) { "Fullscreen image viewer leaves a system-bar or dimmed-page margin" }
                    fullscreen.recycle()
                }
                swipeLeft(false)
                check(find(counter(1, 14)) != null) { "First book image must block previous navigation" }
                repeat(3) { swipeLeft(true) }
                await("Left swipes did not reach fourth image") { find(counter(4, 14)) != null }
                click(close)
                await("Gallery exit did not locate the fourth image in $mode/$animation") { located(0, 3) }
                if (mode == PageMode.PAGE && animation == PageAnimation.SLIDE) {
                    click(image)
                    await("Image reopen lost its position") { find(counter(4, 14)) != null }
                    repeat(10) { swipeLeft(true) }
                    await("Last image of chapter missing") { find(counter(14, 14)) != null }
                    swipeLeft(true)
                    await("Next chapter images missing") { find(counter(1, 8)) != null }
                    swipeLeft(false)
                    await("Previous chapter last image missing") { find(counter(14, 14)) != null }
                    swipeLeft(true)
                    await("Next chapter image did not reopen") { find(counter(1, 8)) != null }
                    repeat(7) { swipeLeft(true) }
                    swipeLeft(true)
                    check(find(counter(8, 8)) != null) { "Final book image must block next navigation" }
                    click(close)
                    await("Cross-chapter exit lost the image anchor") { located(2, 7) }
                }
            }
            capture("gallery-exit").recycle()
            return data.report.put("readerUi", org.json.JSONArray(listOf("page rendering", "fullscreen open/close", "pinch changes image pixels", "forward/back page gestures", "scroll rendering", "PDF picture and scanned-page reader/fullscreen",
                "gallery 1/14 to 4/14, both book edges, reversible cross-chapter navigation, image anchors in all four page animations and scroll mode",
                "image save keeps original bytes")))
        } finally {
            runner.runOnMainSync { activity.setContent { InkRoot() }; container.scope.cancel() }
            runner.waitForIdleSync(); container.repo.db.close()
        }
    }
}
