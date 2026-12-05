package com.inkreader

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import com.inkreader.data.model.*
import com.inkreader.ui.reader.*
import com.inkreader.ui.theme.InkTheme
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Disposable reader library; real pagination, accessibility actions and physical touch events. */
object ReaderPageSeekChecks {
    fun run(runner: Instrumentation, context: Context): JSONObject = runBlocking {
        val report = JSONArray()
        var latestSession: ReaderSession? = null
        var details = ""
        fun state(): String = latestSession?.let { s ->
            "chapter=${s.chapterIndex}, page=${s.pageIndex}, pages=${s.pages.size}, offset=${s.currentOffset()}, jump=${s.jumpRequest}, changing=${s.changingChapter}, prefs=${s.prefs.pageMode}/${s.prefs.pageAnimation}, starts=${s.pages.take(6).map { it.startOffset }}, pending=" +
                ReaderSession::class.java.getDeclaredField("pendingPageSeek").apply { isAccessible = true }.get(s)
        }.orEmpty()
        suspend fun checkCase(name: String, action: suspend () -> Unit) {
            try { details = ""; action(); report.put(JSONObject().put("name", name).put("passed", true).put("details", details)) }
            catch (error: Exception) { report.put(JSONObject().put("name", name).put("passed", false).put("error", error.stackTraceToString().take(4000)).put("state", state()).put("details", details)) }
        }
        lateinit var container: AppContainer
        runner.runOnMainSync { container = AppContainer(context) }
        val repo = container.repo
        val activity = runner.startActivitySync(Intent(runner.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        fun main(action: () -> Unit) = runner.runOnMainSync(action)
        fun await(message: String, predicate: () -> Boolean) {
            val end = SystemClock.elapsedRealtime() + 30000
            while (!predicate()) { check(SystemClock.elapsedRealtime() < end) { message }; Thread.sleep(60) }
        }
        fun nodes(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (node == null) emptyList()
            else listOf(node) + (0 until node.childCount).flatMap { nodes(node.getChild(it)) }
        fun visible(): List<AccessibilityNodeInfo> {
            if (android.os.Build.VERSION.SDK_INT >= 33) runner.uiAutomation.clearCache()
            return nodes(runner.uiAutomation.rootInActiveWindow).filter { it.isVisibleToUser }
        }
        fun find(label: String) = visible().firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }
        fun click(label: String) {
            await("Missing control $label") {
                var node = find(label)
                while (node != null && !node.isClickable) node = node.parent
                node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }; Thread.sleep(180)
        }
        fun touch(action: Int, x: Float, y: Float, down: Long) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try { check(runner.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        fun tapBody() {
            await("Reader window unavailable") { runner.uiAutomation.rootInActiveWindow != null }
            val bounds = Rect().also { runner.uiAutomation.rootInActiveWindow.getBoundsInScreen(it) }
            val down = SystemClock.uptimeMillis()
            touch(MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.height() * .35f, down)
            touch(MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.height() * .35f, down)
            Thread.sleep(250)
        }
        fun active(): ReaderSession? {
            var value: ReaderSession? = null
            main {
                val handler = container.readerKeyHandler
                value = handler?.javaClass?.declaredFields?.firstOrNull { it.type == ReaderSession::class.java }
                    ?.apply { isAccessible = true }?.get(handler) as? ReaderSession
            }
            return value
        }
        val book = repo.createManualBook("PAGE_SEEK_FIXTURE", "")
        val first = repo.chapters(book).single()
        repo.saveChapterText(first, (1..100).joinToString("\n\n") { "页级定位校验 $it。山间清风徐来，翻阅书卷，保持每页文字位置。" })
        val second = repo.addEmptyChapter(book, "Second chapter")
        repo.saveChapterText(repo.chapters(book).single { it.id == second }, "第二章定位校验。".repeat(450))
        repo.addEmptyChapter(book, "Empty chapter")
        var mountSequence = 0
        fun mount(theme: ReaderTheme = ReaderTheme.PAPER, mode: PageMode = PageMode.PAGE,
                  animation: PageAnimation = PageAnimation.NONE, id: Long = book): ReaderSession {
            main { activity.setContent {} }
            runner.waitForIdleSync()
            val previous = active()
            val mountToken = ++mountSequence
            main {
                container.prefs.save(ReaderPrefs(theme = theme, pageMode = mode, pageAnimation = animation, chapterFlash = false))
                activity.setContent { key(mountToken, theme, mode, animation, id) { InkTheme(readerTheme = theme) {
                    ReaderScreen(container, id, 0, 0, {}, { _, _ -> }, { _, _ -> }, {}, {})
                } } }
            }
            await("Reader/page counts not ready: $theme/$mode/$animation") {
                active()?.let { it !== previous && it.bookId == id && it.prefs.theme == theme && it.prefs.pageMode == mode && it.prefs.pageAnimation == animation && it.pages.isNotEmpty() && !it.changingChapter && it.pageSeekMap.exact } == true
            }
            val session = active()!!
            latestSession = session
            Thread.sleep(700)
            if (find(context.getString(R.string.reader_book_page_progress)) == null) tapBody()
            await("Progress control unavailable") { find(context.getString(R.string.reader_book_page_progress)) != null }
            return session
        }
        fun seek(session: ReaderSession, chapter: Int, page: Int) {
            val value = session.pageSeekMap.fractionOf(chapter, page, 0f)
            val node = find(context.getString(R.string.reader_book_page_progress)) ?: error("No progress control")
            check(node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) }))
            await("Wrong page after seek $chapter/$page") {
                !session.changingChapter && session.chapterIndex == chapter && (session.pages.getOrNull(page)?.startOffset ?: if (page == 0 && session.chapterText.isBlank()) 0 else -1) == session.currentOffset()
            }
            Thread.sleep(250)
            check(!session.changingChapter && session.chapterIndex == chapter &&
                (session.pages.getOrNull(page)?.startOffset ?: if (page == 0 && session.chapterText.isBlank()) 0 else -1) == session.currentOffset()) { "Page did not remain at the released target" }
        }
        try {
            checkCase("chapter history survives skipped chapters, completed rereads, partial reads and reopening") {
                val historyBook = repo.createManualBook("INDEPENDENT_CHAPTER_HISTORY", "")
                try {
                    val firstHistory = repo.chapters(historyBook).single()
                    val body = (1..130).joinToString("\n\n") { "独立阅读进度测试 $it。沿着山路翻阅书卷，不应把未打开的章节标记成已读。" } + "\n\n"
                    repo.saveChapterText(firstHistory, body)
                    repeat(5) { i ->
                        val id = repo.addEmptyChapter(historyBook, "History chapter ${i + 2}")
                        repo.saveChapterText(repo.chapters(historyBook).single { it.id == id }, body)
                    }
                    val session = mount(id = historyBook)
                    seek(session, 0, session.pageSeekMap.pagesInChapter(0)!! - 1)
                    seek(session, 1, session.pageSeekMap.pagesInChapter(1)!! - 1)
                    seek(session, 4, 2)
                    withContext(Dispatchers.Main) { session.flushProgress() }
                    var values = repo.chapters(historyBook).map { it.readProgress }
                    check(values[0] == 1f && values[1] == 1f && values[2] == 0f && values[3] == 0f && values[4] > 0f && values[4] < 1f && values[5] == 0f) { "Wrong history $values" }
                    val furthest = values[4]
                    click(context.getString(R.string.reader_toc))
                    val partialLabel = context.getString(R.string.sheets_toc_current_read_percent,
                        com.inkreader.ui.component.chapterReadPercent(furthest)!!)
                    await("Partly read chapter percentage absent from contents") { find(partialLabel) != null }
                    click("History chapter 5")
                    await("Contents jump failed") { !session.changingChapter && session.chapterIndex == 4 }
                    if (find(context.getString(R.string.reader_book_page_progress)) == null) tapBody()
                    seek(session, 4, 0)
                    seek(session, 1, 0)
                    withContext(Dispatchers.Main) { session.flushProgress() }
                    check(repo.chapters(historyBook)[1].readProgress == 1f)
                    check(repo.chapters(historyBook)[4].readProgress == furthest)
                    val reopened = mount(id = historyBook)
                    check(reopened.chapterReadProgress(1) == 1f && reopened.chapterReadProgress(2) == 0f && reopened.chapterReadProgress(4) == furthest)
                    seek(reopened, 4, reopened.pageSeekMap.pagesInChapter(4)!! - 1)
                    withContext(Dispatchers.Main) { reopened.flushProgress() }
                    values = repo.chapters(historyBook).map { it.readProgress }
                    check(values[4] == 1f && values[2] == 0f && values[3] == 0f)
                    check(com.inkreader.ui.component.chapterReadPercent(values[4]) == null)
                    click(context.getString(R.string.reader_toc))
                    await("Completed chapter absent from contents") { find("History chapter 5") != null }
                    check(find(context.getString(R.string.sheets_toc_current_read_percent, 100)) == null)
                    val scrolling = mount(mode = PageMode.SCROLL, id = historyBook)
                    main { scrolling.gotoChapter(2, 0) }
                    await("Scroll chapter visible text was not recorded") {
                        !scrolling.changingChapter && scrolling.chapterIndex == 2 && scrolling.chapterReadProgress(2) > 0f
                    }
                    check(scrolling.chapterReadProgress(3) == 0f)
                    main { scrolling.jumpToOffset(body.length - 5) }
                    await("Scroll chapter end did not finish the chapter") {
                        details = "scroll chapter=${scrolling.chapterIndex}, offset=${scrolling.currentOffset()}, jump=${scrolling.jumpRequest}, reads=${scrolling.chapters.indices.map(scrolling::chapterReadProgress)}"
                        scrolling.chapterReadProgress(2) == 1f
                    }
                    withContext(Dispatchers.Main) { scrolling.flushProgress() }
                    check(repo.chapters(historyBook)[2].readProgress == 1f && repo.chapters(historyBook)[3].readProgress == 0f)
                    val screen = Rect().also { runner.uiAutomation.rootInActiveWindow.getBoundsInScreen(it) }
                    val down = SystemClock.uptimeMillis()
                    val x = screen.exactCenterX()
                    val startY = screen.height() * .60f
                    touch(MotionEvent.ACTION_DOWN, x, startY, down)
                    repeat(10) { step ->
                        touch(MotionEvent.ACTION_MOVE, x, startY - screen.height() * .035f * (step + 1), down)
                        Thread.sleep(20)
                    }
                    touch(MotionEvent.ACTION_UP, x, startY - screen.height() * .35f, down)
                    await("Natural scroll did not advance into the next chapter") {
                        scrolling.chapterIndex == 3 && !scrolling.changingChapter && scrolling.chapterReadProgress(3) > 0f
                    }
                } finally { repo.deleteBook(historyBook) }
            }
            checkCase("all five themes and four animations seek within and across chapters without changing chapter buttons") {
                for ((i, theme) in ReaderTheme.entries.withIndex()) {
                    val session = mount(theme, animation = PageAnimation.entries[i % PageAnimation.entries.size])
                    check(session.pageSeekMap.pagesInChapter(0)!! > 3)
                    seek(session, 0, 2)
                    seek(session, 1, 2)
                    click(context.getString(R.string.reader_prev_chapter))
                    await("Previous chapter must start at zero") { session.chapterIndex == 0 && session.currentOffset() == 0 && !session.changingChapter }
                    click(context.getString(R.string.reader_next_chapter))
                    await("Next chapter must start at zero") { session.chapterIndex == 1 && session.currentOffset() == 0 && !session.changingChapter }
                }
            }
            checkCase("explicit positioning wins over in-flight cover and fold animations") {
                for (animation in listOf(PageAnimation.COVER, PageAnimation.FOLD)) {
                    val session = mount(animation = animation)
                    tapBody()
                    await("Toolbar did not close") { find(context.getString(R.string.reader_book_page_progress)) == null }
                    fun turnThen(position: () -> Unit) {
                        var handled = false
                        main { handled = container.readerKeyHandler?.invoke(android.view.KeyEvent.KEYCODE_VOLUME_DOWN) == true }
                        check(handled) { "Reader did not receive volume-down page turn" }
                        Thread.sleep(70)
                        main(position)
                        Thread.sleep(800)
                    }
                    turnThen { session.seekToPage(BookPageTarget(0, 4)) }
                    check(session.chapterIndex == 0 && session.pageIndex == 4) { "Old $animation animation overrode page seek: ${state()}" }
                    val anchor = session.pages[2].startOffset
                    turnThen { session.jumpToOffset(anchor) }
                    check(session.chapterIndex == 0 && session.currentOffset() == anchor) { "Old $animation animation overrode search anchor: ${state()}" }
                    turnThen { session.nextChapter() }
                    check(session.chapterIndex == 1 && session.currentOffset() == 0) { "Old $animation animation overrode chapter navigation: ${state()}" }
                }
            }
            checkCase("scroll-mode empty chapters keep volume-key navigation working") {
                val session = mount(mode = PageMode.SCROLL)
                seek(session, 1, 2)
                seek(session, 2, 0)
                tapBody()
                await("Toolbar did not close") { find(context.getString(R.string.reader_book_page_progress)) == null }
                main { container.readerKeyHandler?.invoke(android.view.KeyEvent.KEYCODE_VOLUME_UP) }
                await("Volume-up stayed on empty chapter") { session.chapterIndex == 1 && session.currentOffset() == 0 && !session.changingChapter }
            }
            checkCase("font relayout retains the same text anchor across all page animations") {
                for (animation in PageAnimation.entries) {
                    val session = mount(animation = animation)
                    main { session.seekToPage(BookPageTarget(0, 4)) }
                    await("Initial anchor missing") { session.pageIndex == 4 && !session.changingChapter }
                    val anchor = session.currentOffset()
                    val before = session.pages
                    main { session.updatePrefs({ it.copy(fontSize = it.fontSize + 4f) }, persist = false) }
                    await("Text anchor lost during font relayout: $animation") {
                        session.pages !== before && session.pages.getOrNull(session.pageIndex)?.let { anchor in it.startOffset until it.endOffset } == true
                    }
                    Thread.sleep(400)
                    check(session.pages.getOrNull(session.pageIndex)?.let { anchor in it.startOffset until it.endOffset } == true) { "Old pager overwrote relayout anchor: $animation" }
                }
            }
            checkCase("physical dragging previews pages without seeking; release commits; cancellation does not jump") {
                val session = mount()
                val label = context.getString(R.string.reader_book_page_progress)
                val bounds = Rect().also { find(label)!!.getBoundsInScreen(it) }
                val knob = 6 * activity.resources.displayMetrics.density
                val fraction = session.pageSeekMap.fractionOf(1, 2, 0f)
                val x = bounds.left + knob + (bounds.width() - 2 * knob) * fraction
                val down = SystemClock.uptimeMillis()
                touch(MotionEvent.ACTION_DOWN, bounds.left + knob, bounds.exactCenterY(), down)
                touch(MotionEvent.ACTION_MOVE, x, bounds.exactCenterY(), down)
                Thread.sleep(350)
                check(session.chapterIndex == 0 && session.currentOffset() == 0) { "Drag preview loaded a chapter" }
                check(visible().any { it.text?.contains("Second chapter") == true }) { "No page preview" }
                details = "bounds=$bounds, x=$x, dpi=${activity.resources.displayMetrics.density}, fraction=$fraction, target=${session.pageSeekMap.targetAt(fraction)}, preview=${find(label)?.stateDescription}, before=${state()}"
                runner.uiAutomation.takeScreenshot()?.let { image ->
                    File(runner.targetContext.cacheDir, "reader-page-seek-drag.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }; image.recycle()
                }
                val previewNumbers = Regex("[0-9]+").findAll(find(label)!!.stateDescription.toString()).map { it.value.toInt() }.toList()
                check(previewNumbers.size >= 3 && previewNumbers[0] == 2)
                val previewPage = previewNumbers[1] - 1
                touch(MotionEvent.ACTION_UP, x, bounds.exactCenterY(), down)
                await("Release did not reach previewed page") { session.chapterIndex == 1 && session.pageIndex == previewPage && !session.changingChapter }
                val image = runner.uiAutomation.takeScreenshot()!!
                File(runner.targetContext.cacheDir, "reader-page-seek.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }; image.recycle()
                val before = session.currentOffset()
                val updated = Rect().also { find(label)!!.getBoundsInScreen(it) }
                val cancelDown = SystemClock.uptimeMillis()
                touch(MotionEvent.ACTION_DOWN, updated.left + knob, updated.exactCenterY(), cancelDown)
                touch(MotionEvent.ACTION_CANCEL, updated.left + knob, updated.exactCenterY(), cancelDown)
                Thread.sleep(300)
                check(session.chapterIndex == 1 && session.currentOffset() == before)
            }
            checkCase("scroll mode resolves page starts and saved position; book endpoints include empty chapter") {
                val session = mount(mode = PageMode.SCROLL)
                seek(session, 1, 2)
                runBlocking { session.flushProgress() }
                check(repo.book(book)!!.lastChapterIndex == 1 && repo.book(book)!!.lastCharOffset == session.pages[2].startOffset)
                seek(session, 2, 0)
                check(session.currentOffset() == 0)
                seek(session, 0, 0)
            }
            checkCase("rapid seeks and chapter navigation discard stale pending targets") {
                val session = mount()
                main {
                    session.seekToPage(BookPageTarget(1, 4))
                    session.seekToPage(BookPageTarget(0, 1))
                    session.seekToPage(BookPageTarget(1, 2))
                }
                await("Latest seek lost") { session.chapterIndex == 1 && session.pageIndex == 2 && !session.changingChapter }
                main { session.seekToPage(BookPageTarget(0, 5)); session.nextChapter() }
                await("Next chapter did not override pending seek") { session.chapterIndex == 2 && session.currentOffset() == 0 && !session.changingChapter }
            }
            checkCase("one chapter books can seek to their last page") {
                val single = repo.createManualBook("SINGLE_PAGE_SEEK", "")
                repo.saveChapterText(repo.chapters(single).single(), "单章多页定位。".repeat(800))
                val session = mount(id = single)
                val count = session.pageSeekMap.pagesInChapter(0)!!
                check(count > 2); seek(session, 0, count - 1); seek(session, 0, 0)
            }
            checkCase("pending counts resolve an intra-chapter fraction after initial layout; font changes retain page anchor") {
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                lateinit var session: ReaderSession
                try {
                    main { session = ReaderSession(container, book, scope); session.open(0, 0) }
                    latestSession = session
                    await("Session not loaded") { !session.loading && session.chapterText.isNotEmpty() }
                    check(!session.pageSeekMap.exact)
                    val target = session.pageSeekMap.targetAt(.6f)!!
                    main { session.seekToPage(target) }
                    await("Target chapter body not loaded") { session.chapterIndex == target.chapterIndex && !session.changingChapter }
                    main { session.setPaginationContext(TextMeasurer(createFontFamilyResolver(context), Density(1f), LayoutDirection.Ltr),
                        TextStyle(fontSize = 22.sp, lineHeight = 36.sp), 400, 650, Density(1f)) }
                    await("Pending page was not resolved") { session.pages.isNotEmpty() && session.currentOffset() == session.pages[target.resolvePage(session.pages.size)].startOffset }
                    val offset = session.currentOffset()
                    val oldPages = session.pages
                    details = "font offset=$offset before=${state()}"
                    main {
                        session.updatePrefs({ it.copy(fontSize = it.fontSize + 1) })
                        session.setPaginationContext(TextMeasurer(createFontFamilyResolver(context), Density(1f), LayoutDirection.Ltr),
                            TextStyle(fontSize = session.prefs.fontSize.sp, lineHeight = 36.sp), 400, 650, Density(1f))
                        session.jumpToOffset(offset)
                    }
                    await("Font update lost text anchor") { session.pages !== oldPages && session.pages.isNotEmpty() && session.currentOffset() <= offset &&
                        session.pages.getOrNull(session.pageIndex)?.endOffset?.let { it > offset } == true }
                } finally { main { scope.cancel() } }
            }
        } finally {
            main { activity.setContent {}; container.scope.cancel() }; repo.db.close()
        }
        JSONObject().put("checks", report).put("passed", (0 until report.length()).count { report.getJSONObject(it).getBoolean("passed") })
            .put("failed", (0 until report.length()).count { !report.getJSONObject(it).getBoolean("passed") })
    }
}
