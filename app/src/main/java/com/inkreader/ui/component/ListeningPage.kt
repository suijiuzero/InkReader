package com.inkreader.ui.component

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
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
import androidx.compose.ui.semantics.clearAndSetSemantics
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
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
fun ListeningPage(state: TtsState, collapse: () -> Unit, read: () -> Unit) {
    val ctx = LocalContext.current
    val p = LocalInkPalette.current
    val prefs = remember { ctx.getSharedPreferences("listening", 0) }
    var paper by remember { mutableStateOf(Paper.entries.find { it.name == prefs.getString("paper", null) } ?: Paper.AUTO) }
    val ink = if (paper == Paper.AUTO) p.textPrimary else Color(paper.ink)
    val mark = if (paper == Paper.AUTO) p.accent else Color(paper.mark)
    var sheet by rememberSaveable { mutableStateOf("") }
    ListeningSystemBars(if (sheet.isEmpty()) paper.topColor() else p.scrim.compositeOver(paper.topColor()), if (sheet.isEmpty()) paper.bottomColor() else p.surface)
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
    val voiceLabel = if (state.computerVoice) state.computerModel.ifBlank { "电脑语音" } else "系统语音"
    val speedLabel = "%.1f ×".format(state.rate)
    val open: (String) -> Unit = { sheet = it }
    @Composable fun Header() {
        Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            ListeningButton(R.drawable.ic_chevron_down, "收起听书", ink, collapse)
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                VoiceMark(mark, Modifier.size(22.dp, 14.dp))
                Text("墨阅听书", Modifier.padding(start = 7.dp), color = ink, fontSize = 14.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.Medium, letterSpacing = 1.2.sp)
            }
            ListeningButton(R.drawable.ic_more, "更多", ink, { open("更多") })
        }
    }
    @Composable fun Transcript(modifier: Modifier, compact: Boolean) {
        Column(modifier) {
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = if (compact) 2.dp else 12.dp)) {
                Text(state.bookTitle.ifBlank { "正在听书" }, color = ink.copy(alpha = .72f),
                    fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(title, Modifier.padding(top = 3.dp), color = ink, fontSize = if (compact) 20.sp else 24.sp,
                    lineHeight = if (compact) 25.sp else 31.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
            }
            key(state.bookId, state.chapterIndex, state.body) {
                Lyrics(state, ink, mark, Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
    @Composable fun Transport(compact: Boolean) {
        val strip = RoundedCornerShape(22.dp)
        Column(Modifier.fillMaxWidth().clip(strip).background(ink.copy(alpha = .04f)).border(1.dp, ink.copy(alpha = .11f), strip)
            .padding(horizontal = if (compact) 9.dp else 12.dp, vertical = 8.dp)) {
            if (state.buffering || (state.engineMissing && !state.computerVoice)) {
                Text(if (state.buffering) "正在准备语音…" else "系统朗读引擎不可用，请检查音色设置",
                    Modifier.padding(horizontal = 6.dp, vertical = 3.dp), color = ink, fontSize = 12.sp, lineHeight = 17.sp)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("约 " + timeLabel((length * fraction / cps).toInt()), fontSize = 12.sp, color = ink, fontWeight = FontWeight.SemiBold)
                Text(timeLabel((length / cps).toInt()), fontSize = 12.sp, color = ink.copy(alpha = .72f))
            }
            Slider(fraction, { drag = it }, Modifier.fillMaxWidth().height(40.dp).semantics { contentDescription = "章节进度" },
                onValueChangeFinished = { drag?.let { seek(state.chapterIndex, (length * it).toInt()) }; drag = null },
                thumb = { Box(Modifier.size(13.dp).background(ink, CircleShape)) },
                track = { slider ->
                    Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(ink.copy(alpha = .25f))) {
                        Spacer(Modifier.fillMaxWidth(slider.value.coerceIn(0f, 1f)).fillMaxHeight().background(ink))
                    }
                })
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                for (direction in listOf(-1, 1)) {
                    if (direction > 0) {
                        ListeningButton(R.drawable.ic_prev, "上一章", ink, { seek(state.chapterIndex - 1) }, enabled = state.chapterIndex > 0)
                        ListeningButton(state.playIcon, state.label, ink, { TtsService.send(ctx, state.toggle) },
                            main = true, buttonInk = paper.bottomColor())
                        ListeningButton(R.drawable.ic_next, "下一章", ink, { seek(state.chapterIndex + 1) }, enabled = state.chapterIndex + 1 < state.totalChapters)
                    }
                    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) {
                        val target = (state.sentenceStart + direction * cps * 15).roundToInt()
                        seek(state.chapterIndex, (if (direction > 0) maxOf(target, state.sentenceEnd + 1) else target).coerceIn(0, length))
                    }.semantics { contentDescription = if (direction < 0) "后退15秒" else "前进15秒" }, contentAlignment = Alignment.Center) {
                        Text(if (direction < 0) "−15s" else "+15s", fontSize = 12.sp, color = ink)
                    }
                }
            }
            Spacer(Modifier.height(7.dp))
            val actions = listOf(Triple("目录", R.drawable.ic_toc, "目录"), Triple(timer, R.drawable.ic_timer, "定时关闭"),
                Triple("语速", R.drawable.ic_listen_tune, "语速与音调"), Triple("音色设置", R.drawable.ic_headphones, "音色设置"),
                Triple("边听边读", R.drawable.ic_book, "阅读"))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val cols = if (maxWidth / LocalDensity.current.fontScale.coerceAtLeast(1f) >= 322.dp) 5 else 3
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    actions.chunked(cols).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            row.forEach { (name, icon, page) ->
                                UtilityTile(name, null, icon, ink, Modifier.weight(1f)) {
                                    if (page == "阅读") read() else open(page)
                                }
                            }
                            repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
        Backdrop(paper, state.playing)
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().then(if (sheet.isEmpty()) Modifier else Modifier.clearAndSetSemantics { }), contentAlignment = Alignment.Center) {
            val wide = maxWidth >= 600.dp && maxWidth > maxHeight * 1.3f
            val compact = maxHeight < 540.dp
            val controlsLimit = maxHeight * .60f
            Column(Modifier.widthIn(max = if (wide) 1040.dp else 680.dp).fillMaxSize()) {
                Header()
                if (wide) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        Transcript(Modifier.weight(1.05f).fillMaxHeight(), true)
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp)) {
                            Transport(true)
                        }
                    }
                } else {
                    Transcript(Modifier.weight(1f).fillMaxWidth(), compact)
                    Column(Modifier.fillMaxWidth().heightIn(max = controlsLimit).verticalScroll(rememberScrollState())
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) { Transport(compact) }
                }
            }
        }
        if (sheet.isNotEmpty()) key(sheet) {
            val heading = if (sheet == "更多") "听书首选项" else sheet
            InkSheet(dismiss, heading, wrapContentHeight = sheet != "目录", maxSheetWidth = 640.dp) {
                when (sheet) {
                    "更多" -> ListeningPreferences(paper, speedLabel + "  ·  音调 " + "%.1f".format(state.pitch),
                        voiceLabel, if (state.sleepRemainingMs > 0) "剩余 " + timer else state.sleepMode.label(), open) {
                        TtsService.send(ctx, TtsService.ACTION_STOP)
                    }
                    "听书背景" -> PaperPicker(paper) { item ->
                        paper = item
                        prefs.edit().putString("paper", item.name).apply()
                        dismiss()
                    }
                    "目录" -> LazyColumn(modifier = Modifier.selectableGroup(), state = rememberLazyListState(state.chapterIndex.coerceAtLeast(0)),
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                        itemsIndexed(state.titles) { i, name ->
                            ChoiceRow(name.ifBlank { "第 ${i + 1} 章" }, i == state.chapterIndex, { seek(i); dismiss() }, "%02d".format(i + 1))
                        }
                    }
                    "定时关闭" -> Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()
                        .padding(start = 18.dp, end = 18.dp, bottom = 16.dp)) {
                        ListeningSection("停止播放的时间")
                        PrefGroup { SleepMode.entries.forEach { mode ->
                            ChoiceRow(mode.label(), state.sleepMode == mode, { TtsService.setSleep(ctx, mode); dismiss() })
                        } }
                    }
                    "音色设置" -> Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 16.dp)) {
                        PrefGroup {
                            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                                ComputerVoiceSettings(remember(state.body) { SpeechLanguage.chapter(state.body) })
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        PrefGroup { PreferenceRow("系统语音设置", "打开设备的文字转语音设置", R.drawable.ic_settings, {
                            runCatching { ctx.startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS")) }
                                .onFailure { android.widget.Toast.makeText(ctx, "请从系统设置打开文字转语音", 0).show() }
                        }) }
                    }
                    "语速与音调" -> Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 16.dp)) {
                        var rate by remember(state.rate) { mutableFloatStateOf(state.rate) }
                        var pitch by remember(state.pitch) { mutableFloatStateOf(state.pitch) }
                        val commit = { TtsService.setVoice(ctx, rate, pitch) }
                        ListeningSection("朗读参数")
                        PrefGroup {
                            VoiceSlider("语速", rate, .5f..2.5f, 19, " ×", { rate = it }, commit)
                            ListeningRule()
                            VoiceSlider("音调", pitch, .5f..2f, 14, "", { pitch = it }, commit)
                        }
                    }
                }
            }
        }
    }
}
