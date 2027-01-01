package com.inkreader.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkreader.R
import com.inkreader.ui.component.InkChip
import com.inkreader.ui.component.InkIcon
import com.inkreader.ui.component.InkIconButton
import com.inkreader.ui.component.InkTextButton
import com.inkreader.ui.component.InkTextField
import com.inkreader.ui.theme.HighlightColors
import com.inkreader.ui.theme.InkType
import com.inkreader.ui.theme.LocalInkPalette

private val BarShape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
private val BarShapeTop = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)

// ==================== 顶栏 ====================

@Composable
fun ReaderTopBar(
    bookTitle: String,
    chapterTitle: String,
    onBack: () -> Unit,
    onToc: () -> Unit,
    onMore: () -> Unit,
    onTitleClick: () -> Unit
) {
    val p = LocalInkPalette.current
    val topInset = maxOf(
        WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
        WindowInsets.displayCutout.asPaddingValues().calculateTopPadding(),
        12.dp
    )
    Column(
        Modifier
            .fillMaxWidth()
            .background(p.background)
            .padding(top = topInset)
    ) {
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InkIconButton(R.drawable.ic_arrow_back, stringResource(R.string.action_back_home), onBack, tint = p.textPrimary)
            Column(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onTitleClick() }
                    .padding(vertical = 4.dp)
            ) {
                Text(
                    text = chapterTitle,
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = p.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = bookTitle,
                    style = InkType.Caption.copy(fontSize = 11.sp),
                    color = p.textFaint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            InkIconButton(R.drawable.ic_toc, stringResource(R.string.reader_toc), onToc, tint = p.textSecondary)
            InkIconButton(R.drawable.ic_more, stringResource(R.string.reader_chapter_manage), onMore, tint = p.textSecondary)
        }
    }
}

// ==================== 底栏 ====================

@Composable
fun ReaderBottomBar(
    autoTurning: Boolean,
    onAutoTurn: () -> Unit,
    onAutoTurnSettings: () -> Unit,
    chapterIndex: Int,
    chapterCount: Int,
    chapterTitleOf: (Int) -> String,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    seekMap: BookPageSeekMap,
    seekFraction: Float,
    onSeekPage: (BookPageTarget) -> Unit,
    onToc: () -> Unit,
    onTheme: () -> Unit,
    onSettings: () -> Unit,
    onTts: () -> Unit,
    onVoiceSettings: () -> Unit,
    onSearch: () -> Unit,
    themeExpanded: Boolean = false,
    themePanel: (@Composable () -> Unit)? = null
) {
    val p = LocalInkPalette.current
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(
        Modifier
            .fillMaxWidth()
            .clip(BarShapeTop)
            .background(p.background)
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.divider))
        if (themePanel != null) { themePanel() } else {
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            InkTextButton(
                stringResource(if (autoTurning) R.string.reader_auto_turn_stop else R.string.reader_auto_turn),
                onClick = onAutoTurn
            )
            InkIconButton(
                R.drawable.ic_settings, stringResource(R.string.reader_auto_turn_settings),
                onClick = onAutoTurnSettings, size = 18
            )
        }
        BookPageScrubber(
            chapterIndex = chapterIndex,
            chapterCount = chapterCount,
            titleOf = chapterTitleOf,
            onPrev = onPrevChapter,
            onNext = onNextChapter,
            seekMap = seekMap,
            seekFraction = seekFraction,
            onSeek = onSeekPage
        )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.divider))
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp, bottom = bottomInset + 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BarItem(R.drawable.ic_toc, stringResource(R.string.reader_toc), Modifier.weight(1f), onToc)
            BarItem(if (themeExpanded) R.drawable.ic_down else R.drawable.ic_theme, stringResource(if (themeExpanded) R.string.background_collapse else R.string.reader_theme), Modifier.weight(1f), onTheme)
            BarItem(R.drawable.ic_headphones, stringResource(R.string.reader_read_aloud), Modifier.weight(1f), onTts, onVoiceSettings)
            BarItem(R.drawable.ic_search, stringResource(R.string.action_search), Modifier.weight(1f), onSearch)
            BarItem(R.drawable.ic_settings, stringResource(R.string.action_settings), Modifier.weight(1f), onSettings)
        }
    }
}

@Composable
private fun BookPageScrubber(
    chapterIndex: Int,
    chapterCount: Int,
    titleOf: (Int) -> String,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    seekMap: BookPageSeekMap,
    seekFraction: Float,
    onSeek: (BookPageTarget) -> Unit
) {
    val p = LocalInkPalette.current
    val knobR = with(LocalDensity.current) { 6.dp.toPx() }
    var trackWidth by remember { mutableFloatStateOf(0f) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var dragMap by remember { mutableStateOf<BookPageSeekMap?>(null) }
    val latestMap by rememberUpdatedState(seekMap)
    val latestSeek by rememberUpdatedState(onSeek)
    val fraction = dragFraction ?: seekFraction
    val map = dragMap ?: seekMap
    val target = map.targetAt(fraction)
    val pageCount = target?.let { map.pagesInChapter(it.chapterIndex) }
    val preview = if (target == null) "" else if (pageCount != null) stringResource(
        R.string.reader_page_preview, target.chapterIndex + 1, (target.pageIndex ?: 0) + 1,
        pageCount, titleOf(target.chapterIndex)
    ) else stringResource(R.string.reader_pages_pending, target.chapterIndex + 1, titleOf(target.chapterIndex))
    val progressLabel = stringResource(R.string.reader_book_page_progress)

    fun fractionAt(x: Float): Float = ((x - knobR) / (trackWidth - 2 * knobR).coerceAtLeast(1f)).coerceIn(0f, 1f)

    Column(Modifier.fillMaxWidth()) {
        AnimatedVisibility(visible = dragFraction != null) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    text = preview,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 11.5.sp,
                    color = p.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(p.surfaceHigh)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ChapterStepButton(stringResource(R.string.reader_prev_chapter), enabled = chapterIndex > 0, onClick = onPrev)
            Box(
                Modifier.weight(1f).height(34.dp)
                    .onSizeChanged { trackWidth = it.width.toFloat() }
                    .semantics {
                        contentDescription = progressLabel
                        stateDescription = preview
                        progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                        setProgress { value ->
                            val requested = if (value.isFinite()) latestMap.targetAt(value) else null
                            if (requested != null) latestSeek(requested)
                            requested != null
                        }
                    }
                    .pointerInput(chapterCount, chapterIndex, knobR) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            // Counts may finish while a finger is down; keep that gesture's map stable.
                            val gestureMap = latestMap
                            dragMap = gestureMap
                            dragFraction = fractionAt(down.position.x)
                            try {
                                val completed = drag(down.id) { change ->
                                    change.consume()
                                    dragFraction = fractionAt(change.position.x)
                                }
                                if (completed) gestureMap.targetAt(dragFraction ?: 0f)?.let(latestSeek)
                            } finally {
                                dragFraction = null
                                dragMap = null
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Canvas(Modifier.fillMaxWidth().height(34.dp)) {
                    val cy = size.height / 2f
                    val barH = 3.dp.toPx()
                    val startX = knobR
                    val endX = (size.width - knobR).coerceAtLeast(startX)
                    val x = startX + (endX - startX) * fraction
                    drawLine(p.divider, Offset(startX, cy), Offset(endX, cy), barH, StrokeCap.Round)
                    drawLine(p.accent, Offset(startX, cy), Offset(x, cy), barH, StrokeCap.Round)
                    drawCircle(p.accent, if (dragFraction != null) knobR * 1.5f else knobR, Offset(x, cy))
                }
            }
            ChapterStepButton(stringResource(R.string.reader_next_chapter), enabled = chapterIndex < chapterCount - 1, onClick = onNext)
        }
    }
}

@Composable
private fun ChapterStepButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val p = LocalInkPalette.current
    Box(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            fontFamily = FontFamily.SansSerif,
            fontSize = 12.5.sp,
            color = if (enabled) p.textSecondary else p.textFaint.copy(alpha = 0.5f),
            maxLines = 1
        )
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun BarItem(icon: Int, label: String, modifier: Modifier = Modifier, onClick: () -> Unit,
                    onLongClick: (() -> Unit)? = null) {
    val p = LocalInkPalette.current
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick,
                onLongClickLabel = if (onLongClick != null) stringResource(R.string.sheets_tts_title) else null)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        InkIcon(icon, label, tint = p.textSecondary, size = 21)
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            style = InkType.Caption.copy(fontSize = 10.5.sp),
            color = p.textFaint
        )
    }
}

// ==================== 选中操作条（含「从此处拆分为下一章」） ====================

@Composable
fun SelectionBar(
    text: String,
    tagged: Boolean,
    activeColor: Int?,
    onExpandSentence: () -> Unit,
    onExpandParagraph: () -> Unit,
    onTag: () -> Unit,
    onReadAloud: () -> Unit,
    onHighlight: (Int) -> Unit,
    onNote: (String) -> Unit,
    onCancel: () -> Unit,
    onSplitHere: () -> Unit = {}
) {
    val p = LocalInkPalette.current
    var noteDialog by remember { mutableStateOf(false) }
    var noteText by remember { mutableStateOf("") }
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    Column(
        Modifier
            .fillMaxWidth()
            .clip(BarShape)
            .background(p.surfaceHigh)
            .padding(top = topInset)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.width(3.dp).height(20.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(p.accent)
            )
            Spacer(Modifier.width(11.dp))
            Text(
                text = text.ifBlank { stringResource(R.string.reader_selected) },
                fontFamily = FontFamily.SansSerif,
                fontSize = 13.sp,
                color = p.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(6.dp))
            InkChip(text = stringResource(R.string.reader_expand_sentence), onClick = onExpandSentence)
            Spacer(Modifier.width(5.dp))
            InkChip(text = stringResource(R.string.reader_expand_paragraph), onClick = onExpandParagraph)
            Spacer(Modifier.width(5.dp))
            InkChip(text = stringResource(R.string.reader_split_from_here), onClick = onSplitHere)
            InkIconButton(R.drawable.ic_close, stringResource(R.string.reader_cancel_selection), onCancel, tint = p.textFaint, size = 18)
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(p.divider))

        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                HighlightColors.forEachIndexed { i, c ->
                    val on = activeColor == i
                    Box(
                        Modifier
                            .size(25.dp)
                            .clip(CircleShape)
                            .background(c)
                            .border(
                                width = if (on) 2.dp else 1.dp,
                                color = if (on) p.accent else p.divider,
                                shape = CircleShape
                            )
                            .clickable { onHighlight(i) },
                        contentAlignment = Alignment.Center
                    ) {
                        if (on) InkIcon(R.drawable.ic_close, stringResource(R.string.reader_remove_highlight), tint = Color.White, size = 12)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                InkIconButton(
                    res = if (tagged) R.drawable.ic_bookmark else R.drawable.ic_bookmark_outline,
                    contentDescription = if (tagged) stringResource(R.string.reader_untag_range) else stringResource(R.string.reader_tag_range),
                    onClick = onTag,
                    tint = if (tagged) p.accent else p.textSecondary,
                    size = 19
                )
                InkIconButton(R.drawable.ic_headphones, stringResource(R.string.reader_read_from_here), onReadAloud, tint = p.textSecondary, size = 19)
                InkIconButton(R.drawable.ic_note, stringResource(R.string.reader_write_note), { noteDialog = true }, tint = p.textSecondary, size = 19)
            }
        }
    }

    if (noteDialog) {
        NoteDialog(
            quote = text,
            initial = noteText,
            onDismiss = { noteDialog = false },
            onConfirm = {
                noteText = it
                noteDialog = false
                onNote(it)
            }
        )
    }
}

@Composable
private fun NoteDialog(
    quote: String,
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val p = LocalInkPalette.current
    var value by remember { mutableStateOf(initial) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surfaceHigh,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(20.dp),
        title = {
            Text(
                stringResource(R.string.reader_write_note),
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                color = p.textPrimary
            )
        },
        text = {
            Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(p.background)
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = stringResource(
                            R.string.reader_note_quote,
                            quote.take(60) + if (quote.length > 60) "…" else ""
                        ),
                        fontSize = 12.5.sp,
                        lineHeight = 19.sp,
                        color = p.textSecondary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(12.dp))
                InkTextField(
                    value = value,
                    onValueChange = { value = it },
                    placeholder = stringResource(R.string.reader_note_placeholder),
                    singleLine = false,
                    minLines = 3
                )
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    InkTextButton(stringResource(R.string.action_cancel), color = p.textSecondary) { onDismiss() }
                    InkTextButton(stringResource(R.string.action_save)) { onConfirm(value) }
                }
            }
        },
        confirmButton = {}
    )
}
