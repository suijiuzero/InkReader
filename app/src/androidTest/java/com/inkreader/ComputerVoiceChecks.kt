package com.inkreader

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.media.MediaPlayer
import android.os.Bundle
import com.inkreader.tts.ComputerVoiceClient
import com.inkreader.tts.ComputerVoiceModel
import com.inkreader.tts.ThreeEngine
import com.inkreader.tts.ThreeVoiceChoice
import com.inkreader.tts.ThreeRole
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Fixed synthetic sentences only; no access to the user's books or reading progress. */
object ComputerVoiceChecks {
    fun run(runner: Instrumentation, arguments: Bundle) {
        val target = runner.targetContext
        val testPrefs = "audit_computer_voice"
        val isolated = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences(testPrefs, mode)
        }
        val output = Bundle()
        val file = File(target.cacheDir, "voice-bridge-test.wav")
        var player: MediaPlayer? = null
        try {
            val code = arguments.getString("pairCode") ?: error("Missing pairing code")
            val client = ComputerVoiceClient(isolated)
            checkCatalogCompatibility(client)
            client.forget()
            val model = ComputerVoiceModel.fromStored(arguments.getString("voiceModel"))
            client.model = model
            check(ComputerVoiceClient(isolated).model == model)
            val voice = client.pair(code, arguments.getString("host").orEmpty()) // Broadcast by default; emulator NAT can use its host gateway.
            check(client.connect()?.id == voice.id)
            val japanese = arguments.getString("voiceLanguage") == "ja-JP"
            val three = arguments.getString("dialogueMode") == "three" && !japanese
            val chosen = if (three) {
                val engines = when (arguments.getString("threeEngines")) {
                    "qwen" -> setOf(ThreeEngine.QWEN)
                    "cosy" -> setOf(ThreeEngine.COSY)
                    "both" -> setOf(ThreeEngine.QWEN, ThreeEngine.COSY)
                    else -> error("threeEngines must be qwen, cosy or both")
                }
                ThreeVoiceChoice(engines).let { choice ->
                    ThreeEngine.fromWire(arguments.getString("threeNarrator"))?.let(choice::chooseNarrator) ?: choice
                }
            } else ThreeVoiceChoice()
            client.threeChoice = chosen
            check(ComputerVoiceClient(isolated).threeChoice.engines == chosen.engines)
            check(ComputerVoiceClient(isolated).threeChoice.narrator == chosen.narrator)
            if (three) check(chosen.supportedBy(voice)) { "New bridge and selected models required" }
            val sample = if (three) "她问：“准备好了吗？”他答道：“准备好了。”屋外的雨停了。" else if (japanese) "こんにちは。墨阅につながりました。日本語の本を読みましょう。" else "你好，这是墨阅的局域网语音测试。晓晓已经连接成功。"
            val rate = arguments.getString("voiceRate")?.toFloat() ?: 1.2f
            if (three && arguments.getString("prepareThree") == "true") {
                check(client.prepareThree(voice, sample, rate, 1f, "zh-CN", model, "" to "", chosen)) {
                    "Selected model preparation not accepted"
                }
            }
            val audio = client.synthesize(voice, sample, rate, 1f,
                if (japanese) "ja-JP" else "zh-CN", model, if (three) "" to "" else null, chosen)
            check(audio.size > 1000)
            file.writeBytes(audio)
            val completed = CountDownLatch(1)
            val failure = AtomicReference<String?>(null)
            runner.runOnMainSync {
                player = MediaPlayer().apply {
                    setDataSource(file.path)
                    setVolume(0f, 0f)
                    setOnPreparedListener { check(it.duration > 500); it.start() }
                    setOnCompletionListener { completed.countDown() }
                    setOnErrorListener { _, what, extra -> failure.set("MediaPlayer $what/$extra"); completed.countDown(); true }
                    prepareAsync()
                }
            }
            check(completed.await(30, TimeUnit.SECONDS)) { "Audio playback timed out" }
            check(failure.get() == null) { failure.get().orEmpty() }
            if (three) {
                client.threeChoice = ThreeVoiceChoice()
                check(!ComputerVoiceClient(isolated).threeVoice)
                check(!client.threeChoice.supportedBy(voice))
                check(client.synthesize(voice, "三声已关闭。", rate, 1f, "zh-CN", model,
                    "" to "", client.threeChoice).size > 1000)
                client.threeChoice = chosen
            }
            client.enabled = false
            check(client.connect() == null)
            client.enabled = true
            val manual = !arguments.getString("host").isNullOrBlank()
            if (!manual) {
                // Only real LAN discovery can verify changed-IP recovery; ADB reverse covers all loopbacks.
                isolated.getSharedPreferences(testPrefs, 0).edit().putString("host", "127.0.0.2").commit()
                check(client.connect()?.id == voice.id)
            }
            check(runCatching { client.pair("0000000000000000", voice.host) }.isFailure)
            if (arguments.getString("configurePhone") == "true") {
                ComputerVoiceClient(target).pair(code, voice.host)
                // Instrumentation may exit before apply() reaches disk; flush before killing the test process.
                check(target.getSharedPreferences("computer_voice", 0).edit().putString("host", voice.host).commit())
            }
            client.forget()
            check(client.model == model && !client.paired && client.threeChoice.engines == chosen.engines &&
                client.threeChoice.narrator == chosen.narrator)
            output.putString("stream", "PASS: model=${model.wireName}, authenticated pairing, local synthesis, Android audio completion, disabled fallback, wrong-key rejection, model retained on unpair" +
                (if (manual) "; explicit emulator endpoint; threeVoice=$three; engines=${chosen.engines.map { it.wire }} (no discovery assertion)" else "; LAN discovery and changed-IP recovery") +
                if (arguments.getString("configurePhone") == "true") "; phone paired" else "")
            runner.finish(Activity.RESULT_OK, output)
        } catch (error: Throwable) {
            output.putString("stream", "FAIL: ${error.stackTraceToString()}")
            runner.finish(Activity.RESULT_CANCELED, output)
        } finally {
            runner.runOnMainSync { player?.release() }
            file.delete()
            isolated.getSharedPreferences(testPrefs, 0).edit().clear().commit()
        }
    }

    /** Authentication-independent synthetic catalog check: no external reference text or audio. */
    private fun checkCatalogCompatibility(client: ComputerVoiceClient) {
        val rows = org.json.JSONArray()
        repeat(5) { i ->
            rows.put(JSONObject().put("id", "old-$i").put("label", "旧音色$i")
                .put("gender", if (i % 2 == 0) "female" else "male")
                .put("description", "兼容目录").put("previewAvailable", true))
        }
        repeat(10) { i ->
            rows.put(JSONObject().put("id", "candidate-$i").put("label", "参考音色$i")
                .put("gender", if (i < 7) "female" else "male")
                .put("description", "本地研究候选").put("previewAvailable", true)
                .put("synthesisReady", false).put("previewKind", "reference"))
        }
        val obj = JSONObject().put("cosy", JSONObject().put("voices", rows).put("defaults",
            JSONObject().put("narrator", "old-0").put("male", "candidate-9").put("female", "old-0")))
        val parsed = client.parseProfiles(obj)
        val profile = checkNotNull(parsed[ThreeEngine.COSY])
        check(profile.voices.size == 15)
        check(profile.voices.count { it.synthesisReady } == 5)
        check(profile.voices.filter { !it.synthesisReady }.all { it.previewAvailable && it.previewKind == "reference" })
        check(profile.voices.filter { it.synthesisReady }.all { it.previewKind == "synthesized" })
        check(ThreeRole.MALE !in profile.defaults)
        check(profile.accepts(ThreeRole.MALE, "old-1") && !profile.accepts(ThreeRole.MALE, "candidate-9"))
        check(client.parseProfiles(client.profilesJson(parsed)) == parsed) { "Voice readiness or preview metadata lost on cache roundtrip" }
    }

}
