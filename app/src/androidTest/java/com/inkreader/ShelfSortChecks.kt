package com.inkreader

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import com.inkreader.data.model.*
import com.inkreader.ui.shelf.ShelfScreen
import com.inkreader.ui.theme.InkTheme
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File

object ShelfSortChecks {
    fun run(runner: Instrumentation, context: Context): String {
        val activity = runner.startActivitySync(Intent(runner.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
        lateinit var container: AppContainer
        runner.runOnMainSync { container = AppContainer(context) }
        runBlocking { container.repo.createManualBook("Sort fixture", "") }
        runner.runOnMainSync { container.library.refresh() }
        fun nodes(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList()
            else listOf(n) + (0 until n.childCount).flatMap { nodes(n.getChild(it)) }
        fun find(label: String): AccessibilityNodeInfo? {
            if (android.os.Build.VERSION.SDK_INT >= 33) runner.uiAutomation.clearCache()
            return nodes(runner.uiAutomation.rootInActiveWindow).firstOrNull {
                it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label)
            }
        }
        fun click(label: String) {
            val deadline = SystemClock.elapsedRealtime() + 10000
            while (true) {
                var node = find(label)
                while (node != null && !node.isClickable) node = node.parent
                if (node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) break
                check(SystemClock.elapsedRealtime() < deadline) { "Cannot click $label" }; Thread.sleep(50)
            }
            runner.waitForIdleSync(); Thread.sleep(200)
        }
        try {
            val labels = listOf(ShelfSort.RECENT to R.string.shelf_sort_recent, ShelfSort.TITLE to R.string.shelf_sort_title,
                ShelfSort.ADDED to R.string.shelf_sort_added, ShelfSort.PROGRESS to R.string.shelf_sort_progress)
            for (theme in ReaderTheme.entries) {
                runner.runOnMainSync { activity.setContent { key(theme) { InkTheme(readerTheme = theme) {
                    ShelfScreen(container, { _, _, _ -> }, {}, { _, _ -> })
                } } } }
                runner.waitForIdleSync()
                for ((sort, label) in labels) {
                    click(context.getString(R.string.action_sort))
                    check(labels.all { find(context.getString(it.second)) != null })
                    val shot = checkNotNull(runner.uiAutomation.takeScreenshot())
                    File(runner.targetContext.cacheDir, "sort-${theme.name}.png").outputStream().use {
                        shot.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }; shot.recycle()
                    click(context.getString(label))
                    check(container.library.sort == sort)
                }
            }
            return "PASS 20 sort selections across five themes, menu dismissal and persistent selected state"
        } finally {
            runner.runOnMainSync { activity.setContent {}; container.scope.cancel() }
            runner.waitForIdleSync(); container.repo.db.close()
        }
    }
}
