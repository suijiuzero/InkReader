package com.inkreader

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.key
import com.inkreader.data.model.PageAnimation
import com.inkreader.data.model.PageMode
import com.inkreader.data.model.ReaderPrefs
import com.inkreader.data.model.ReaderTheme
import com.inkreader.tts.*
import com.inkreader.ui.reader.ComputerVoiceSettings
import com.inkreader.ui.reader.ReaderScreen
import com.inkreader.ui.reader.ReaderSession
import com.inkreader.ui.theme.InkTheme
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID

/** Real device verification against synthetic disposable storage; existing user library is never read.
 * Only model and multi-voice enabled prefs are temporarily overridden, restored before finish.
 */
object VoicePagePlaybackChecks {
    fun run(runner: Instrumentation, punctuationOnly: Boolean = false) {
        val target = runner.targetContext
        // Instrumentation.onStart can run before Application.onCreate; wait for main initialization.
        runner.runOnMainSync { }
        val app = target.applicationContext as InkApp
        check(!TtsBus.state.value.active) { "User listening active; refuse test" }
        val original = app.container
        val field = InkApp::class.java.getDeclaredField("container").apply { isAccessible = true }
        val id = UUID.randomUUID().toString()
        val root = File(target.cacheDir, "audit-voice-page-$id").apply { mkdirs() }
        val isolationPrefix = "audit_page_voice_${id.take(8)}_"
        val prefNames = mutableSetOf<String>()
        val isolated = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                prefNames += isolationPrefix + name
                return super.getSharedPreferences(isolationPrefix + name, mode)
            }
            override fun getDatabasePath(name: String): File = File(root, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
                SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
                SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        }
        // Snapshot only keys that this check changes. No key, profile or book is printed.
        val raw = target.getSharedPreferences("computer_voice", Context.MODE_PRIVATE)
        val savedModel = raw.getString("model", null)
        val hadModel = raw.contains("model")
        val savedThree = raw.getBoolean("three_voice", false)
        val hadThree = raw.contains("three_voice")
        val client = ComputerVoiceClient(target)
        lateinit var container: AppContainer
        var containerCreated=false
        var activity: MainActivity? = null
        val passed = mutableListOf<String>()
        var result = Activity.RESULT_CANCELED
        var failure = ""
        fun main(action: () -> Unit) = runner.runOnMainSync(action)
        fun await(message: String, timeout: Long = 30000, predicate: () -> Boolean) {
            val end = SystemClock.elapsedRealtime() + timeout
            while (!predicate()) { check(SystemClock.elapsedRealtime() < end) { message }; Thread.sleep(60) }
        }
        fun activeSession(): ReaderSession? {
            var value: ReaderSession? = null
            main {
                val handler = container.readerKeyHandler
                value = handler?.javaClass?.declaredFields?.firstOrNull { it.type == ReaderSession::class.java }
                    ?.apply { isAccessible = true }?.get(handler) as? ReaderSession
            }
            return value
        }
        fun nodes(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (node == null) emptyList()
            else listOf(node) + (0 until node.childCount).flatMap { nodes(node.getChild(it)) }
        fun find(label: String): AccessibilityNodeInfo? {
            if (android.os.Build.VERSION.SDK_INT >= 33) runner.uiAutomation.clearCache()
            return nodes(runner.uiAutomation.rootInActiveWindow).firstOrNull {
                it.isVisibleToUser && (it.text?.toString() == label || it.contentDescription?.toString() == label)
            }
        }
        fun tap(label: String) {
            await("control missing: $label") {
                var n=find(label)
                while(n != null && !n.isClickable) n=n.parent
                n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
            Thread.sleep(300)
        }
        fun command(action: String) = main { TtsService.send(target, action) }
        try {
            check(client.paired && client.enabled && client.connect()!=null) {"Original paired PC unreachable"}
            main { container=AppContainer(isolated);containerCreated=true;field.set(app,container) }
            val body = if (punctuationOnly) "清晨，海风从窗外吹来，远方的灯塔亮起了温暖的灯光。……我们继续向前走。！？一路顺风。。”晨光照亮了安静的海岸，白色的帆船缓缓驶来。"
                else ("清晨的海风吹过木桥石阶与窗灯沿着河岸慢慢前行远处山影映入水中我们静静望着天空的云朵逐渐铺开"
                + "院子里的树叶轻轻摇动浅色鸟儿飞过山坡远方的灯光穿过薄雾").repeat(8)+"。"
            val book = runBlocking {
                val b=container.repo.createManualBook("AUDIT_GENERATED_PAGE_SPEECH","")
                val ch=container.repo.chapters(b).single()
                container.repo.saveChapterText(ch,body);b
            }
            if (punctuationOnly) {
                check(raw.edit().putString("model",ComputerVoiceModel.XIAOXIAO.wireName).putBoolean("three_voice",false).commit())
            }
            activity=runner.startActivitySync(Intent(target,MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity
            val act=checkNotNull(activity)
            if (punctuationOnly) {
                // Open the production listening page from the actual mini player.
                val chosen = "电脑 · 晓晓"
                val ranges = SentenceSplitter.split(body)
                check(ranges.count { r -> r.all { !body[it].isLetterOrDigit() } } >= 2)
                main { TtsService.startReading(act,book,0,0,SleepMode.OFF) }
                await("First Xiaoxiao audio did not start") {
                    TtsBus.state.value.let { it.active && it.playing && !it.buffering && it.computerVoice && it.actualVoiceLabel==chosen }
                }
                tap("打开听书页")
                await("Actual listening page did not open") { find("收起听书")!=null }
                // Verify the source remains the PC through every intervening unit.
                val expectedEnd = ranges.last().first
                val deadline = SystemClock.elapsedRealtime() + 35000
                var reachedLast = false
                while (SystemClock.elapsedRealtime() < deadline) {
                    val state = TtsBus.state.value
                    if (!state.active) break
                    check(state.computerVoice) { "Connection disappeared during punctuation" }
                    check(state.actualVoiceLabel.isEmpty() || state.actualVoiceLabel == chosen) { "Unexpected phone fallback" }
                    if (state.speechOffset >= expectedEnd && state.actualVoiceLabel == chosen) { reachedLast = true; break }
                    Thread.sleep(20)
                }
                check(reachedLast) { "Continuous PC playback after punctuation not observed" }
                check(client.connect()!=null && client.paired)
                passed+="production listening page: continuous real computer Xiaoxiao playback across punctuation, no phone fallback, original pair still authenticated"
            } else {
            // The actual shared settings component, not a fake UI.
            main { act.setContent { InkTheme(readerTheme=ReaderTheme.MIST) {
                Column(androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) { ComputerVoiceSettings() }
            } } }
            tap("基础朗读模型")
            await("phone and Xiaoxiao choices must both exist") { find("手机系统 TTS")!=null && find("晓晓")!=null }
            tap("手机系统 TTS")
            check(client.model==ComputerVoiceModel.PHONE && client.paired && client.enabled)
            passed+="phone model UI selected, original pair retained"
            // Disable neural during this controlled test so only actual base engines run.
            check(raw.edit().putBoolean("three_voice",false).commit())
            var mountToken=0
            fun mount(): ReaderSession {
                val before=activeSession()
                val token=++mountToken
                main {
                    container.prefs.save(ReaderPrefs(fontSize=38f,lineHeight=1.9f,margin=24f,
                        pageMode=PageMode.PAGE,pageAnimation=PageAnimation.NONE,chapterFlash=false,ttsRate=2.5f))
                    act.setContent { key(token) { InkTheme(readerTheme=ReaderTheme.MIST) {
                        ReaderScreen(container,book,0,0,{},{_,_->},{_,_->},{},{})
                    } } }
                }
                await("real pagination not ready") { activeSession()?.let { it !== before && it.bookId==book &&
                    it.hasSpeechPageLayout && !it.changingChapter && it.pages.size>1 && !it.ttsPageBoundaries(0).isNullOrEmpty() }==true }
                return checkNotNull(activeSession())
            }
            fun pageTest(mode: ComputerVoiceModel) {
                check(raw.edit().putString("model",mode.wireName).putBoolean("three_voice",false).commit())
                val session=mount();val cuts=checkNotNull(session.ttsPageBoundaries(0)).toIntArray()
                val originalRanges=SentenceSplitter.split(body)
                val cut=cuts.firstOrNull { c -> originalRanges.any { c>it.first && c<=it.last } }
                    ?: error("layout did not cross a sentence")
                val beforePage=session.pages.indexOfFirst { it.endOffset==cut }
                check(beforePage>=0 && beforePage+1<session.pages.size)
                val start=session.pages[beforePage].startOffset
                val ranges=PageSpeechBoundaries.split(body,originalRanges,cuts)
                val first=SpeechCursor.seek(ranges,start);check(first in ranges.indices)
                main { TtsService.startReading(act,book,0,start,SleepMode.OFF,cuts) }
                val expected=if(mode==ComputerVoiceModel.PHONE) "手机系统 TTS" else "电脑 · 晓晓"
                await("actual source $expected did not start",20000) {
                    val s=TtsBus.state.value;s.active && s.playing && s.actualVoiceLabel==expected && s.speechOffset>=start
                }
                val s0=TtsBus.state.value
                check(s0.sentenceEnd<cut || s0.speechOffset>=cut)
                val end=SystemClock.elapsedRealtime()+30000
                var observedBefore=false
                var crossed=false
                while(SystemClock.elapsedRealtime()<end) {
                    val s=TtsBus.state.value
                    var page=-1;main { page=session.pageIndex }
                    if(s.speechOffset in start until cut) {
                        observedBefore=true
                        check(page<=beforePage) {"reader turned before actual audio reached page boundary"}
                    }
                    if(s.active && s.actualVoiceLabel==expected && s.speechOffset>=cut && page>beforePage) { crossed=true;break }
                    Thread.sleep(50)
                }
                check(observedBefore && crossed) {"actual page-boundary follow not observed for $expected"}
                passed+="${mode.wireName} real playback and automatic page transition at real offset $cut"
                if(mode==ComputerVoiceModel.PHONE) check(!TtsBus.state.value.computerVoice)
                else {
                    check(TtsBus.state.value.computerVoice)
                    command(TtsService.ACTION_PAUSE)
                    await("real PC pause failed") {!TtsBus.state.value.playing}
                    val offset=TtsBus.state.value.speechOffset
                    Thread.sleep(350);check(TtsBus.state.value.speechOffset==offset)
                    command(TtsService.ACTION_RESUME)
                    await("real PC resume failed") {TtsBus.state.value.playing && TtsBus.state.value.actualVoiceLabel==expected}
                    passed+="PC pause and resume preserve current audio"
                }
                command(TtsService.ACTION_STOP);await("synthetic service did not stop") {!TtsBus.state.value.active}
            }
            pageTest(ComputerVoiceModel.PHONE)
            pageTest(ComputerVoiceModel.XIAOXIAO)
            check(client.connect()!=null && client.paired)
            passed+="original PC pair still authenticated after both engines"
            }
            result=Activity.RESULT_OK
        } catch (e:Throwable) {
            failure=e.javaClass.simpleName+": "+(e.message ?: "test failed")
        } finally {
            runCatching { command(TtsService.ACTION_STOP);await("stop",8000){!TtsBus.state.value.active} }
            // Stop only the disposable test service before restoring the user's real container.
            runCatching { main { target.stopService(Intent(target,TtsService::class.java));activity?.finish();field.set(app,original) } }
            val edit=raw.edit()
            if(hadModel)edit.putString("model",savedModel) else edit.remove("model")
            if(hadThree)edit.putBoolean("three_voice",savedThree) else edit.remove("three_voice")
            if(!edit.commit()) { result=Activity.RESULT_CANCELED;failure+="; preference restoration failed" }
            if(containerCreated) {
                runCatching {container.scope.cancel();container.repo.db.close()}
            }
            prefNames.forEach { runCatching { target.deleteSharedPreferences(it) } }
            if(!root.deleteRecursively()) {result=Activity.RESULT_CANCELED;failure+="; disposable storage cleanup failed"}
        }
        val resultBundle=Bundle().apply {putString("stream",(if(result==Activity.RESULT_OK)"PASS" else "FAIL: $failure")+"\n"+passed.joinToString("\n")+"\nOriginal preferences restored; disposable repository cleaned.")}
        runner.finish(result,resultBundle)
    }
}
