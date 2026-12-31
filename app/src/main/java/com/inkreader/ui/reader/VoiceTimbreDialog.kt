package com.inkreader.ui.reader

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.inkreader.R
import com.inkreader.tts.ComputerVoice
import com.inkreader.tts.ComputerVoiceClient
import com.inkreader.tts.ThreeEngine
import com.inkreader.tts.ThreeRole
import com.inkreader.tts.ThreeVoiceChoice
import com.inkreader.tts.TtsBus
import com.inkreader.tts.VoiceProfile
import com.inkreader.tts.VoiceTimbre
import com.inkreader.ui.component.InkButton
import com.inkreader.ui.component.InkIcon
import com.inkreader.ui.theme.InkType
import com.inkreader.ui.theme.LocalInkPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Audition only uses the dedicated authenticated voice endpoint; no generic TTS or synthesized stand-ins. */
@Composable
internal fun VoiceTimbreDialog(
    engine: ThreeEngine,
    narrator: Boolean,
    selected: ThreeVoiceChoice,
    profile: VoiceProfile?,
    voice: ComputerVoice?,
    client: ComputerVoiceClient,
    directoryStatus: String,
    syncing: Boolean,
    connected: Boolean,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onSelect: (ThreeVoiceChoice) -> Unit,
    onDismiss: () -> Unit
) {
    val p = LocalInkPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playback by TtsBus.state.collectAsState()
    var job by remember { mutableStateOf<Job?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var file by remember { mutableStateOf<File?>(null) }
    var activeId by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf("") }
    var token by remember { mutableIntStateOf(0) }
    fun stop(reason: String = "") {
        token++
        job?.cancel(); job = null
        runCatching { player?.release() }; player = null
        file?.delete(); file = null
        activeId = null
        message = reason
    }
    fun leave() { stop(); onDismiss() }
    fun audition(item: VoiceTimbre) {
        if (activeId == item.id) { stop("已停止试听"); return }
        if (syncing) { message = "正在同步目录，请稍候"; return }
        val computer = voice ?: run { message = "请先连接支持此音色的电脑"; return }
        if (!item.previewAvailable) { message = "电脑试听样本未就绪"; return }
        val sampleLabel = if (item.previewKind == "reference") "参考音频" else "合成音频"
        if (TtsBus.state.value.playing) { message = "请先暂停听书，再试听单个音色"; return }
        stop()
        val attempt = token
        activeId = item.id
        message = "正在读取 ${item.label} 的${sampleLabel}…"
        job = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { client.previewVoice(computer, engine, item.id) }
                if (attempt != token || TtsBus.state.value.playing) return@launch
                val bytes = result.audio
                if (bytes == null) {
                    val reason = when (result.status) {
                        "busy", "resource_low", "capacity" -> "电脑资源不足，暂不能试听"
                        "preparing", "not_ready", "queued" -> "电脑试听样本尚未准备好"
                        "unavailable", "" -> "电脑试听样本未就绪，请重新连接检查"
                        "unauthorized" -> "电脑语音配对已失效，请重新配对"
                        "catalog_changed" -> "电脑音色样本状态已变化，正在重新同步，请稍后重新试听"
                        else -> "电脑暂未提供该音色的试听"
                    }
                    stop(reason + if (result.retryAfterMs > 0) "（约 ${(result.retryAfterMs + 999) / 1000} 秒后重试）" else "")
                    if (result.status == "catalog_changed" && canRetry && !syncing) onRetry()
                    return@launch
                }
                val temp = File.createTempFile("voice-timbre-preview-", ".wav", context.cacheDir)
                file = temp
                temp.writeBytes(bytes)
                val audio = MediaPlayer()
                player = audio
                audio.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                audio.setDataSource(temp.path)
                audio.setOnPreparedListener {
                    if (attempt == token && player === it) {
                        if (TtsBus.state.value.playing) stop("主朗读已继续，试听已停止")
                        else { it.start(); message = "正在试听${sampleLabel} · ${item.label}" }
                    }
                }
                audio.setOnCompletionListener { if (attempt == token && player === it) stop("试听${sampleLabel}完成 · ${item.label}") }
                audio.setOnErrorListener { failed, _, _ ->
                    if (attempt == token && player === failed) stop("试听播放失败，请重试")
                    true
                }
                audio.prepareAsync()
            } catch (cancelled: CancellationException) {
                if (attempt == token) stop()
                throw cancelled
            } catch (error: Exception) {
                if (attempt == token) stop(error.message ?: "试听失败，请检查电脑连接")
            }
        }
    }
    LaunchedEffect(playback.playing) {
        if (playback.playing && activeId != null) stop("主朗读已继续，试听已停止")
    }
    LaunchedEffect(connected) {
        if (!connected && activeId != null) stop("电脑已断开，试听已停止")
    }
    DisposableEffect(Unit) { onDispose { stop() } }

    val maxHeight = LocalConfiguration.current.screenHeightDp.dp * .88f
    Dialog(onDismissRequest = ::leave,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = false)) {
        Column(Modifier.padding(horizontal = 18.dp).widthIn(max = 480.dp).fillMaxWidth()
            .heightIn(max = maxHeight).clip(RoundedCornerShape(22.dp)).background(p.surface).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = ::leave)
                    .semantics { contentDescription = "返回音色设置" }, contentAlignment = Alignment.Center) {
                    InkIcon(R.drawable.ic_arrow_back, null, tint = p.textPrimary, size = 20)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(engine.title + if (narrator) " · 旁白音色" else " · 人物音色", style = InkType.Title, color = p.textPrimary)
                    Text(if (narrator) "选择一种旁白声音" else "男声、女声各选择一种", style = InkType.Caption, color = p.textSecondary)
                }
            }
            val status = when {
                directoryStatus.isNotBlank() -> directoryStatus
                profile == null -> "音色目录尚未同步，请连接提供该模型的电脑。"
                voice == null -> "已同步音色目录 · 离线可选择，试听需连接电脑。"
                playback.playing -> "正在主朗读，请先暂停，再试听单个音色。"
                else -> "音色从电脑读取；参考音频只供试听，合成验收通过后才可用于朗读。"
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.background).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(status, style = InkType.Caption, color = p.textSecondary)
                if (directoryStatus.isNotBlank() && canRetry) {
                    InkButton(if (syncing) "同步中…" else "重试同步", onClick = onRetry,
                        enabled = !syncing, filled = false, modifier = Modifier.align(Alignment.End))
                }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (profile != null) {
                    val roles = if (narrator) listOf(ThreeRole.NARRATOR) else listOf(ThreeRole.MALE, ThreeRole.FEMALE)
                    roles.forEach { role ->
                        val choices = profile.forRole(role)
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(roleLabel(role), style = InkType.Body, color = p.textPrimary)
                            val ready = choices.count { it.synthesisReady }
                            Text(if (ready == choices.size) "${choices.size} 种音色" else
                                "${ready} 种可选 · ${choices.size - ready} 种待验收",
                                style = InkType.Caption, color = p.textSecondary)
                        }
                        if (choices.isEmpty()) Text("没有可选音色", style = InkType.Caption, color = p.textSecondary)
                        val stored = selected.voiceSelections[engine]?.get(role)
                        if (stored != null && !profile.accepts(role, stored)) {
                            Text("原选择暂不可用，请改选已验收音色；相关朗读将回退基础单声。",
                                style = InkType.Caption, color = p.textSecondary)
                        }
                        choices.forEach { item ->
                            val current = selected.selectedVoice(engine, role, profile) == item.id
                            TimbreOption(item, role, current, activeId == item.id, voice != null && !syncing && !playback.playing,
                                onSelect = {
                                    if (profile.accepts(role, item.id)) onSelect(selected.chooseVoice(engine, role, item.id))
                                },
                                onAudition = { audition(item) })
                        }
                    }
                }
            }
            if (message.isNotBlank()) Text(message, style = InkType.Caption, color = p.accent)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (activeId != null) InkButton("停止试听", modifier = Modifier.weight(1f), filled = false,
                    iconRes = R.drawable.ic_stop, onClick = { stop("已停止试听") })
                InkButton("完成", modifier = Modifier.weight(1f), onClick = ::leave,
                    contentColor = if (p.isDark) p.background else null)
            }
        }
    }
}

@Composable
private fun TimbreOption(item: VoiceTimbre, role: ThreeRole, selected: Boolean, active: Boolean, online: Boolean,
                         onSelect: () -> Unit, onAudition: () -> Unit) {
    val p = LocalInkPalette.current
    val shape = RoundedCornerShape(12.dp)
    val selectable = item.synthesisReady
    val highlighted = selected && selectable
    Row(Modifier.fillMaxWidth().clip(shape).background(if (highlighted) p.accentSoft else p.background)
        .border(1.dp, if (highlighted) p.accent else p.divider, shape),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 56.dp)
            .selectable(highlighted, enabled = selectable, role = Role.RadioButton, onClick = onSelect)
            .semantics { contentDescription = "${roleLabel(role)} ${item.label}" }
            .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(highlighted, onClick = null, enabled = selectable,
                colors = RadioButtonDefaults.colors(selectedColor = p.accent, unselectedColor = p.textSecondary,
                    disabledSelectedColor = p.textFaint, disabledUnselectedColor = p.divider))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.label, style = InkType.Body, color = p.textPrimary)
                val description = if (role == ThreeRole.NARRATOR) {
                    val gender = when (item.gender) { "male" -> "男声风格"; "female" -> "女声风格"; else -> "" }
                    listOf(gender, item.description).filter { it.isNotBlank() }.joinToString(" · ")
                } else item.description
                if (description.isNotBlank()) Text(description, style = InkType.Caption, color = p.textSecondary)
                if (!item.synthesisReady) Text(
                    if (item.previewKind == "reference") "参考音频 · 合成尚未验收" else "合成尚未验收",
                    style = InkType.Caption, color = p.textSecondary)
                else if (item.previewKind == "reference") Text("参考音频试听", style = InkType.Caption, color = p.textSecondary)
                if (!item.previewAvailable) Text("电脑试听样本未就绪", style = InkType.Caption, color = p.textFaint)
            }
        }
        val enabled = active || online && item.previewAvailable
        val reference = item.previewKind == "reference"
        Column(Modifier.width(54.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onAudition)
            .semantics { contentDescription = when {
                active -> "停止试听 ${item.label}"
                reference -> "试听参考音频 ${item.label}"
                else -> "试听 ${item.label}"
            } }
            .padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            val tint = if (enabled) p.accent else p.textFaint
            InkIcon(if (active) R.drawable.ic_stop else R.drawable.ic_play, null, tint = tint, size = 17)
            Text(if (active) "停止" else if (reference) "参考试听" else "试听", style = InkType.Caption.copy(fontSize = 10.sp), color = tint)
        }
    }
}

private fun roleLabel(role: ThreeRole): String = when (role) {
    ThreeRole.NARRATOR -> "旁白"
    ThreeRole.MALE -> "男声"
    ThreeRole.FEMALE -> "女声"
}
