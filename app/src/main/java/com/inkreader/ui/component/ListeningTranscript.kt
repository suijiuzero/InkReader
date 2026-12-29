package com.inkreader.ui.component

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.unit.*
import com.inkreader.R
import com.inkreader.tts.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A continuous chapter viewport. Manual browsing is independent of the TTS cursor;
 * only the explicit play action seeks. Lyrics are lazy and keep original offsets.
 */
@Composable
internal fun ListeningTranscript(
    state: TtsState, ink: Color, mark: Color, buttonInk: Color, modifier: Modifier,
    controlsVisible: Boolean, followRequest: Int, pageInteracting: Boolean, pageInteraction: Int,
    onToggleControls: () -> Unit
) {
    val context = LocalContext.current
    val toggleControls by rememberUpdatedState(onToggleControls)
    var browseInteraction by remember { mutableIntStateOf(0) }
    val semantics = modifier.pointerInput(Unit) {
        detectTapGestures(onLongPress = {}, onTap = { browseInteraction++; toggleControls() })
    }.semantics {
        contentDescription = "小说正文"
        stateDescription = if (controlsVisible) "播放面板已显示" else "播放面板已隐藏"
        onClick(label = if (controlsVisible) "隐藏播放面板" else "显示播放面板") {
            browseInteraction++
            toggleControls()
            true
        }
    }
    val body = state.body
    val spans by produceState(emptyList<LyricSpan>(), body) {
        value = emptyList()
        value = withContext(Dispatchers.Default) { lyricSpans(body) }
    }
    if (spans.isEmpty() || spans.last().endExclusive > body.length) {
        Spacer(semantics)
        return
    }
    // The index is computed only when the chapter or speech cursor changes.
    val current = remember(spans, state.sentenceStart) {
        var lo = 0
        var hi = spans.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (spans[mid].start <= state.sentenceStart) lo = mid + 1 else hi = mid
        }
        (lo - 1).coerceAtLeast(0)
    }
    // Do not save an exploratory scroll position across closing/reopening or rotation.
    val list = remember { LazyListState(firstVisibleItemIndex = current) }
    var browsing by remember { mutableStateOf(false) }
    var pendingOffset by remember { mutableStateOf<Int?>(null) }
    //  An external, explicit transport seek also returns to the real reading cursor.
    LaunchedEffect(followRequest) {
        browsing = false
        pendingOffset = null
    }
    val scrollObserver = remember(list) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput &&
                    (available.y < 0f && list.canScrollForward || available.y > 0f && list.canScrollBackward)) {
                    browsing = true
                    pendingOffset = null
                    browseInteraction++
                }
                return Offset.Zero
            }
        }
    }
    // Choose the *visible* paragraph under the center of the viewport. This is
    // independent of the current TTS sentence; moving the list never performs a seek.
    val candidate by remember(list) {
        derivedStateOf {
            val info = list.layoutInfo
            val anchor = (info.viewportStartOffset + info.viewportEndOffset) / 2
            info.visibleItemsInfo.asSequence()
                .filter { spans.getOrNull(it.index)?.speechStart != null }
                .minByOrNull { lyricFocusDistance(anchor, it.offset, it.size) }?.index
        }
    }
    // A tap on the candidate triggers a single seek+play service command. Wait
    // for the acknowledged sentence to prevent flashing the old reading position.
    LaunchedEffect(pendingOffset, state.playing, state.sentenceStart, state.sentenceEnd) {
        val target = pendingOffset
        if (target != null && state.playing && target in state.sentenceStart..state.sentenceEnd) {
            pendingOffset = null
            browsing = false
        }
    }
    LaunchedEffect(pendingOffset) {
        if (pendingOffset != null) {
            delay(1800)
            pendingOffset = null // Allow retry if the service could not accept the command.
        }
    }
    // Wait for fingers, fling, wheel movement and other page controls to finish.
    // A new input restarts the full three seconds. Re-entering follow mode only
    // changes the viewport, never the actual playback cursor or play/pause state.
    LaunchedEffect(browsing, list.isScrollInProgress, pageInteracting, pageInteraction,
        browseInteraction, pendingOffset) {
        if (browsing && !list.isScrollInProgress && !pageInteracting && pendingOffset == null) {
            delay(3000)
            browsing = false
        }
    }

    BoxWithConstraints(semantics.clipToBounds()) {
        val viewportHeight = with(LocalDensity.current) { maxHeight.roundToPx() }
        val rowPaddingTop = with(LocalDensity.current) { (if (spans[current].continued) 0.dp else 12.dp).roundToPx() }
        val listPaddingTop = with(LocalDensity.current) { 10.dp.roundToPx() }
        val layouts = remember(body) { mutableStateMapOf<Int, TextLayoutResult>() }
        // Smoothly recenter the narrated sentence after pane expansion/rotation,
        // rather than running a competing scroll on every animation frame.
        var resizeEpoch by remember { mutableIntStateOf(0) }
        LaunchedEffect(maxWidth, maxHeight) {
            delay(260)
            resizeEpoch++
        }
        LaunchedEffect(current, state.sentenceStart, browsing, resizeEpoch, followRequest) {
            if (browsing) return@LaunchedEffect
            val position = (state.sentenceStart - spans[current].start).coerceAtLeast(0)
            var layout = layouts[current]
            if (layout == null) {
                val height = list.layoutInfo.viewportSize.height.takeIf { it > 0 } ?: viewportHeight
                list.animateScrollToItem(current, rowPaddingTop + listPaddingTop - height / 2)
                layout = withTimeoutOrNull(350L) {
                    snapshotFlow { layouts[current] }.filterNotNull().first()
                }
            }
            val centerLine = layout?.let {
                val line = it.getLineForOffset(position.coerceAtMost(it.layoutInput.text.length))
                (it.getLineTop(line) + it.getLineBottom(line)) / 2
            } ?: 0f
            val actualHeight = list.layoutInfo.viewportSize.height.takeIf { it > 0 } ?: viewportHeight
            val offset = centerLine.toInt() + rowPaddingTop + listPaddingTop - actualHeight / 2
            list.animateScrollToItem(current, offset)
        }
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize().nestedScroll(scrollObserver)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(Brush.verticalGradient(
                        0f to Color.Transparent, .055f to Color.Black,
                        .945f to Color.Black, 1f to Color.Transparent
                    ), blendMode = BlendMode.DstIn)
                },
            // No artificial centering padding: chapter boundaries stay natural,
            // and adjacent paragraphs fill the newly expanded reading viewport.
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp)
        ) {
            items(spans.size, key = { spans[it].start }) { i ->
                val span = spans[i]
                val paragraph = remember(body, span) { body.substring(span.start, span.endExclusive) }
                val selected = browsing && candidate == i
                val shape = RoundedCornerShape(12.dp)
                DisposableEffect(i) { onDispose { layouts.remove(i) } }
                val blank = span.speechStart == null
                Box(Modifier.fillMaxWidth().padding(
                    top = if (span.continued || blank) 0.dp else 4.dp,
                    bottom = if (span.continues || blank) 0.dp else 4.dp)
                    .clip(shape)
                    .then(if (selected) Modifier
                        .background(ink.copy(alpha = .10f))
                        .border(1.dp, ink.copy(alpha = .24f), shape)
                        .semantics { contentDescription = "定位段落"; stateDescription = "滑动定位，可从此处播放" }
                    else Modifier)
                    .padding(start = 12.dp, end = 12.dp,
                        top = if (span.continued || blank) 0.dp else 8.dp,
                        bottom = if (span.continues || blank) 0.dp else 8.dp)) {
                    Text(buildAnnotatedString {
                        append(paragraph)
                        val a = (state.sentenceStart - span.start).coerceAtLeast(0)
                        val b = (state.sentenceEnd + 1 - span.start).coerceAtMost(length)
                        if (a < b) addStyle(SpanStyle(color = mark), a, b)
                    }, color = when {
                        i == current -> ink
                        selected -> ink.copy(alpha = .94f)
                        else -> ink.copy(alpha = .65f)
                    }, fontSize = 21.sp, lineHeight = 34.sp,
                        style = LocalTextStyle.current.copy(textIndent = TextIndent(0.sp, 0.sp)),
                        onTextLayout = { if (i == current) layouts[i] = it })
                }
            }
        }

        if (browsing && candidate != null) {
            val selectedIndex = candidate!!
            // A small pill sits on the top-right frame boundary, independent of
            // text measurement. It remains reachable even in a very tall paragraph.
            Box(Modifier.align(Alignment.TopEnd).padding(end = 12.dp).offset {
                val info = list.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.index == selectedIndex }
                val localTop = (item?.offset ?: 0) - info.viewportStartOffset
                val pill = 44.dp.roundToPx()
                IntOffset(0, (localTop - pill / 2).coerceIn(0, (viewportHeight - pill).coerceAtLeast(0)))
            }) {
                Row(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(13.dp))
                    .background(ink)
                    .semantics { contentDescription = "从此处播放" }
                    .clickable(enabled = pendingOffset == null, role = Role.Button) {
                        val target = spans[selectedIndex].speechStart ?: return@clickable
                        pendingOffset = target
                        TtsService.seek(context, state.bookId, state.chapterIndex, target, resume = true)
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    InkIcon(R.drawable.ic_play, null, tint = buttonInk, size = 15)
                    Text("播放", color = buttonInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }

        }
    }
}
