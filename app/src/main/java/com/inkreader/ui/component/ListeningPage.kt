package com.inkreader.ui.component

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.inkreader.R
import com.inkreader.tts.*
import com.inkreader.ui.reader.ComputerVoiceSettings
import com.inkreader.ui.reader.InkSheet
import com.inkreader.ui.theme.LocalInkPalette
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val TtsState.playIcon get() = if (playing) R.drawable.ic_pause else R.drawable.ic_play
private val TtsState.toggle get() = if (playing) TtsService.ACTION_PAUSE else TtsService.ACTION_RESUME
private val TtsState.label get() = if (playing) "暂停播放" else "继续播放"

@Composable
fun ReadingPause(state: TtsState, modifier: Modifier) {
    val ctx = LocalContext.current
    val p = LocalInkPalette.current
    Row(modifier.navigationBarsPadding().padding(bottom = 5.dp).clip(CircleShape)
        .background(p.accent).clickable { TtsService.send(ctx, state.toggle) }
        .padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        InkIcon(state.playIcon, null, tint = p.background, size = 16)
        Spacer(Modifier.width(5.dp))
        Text(if (state.buffering && state.playing) "准备中 · 暂停" else state.label, color = p.background, fontSize = 13.sp)
    }
}

@Composable
fun MiniTtsBar(state: TtsState, modifier: Modifier = Modifier, includeNavigationBarPadding: Boolean = true,
               draggable: Boolean = false, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val p = LocalInkPalette.current
    val max = with(LocalDensity.current) { (LocalConfiguration.current.screenHeightDp - 160).coerceAtLeast(0).dp.toPx() }
    var y by rememberSaveable { mutableFloatStateOf(0f) }
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(state.playing) {
        while (state.playing) {
            rotation.animateTo(360f, tween(((360f - rotation.value) * 60).toInt(), easing = LinearEasing))
            rotation.snapTo(0f)
        }
    }
    Row(modifier.then(if (includeNavigationBarPadding) Modifier.navigationBarsPadding() else Modifier)
        .padding(start = 12.dp, bottom = if (draggable) 24.dp else 10.dp)
        .then(if (draggable) Modifier.offset { IntOffset(0, y.coerceIn(-max, 0f).roundToInt()) }
            .draggable(rememberDraggableState { y = (y + it).coerceIn(-max, 0f) }, Orientation.Vertical) else Modifier)
        .shadow(5.dp, CircleShape).background(p.accent).semantics { contentDescription = "打开听书页" }.clickable(onClickLabel = "打开听书页", onClick = onOpen)
        .padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(CircleShape).graphicsLayer { rotationZ = rotation.value },
            contentAlignment = Alignment.Center) {
            state.book?.let { BookCover(it, Modifier.requiredSize(46.dp, 66.dp)) }
                ?: InkIcon(R.drawable.ic_headphones, state.bookTitle, tint = p.background)
        }
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(34.dp)) {
                val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(p.background.copy(alpha = .32f), style = stroke)
                drawArc(p.background, -90f, state.chapterProgress * 360f, false, style = stroke)
            }
            InkIconButton(state.playIcon, state.label, { TtsService.send(ctx, state.toggle) }, tint = p.background, size = 19)
        }
        InkIconButton(R.drawable.ic_close, "结束听书", { TtsService.send(ctx, TtsService.ACTION_STOP) },
            tint = p.background, size = 20)
    }
}

private enum class Paper(val title: String, val top: Long, val bottom: Long, val ink: Long = 0xFFFAFAFA, val mark: Long = 0xFF9DE8FF) {
    AUTO("跟随主题", 0, 0),
    SEA("暮海", 0xFF456978, 0xFF182E39),
    PINE("松烟", 0xFF405D52, 0xFF122C2A, mark = 0xFFB7F5D2),
    SUNSET("晚霞", 0xFF824D42, 0xFF34232C, mark = 0xFFFFD299),
    STARS("星夜", 0xFF383963, 0xFF141529, mark = 0xFFD2BDFF),
    MOON("月白", 0xFFE0EDF6, 0xFFF9F8F4, 0xFF25394A, 0xFF00669A),
    INK("玄墨", 0xFF222327, 0xFF08090B, mark = 0xFFEEC891)
}

@Composable
private fun Backdrop(paper: Paper, playing: Boolean) {
    val p = LocalInkPalette.current
    val top = if (paper == Paper.AUTO) p.background else Color(paper.top)
    val bottom = if (paper == Paper.AUTO) p.surfaceHigh else Color(paper.bottom)
    val glow = if (paper == Paper.AUTO) p.accent else Color(paper.mark)
    val phase = remember { Animatable(.2f) }
    LaunchedEffect(playing) {
        while (playing) phase.animateTo(if (phase.value < .5f) .85f else .15f, tween(14000, easing = FastOutSlowInEasing))
    }
    Canvas(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, bottom)))) {
        drawRect(Brush.radialGradient(listOf(glow.copy(alpha = .08f), Color.Transparent),
            Offset(size.width * phase.value, size.height * .25f), size.maxDimension * .66f))
        if (paper == Paper.STARS) repeat(56) {
            drawCircle(Color.White.copy(alpha = .16f), (.45f + it % 3 * .22f).dp.toPx(),
                Offset(size.width * ((it * 37) % 97) / 97, size.height * ((it * 53) % 89) / 89))
        }
    }
}

@Composable
private fun Lyrics(state: TtsState, ink: Color, mark: Color, modifier: Modifier) {
    val body = state.body
    val starts by produceState(emptyList<Int>(), body) {
        value = emptyList()
        value = withContext(Dispatchers.Default) { lyricStarts(body) }
    }
    if (starts.isEmpty() || starts.last() >= body.length) { Spacer(modifier); return }
    val current = starts.binarySearch(state.sentenceStart).let { if (it < 0) (-it - 2).coerceAtLeast(0) else it }
    val list = rememberLazyListState()
    BoxWithConstraints(modifier.clipToBounds().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            drawRect(Brush.verticalGradient(0f to Color.Transparent, .13f to Color.Black,
                .82f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
        }) {
        val padding = maxHeight * .34f
        val offset = with(LocalDensity.current) { padding.roundToPx() }
        val layouts = remember(body) { mutableStateMapOf<Int, TextLayoutResult>() }
        val layout = layouts[current]
        LaunchedEffect(current, state.sentenceStart, layout, offset) {
            val position = (state.sentenceStart - starts[current]).coerceAtLeast(0)
            val dy = layout?.let { it.getLineTop(it.getLineForOffset(position.coerceAtMost(it.layoutInput.text.length))).toInt() } ?: 0
            if (kotlin.math.abs(list.firstVisibleItemIndex - current) > 6) list.scrollToItem(current, dy)
            else list.animateScrollToItem(current, dy)
        }
        LazyColumn(state = list, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = padding, bottom = maxHeight * .58f)) {
            items(starts.size) { i ->
                val start = starts[i]
                val end = starts.getOrNull(i + 1) ?: body.length
                val line = body.substring(start, end).trimEnd()
                DisposableEffect(i) { onDispose { layouts.remove(i) } }
                if (line.isNotEmpty()) Text(buildAnnotatedString {
                    append(line)
                    val a = (state.sentenceStart - start).coerceAtLeast(0)
                    val b = (state.sentenceEnd + 1 - start).coerceAtMost(length)
                    if (a < b) addStyle(SpanStyle(color = mark), a, b)
                }, Modifier.padding(bottom = 14.dp), color = if (i == current) ink else ink.copy(alpha = .55f),
                    fontSize = 21.sp, lineHeight = 34.sp, onTextLayout = { if (i == current) layouts[i] = it })
            }
        }
    }
}

private fun timeLabel(seconds: Int) = "%02d:%02d".format(seconds / 60, seconds % 60)

@Composable
fun ListeningPage(state: TtsState, collapse: () -> Unit, read: () -> Unit) {
    val ctx = LocalContext.current
    val p = LocalInkPalette.current
    val prefs = remember { ctx.getSharedPreferences("listening", 0) }
    var paper by remember { mutableStateOf(Paper.entries.find { it.name == prefs.getString("paper", null) } ?: Paper.AUTO) }
    val ink = if (paper == Paper.AUTO) p.textPrimary else Color(paper.ink)
    val mark = if (paper == Paper.AUTO) p.accent else Color(paper.mark)
    var sheet by rememberSaveable { mutableStateOf("") }
    val dismiss = { sheet = "" }
    BackHandler { if (sheet.isEmpty()) collapse() else dismiss() }
    fun seek(index: Int, offset: Int = 0) = TtsService.seek(ctx, state.bookId, index, offset)
    val length = state.body.length.coerceAtLeast(1)
    val cps = 4.5f * state.rate.coerceIn(.5f, 2.5f)
    var drag by remember(state.bookId, state.chapterIndex) { mutableStateOf<Float?>(null) }
    val fraction = drag ?: state.chapterProgress
    val title = state.chapterTitle.ifBlank { "第 ${state.chapterIndex + 1} 章" }
    val timer = when {
        state.sleepRemainingMs > 0 -> "${(state.sleepRemainingMs + 59999) / 60000} 分"
        state.sleepMode == SleepMode.CHAPTER_END -> "章末"
        else -> "定时"
    }
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
        Backdrop(paper, state.playing)
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val compact = maxHeight < 500.dp
            Column(Modifier.align(Alignment.Center).widthIn(max = 720.dp).fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    InkIconButton(R.drawable.ic_chevron_down, "收起听书", collapse, tint = ink)
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(title, color = ink, fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!compact) Text(state.bookTitle, color = ink.copy(alpha = .65f), fontSize = 12.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    InkIconButton(R.drawable.ic_more, "更多", { sheet = "更多" }, tint = ink)
                }
                key(state.bookId, state.chapterIndex, state.body) {
                    Lyrics(state, ink, mark, Modifier.fillMaxWidth().weight(1f))
                }
                if (state.buffering || (state.engineMissing && !state.computerVoice)) {
                    Text(if (state.buffering) "正在准备语音…" else "系统朗读引擎不可用，请检查音色设置",
                        Modifier.align(Alignment.CenterHorizontally), color = mark, fontSize = 13.sp)
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    for (direction in listOf(-1, 1)) {
                        if (direction == 1) {
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("约 ${timeLabel((length * fraction / cps).toInt())} / ${timeLabel((length / cps).toInt())}",
                                    color = ink.copy(alpha = .78f), fontSize = 12.sp)
                                Slider(fraction, { drag = it }, Modifier.height(32.dp),
                                    onValueChangeFinished = {
                                        drag?.let { seek(state.chapterIndex, (length * it).toInt()) }
                                        drag = null
                                    }, colors = SliderDefaults.colors(thumbColor = ink, activeTrackColor = ink,
                                        inactiveTrackColor = ink.copy(alpha = .22f)))
                            }
                        }
                        Text(if (direction < 0) "−15s" else "+15s", Modifier.clip(CircleShape).clickable {
                            val target = (state.sentenceStart + direction * cps * 15).roundToInt()
                            val offset = if (direction > 0) maxOf(target, state.sentenceEnd + 1) else target
                            seek(state.chapterIndex, offset.coerceIn(0, length))
                        }.padding(horizontal = 8.dp, vertical = 14.dp), color = ink, fontSize = 13.sp)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable { sheet = "目录" }.padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        InkIcon(R.drawable.ic_toc, null, tint = ink)
                        Text("目录", color = ink, fontSize = 12.sp)
                    }
                    InkIconButton(R.drawable.ic_prev, "上一章", { seek(state.chapterIndex - 1) },
                        tint = ink, enabled = state.chapterIndex > 0, size = 27)
                    InkIconButton(state.playIcon, state.label, { TtsService.send(ctx, state.toggle) },
                        tint = ink, size = if (compact) 34 else 46)
                    InkIconButton(R.drawable.ic_next, "下一章", { seek(state.chapterIndex + 1) },
                        tint = ink, enabled = state.chapterIndex + 1 < state.totalChapters, size = 27)
                    Column(Modifier.clip(RoundedCornerShape(12.dp)).clickable { sheet = "定时关闭" }.padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        InkIcon(R.drawable.ic_timer, null, tint = ink)
                        Text(timer, color = ink, fontSize = 12.sp)
                    }
                }
                Row(Modifier.padding(horizontal = 16.dp, vertical = if (compact) 4.dp else 22.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    @Composable fun Card(name: String, value: String, action: () -> Unit) {
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                            .background(ink.copy(alpha = .09f)).clickable(onClick = action)
                            .padding(horizontal = 10.dp, vertical = if (compact) 10.dp else 16.dp)) {
                            Text(name, color = ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                            if (!compact) Text(value, Modifier.padding(top = 6.dp), color = ink.copy(alpha = .66f),
                                fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Card("语速", "%.1f ×".format(state.rate)) { sheet = "语速与音调" }
                    Card("音色设置", if (state.computerVoice) state.computerModel else "系统语音") { sheet = "音色设置" }
                    Card("边听边读", title, read)
                }
            }
        }
        if (sheet.isNotEmpty()) InkSheet(dismiss, sheet, wrapContentHeight = sheet != "目录") {
            @Composable fun Option(name: String, selected: Boolean = false, action: () -> Unit) {
                Text(name, Modifier.fillMaxWidth().clickable(onClick = action).padding(horizontal = 24.dp, vertical = 15.dp),
                    color = if (selected) p.accent else p.textPrimary,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            }
            when (sheet) {
                "更多" -> {
                    Option("听书背景　·　${paper.title}") { sheet = "听书背景" }
                    Option("结束听书") { TtsService.send(ctx, TtsService.ACTION_STOP) }
                }
                "听书背景" -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    Paper.entries.forEach { item ->
                        Option(item.title, paper == item) {
                            paper = item
                            prefs.edit().putString("paper", item.name).apply()
                            dismiss()
                        }
                    }
                }
                "目录" -> LazyColumn(state = rememberLazyListState(state.chapterIndex)) {
                    itemsIndexed(state.titles) { i, name ->
                        Option(name.ifBlank { "第 ${i + 1} 章" }, i == state.chapterIndex) { seek(i); dismiss() }
                    }
                }
                "定时关闭" -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    SleepMode.entries.forEach { mode ->
                        Option(when (mode) {
                            SleepMode.OFF -> "不开启"
                            SleepMode.CHAPTER_END -> "本章结束"
                            else -> "${mode.minutes} 分钟"
                        }, state.sleepMode == mode) { TtsService.setSleep(ctx, mode); dismiss() }
                    }
                }
                "音色设置" -> Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp)) {
                    ComputerVoiceSettings(remember(state.body) { SpeechLanguage.chapter(state.body) })
                    Option("系统语音设置") {
                        runCatching { ctx.startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS")) }
                            .onFailure { android.widget.Toast.makeText(ctx, "请从系统设置打开文字转语音", 0).show() }
                    }
                }
                "语速与音调" -> Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                    var rate by remember { mutableFloatStateOf(state.rate) }
                    var pitch by remember { mutableFloatStateOf(state.pitch) }
                    val commit = { TtsService.setVoice(ctx, rate, pitch) }
                    Text("语速　%.1f ×".format(rate), color = p.textPrimary)
                    Slider(rate, { rate = it }, valueRange = .5f..2.5f, steps = 19, onValueChangeFinished = commit)
                    Text("音调　%.1f".format(pitch), color = p.textPrimary)
                    Slider(pitch, { pitch = it }, valueRange = .5f..2f, steps = 14, onValueChangeFinished = commit)
                }
            }
        }
    }
}
