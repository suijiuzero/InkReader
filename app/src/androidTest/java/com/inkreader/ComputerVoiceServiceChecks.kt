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
import com.inkreader.tts.ComputerVoiceClient
import com.inkreader.tts.ThreeEngine
import com.inkreader.tts.ThreeVoiceChoice
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Runs the real playback service against a disposable repository, never the user's library. */
object ComputerVoiceServiceChecks {
    fun run(runner: Instrumentation, listeningPage: Boolean = false, screenshots: Boolean = false, dark: Boolean = false, voiceSettingsOnly: Boolean = false) {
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
                    container.repo.saveChapterText(first, "　　海雾散去的时候，我第一次看见了那座灯塔。\n窗台上搁着一封没有封口的信。潮风翻动信纸，像有人在很轻地叩门。\n  我拾起那张纸，等墨迹在晨光里一点点变得清楚。\n\t远处，一只小船慢慢驶过蓝色的水面。")
                }
                val secondTitle = if (listeningPage) "第二章 · 潮声里的远航" else "第二章"
                val secondId = container.repo.addEmptyChapter(id, secondTitle)
                val second = container.repo.chapters(id).first { it.id == secondId }
                val passages = listOf(
                    "天刚亮时，码头的铁链已经在潮水里发出轻响。我沿着青石小路走向岸边，昨夜那场雨让一切都像刚刚洗过。",
                    "远山隐没在薄雾中，海面只露出很窄的一线晨光。渔人把帆一面面升起，没有谁急着说话。",
                    "那封信仍在外套口袋里。我隔着布料摸到折痕，忽然想起灯塔门前的约定。",
                    "堤岸尽头停着一艘旧渡船。木板被风浪磨去了原有的颜色，却依然稳稳地托住来往的人。",
                    "一群海鸟追着船尾掠过，翅膀几乎碰到水面。它们在空中转了一圈，又消失在远处的光里。",
                    "我们把行李放在靠窗的位置。窗外的村落渐渐缩成一串灰白色的屋顶，像被海水轻轻推远。",
                    "时间在航行中仿佛变慢了。有人靠着座椅打盹，有人翻阅带来的旧书，只有海浪还在不知疲倦地响着。",
                    "到了正午，雾气终于散尽。地平线上出现一座熟悉的小岛，山坡上隐约可见白色的石屋。",
                    "我想起一个关于归途的故事。故事没有写下结尾，或许是因为每个人都要亲自去寻找自己的答案。",
                    "船长从驾驶室里探出身来，告诉我们再过一会儿就能靠岸。甲板上的人纷纷站起，整理好随身的东西。",
                    "一束阳光越过栏杆，落在摊开的信纸上。那些字迹本来有些模糊，此刻却一点一点重新清晰起来。",
                    "岸边传来钟声，海风送来了雨后泥土的气息。我们在陌生的码头相视一笑，继续向前走去。"
                )
                container.repo.saveChapterText(second, if (listeningPage) passages.mapIndexed { i, paragraph ->
                    val indent = when (i % 4) { 0 -> "　　"; 1 -> ""; 2 -> "  "; else -> "\t" }
                    indent + paragraph
                }.joinToString("\n")
                    else (1..20).joinToString("\n") { "$it$sentence" })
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
                val lastSentence = TtsBus.state.value.sentenceStart
                command(TtsService.ACTION_PREV)
                await("Paused skip didn't publish") { TtsBus.state.value.let { !it.playing && it.sentenceStart < lastSentence } }
                command(TtsService.ACTION_NEXT)
                await("Paused skip didn't return") { TtsBus.state.value.let { !it.playing && it.sentenceStart == lastSentence } }
                fun find(label: String): android.view.accessibility.AccessibilityNodeInfo? {
                    if (android.os.Build.VERSION.SDK_INT >= 33) runner.uiAutomation.clearCache()
                    fun match(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                        if (node == null) return null
                        if (node.isVisibleToUser && (node.text?.toString()?.trimStart()?.startsWith(label.trimStart()) == true ||
                            node.contentDescription?.toString() == label)) return node
                        for (index in node.childCount - 1 downTo 0) match(node.getChild(index))?.let { return it }
                        return null
                    }
                    return match(runner.uiAutomation.rootInActiveWindow)
                }
                fun bounds(label: String): android.graphics.Rect {
                    var node: android.view.accessibility.AccessibilityNodeInfo? = null
                    await("Missing bounds for $label") { find(label).also { node = it } != null }
                    return android.graphics.Rect().also { node!!.getBoundsInScreen(it) }
                }
                fun touch(vararg coordinates: Int, swipe: Boolean = false) {
                    val action = if (swipe) "swipe" else "tap"
                    ParcelFileDescriptor.AutoCloseInputStream(runner.uiAutomation.executeShellCommand(
                        "input $action " + coordinates.joinToString(" ")
                    )).use { it.readBytes() }
                    Thread.sleep(400)
                }
                fun expectPanel(visible: Boolean) {
                    await("Panel visibility $visible") {
                        find("小说正文")?.stateDescription?.toString() ==
                            if (visible) "播放面板已显示" else "播放面板已隐藏"
                    }
                    await("Progress visibility $visible") { (find("章节进度") != null) == visible }
                    check(find("收起听书") != null && find("更多") != null) { "Header must remain available" }
                }
                fun tap(label: String) {
                    await("Missing $label") {
                        var node = find(label)
                        while (node != null && !node.isClickable) node = node.parent
                        node?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true
                    }
                    Thread.sleep(450)
                }
                fun expectToolbar() {
                    val labels = listOf("目录", "定时关闭", "语速与音调", "音色设置", "边听边读")
                    val boxes = labels.map(::bounds)
                    val minTouch = (48 * target.resources.displayMetrics.density).toInt() - 2
                    check(boxes.all { it.width() >= minTouch && it.height() >= minTouch }) { "Toolbar hit targets smaller than 48dp: $boxes" }
                    check(boxes.maxOf { it.centerY() } - boxes.minOf { it.centerY() } <= 2) { "Toolbar wrapped vertically: $boxes" }
                    val steps = boxes.zipWithNext { a, b -> b.centerX() - a.centerX() }
                    check(steps.all { it > 0 } && steps.maxOrNull()!! - steps.minOrNull()!! <= 2) { "Toolbar not evenly spaced: $boxes" }
                }
                fun touchTool(label: String) {
                    val b = bounds(label)
                    touch(b.centerX(), b.centerY())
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
                if (voiceSettingsOnly) {
                    // This check changes app voice preferences transiently, never on a real/personal phone.
                    check(android.os.Build.HARDWARE.contains("ranchu") || android.os.Build.HARDWARE.contains("goldfish") ||
                        android.os.Build.FINGERPRINT.startsWith("generic")) { "Disposable emulator required" }
                    val client = ComputerVoiceClient(target)
                    val oldChoice = client.threeChoice
                    val oldEnabled = client.enabled
                    var modelLineGeometry = false
                    var narratorLineGeometry = false
                    try {
                        client.threeChoice = ThreeVoiceChoice()
                        client.enabled = false
                        touchTool("音色设置")
                        await("Missing offline Qwen checkbox") { find("Qwen 模型") != null }
                        await("Missing offline CosyVoice checkbox") { find("CosyVoice 模型") != null }
                        val minTouch = (48 * target.resources.displayMetrics.density).toInt() - 2
                        check(listOf("Qwen 模型", "CosyVoice 模型", "Qwen 人物音色", "CosyVoice 人物音色").all {
                            bounds(it).height() >= minTouch
                        })
                        // Android exposes per-character geometry on supported Compose/accessibility versions.
                        // A complete semantic label alone does not prove that the word rendered on one line.
                        fun checkCosyLine(label: String): Boolean {
                            val node = find(label) ?: return false
                            val displayed = node.text?.toString().orEmpty()
                            val start = displayed.indexOf("CosyVoice")
                            if (start < 0) return false
                            val key = android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
                            val args = Bundle().apply {
                                putInt(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, start)
                                putInt(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, "CosyVoice".length)
                            }
                            if (!node.refreshWithExtraData(key, args)) return false
                            val letters = node.extras.getParcelableArray(key)?.mapNotNull { it as? android.graphics.RectF }.orEmpty()
                            if (letters.size != "CosyVoice".length) return false
                            val maxHeight = letters.maxOf { it.height() }
                            check(letters.all { it.width() > 0f && it.height() > 0f }) { "Clipped CosyVoice glyph" }
                            check(letters.maxOf { it.centerY() } - letters.minOf { it.centerY() } <= maxHeight * .7f) {
                                "CosyVoice wrapped onto multiple lines"
                            }
                            return true
                        }
                        modelLineGeometry = checkCosyLine("CosyVoice 模型")
                        tap("Qwen 人物音色")
                        await("Qwen character timbre subpanel missing") { find("返回音色设置") != null }
                        check(!client.threeChoice.needsPreparation) { "Timbre arrow toggled model unexpectedly" }
                        tap("返回音色设置")
                        await("Model settings did not restore") { find("Qwen 模型") != null }
                        tap("CosyVoice 人物音色")
                        await("Cosy character timbre subpanel missing") { find("返回音色设置") != null }
                        check(!client.threeChoice.needsPreparation)
                        ParcelFileDescriptor.AutoCloseInputStream(runner.uiAutomation.executeShellCommand("input keyevent 4")).use { it.readBytes() }
                        await("System back did not restore settings") { find("Qwen 模型") != null && find("返回音色设置") == null }
                        tap("Qwen 模型")
                        check(client.threeChoice.engines == setOf(ThreeEngine.QWEN))
                        tap("CosyVoice 模型")
                        check(client.threeChoice.engines == ThreeEngine.entries.toSet())
                        check(client.threeChoice.narrator == ThreeEngine.COSY)
                        narratorLineGeometry = checkCosyLine("CosyVoice 旁白")
                        tap("Qwen 旁白音色")
                        await("Qwen narrator subpanel missing") { find("返回音色设置") != null }
                        check(client.threeChoice.narrator == ThreeEngine.COSY) { "Narrator arrow changed active narrator" }
                        tap("返回音色设置")
                        tap("CosyVoice 旁白音色")
                        await("Cosy narrator subpanel missing") { find("返回音色设置") != null }
                        check(client.threeChoice.narrator == ThreeEngine.COSY)
                        tap("返回音色设置")
                        tap("Qwen 旁白")
                        check(client.threeChoice.narrator == ThreeEngine.QWEN)
                        capture("voices-inline-dual")
                        tap(target.getString(R.string.action_close))
                        touchTool("边听边读")
                        command(TtsService.ACTION_STOP)
                        await("Could not stop sample playback") { !TtsBus.state.value.active }
                        val label = target.getString(R.string.reader_read_aloud)
                        Thread.sleep(500)
                        if (find(label) == null) {
                            val metrics = target.resources.displayMetrics
                            touch(metrics.widthPixels / 2, metrics.heightPixels / 2)
                        }
                        val control = bounds(label)
                        touch(control.centerX(), control.centerY(), control.centerX(), control.centerY(), 800, swipe = true)
                        await("Missing reader-sheet Qwen") { find("Qwen 模型") != null }
                        await("Missing reader-sheet CosyVoice") { find("CosyVoice 模型") != null }
                        await("Missing reader-sheet start button") { find(target.getString(R.string.sheets_tts_start)) != null }
                        check(!TtsBus.state.value.active) { "Opening initial read-aloud settings must not start playback" }
                        check(client.threeChoice.narrator == ThreeEngine.QWEN)
                        tap("CosyVoice 人物音色")
                        await("Reader timbre subpanel missing") { find("返回音色设置") != null }
                        check(client.threeChoice.engines == ThreeEngine.entries.toSet())
                        capture("reader-timbre-subpanel")
                        tap("返回音色设置")
                        capture("reader-voices-inline")
                        tap("Qwen 模型")
                        check(client.threeChoice.engines == setOf(ThreeEngine.COSY))
                        tap("CosyVoice 模型")
                        check(!client.threeChoice.needsPreparation)
                        tap(target.getString(R.string.action_close))
                    } finally {
                        client.threeChoice = oldChoice
                        client.enabled = oldEnabled
                    }
                    output.putString("stream", "PASS: offline model checkboxes and independent timbre arrows, 48dp minimum, subpanel top/system back, persistent dual/individual settings, narrator selection, reader/listening entry, paused/initial settings without autoplay, unselect returns to single; CosyVoice glyph-line geometry model=$modelLineGeometry narrator=$narratorLineGeometry (false = unavailable from accessibility)")
                    runner.finish(Activity.RESULT_OK, output)
                    return
                }
                tap("更多")
                tap("听书背景")
                tap("暮海")
                check(paperPrefs.getString("paper", null) == "SEA")
                runner.runOnMainSync { TtsService.seek(target, bookId, 0, 32) }
                await("Seek back failed") { TtsBus.state.value.chapterProgress < .85f }
                capture("player")
                expectPanel(true)
                expectToolbar()
                val initialText = bounds("窗台上搁着一封")
                val originalViewport = bounds("小说正文")
                touch(initialText.centerX(), initialText.centerY())
                expectPanel(false)
                val expandedViewport = bounds("小说正文")
                check(expandedViewport.width() > originalViewport.width() || expandedViewport.height() > originalViewport.height()) {
                    "Transcript did not expand with controls hidden"
                }
                capture("hidden")
                val expandedText = bounds("窗台上搁着一封")
                touch(expandedText.centerX(), expandedText.centerY())
                expectPanel(true)
                tap("更多")
                capture("preferences")
                tap("听书背景")
                capture("backgrounds")
                tap("跟随主题")
                expectToolbar()
                touchTool("定时关闭")
                tap("本章结束")
                await("Sleep preference did not apply") { TtsBus.state.value.sleepMode == SleepMode.CHAPTER_END }
                await("Timer active state not exposed by toolbar") { find("定时关闭")?.stateDescription?.toString() == "本章结束" }
                touchTool("语速与音调")
                capture("speed")
                tap(target.getString(R.string.action_close))
                touchTool("音色设置")
                capture("voices")
                tap(target.getString(R.string.action_close))
                touchTool("目录")
                capture("contents")
                tap(target.getString(R.string.action_close))
                expectToolbar()

                tap("下一章")
                await("Chapter change failed") { TtsBus.state.value.chapterIndex == 1 }
                check(!TtsBus.state.value.playing)
                val viewport = bounds("小说正文")
                val tapX = viewport.centerX()
                val tapY = viewport.centerY()
                touch(tapX, tapY, tapX, tapY, 900, swipe = true)
                expectPanel(true)
                touch(tapX, tapY)
                expectPanel(false)
                fun currentParagraphVisible(): Boolean {
                    val current = TtsBus.state.value
                    val offset = current.sentenceStart.coerceAtLeast(0)
                    val text = current.body.substring(current.body.lastIndexOf('\n', (offset - 1).coerceAtLeast(0)) + 1).takeWhile { it != '\n' }
                    return find(text.trimStart()) != null
                }
                val rawFirst = TtsBus.state.value.body.lineSequence().first()
                check(rawFirst.startsWith("　　"))
                check(find("天刚亮时")?.text?.toString() == rawFirst) { "Original first-line indent was changed by display" }
                val rawSecond = TtsBus.state.value.body.lineSequence().drop(1).first()
                check(!rawSecond.first().isWhitespace())
                check(find("远山隐没")?.text?.toString() == rawSecond) { "Unindented paragraph was altered" }
                val pausedOffset = TtsBus.state.value.sentenceStart
                val beforeScroll = bounds("天刚亮时")
                fun browseForward() {
                    val area = bounds("小说正文")
                    touch(area.centerX(), area.top + area.height() * 3 / 4,
                        area.centerX(), area.top + area.height() / 4, 450, swipe = true)
                }
                fun browseBack() {
                    val area = bounds("小说正文")
                    touch(area.centerX(), area.top + area.height() / 4,
                        area.centerX(), area.top + area.height() * 3 / 4, 450, swipe = true)
                }
                fun selectedParagraph(): String {
                    var result: String? = null
                    val paragraphs = TtsBus.state.value.body.lineSequence().filter { it.isNotBlank() }.toList()
                    fun textIn(node: android.view.accessibility.AccessibilityNodeInfo?): String? {
                        if (node == null) return null
                        val text = node.text?.toString()
                        if (!text.isNullOrBlank()) paragraphs.firstOrNull { it == text }?.let { return it }
                        for (i in 0 until node.childCount) textIn(node.getChild(i))?.let { return it }
                        return null
                    }
                    await("No preview paragraph frame") {
                        result = textIn(find("定位段落"))
                        result != null && find("从此处播放") != null
                    }
                    check(find("返回朗读") == null) { "Unexpected return overlay" }
                    return result!!
                }
                fun spokenOffset(paragraph: String): Int =
                    TtsBus.state.value.body.indexOf(paragraph) + paragraph.indexOfFirst { !it.isWhitespace() }
                fun waitForFollow() {
                    await("Three-second idle follow did not restore", 7500L) { find("从此处播放") == null && find("定位段落") == null }
                    await("Returned viewport does not contain the actual narration cursor", 7500L) { currentParagraphVisible() }
                }
                browseForward()
                expectPanel(false)
                val firstAfterScroll = find("天刚亮时")
                val afterScroll = android.graphics.Rect().also { firstAfterScroll?.getBoundsInScreen(it) }
                check(firstAfterScroll == null || afterScroll.top < beforeScroll.top) { "Swiping should scroll, not toggle or snap back" }
                val forwardOffset = spokenOffset(selectedParagraph())
                check(forwardOffset > pausedOffset)
                Thread.sleep(900)
                check(find("从此处播放") != null) { "Returned before three seconds of idle time" }
                browseBack()
                expectPanel(false)
                val backwardOffset = spokenOffset(selectedParagraph())
                check(backwardOffset < forwardOffset) { "Downward drag did not move the preview backwards" }
                Thread.sleep(1350)
                check(find("从此处播放") != null) { "Repeated swipe did not restart the idle timeout" }
                check(TtsBus.state.value.sentenceStart == pausedOffset && !TtsBus.state.value.playing)
                waitForFollow()
                check(TtsBus.state.value.sentenceStart == pausedOffset && !TtsBus.state.value.playing) { "Idle return must not change saved cursor or resume paused playback" }

                browseForward()
                val selected = selectedParagraph()
                val selectedOffset = spokenOffset(selected)
                check(selectedOffset > pausedOffset) { "Preview target must be away from playing position" }
                capture("browse-hidden")
                val previewButton = bounds("从此处播放")
                touch(previewButton.centerX(), previewButton.centerY())
                await("Selected paragraph did not seek and resume") {
                    TtsBus.state.value.let { it.playing && selectedOffset in it.sentenceStart..it.sentenceEnd }
                }
                await("Follow did not restore on preview play") { find("从此处播放") == null && find("定位段落") == null }
                expectPanel(false)
                browseForward()
                selectedParagraph()
                check(TtsBus.state.value.active && TtsBus.state.value.playing) { "Manual browsing interrupted playback" }
                waitForFollow()
                // Real Android synthesis callbacks can advance while previewing;
                // after timeout the current (not the old) sentence is followed.
                await("Narration did not advance after manual browse", 16000L) {
                    TtsBus.state.value.playing && TtsBus.state.value.sentenceStart > selectedOffset
                }
                await("Latest spoken paragraph was not followed") { currentParagraphVisible() }
                expectPanel(false)
                val hiddenViewport = bounds("小说正文")
                touch(hiddenViewport.centerX(), hiddenViewport.centerY())
                expectPanel(true)
                check(TtsBus.state.value.active && TtsBus.state.value.playing) { "Showing controls interrupted playback" }
                tap("暂停播放")
                await("Pause failed after restoring controls") { !TtsBus.state.value.playing }
                val beforeVisibleBrowse = TtsBus.state.value.sentenceStart
                browseForward()
                selectedParagraph()
                expectPanel(true)
                capture("browse-visible")
                // A stationary held finger is still interaction, even when
                // the gesture outlasts the return interval.
                val heldArea = bounds("小说正文")
                touch(heldArea.centerX(), heldArea.centerY(), heldArea.centerX(), heldArea.centerY(), 3400, swipe = true)
                check(find("从此处播放") != null) { "Auto-follow returned while finger was still held" }
                expectPanel(true)
                waitForFollow()
                check(TtsBus.state.value.sentenceStart == beforeVisibleBrowse)
                browseForward()
                selectedParagraph()
                tap("收起听书")
                tap("打开听书页")
                expectPanel(true)
                check(find("从此处播放") == null && find("定位段落") == null) { "Reopened listening page restored transient browse state" }
                check(TtsBus.state.value.sentenceStart == beforeVisibleBrowse && !TtsBus.state.value.playing)
                await("Reopened page did not follow actual cursor") { currentParagraphVisible() }

                val visibleViewport = bounds("小说正文")
                touch(visibleViewport.centerX(), visibleViewport.centerY())
                expectPanel(false)
                runner.runOnMainSync { TtsService.seek(target, bookId, 1, 350) }
                await("Hidden transcript seek failed") { TtsBus.state.value.chapterProgress > .1f }
                await("Current transcript did not follow seek") { currentParagraphVisible() }
                tap("小说正文")
                expectPanel(true)
                expectToolbar()
                touchTool("边听边读")
                tap("继续播放")
                await("Resume failed") { TtsBus.state.value.playing }
                command(TtsService.ACTION_PAUSE)
                await("Pause before edit failed") { !TtsBus.state.value.playing }
                val old = runBlocking { container.repo.chapters(bookId).last() }
                runBlocking { container.repo.moveChapter(bookId, old.id, -1) }
                await("Paused playback not remapped") {
                    TtsBus.state.value.let { it.active && !it.playing && it.chapterIndex == 0 && it.chapterTitle == old.title }
                }
                runBlocking {
                    container.repo.updateProgress(bookId, 1, 0, .95f, expected = old)
                    check(container.repo.book(bookId)?.lastChapterIndex == 0)
                    container.repo.deleteBook(bookId)
                }
                await("Deleted book remained active") { !TtsBus.state.value.active }
                output.putString("stream", "PASS: paused skip, reorder, stale progress, deletion, flat five-icon equal 48dp toolbar, direct tools, active timer, original indentation, 3s idle, preview seek+play, reopen and playback cursor")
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
