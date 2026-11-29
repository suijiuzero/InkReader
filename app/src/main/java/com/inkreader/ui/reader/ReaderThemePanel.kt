package com.inkreader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.disabled
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkreader.R
import com.inkreader.data.model.ReaderBackground
import com.inkreader.ui.component.InkTextButton
import com.inkreader.ui.theme.LocalInkPalette
import com.inkreader.ui.theme.paletteFor
import kotlin.math.max
import kotlin.math.roundToInt

internal val backgroundNames = listOf(R.string.background_none, R.string.background_paper, R.string.background_aged,
    R.string.background_bamboo, R.string.background_mountains, R.string.background_mist,
    R.string.background_sunlight, R.string.background_night, R.string.background_stars)

/** An embedded panel, replacing only the scrubber/auto-turn rows above the five fixed actions. */
@Composable
internal fun ReaderThemePanel(session: ReaderSession, working: Boolean, onImport: () -> Unit,
    onPosition: () -> Unit, onDelete: () -> Unit, onFollowGlobal: () -> Unit) {
    val p = LocalInkPalette.current
    val config = session.background
    val opacityLabel = stringResource(R.string.background_opacity)
    val blurLabel = stringResource(R.string.background_blur)
    val rowState = rememberLazyListState()
    val ids = ReaderBackground.builtins + session.backgroundFavorites.map { "custom:$it" }
    LaunchedEffect(config.id, ids) {
        val index = ids.indexOf(config.id)
        val visible = rowState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
        if (index >= 0 && (visible == null || visible.offset < rowState.layoutInfo.viewportStartOffset ||
            visible.offset + visible.size > rowState.layoutInfo.viewportEndOffset)) rowState.scrollToItem(index)
    }
    Column(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * .45f).dp)
        .pointerInput(Unit) { awaitPointerEventScope { while (true) {
            awaitPointerEvent(PointerEventPass.Final).changes.forEach {
                if (!it.pressed && it.previousPressed && !it.isConsumed) it.consume()
            }
        } } }.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.background_colors), color = p.textSecondary, fontSize = 12.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            ReaderThemes.forEach { (theme, label) ->
                val name = stringResource(label); val chosen = session.prefs.theme == theme
                Box(Modifier.size(44.dp).clip(CircleShape).background(paletteFor(theme).background)
                    .border(if (chosen) 2.dp else 1.dp, if (chosen) p.accent else p.textFaint.copy(alpha = .4f), CircleShape)
                    .semantics { contentDescription = name; selected = chosen }
                    .clickable(enabled = !working) { session.updatePrefs({ it.copy(theme = theme) }) }, contentAlignment = Alignment.Center) {
                    if (chosen) Text("✓", color = p.accent, fontSize = 20.sp)
                }
            }
        }
        Text(stringResource(R.string.background_label), color = p.textSecondary, fontSize = 12.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        LazyRow(state = rowState, modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            itemsIndexed(ReaderBackground.builtins, key = { _, id -> id }) { index, id ->
                BackgroundChoice(id, stringResource(backgroundNames[index]), session, working) {
                    session.updateBackground(config.copy(id = id, focusX = .5f, focusY = .5f, zoom = 1f))
                }
            }
            itemsIndexed(session.backgroundFavorites, key = { _, key -> key }) { index, key ->
                BackgroundChoice("custom:$key", stringResource(R.string.background_custom_number, index + 1), session, working) {
                    session.updateBackground(config.copy(id = "custom:$key", focusX = .5f, focusY = .5f, zoom = 1f))
                }
            }
        }
                Column(Modifier.width(72.dp).clickable(enabled = !working, onClick = onImport), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(7.dp)).background(p.surfaceHigh)
                        .border(1.dp, p.divider, RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
                        Text("+", fontSize = 26.sp, color = p.textSecondary)
                    }
                    Text(stringResource(R.string.background_custom), fontSize = 11.sp, color = p.textSecondary,
                        modifier = Modifier.padding(top = 4.dp), maxLines = 1)
                }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.background_opacity), color = p.textSecondary, fontSize = 12.sp)
            Text("${(config.opacity * 100).roundToInt()}%", color = p.textPrimary, fontSize = 12.sp)
        }
        BackgroundSlider(config.opacity, 0f..1f, opacityLabel, !working && config.id != "none") {
            session.updateBackground(config.copy(opacity = it))
        }
        if (config.custom) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.background_blur), color = p.textSecondary, fontSize = 12.sp)
                Text("${config.blur}", color = p.textPrimary, fontSize = 12.sp)
            }
            BackgroundSlider(config.blur.toFloat(), 0f..24f, blurLabel, !working, steps = 23) {
                session.updateBackground(config.copy(blur = it.roundToInt()))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (!working) {
                    InkTextButton(stringResource(R.string.background_position), onClick = onPosition)
                    InkTextButton(stringResource(R.string.background_delete), color = p.textSecondary, onClick = onDelete)
                }
            }
        }
        Text(stringResource(if (session.backgroundInherited) R.string.background_inherited else R.string.background_book_only),
            color = p.textFaint, fontSize = 11.sp)
        if (working) Text(stringResource(R.string.background_working), color = p.textSecondary, fontSize = 12.sp)
        else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            InkTextButton(stringResource(R.string.background_follow_global), onClick = onFollowGlobal)
            InkTextButton(stringResource(R.string.background_make_global)) { session.makeBackgroundGlobal() }
        }
        if (!working) InkTextButton(stringResource(R.string.background_reset)) { session.updateBackground(ReaderBackground()) }
    }
}

/** Matches the reader scrubber while retaining an accessible Android seek-bar action. */
@Composable
private fun BackgroundSlider(value: Float, range: ClosedFloatingPointRange<Float>, label: String,
    enabled: Boolean, steps: Int = 0, onChange: (Float) -> Unit) {
    val p = LocalInkPalette.current
    val latest = rememberUpdatedState(onChange)
    var dragging by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(40.dp).semantics {
        contentDescription = label
        progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(range), range, steps)
        if (!enabled) disabled()
        setProgress { target -> if (enabled) { latest.value(target.coerceIn(range)); true } else false }
    }.then(if (enabled) Modifier.pointerInput(range) {
        val radius = 8.dp.toPx()
        fun update(x: Float) {
            val fraction = ((x - radius) / (size.width - radius * 2).coerceAtLeast(1f)).coerceIn(0f, 1f)
            latest.value(range.start + fraction * (range.endInclusive - range.start))
        }
        awaitEachGesture {
            val down = awaitFirstDown(); down.consume(); dragging = true
            try { update(down.position.x); drag(down.id) { it.consume(); update(it.position.x) } }
            finally { dragging = false }
        }
    } else Modifier)) {
        Canvas(Modifier.fillMaxSize()) {
            val start = 8.dp.toPx(); val end = (size.width - start).coerceAtLeast(start + 1)
            val x = start + (end - start) * ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
            val y = size.height / 2
            drawLine(p.divider, Offset(start, y), Offset(end, y), 3.dp.toPx(), StrokeCap.Round)
            drawLine(if (enabled) p.accent else p.textFaint, Offset(start, y), Offset(x, y), 3.dp.toPx(), StrokeCap.Round)
            drawCircle(if (enabled) p.accent else p.textFaint, (if (dragging) 9.dp else 7.dp).toPx(), Offset(x, y))
        }
    }
}

@Composable
private fun BackgroundChoice(id: String, name: String, session: ReaderSession, working: Boolean, onClick: () -> Unit) {
    val p = LocalInkPalette.current
    val selected = session.background.id == id
    val sample = rememberBackgroundPaint(ReaderBackground(id, opacity = if (id.startsWith("custom:")) 1f else .85f), session.backgroundAssets)
    Column(Modifier.width(72.dp).semantics { contentDescription = name; this.selected = selected }
        .clickable(enabled = !working, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        CompositionLocalProvider(LocalReaderBackground provides sample) {
            Box(Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(7.dp)).readerPaper()
                .border(if (selected) 2.dp else 1.dp, if (selected) p.accent else p.divider, RoundedCornerShape(7.dp)))
        }
        Text(name, fontSize = 11.sp, color = if (selected) p.accent else p.textSecondary,
            modifier = Modifier.padding(top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Focal coordinates are normalized, so the same saved image can fill any orientation. */
internal fun moveBackgroundCrop(config: ReaderBackground, width: Int, height: Int, vw: Float, vh: Float,
    panX: Float, panY: Float, factor: Float, centerX: Float, centerY: Float): ReaderBackground {
    if (vw <= 0 || vh <= 0 || width <= 0 || height <= 0) return config
    val oldScale = max(vw / width, vh / height) * config.zoom
    val zoom = (config.zoom * factor).coerceIn(1f, 3f)
    val scale = max(vw / width, vh / height) * zoom
    val oldW = vw / oldScale; val oldH = vh / oldScale
    val w = vw / scale; val h = vh / scale
    val left = (width - oldW) * config.focusX + centerX / oldScale - (centerX + panX) / scale
    val top = (height - oldH) * config.focusY + centerY / oldScale - (centerY + panY) / scale
    return config.copy(zoom = zoom, focusX = if (width - w <= .01f) .5f else (left / (width - w)).coerceIn(0f, 1f),
        focusY = if (height - h <= .01f) .5f else (top / (height - h)).coerceIn(0f, 1f))
}

@Composable
internal fun BackgroundPositionEditor(session: ReaderSession, initial: ReaderBackground, onDismiss: () -> Unit) {
    val p = LocalInkPalette.current
    var draft by remember(initial.id) { mutableStateOf(initial) }
    val paint = rememberBackgroundPaint(draft.copy(opacity = 1f, blur = 0), session.backgroundAssets)
    val current = rememberUpdatedState(draft)
    BackHandler(onBack = onDismiss)
    CompositionLocalProvider(LocalReaderBackground provides paint) {
        Box(Modifier.fillMaxSize().readerPaper().pointerInput(paint.image) {
            detectTransformGestures { center, pan, zoom, _ ->
                val image = paint.image ?: return@detectTransformGestures
                draft = moveBackgroundCrop(current.value, image.width, image.height, size.width.toFloat(), size.height.toFloat(),
                    pan.x, pan.y, zoom, center.x, center.y)
            }
        }) {
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(p.background)
                .statusBarsPadding().padding(12.dp)) {
                Text(stringResource(R.string.background_position), color = p.textPrimary, fontSize = 17.sp)
                Text(stringResource(R.string.background_position_hint), color = p.textSecondary, fontSize = 12.sp)
            }
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(p.background).navigationBarsPadding()
                .padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                InkTextButton(stringResource(R.string.action_cancel), onClick = onDismiss)
                InkTextButton(stringResource(R.string.background_reset_position)) { draft = draft.copy(focusX = .5f, focusY = .5f, zoom = 1f) }
                InkTextButton(stringResource(R.string.action_save)) { session.updateBackground(draft); onDismiss() }
            }
        }
    }
}
