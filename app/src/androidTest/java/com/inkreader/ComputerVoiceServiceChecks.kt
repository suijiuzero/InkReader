package com.inkreader

import android.app.Activity
import android.app.Instrumentation
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import com.inkreader.tts.SleepMode
import com.inkreader.tts.TtsBus
import com.inkreader.tts.TtsService
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Runs the real playback service against a disposable repository, never the user's library. */
object ComputerVoiceServiceChecks {
    fun run(runner: Instrumentation, listeningPage: Boolean = false, screenshots: Boolean = false, dark: Boolean = false) {
        val target = runner.targetContext
        runner.runOnMainSync { }
        val app = target.applicationContext as InkApp
        val original = app.container
        val field = InkApp::class.java.getDeclaredField("container").apply { isAccessible = true }
        val root = File(target.cacheDir, "voice-service-${UUID.randomUUID()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("audit_service_$name", mode)
            override fun getDatabasePath(name: String) = File(root, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) = SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
                SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        }
        if (listeningPage) isolated.getSharedPreferences("ink_prefs", 0).edit().putString("theme", if (dark) "INK" else "MIST").commit()
        val container = AppContainer(isolated)
        var activity: Activity? = null
        val output = Bundle()
        val paperPrefs = target.getSharedPreferences("listening", 0)
        val originalPaper = paperPrefs.getString("paper", null)
        if (listeningPage) paperPrefs.edit().putString("paper", "AUTO").commit()
        try {
            runner.runOnMainSync { field.set(app, container) }
            val bookId = runBlocking {
                val id = container.repo.createManualBook(if (listeningPage) "灯塔来信" else "语音服务隔离测试", "")
                val first = container.repo.chapters(id).single()
                val sentence = "这是独立的测试内容，用于验证晓晓语音的暂停、继续、跳句以及电脑断线后的自动回退。"
                container.repo.saveChapterText(first, (1..20).joinToString("\n") { "$it$sentence" })
                if (listeningPage) {
                    container.repo.renameChapter(first.id, "海雾散去的时候")
                    container.repo.saveChapterText(first, "海雾散去的时候，我第一次看见了那座灯塔。\n窗台上搁着一封没有封口的信。潮风翻动信纸，像有人在很轻地叩门。\n我拾起那张纸，等墨迹在晨光里一点点变得清楚。\n远处，一只小船慢慢驶过蓝色的水面。")
                }
                val secondId = container.repo.addEmptyChapter(id, "第二章")
                val second = container.repo.chapters(id).first { it.id == secondId }
                container.repo.saveChapterText(second, (1..20).joinToString("\n") { "$it$sentence" })
                id
            }
            val activityRef = AtomicReference<Activity?>(null)
            val callbacks = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(value: Activity, state: Bundle?) { if (value is MainActivity) activityRef.set(value) }
                override fun onActivityStarted(value: Activity) = Unit
                override fun onActivityResumed(value: Activity) = Unit
                override fun onActivityPaused(value: Activity) = Unit
                override fun onActivityStopped(value: Activity) = Unit
                override fun onActivitySaveInstanceState(value: Activity, state: Bundle) = Unit
                override fun onActivityDestroyed(value: Activity) = Unit
            }
            runner.runOnMainSync { app.registerActivityLifecycleCallbacks(callbacks) }
            try {
                ParcelFileDescriptor.AutoCloseInputStream(runner.uiAutomation.executeShellCommand(
                    "am start --user 0 -f 0x10008000 -n ${target.packageName}/.MainActivity"
                )).use { it.readBytes() }
                val deadline = SystemClock.elapsedRealtime() + if (listeningPage) 20000 else 5000
                while (activityRef.get() == null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(40)
                activity = activityRef.get() ?: error("Test activity launch blocked")
            } finally { runner.runOnMainSync { app.unregisterActivityLifecycleCallbacks(callbacks) } }
            fun command(action: String) = runner.runOnMainSync { TtsService.send(target, action) }
            fun start(chapter: Int) = runner.runOnMainSync { TtsService.startReading(target, bookId, chapter, 0, SleepMode.OFF) }
            fun await(message: String, timeout: Long = 25000, condition: () -> Boolean) {
                val end = SystemClock.elapsedRealtime() + timeout
                while (!condition()) {
                    check(SystemClock.elapsedRealtime() < end) { message }
                    Thread.sleep(80)
                }
            }
            start(0)
            if (listeningPage) {
                await("No chapter") { TtsBus.state.value.active }
                command(TtsService.ACTION_PAUSE)
                await("Not paused") { !TtsBus.state.value.playing }
                runner.runOnMainSync { TtsService.seek(target, bookId, 0, Int.MAX_VALUE) }
                await("Seek failed") { TtsBus.state.value.let { it.body.isNotBlank() && it.sentenceEnd >= it.body.trimEnd().lastIndex } }
                fun tap(label: String) {
                    await("Missing $label") {
                        if (android.os.Build.VERSION.SDK_INT >= 33) runner.uiAutomation.clearCache()
                        val rootNode = runner.uiAutomation.rootInActiveWindow ?: return@await false
                        fun match(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                            if (node == null) return null
                            if (node.isVisibleToUser && (node.text?.toString()?.startsWith(label) == true ||
                                node.contentDescription?.toString() == label)) return node
                            for (index in node.childCount - 1 downTo 0) match(node.getChild(index))?.let { return it }
                            return null
                        }
                        var node = match(rootNode)
                        while (node != null && !node.isClickable) node = node.parent
                        node?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true
                    }
                    Thread.sleep(450)
                }
                fun capture(name: String) {
                    if (!screenshots) return
                    runner.waitForIdleSync()
                    Thread.sleep(240)
                    val image = checkNotNull(runner.uiAutomation.takeScreenshot()) { "Screenshot unavailable" }
                    try {
                        File(target.cacheDir, "listen-$name.png").outputStream().use {
                            check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally { image.recycle() }
                }
                tap("打开听书页")
                tap("更多")
                tap("听书背景")
                tap("暮海")
                check(paperPrefs.getString("paper", null) == "SEA")
                runner.runOnMainSync { TtsService.seek(target, bookId, 0, 32) }
                await("Seek back failed") { TtsBus.state.value.chapterProgress < .85f }
                capture("player")
                tap("更多")
                capture("preferences")
                tap("听书背景")
                capture("backgrounds")
                tap("跟随主题")
                tap("更多")
                tap("定时关闭")
                tap("本章结束")
                await("Sleep preference did not apply") { TtsBus.state.value.sleepMode == SleepMode.CHAPTER_END }
                tap("更多")
                tap("语速与音调")
                capture("speed")
                tap(target.getString(R.string.action_close))
                tap("更多")
                tap("音色设置")
                capture("voices")
                tap(target.getString(R.string.action_close))
                tap("目录")
                capture("contents")
                tap(target.getString(R.string.action_close))

                tap("下一章")
                await("Chapter change failed") { TtsBus.state.value.chapterIndex == 1 }
                check(!TtsBus.state.value.playing)
                tap("边听边读")
                tap("继续播放")
                await("Resume failed") { TtsBus.state.value.playing }
                command(TtsService.ACTION_STOP)
                await("Stop failed") { !TtsBus.state.value.active }
                output.putString("stream", "PASS: listening controls")
                runner.finish(Activity.RESULT_OK, output)
                return
            }
            await("Computer playback did not start") { TtsBus.state.value.let { it.active && it.computerVoice && it.playing && !it.buffering } }
            command(TtsService.ACTION_PAUSE)
            await("Pause failed") { !TtsBus.state.value.playing }
            val paused = TtsBus.state.value.sentenceStart
            Thread.sleep(1200)
            check(TtsBus.state.value.sentenceStart == paused)
            command(TtsService.ACTION_NEXT)
            command(TtsService.ACTION_RESUME)
            await("Skip or resume failed") { TtsBus.state.value.let { it.computerVoice && it.playing && !it.buffering && it.sentenceStart > paused } }
            command(TtsService.ACTION_PREV)
            await("Previous sentence failed") { TtsBus.state.value.let { it.computerVoice && !it.buffering && it.sentenceStart == paused } }
            start(1)
            await("Chapter switch failed") { TtsBus.state.value.let { it.chapterIndex == 1 && it.computerVoice && !it.buffering } }
            runner.sendStatus(0, Bundle().apply { putString("stream", "CONTROLS_PASS; WAIT_FOR_BRIDGE_OFF") })
            await("Did not fall back when computer disconnected", 60000) { TtsBus.state.value.let { it.active && !it.computerVoice && it.playing } }
            runner.sendStatus(0, Bundle().apply { putString("stream", "FALLBACK_PASS; WAIT_FOR_BRIDGE_ON") })
            // The test driver restarts the PC bridge before this new listening session.
            Thread.sleep(6500)
            start(0)
            await("Computer reconnect failed", 30000) { TtsBus.state.value.let { it.chapterIndex == 0 && it.computerVoice && !it.buffering } }
            command(TtsService.ACTION_STOP)
            await("Stop failed") { !TtsBus.state.value.active }
            output.putString("stream", "PASS: real service playback, pause stability, next/resume, previous, chapter switch, disconnect fallback, reconnect, stop; disposable library only")
            runner.finish(Activity.RESULT_OK, output)
        } catch (error: Throwable) {
            output.putString("stream", "FAIL: ${error.javaClass.simpleName}: ${error.message}")
            runner.finish(Activity.RESULT_CANCELED, output)
        } finally {
            runner.runOnMainSync {
                target.stopService(Intent(target, TtsService::class.java))
                activity?.finish()
            }
            runner.runOnMainSync { field.set(app, original) }
            if (listeningPage) paperPrefs.edit().putString("paper", originalPaper).commit()
            container.scope.cancel()
            container.repo.db.close()
            root.deleteRecursively()
        }
    }
}
