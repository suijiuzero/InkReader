package com.inkreader

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.inkreader.data.model.*
import com.inkreader.ui.shelf.*
import com.inkreader.ui.theme.*
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File

/** Exercises the shelf in isolated storage with synthetic books only. */
object ShelfHomeChecks {
    fun run(runner: Instrumentation, context: Context): String {
        val activity = runner.startActivitySync(Intent(runner.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        lateinit var container: AppContainer
        runner.runOnMainSync { container = AppContainer(context) }
        fun nodes(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (root == null) emptyList()
            else listOf(root) + (0 until root.childCount).flatMap { nodes(root.getChild(it)) }
        fun visible(): List<AccessibilityNodeInfo> {
            if (android.os.Build.VERSION.SDK_INT >= 33) runner.uiAutomation.clearCache()
            return nodes(runner.uiAutomation.rootInActiveWindow).filter { it.isVisibleToUser }
        }
        fun find(label: String) = visible().firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }
        fun await(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 25000
            while (!condition()) { check(SystemClock.elapsedRealtime() < deadline) { message }; Thread.sleep(100) }
        }
        fun click(label: String) {
            await("Target unavailable: $label") {
                var n = find(label)
                while (n != null && !n.isClickable) n = n.parent
                n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
            Thread.sleep(400)
        }
        fun capture(name: String) {
            runner.waitForIdleSync(); Thread.sleep(600)
            val frame = runner.uiAutomation.takeScreenshot() ?: error("Screenshot unavailable")
            File(runner.targetContext.cacheDir, "shelf-home-$name.png").outputStream().use {
                frame.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            frame.recycle()
        }
        var opened = 0L
        var picks = 0
        var openedGroup = 0L
        val label = { id: Int -> context.getString(id) }
        try {
            val recent = runBlocking {
                val repo = container.repo
                for (size in 0..4) {
                    val group = repo.createGroup("Group $size")
                    repeat(size) { n -> repo.moveBooksToGroup(listOf(repo.createManualBook("Cover $size-$n", "")), group) }
                }
                // Group members are represented by group cards on the home shelf.
                // Keep a separate unread book visible when checking the zero label.
                repo.createManualBook("Unread fixture", "")
                val id = repo.createManualBook("Resume fixture", "")
                repo.saveChapterText(repo.chapters(id).first(), "Shelf fixture body. ".repeat(100))
                repo.updateProgress(id, 0, 42, .4f)
                id
            }
            fun render(theme: ReaderTheme, large: Boolean = false) {
                runner.runOnMainSync {
                    container.library.applySort(ShelfSort.RECENT)
                    container.library.applyView(ShelfView.GRID)
                    container.library.refresh()
                    activity.setContent {
                        key(theme, large) {
                            InkTheme(readerTheme = theme) {
                                val density = LocalDensity.current
                                CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 1.5f else 1f)) {
                                    ShelfScreen(container, { id, chapter, offset ->
                                        check(chapter == -1 && offset == 0); opened = id
                                    }, {}, { _, _ -> }, onOpenGroup = { openedGroup = it }, onPickFiles = { picks++ })
                                }
                            }
                        }
                    }
                }
                await("Shelf header missing") { find(label(R.string.shelf_my_library)) != null && find("Resume fixture") != null }
                runner.waitForIdleSync()
            }
            for (theme in ReaderTheme.entries) {
                render(theme)
                capture(theme.name.lowercase())
                check(visible().count { it.text?.toString() == "Resume fixture" } >= 2) { "Resume book disappeared from shelf" }
                click(label(R.string.shelf_resume_action)); check(opened == recent)
                click(label(R.string.shelf_add_actions))
                await("Add menu did not expand") { find(label(R.string.shelf_new_book)) != null }
                capture("${theme.name.lowercase()}-add")
                runner.runOnMainSync { activity.onBackPressedDispatcher.onBackPressed() }
                await("Back did not collapse add menu") { find(label(R.string.shelf_new_book)) == null }
            }
            runBlocking { container.repo.updateProgress(recent, 0, 0, 0f) }
            render(ReaderTheme.PAPER)
            await("Under-one-percent progress absent") { find(label(R.string.progress_under_one)) != null }
            await("Unread zero progress absent") { find(context.getString(R.string.shelf_chapter_progress, 1, 0)) != null }
            capture("paper-zero")
            val progressNode = visible().firstOrNull { it.rangeInfo?.current == 0f } ?: error("Zero progress indicator missing")
            val bounds = android.graphics.Rect().also(progressNode::getBoundsInScreen)
            val frame = runner.uiAutomation.takeScreenshot() ?: error("Zero progress screenshot missing")
            val x = bounds.left + bounds.width() * 4 / 5
            val y = bounds.centerY()
            val track = frame.getPixel(x, y)
            val background = frame.getPixel(x, y + (8 * activity.resources.displayMetrics.density).toInt())
            val difference = kotlin.math.abs(android.graphics.Color.red(track) - android.graphics.Color.red(background)) +
                kotlin.math.abs(android.graphics.Color.green(track) - android.graphics.Color.green(background)) +
                kotlin.math.abs(android.graphics.Color.blue(track) - android.graphics.Color.blue(background))
            frame.recycle()
            check(difference > 16) { "Zero progress track is invisible" }
            val titleBounds = android.graphics.Rect().also(find(label(R.string.shelf_my_library))!!::getBoundsInScreen)
            val countText = context.resources.getQuantityString(R.plurals.shelf_home_book_count, 12, 12)
            val countBounds = android.graphics.Rect().also(find(countText)!!::getBoundsInScreen)
            check(kotlin.math.abs(titleBounds.centerY() - countBounds.centerY()) < 12) { "Book count uses a separate row" }
            runBlocking { container.repo.updateProgress(recent, 0, 100, .83f) }
            runner.runOnMainSync { container.library.refresh() }
            await("Updated progress absent") { find("83%") != null }
            capture("paper-eighty-three")
            click(label(R.string.shelf_filter_unread))
            check(find(label(R.string.shelf_resume_action)) != null) { "Filter hid resume card" }
            click(label(R.string.shelf_filter_all))
            click(label(R.string.action_sort)); click(label(R.string.shelf_sort_title))
            check(container.library.sort == ShelfSort.TITLE)
            click(label(R.string.action_sort)); click(label(R.string.manual_order))
            await("Manual order did not open") { find(label(R.string.pin_book)) != null }
            fun rect(title: String) = android.graphics.Rect().also(
                visible().first { it.text?.toString() == title }::getBoundsInScreen)
            fun drag(start: String, end: String) {
                val first = rect(start)
                val last = rect(end)
                val down = SystemClock.uptimeMillis()
                fun touch(action: Int, t: Float) {
                    val x = first.exactCenterX() + (last.exactCenterX() - first.exactCenterX()) * t
                    val y = first.top + (last.top - first.top) * t - first.width() * .65f
                    val event = android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try { check(runner.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
                }
                touch(android.view.MotionEvent.ACTION_DOWN, 0f)
                Thread.sleep(750)
                repeat(14) { step ->
                    touch(android.view.MotionEvent.ACTION_MOVE, (step + 1) / 14f)
                    Thread.sleep(40)
                }
                touch(android.view.MotionEvent.ACTION_UP, 1f)
                Thread.sleep(600)
            }
            capture("order-grid")
            check(kotlin.math.abs(rect("Group 0").top - rect("Group 2").top) <= 3 &&
                rect("Group 3").top > rect("Group 2").bottom)
            drag("Group 0", "Group 4")
            check(rect("Group 0").top > rect("Group 1").top)
            click("Group 3")
            await("Grouped books missing") { visible().any { it.text?.toString() == "Cover 3-2" } }
            capture("order-members")
            drag("Cover 3-0", "Cover 3-2")
            check(rect("Cover 3-0").left > rect("Cover 3-2").left)
            click(label(R.string.action_back))
            val topPin = visible().filter { it.contentDescription?.toString() == label(R.string.pin_book) }
                .minBy { android.graphics.Rect().also(it::getBoundsInScreen).let { r -> r.top * 10000 + r.left } }
            check(topPin.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await("Pin did not apply") { find(label(R.string.unpin_book)) != null }
            click(label(R.string.layout_save))
            await("Group or child order not saved") {
                val rows = shelfEntries(container.library.books, container.library.groups, container.library.sort)
                container.library.sort == ShelfSort.CUSTOM && rows.first().pinned &&
                    rows.first { it.title == "Group 3" }.books.map { it.title } == listOf("Cover 3-1", "Cover 3-2", "Cover 3-0") &&
                    rows.indexOfFirst { it.title == "Group 0" } > rows.indexOfFirst { it.title == "Group 3" }
            }
            click(label(R.string.action_sort)); click(label(R.string.manual_order))
            click(label(R.string.order_reset)); click(label(R.string.action_cancel))
            check(container.library.groups.any { it.sortOrder < 0 })
            click(label(R.string.shelf_toggle_view)); check(container.library.view == ShelfView.LIST)
            click(label(R.string.shelf_add_actions)); click(label(R.string.shelf_new_book))
            await("New book dialog missing") { find(label(R.string.action_cancel)) != null }
            click(label(R.string.action_cancel))
            click(label(R.string.shelf_add_actions)); click(label(R.string.shelf_add_import_title)); check(picks == 1)
            render(ReaderTheme.PAPER, large = true); capture("large-font")
            // Show every group size together to inspect layout and theme colors.
            val members = runBlocking { container.repo.books(ShelfSort.TITLE) }
            for (theme in ReaderTheme.entries) {
                val p = when (theme) {
                    ReaderTheme.MIST -> InkMist
                    ReaderTheme.PAPER -> InkPaper
                    ReaderTheme.GREEN -> InkGreen
                    ReaderTheme.INK -> InkDark
                    ReaderTheme.NIGHT -> InkNight
                }
                val bg = groupCoverBackground(p)
                check(bg != androidx.compose.ui.graphics.Color.White && bg != p.background && bg != p.surface) {
                    "GroupCover background must adapt to theme $theme"
                }
                runner.runOnMainSync {
                    activity.setContent { InkTheme(readerTheme = theme) {
                        Column(Modifier.fillMaxSize().background(LocalInkPalette.current.background).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            for (sizes in listOf(listOf(0, 1), listOf(2, 3), listOf(4))) {
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    sizes.forEach { size ->
                                        GroupCover(members.take(size), Modifier.width(130.dp).height(180.dp))
                                    }
                                }
                            }
                        }
                    } }
                }
                capture("${theme.name.lowercase()}-groups")
            }
            return "PASS shelf resume and duplicate visibility, all five themes, add/back/new/import, sorting, view switch, filters, large text, group previews 0..4"
        } finally {
            runner.runOnMainSync { activity.setContent { InkRoot() }; container.scope.cancel() }
            runner.waitForIdleSync(); container.repo.db.close()
        }
    }
}
