package com.inkreader.ui.reader

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.inkreader.R
import com.inkreader.tts.ComputerVoiceClient
import com.inkreader.tts.ComputerVoiceModel
import com.inkreader.tts.BasicVoiceCatalog
import com.inkreader.tts.ComputerVoice
import com.inkreader.tts.ThreeVoiceChoice
import com.inkreader.tts.ThreeEngine
import com.inkreader.tts.TtsBus
import com.inkreader.ui.component.InkIcon
import com.inkreader.ui.component.InkTextButton
import com.inkreader.ui.component.InkTextField
import com.inkreader.ui.theme.InkType
import com.inkreader.ui.theme.LocalInkPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
fun ComputerVoiceSettings(previewLanguage: String = "zh-CN") {
    val context = LocalContext.current
    fun refreshPlayback() {
        if (com.inkreader.tts.TtsBus.state.value.active) {
            com.inkreader.tts.TtsService.send(context, com.inkreader.tts.TtsService.ACTION_REFRESH_VOICE)
        }
    }
    val client = remember { ComputerVoiceClient(context) }
    val scope = rememberCoroutineScope()
    val palette = LocalInkPalette.current
    var paired by remember { mutableStateOf(client.paired) }
    var enabled by remember { mutableStateOf(client.enabled) }
    var code by remember { mutableStateOf("") }
    var host by remember { mutableStateOf(client.savedAddress) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(client.model) }
    var showModels by remember { mutableStateOf(false) }
    var choice by remember { mutableStateOf(client.threeChoice) }
    val threeVoice = choice.needsPreparation
    var capabilities by remember { mutableStateOf<ComputerVoice?>(null) }
    val playback by TtsBus.state.collectAsState()
    var showConnection by remember { mutableStateOf(false) }
    var checkingCapability by remember { mutableStateOf(false) }
    var timbreDetails by remember { mutableStateOf<Pair<ThreeEngine, Boolean>?>(null) }
    var directoryRequest by remember { mutableIntStateOf(0) }
    var capabilityGeneration by remember { mutableIntStateOf(0) }
    // AP/SSID switch, hotspot interface/IP migration or VPN transition: refresh the
    // existing pair without asking for a code again. No background work when disabled.
    LaunchedEffect(paired, enabled, model) {
        var network = ""
        while (paired && enabled && model.usesComputer) {
            val latest = withContext(Dispatchers.IO) { client.networkFingerprint() }
            if (network.isNotEmpty() && latest != network) directoryRequest++
            network = latest
            delay(2_000L)
        }
    }
    // Reopening a details pane, a retry, or a live playback reconnect obtains a fresh authenticated health response.
    // Old health capability is only retained during the probe, never treated as the outcome of a failed refresh.
    LaunchedEffect(paired, enabled, model, timbreDetails, directoryRequest, playback.computerVoice, showModels) {
        val generation = ++capabilityGeneration
        if (!paired || !enabled || (!model.usesComputer && !showModels)) {
            capabilities = null
            checkingCapability = false
        } else {
            checkingCapability = true
            val engine = timbreDetails?.first
            try {
                while (true) {
                    val latest = withTimeoutOrNull(10_000L) {
                        withContext(Dispatchers.IO) {
                            try { client.connect() }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { null }
                        }
                    }
                    coroutineContext.ensureActive()
                    if (generation != capabilityGeneration) break
                    capabilities = latest
                    if (latest == null) {
                        // Keep retrying a disconnected but existing pair while settings are
                        // open. Between attempts the user can still use the retry/address UI.
                        checkingCapability = false
                        delay(8_000L)
                        if (generation != capabilityGeneration) break
                        checkingCapability = true
                    } else {
                        checkingCapability = false
                        if (!shouldPollVoiceDirectory(engine, latest) && !showModels) break
                        delay(2_000L)
                    }
                }
            } finally {
                if (generation == capabilityGeneration) checkingCapability = false
            }
        }
    }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var previewTts by remember { mutableStateOf<TextToSpeech?>(null) }
    var previewPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var previewFile by remember { mutableStateOf<File?>(null) }
    fun releasePreview() {
        runCatching { previewTts?.stop() }; runCatching { previewTts?.shutdown() }; previewTts = null
        runCatching { previewPlayer?.release() }; previewPlayer = null
        previewFile?.delete(); previewFile = null
    }
    fun startPreview() {
        if (TtsBus.state.value.playing) { message = "请先暂停听书，再试听"; return }
        if (busy) return
        previewJob = scope.launch {
            busy = true
            message = "正在准备试听…"
            val chosen = model
            if (!chosen.usesComputer) {
                try {
                    releasePreview()
                    val ready = CompletableDeferred<Int>()
                    val phone = TextToSpeech(context.applicationContext) { ready.complete(it) }
                    previewTts = phone
                    check(withTimeoutOrNull(8_000L) { ready.await() } == TextToSpeech.SUCCESS) {
                        "手机系统 TTS 初始化失败，请检查系统语音引擎"
                    }
                    phone.setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    val locale = if (previewLanguage == "ja-JP") Locale.JAPAN else Locale.SIMPLIFIED_CHINESE
                    check(phone.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE) {
                        "手机未安装所需语言语音，请在系统语音设置中下载"
                    }
                    check(phone.setSpeechRate(1f) == TextToSpeech.SUCCESS &&
                        phone.setPitch(1f) == TextToSpeech.SUCCESS) { "手机语音设置失败" }
                    val finished = CompletableDeferred<Boolean>()
                    val spoken = CompletableDeferred<Unit>()
                    val sample = if (previewLanguage == "ja-JP")
                        "こんにちは。これは墨閲のスマートフォンの音声です。"
                    else "你好，这里是墨阅的手机系统语音试听。"
                    val id = "inkreader-phone-preview"
                    phone.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            if (utteranceId == id) spoken.complete(Unit)
                        }
                        override fun onDone(utteranceId: String?) {
                            if (utteranceId == id) finished.complete(true)
                        }
                        @Deprecated("Deprecated in Android")
                        override fun onError(utteranceId: String?) {
                            if (utteranceId == id) finished.complete(false)
                        }
                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            if (utteranceId == id) finished.complete(false)
                        }
                    })
                    check(!TtsBus.state.value.playing) { "请先暂停听书，再试听语音" }
                    check(phone.speak(sample, TextToSpeech.QUEUE_FLUSH, Bundle(), id) == TextToSpeech.SUCCESS) {
                        "手机系统 TTS 无法播放"
                    }
                    val began = withTimeoutOrNull(5_000L) { spoken.await() }
                    check(began != null) { "手机系统 TTS 未开始播放" }
                    message = "正在试听手机系统 TTS"
                    check(withTimeoutOrNull(25_000L) { finished.await() } == true) {
                        "手机系统 TTS 播放失败"
                    }
                    message = "试听完成 · 手机系统 TTS"
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { message = error.message ?: "手机系统 TTS 试听失败" }
                finally { releasePreview(); busy = false }
                return@launch
            }
            val voiceChoice = choice
            val useThree = threeVoice && chosen.supportsThreeVoice
            val japanese = chosen == ComputerVoiceModel.NANAMI || (chosen == ComputerVoiceModel.AUTO && previewLanguage == "ja-JP")
            var name = "电脑语音"
            try {
                val bytes = withContext(Dispatchers.IO) {
                    val voice = client.connect() ?: error("电脑未连接，请开启电脑语音服务并检查同一 Wi-Fi")
                    val sample = if (chosen.wireName == "breeze") "哎呀，你可算忙完啦。外面下雪了，先歇一会儿，听我讲个故事吧。" else if (useThree && !japanese) "清晨，门开了。她轻声说：“早啊。”他答道：“早。”" else if (japanese) "こんにちは。墨阅につながりました。日本語の本を読みましょう。" else "你好，墨阅已经连接到电脑。接下来，我会用本地语音陪你读书。"
                    val liveModel = BasicVoiceCatalog.resolve(voice, chosen)
                    check(liveModel.available && liveModel.previewAvailable) { "电脑尚未提供所选模型的试听" }
                    val allowThree = useThree && liveModel.supportsThreeVoice && !japanese && voiceChoice.supportedBy(voice)
                    if (useThree && !japanese) name = when {
                        !allowThree -> "单声（当前方案不可用）"
                        voiceChoice.needsPreparation -> "三声方案（未预热时可能单声）"
                        else -> "三声"
                    }
                    if (allowThree && voiceChoice.needsPreparation) {
                        // Briefly await exact cache readiness, never label fallback as selected neural audio.
                        for (attempt in 0 until 4) {
                            val prep = client.prepareThreeState(voice, sample, 1f, 1f, "zh-CN", chosen, "" to "", voiceChoice)
                            if (prep.ready || prep.status !in setOf("queued", "running")) break
                            kotlinx.coroutines.delay(prep.retryAfterMs.coerceIn(500L, 1500L))
                        }
                    }
                    val audio = client.synthesizeAudio(voice, sample, 1f, 1f,
                        if (japanese) "ja-JP" else "zh-CN", chosen, if (allowThree) "" to "" else null, voiceChoice)
                    name = if (audio.basicModelTitle != null) "电脑 · ${audio.basicModelTitle}" else when (audio.mode) {
                        "neural" -> "已选多人声"
                        "fallback" -> "电脑单声回退（多人声尚未就绪）"
                        "system" -> if (allowThree) "电脑单声（多人声尚未就绪）" else "电脑基础朗读"
                        else -> "电脑语音（旧服务未报告实际声线）"
                    }
                    audio.bytes
                }
                check(!TtsBus.state.value.playing) { "请先暂停听书，再试听语音" }
                releasePreview()
                val file = File.createTempFile("computer-preview-", ".wav", context.cacheDir)
                previewFile = file
                file.writeBytes(bytes)
                previewPlayer = MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    setDataSource(file.path)
                    setOnPreparedListener { it.start(); message = "正在试听$name，请检查手机媒体音量" }
                    setOnCompletionListener { releasePreview(); busy = false; message = "试听完成 · $name" }
                    setOnErrorListener { _, _, _ -> releasePreview(); busy = false; message = "试听播放失败，请重试"; true }
                    prepareAsync()
                }
            } catch (cancelled: CancellationException) { releasePreview(); throw cancelled
            } catch (error: Exception) { releasePreview(); busy = false; message = error.message ?: "试听失败" }
        }
    }
    LaunchedEffect(playback.playing) {
        if (playback.playing && (previewJob?.isActive == true || previewPlayer != null || previewTts != null)) {
            previewJob?.cancel()
            releasePreview()
            busy = false
            message = "听书继续播放，已停止试听"
        }
    }
    DisposableEffect(Unit) { onDispose { previewJob?.cancel(); releasePreview() } }
    fun selectChoice(value: ThreeVoiceChoice) {
        if (choice == value) return
        choice = value
        client.threeChoice = value
        refreshPlayback()
        message = ""
    }
    fun testConnection() {
        if (busy) return
        scope.launch {
            busy = true
            try {
                val voice = withContext(Dispatchers.IO) { client.connect() }
                capabilities = voice
                message = when {
                    voice == null -> if (enabled) "没找到电脑，请检查同一 Wi-Fi 和语音服务。" else "请先打开电脑语音。"
                    model.usesComputer && !BasicVoiceCatalog.resolve(voice, model).available -> "已连接；电脑尚未配置所选基础模型。"
                    threeVoice && model.supportsThreeVoice && !choice.supportedBy(voice) -> "已连接；电脑尚不支持所选模型。"
                    else -> "连接正常"
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "连接失败，请检查电脑语音服务。" }
            finally { busy = false }
        }
    }
    val voice = capabilities
    val supported = voice?.let(choice::supportedBy) == true
    val basicRows = BasicVoiceCatalog.rows(voice, client.cachedBasicModels, model)
    val selectedModel = basicRows.firstOrNull { it.wireName == model.wireName } ?: model
    val connectionLabel = when {
        !paired -> "尚未配对"
        !enabled -> "已关闭自动连接"
        !model.usesComputer -> "配对已保留 · 手机朗读模式"
        checkingCapability -> "正在连接…"
        voice != null -> "已连接"
        else -> "电脑未在线"
    }
    timbreDetails?.let { (engine, narrator) ->
        val liveProfile = capabilities?.voiceProfiles?.get(engine)?.takeIf { it.voices.isNotEmpty() }
        val cachedProfile = client.cachedVoiceProfiles[engine]?.takeIf { it.voices.isNotEmpty() }
        val fallbackNotice = if (liveProfile == null && cachedProfile != null) " · 显示上次认证的目录" else ""
        val directoryStatus = when {
            !paired -> "尚未配对电脑，请先在音色设置中连接电脑" + fallbackNotice
            !enabled -> "电脑语音已关闭，开启后可同步目录" + fallbackNotice
            checkingCapability -> "正在同步电脑音色目录…" + fallbackNotice
            voice == null -> "电脑未连接，请检查语音服务及网络" + fallbackNotice
            voice.voiceProfileVersion < 1 -> "当前电脑语音服务版本不支持音色目录，请更新服务后重试" + fallbackNotice
            engine.wire !in voice.threeVoiceNarrators || engine.wire !in voice.threeVoiceCasts ->
                "当前电脑未提供${engine.title}音色" + fallbackNotice
            liveProfile == null && (voice.voiceProfilesReady == true ||
                voice.voiceProfilesReady == null && voice.voiceProfiles.values.any { it.voices.isNotEmpty() }) ->
                "电脑未提供该引擎的已验证音色目录" + fallbackNotice
            liveProfile == null -> "电脑支持该模型，但音色目录尚未返回，请重试" + fallbackNotice
            else -> ""
        }
        VoiceTimbreDialog(
            engine = engine,
            narrator = narrator,
            selected = choice,
            profile = liveProfile ?: cachedProfile,
            voice = capabilities?.takeIf { liveProfile != null && enabled },
            client = client,
            directoryStatus = directoryStatus,
            syncing = checkingCapability,
            connected = voice != null && paired && enabled,
            canRetry = paired && enabled,
            onRetry = { directoryRequest++ },
            onSelect = ::selectChoice,
            onDismiss = { timbreDetails = null }
        )
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("多人声朗读", style = InkType.Body, color = palette.textPrimary)
            ThreeVoiceModelOptions(choice, if (checkingCapability) null else capabilities, !busy && selectedModel.supportsThreeVoice, ::selectChoice) { engine, narrator ->
                timbreDetails = engine to narrator
            }
            val status = when {
                !model.usesComputer -> "当前使用手机系统 TTS，电脑多人声暂不参与朗读；切回电脑模式即可恢复原设置。"
                !selectedModel.supportsThreeVoice -> "${selectedModel.title} 使用基础单声，暂不与多人声并行；原设置已保留，切回支持多人声的模型即可恢复。"
                !threeVoice -> "未启用多人声 · 使用基础朗读"
                !paired || !enabled || voice == null -> "选择已保存 · 电脑连接后自动准备"
                !supported -> "所选模型暂不可用 · 使用基础朗读"
                playback.active && playback.threeVoiceStatus.isNotBlank() ->
                    (if (playback.threeVoicePlaying) "当前多人声" else if (voice?.supportsThreeStatus == true) "当前单声" else "旧服务未报告声线") + "\n" + playback.threeVoiceStatus
                else -> "已选本地模型 · 未就绪时自动单声"
            }
            Text(status, style = InkType.Caption,
                color = if (playback.threeVoicePlaying && supported) palette.accent else palette.textSecondary)
        }

        if (playback.active) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(palette.background)
                .padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("实际朗读 · " + playbackVoiceLabel(playback), style = InkType.Caption, color = palette.textPrimary)
                if (playback.actualVoiceLabel.isNotBlank() && playback.actualVoiceDetail.isNotBlank()) {
                    Text(playback.actualVoiceDetail, style = InkType.Caption, color = palette.textSecondary)
                }
            }
        }

        VoiceSettingsRule()
        VoiceSettingsRow(R.drawable.ic_listen_voice, "基础朗读模型", selectedModel.title,
            expanded = showModels, enabled = !busy) { showModels = !showModels }
        if (showModels) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(palette.background)
                .padding(horizontal = 4.dp, vertical = 2.dp)) {
                Text(when {
                    checkingCapability -> "正在同步电脑基础模型目录…"
                    voice == null && client.cachedBasicModels.isNotEmpty() -> "电脑未连接 · 显示上次同步的目录"
                    voice == null -> "手机系统 TTS 始终可用 · 连接电脑可加载模型目录"
                    voice.basicCatalogVersion == 0 -> "旧版电脑服务 · 使用兼容目录"
                    else -> "电脑模型目录已同步"
                }, style = InkType.Caption, color = palette.textSecondary, modifier = Modifier.padding(10.dp))
                basicRows.forEach { value ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp)).selectable(model == value, enabled = !busy && (value.available || voice == null), role = Role.RadioButton,
                            onClick = {
                                model = value; client.model = value; showModels = false; refreshPlayback()
                                message = ""
                            }).padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RadioButton(selected = model == value, onClick = null,
                            colors = RadioButtonDefaults.colors(selectedColor = palette.accent, unselectedColor = palette.textSecondary))
                        Column(Modifier.weight(1f)) {
                            Text(value.title, style = InkType.Body, color = palette.textPrimary)
                            Text(value.subtitle + if (voice != null && !value.available) " · 暂不可用" else "", style = InkType.Caption, color = palette.textSecondary)
                        }
                    }
                }
            }
        }

        VoiceSettingsRule()
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                VoiceSettingsRow(R.drawable.ic_wifi, "电脑连接", connectionLabel, showConnection, !busy) {
                    showConnection = !showConnection
                }
            }
            if (paired) Switch(checked = enabled, onCheckedChange = {
                enabled = it; client.enabled = it; refreshPlayback(); message = ""
            }, enabled = !busy, colors = SwitchDefaults.colors(
                checkedThumbColor = palette.surface, checkedTrackColor = palette.accent,
                uncheckedThumbColor = palette.textFaint, uncheckedTrackColor = palette.surfaceHigh,
                uncheckedBorderColor = palette.divider), modifier = Modifier.padding(start = 8.dp)
                .semantics { contentDescription = "电脑语音自动连接" })
        }
        if (showConnection) {
            Text("同一 Wi-Fi 下连接电脑语音服务，断开后自动使用手机语音。", style = InkType.Caption, color = palette.textSecondary)
            if (!paired) {
                InkTextField(value = code, onValueChange = { code = it.take(24) }, placeholder = "16 位配对码")
                InkTextField(value = host, onValueChange = { host = it.take(15) }, placeholder = "电脑 IP（可留空）")
                InkTextButton(if (busy) "正在配对…" else "连接电脑", modifier = Modifier.fillMaxWidth()) {
                    if (!busy) scope.launch {
                        busy = true
                        try {
                            capabilities = withContext(Dispatchers.IO) { client.pair(code, host) }
                            paired = true; enabled = true; code = ""; host = client.savedAddress; showConnection = false; refreshPlayback()
                            message = "电脑已配对"
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { message = error.message ?: "连接失败" }
                        finally { busy = false }
                    }
                }
            } else {
                Text("原配对信息会保留。自动连接失败时，可输入电脑 WLAN 的 IPv4 地址（电脑 ipconfig）更新地址，无需取消配对。",
                    style = InkType.Caption, color = palette.textSecondary)
                InkTextField(value = host, onValueChange = { host = it.take(15) }, placeholder = "电脑 IPv4 地址")
                InkTextButton(if (busy) "正在连接…" else "更新电脑地址", modifier = Modifier.fillMaxWidth()) {
                    if (!busy && enabled && host.isNotBlank()) scope.launch {
                        busy = true
                        try {
                            capabilities = withContext(Dispatchers.IO) { client.reconnectAddress(host) }
                            host = client.savedAddress
                            showConnection = false
                            refreshPlayback()
                            message = "已验证原电脑并更新地址"
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (error: Exception) { message = error.message ?: "连接失败，原配对保持不变" }
                        finally { busy = false }
                    }
                }
                InkTextButton("取消配对", modifier = Modifier.fillMaxWidth()) {
                    if (!busy) { releasePreview(); client.forget(); paired = false; enabled = false; refreshPlayback()
                        capabilities = null; host = ""; showConnection = false; message = "已取消配对，模型选择已保留" }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VoiceSmallAction(R.drawable.ic_wifi, "测试连接", enabled = paired && enabled && !busy && !checkingCapability, modifier = Modifier.weight(1f), onClick = ::testConnection)
            VoiceSmallAction(R.drawable.ic_play, if (busy) "请稍候" else "试听语音", enabled = (!model.usesComputer || paired && enabled) && !busy,
                modifier = Modifier.weight(1f), onClick = ::startPreview)
        }
        if (message.isNotBlank()) Text(message, style = InkType.Caption, color = palette.accent)
    }
}

/** A new bridge may be authenticated before its available neural engines have been initialized. */
internal fun shouldPollVoiceDirectory(engine: ThreeEngine?, latest: ComputerVoice?): Boolean {
    if (engine == null || latest == null || !latest.voiceProfiles[engine]?.voices.isNullOrEmpty()) return false
    return when (latest.voiceProfilesReady) {
        false -> true
        true -> false
        null -> latest.voiceProfileVersion >= 1 && latest.voiceProfiles.values.none { it.voices.isNotEmpty() }
    }
}

@Composable
private fun VoiceSettingsRule() {
    Spacer(Modifier.fillMaxWidth().height(1.dp).background(LocalInkPalette.current.divider))
}

@Composable
private fun VoiceSettingsRow(icon: Int, title: String, summary: String, expanded: Boolean,
                             enabled: Boolean = true, onClick: () -> Unit) {
    val p = LocalInkPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(p.accentSoft), contentAlignment = Alignment.Center) {
            InkIcon(icon, null, tint = p.accent, size = 17)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = InkType.Body, color = p.textPrimary)
            Text(summary, style = InkType.Caption, color = p.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.rotate(if (expanded) 180f else 0f)) { InkIcon(R.drawable.ic_chevron_down, null, tint = p.textSecondary, size = 14) }
    }
}

@Composable
private fun VoiceSmallAction(icon: Int, label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = LocalInkPalette.current
    val shape = RoundedCornerShape(10.dp)
    Row(modifier.heightIn(min = 48.dp).clip(shape).background(p.background).border(1.dp, p.divider, shape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        val tint = if (enabled) p.accent else p.textFaint
        InkIcon(icon, null, tint = tint, size = 15)
        Spacer(Modifier.width(5.dp))
        Text(label, style = InkType.Caption, color = tint)
    }
}

/** Engine status is only asserted after the player has reported the actual source. */
internal fun playbackVoiceLabel(state: com.inkreader.tts.TtsState): String =
    state.actualVoiceLabel.takeIf { it.isNotBlank() } ?: when {
        state.buffering -> "准备朗读"
        state.playing -> "等待朗读"
        else -> "尚未朗读"
    }
