package com.inkreader

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.inkreader.ui.component.InkFastScroller
import com.inkreader.data.model.*
import com.inkreader.ui.shelf.ShelfScreen
import com.inkreader.ui.theme.InkTheme
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import java.io.File

/** Real shelf gestures in isolated storage; no user books or stored reading positions. */
object ShelfFastScrollChecks {
    fun run(runner: Instrumentation, context: Context): String {
        val activity = runner.startActivitySync(Intent(runner.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        lateinit var container: AppContainer
        runner.runOnMainSync { container = AppContainer(context) }
        fun nodes(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList()
            else listOf(n) + (0 until n.childCount).flatMap { nodes(n.getChild(it)) }
        fun find(label: String): AccessibilityNodeInfo? {
            if (android.os.Build.VERSION.SDK_INT >= 33) runner.uiAutomation.clearCache()
            return nodes(runner.uiAutomation.rootInActiveWindow).firstOrNull {
                it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label)
            }
        }
        fun await(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 15000
            while (!condition()) { check(SystemClock.elapsedRealtime() < deadline) { message }; Thread.sleep(40) }
        }
        fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
        val fast = context.getString(R.string.action_fast_scroll)
        var downTime = 0L
        var touchX = 0f
        var touchY = 0f
        fun touch(action: Int, x: Float = touchX, y: Float = touchY) {
            if (action == MotionEvent.ACTION_DOWN) downTime = SystemClock.uptimeMillis()
            touchX = x; touchY = y
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(runner.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            Thread.sleep(55)
        }
        fun capture(name: String) {
            val shot = checkNotNull(runner.uiAutomation.takeScreenshot())
            File(runner.targetContext.cacheDir, "shelf-fast-$name.png").outputStream().use {
                shot.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            shot.recycle()
        }
        try {
            val recent = runBlocking {
                repeat(100) { container.repo.createManualBook("Scroll fixture %03d".format(it), "") }
                container.repo.books(ShelfSort.TITLE).first().id.also { container.repo.updateProgress(it, 0, 1, .2f) }
            }
            var checks = 0
            for (theme in ReaderTheme.entries) for (view in ShelfView.entries) {
                runner.runOnMainSync {
                    container.library.applySort(ShelfSort.TITLE)
                    container.library.applyView(view)
                    container.library.refresh()
                    activity.setContent { key(theme, view) { InkTheme(readerTheme = theme) {
                        ShelfScreen(container, { _, _, _ -> }, {}, { _, _ -> })
                    } } }
                }
                val resume = context.getString(R.string.shelf_resume_action)
                await("Resume card missing") { find(resume) != null }
                runner.waitForIdleSync(); Thread.sleep(250)
                check(find(fast) == null) { "Idle shelf flashed a fast scroller: $theme/$view" }
                val screen = checkNotNull(runner.uiAutomation.takeScreenshot())
                val width = screen.width.toFloat(); val height = screen.height.toFloat(); screen.recycle()
                val shelfLabel = context.getString(R.string.shelf_my_library)
                val originalTitleY = bounds(checkNotNull(find(shelfLabel))).top
                touch(MotionEvent.ACTION_DOWN, width * .48f, height * .8f)
                try {
                    touch(MotionEvent.ACTION_MOVE, y = touchY - 35)
                    check(find(fast) == null) { "Scroller appeared before the card collapsed" }
                    repeat(10) { touch(MotionEvent.ACTION_MOVE, y = touchY - height * .027f) }
                    await("Scrolling pinned shelf has no handle: $theme/$view") { find(fast) != null }
                    check(find(resume) == null) { "Scroller overlaps the resume card" }
                    val pinnedTitleY = bounds(checkNotNull(find(shelfLabel))).top
                    check(pinnedTitleY < originalTitleY)
                    val handle = checkNotNull(find(fast))
                    val filterBottom = bounds(checkNotNull(find(context.getString(R.string.shelf_filter_all)))).bottom
                    check(bounds(handle).top >= filterBottom) { "Handle starts above the filter row" }
                    capture("${theme.name}-${view.name}-moving")
                } finally { touch(MotionEvent.ACTION_CANCEL) }
                await("Stopped shelf did not hide its handle") { find(fast) == null }
                Thread.sleep(200)
                capture("${theme.name}-${view.name}-idle")
                touch(MotionEvent.ACTION_DOWN, width * .48f, height * .4f)
                try {
                    repeat(12) { touch(MotionEvent.ACTION_MOVE, y = touchY + height * .027f) }
                    check(find(resume) != null) { "Reverse scrolling did not reveal the resume card" }
                    check(find(fast) == null) { "Handle remained visible while the resume card expanded" }
                } finally { touch(MotionEvent.ACTION_CANCEL) }
                checks++
            }
            // With no reading history, the shelf is already pinned and still stays hidden at rest.
            container.repo.db.writableDatabase.execSQL("UPDATE books SET last_read=0, last_offset=0, progress=0 WHERE id=?", arrayOf(recent))
            runner.runOnMainSync { container.library.refresh() }
            await("Reading history did not clear") { find(context.getString(R.string.shelf_resume_action)) == null }
            await("Stopped shelf left an interactive handle") { find(fast) == null }
            touch(MotionEvent.ACTION_DOWN, touchX, touchY)
            try {
                touch(MotionEvent.ACTION_MOVE, y = touchY - 100)
                await("Shelf without a resume card did not expose its handle while scrolling") { find(fast) != null }
            } finally { touch(MotionEvent.ACTION_CANCEL) }
            await("Idle shelf without reading history has a handle") { find(fast) == null }
            // Grab a moving handle, cancel the original animation by dragging, then
            // continue dragging. This catches handles disappearing mid-gesture.
            lateinit var scrollingState: ScrollableState
            lateinit var scrollingScope: CoroutineScope
            fun fixture(view: ShelfView, strict: Boolean) {
                runner.runOnMainSync { activity.setContent { key(view, strict) { InkTheme(readerTheme = ReaderTheme.PAPER) {
                    scrollingScope = rememberCoroutineScope()
                    Box(Modifier.fillMaxSize().systemBarsPadding()) {
                        if (view == ShelfView.GRID) {
                            val state = rememberLazyGridState(); scrollingState = state
                            LazyVerticalGrid(GridCells.Fixed(3), state = state) {
                                items(100) { Text("Fixture $it", Modifier.height(150.dp)) }
                            }
                            InkFastScroller(state, 100, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), onlyWhileScrolling = strict)
                        } else {
                            val state = rememberLazyListState(); scrollingState = state
                            LazyColumn(state = state) { items(100) { Text("Fixture $it", Modifier.height(110.dp)) } }
                            InkFastScroller(state, 100, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), onlyWhileScrolling = strict)
                        }
                    }
                } } } }
                runner.waitForIdleSync(); Thread.sleep(200)
            }
            for (view in ShelfView.entries) {
                fixture(view, true)
                check(find(fast) == null)
                capture("${view.name}-fixture-initial")
                runner.runOnMainSync { scrollingScope.launch { scrollingState.animateScrollBy(800f, tween(4000)) } }
                await("Moving fixture has no handle") { find(fast) != null }
                val start = bounds(checkNotNull(find(fast)))
                val before = checkNotNull(find(fast)).rangeInfo.current
                touch(MotionEvent.ACTION_DOWN, start.exactCenterX(), start.exactCenterY())
                try {
                    repeat(5) { touch(MotionEvent.ACTION_MOVE, y = touchY + 60) }
                    check(checkNotNull(find(fast)) { "Handle vanished during drag" }.rangeInfo.current > before + .05f)
                    val visibleIndices = nodes(runner.uiAutomation.rootInActiveWindow).filter { it.isVisibleToUser }
                        .mapNotNull { it.text?.toString()?.takeIf { text -> text.startsWith("Fixture ") }?.substringAfter("Fixture ")?.toIntOrNull() }
                    check(visibleIndices.isNotEmpty() && visibleIndices.min() >= 5) { "Drag moved the handle but not the content" }
                    capture("${view.name}-drag")
                    val frame = checkNotNull(runner.uiAutomation.takeScreenshot())
                    val height = frame.height.toFloat(); frame.recycle()
                    touch(MotionEvent.ACTION_MOVE, y = height * .98f)
                    await("Dragging did not reach the final item") { find("Fixture 99") != null }
                    touch(MotionEvent.ACTION_MOVE, y = height * .01f)
                    await("Reverse dragging did not reach the first item") { find("Fixture 0") != null }
                } finally { touch(MotionEvent.ACTION_UP) }
                await("Released handle stayed visible") { find(fast) == null }
            }
            // Existing chapter list/drawer callers retain their initial hint and one-second hold.
            fixture(ShelfView.LIST, false)
            await("Legacy initial hint disappeared") { find(fast) != null }
            await("Legacy initial hint stayed forever") { find(fast) == null }
            lateinit var animation: Job
            runner.runOnMainSync { animation = scrollingScope.launch { scrollingState.animateScrollBy(800f, tween(4000)) } }
            await("Legacy scrolling handle missing") { find(fast) != null }
            runner.runOnMainSync { animation.cancel() }
            Thread.sleep(200)
            check(find(fast) != null) { "Legacy hold was removed" }
            await("Legacy stopped handle stayed forever") { find(fast) == null }
            return "PASS $checks shelf cases plus grid/list handle drags and legacy hint/hold: five themes, collapse gate, track bounds, idle hiding, bidirectional fast jumps and no-history shelf"
        } finally {
            runner.runOnMainSync { activity.setContent {}; container.scope.cancel() }
            runner.waitForIdleSync(); container.repo.db.close()
        }
    }
}
