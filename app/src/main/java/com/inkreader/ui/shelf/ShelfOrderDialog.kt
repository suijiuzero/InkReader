package com.inkreader.ui.shelf

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import androidx.compose.ui.zIndex
import com.inkreader.AppContainer
import com.inkreader.R
import com.inkreader.data.model.*
import com.inkreader.ui.component.BookCover
import com.inkreader.ui.theme.LocalInkPalette
import kotlinx.coroutines.*

private enum class OrderIcon { PIN, BACK, RESET }

@Composable
private fun Glyph(icon: OrderIcon, tint: Color, filled: Boolean = false) {
    Canvas(Modifier.size(20.dp)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            val pen = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val path = Path()
            when (icon) {
                OrderIcon.PIN -> {
                    path.moveTo(13f, 2f); path.lineTo(22f, 11f); path.lineTo(19f, 11f)
                    path.lineTo(14f, 16f); path.lineTo(13.5f, 20f); path.lineTo(4f, 10.5f)
                    path.lineTo(8f, 10f); path.lineTo(13f, 5f); path.close()
                    if (filled) drawPath(path, tint)
                    drawLine(tint, Offset(9f, 15f), Offset(3f, 21f), 2f, StrokeCap.Round)
                }
                OrderIcon.BACK -> {
                    path.moveTo(12f, 4f); path.lineTo(4f, 12f); path.lineTo(12f, 20f)
                    path.moveTo(4f, 12f); path.lineTo(21f, 12f)
                }
                OrderIcon.RESET -> {
                    path.moveTo(4f, 4f); path.lineTo(4f, 10f); path.lineTo(10f, 10f)
                    path.moveTo(4f, 10f); path.cubicTo(7f, 0f, 21f, 3f, 21f, 12f)
                    path.cubicTo(21f, 22f, 8f, 24f, 4f, 15f)
                }
            }
            drawPath(path, tint, style = pen)
        }
    }
}

@Composable
internal fun ShelfOrderDialog(container: AppContainer, close: () -> Unit) {
    val p = LocalInkPalette.current
    val scope = rememberCoroutineScope()
    val lib = container.library
    val root = remember { shelfEntries(lib.books, lib.groups, lib.sort).toMutableStateList() }
    val children = remember { root.filterIsInstance<ShelfEntry.Group>().associate { group ->
        group.key to group.books.map<Book, ShelfEntry> { ShelfEntry.Single(it) }.toMutableStateList()
    } }
    val pins = remember { mutableStateMapOf<String, Boolean>().apply {
        (root + children.values.flatten()).forEach { put(it.key, it.pinned) }
    } }
    var group by remember { mutableStateOf<ShelfEntry.Group?>(null) }
    val entries = children[group?.key] ?: root
    val homeState = rememberLazyGridState()
    val state = if (group == null) homeState else key(group?.key) { rememberLazyGridState() }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun dismiss() { if (!saving) { if (group != null) group = null else close() } }
    Dialog(onDismissRequest = ::dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(.92f).widthIn(max = 560.dp).fillMaxHeight(.8f),
            color = p.surfaceHigh, shape = RoundedCornerShape(24.dp)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val back = stringResource(R.string.action_back)
                    if (group != null) IconButton(onClick = ::dismiss, modifier = Modifier.semantics { contentDescription = back }) {
                        Glyph(OrderIcon.BACK, p.textPrimary)
                    }
                    Text(group?.title ?: stringResource(R.string.manual_order), Modifier.weight(1f),
                        color = p.textPrimary, fontSize = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(enabled = !saving, onClick = {
                        entries.forEach { pins[it.key] = false }
                        val reset = entries.sortedByDescending { it.books.maxOfOrNull(Book::createdAt) ?: Long.MIN_VALUE }
                        entries.clear(); entries.addAll(reset)
                        scope.launch { state.scrollToItem(0) }
                    }) {
                        Glyph(OrderIcon.RESET, p.accent)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.order_reset), color = p.accent)
                    }
                }
                Text(stringResource(if (group == null) R.string.order_hint else R.string.order_inside),
                    color = p.textSecondary, fontSize = 12.sp, modifier = Modifier.padding(bottom = 10.dp))
                if (entries.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.group_empty_title), color = p.textSecondary)
                } else key(group?.key) {
                    OrderGrid(entries, state, pins, children, !saving, Modifier.weight(1f)) { group = it }
                }
                if (error) Text(stringResource(R.string.action_unknown_error), color = p.accent)
                HorizontalDivider(color = p.divider)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !saving, onClick = close) { Text(stringResource(R.string.action_cancel), color = p.textSecondary) }
                    TextButton(enabled = !saving, onClick = {
                        saving = true
                        val ranks = mutableMapOf<Long, Int>()
                        val groups = mutableMapOf<Long, Int>()
                        val pinned = mutableSetOf<Long>()
                        for (level in listOf(root) + children.values) level.forEachIndexed { i, item ->
                            val pin = pins[item.key] == true
                            when (item) {
                                is ShelfEntry.Group -> groups[item.group.id] = if (pin) -i - 1 else i + 1
                                is ShelfEntry.Single -> {
                                    ranks[item.book.id] = i
                                    if (pin) pinned.add(item.book.id)
                                }
                            }
                        }
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { container.repo.db.saveShelfOrder(ranks.keys.toList(), pinned, groups, ranks) }
                                lib.applySort(ShelfSort.CUSTOM)
                                close()
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error = true; saving = false }
                        }
                    }) { Text(stringResource(R.string.layout_save), color = p.accent) }
                }
            }
        }
    }
}

@Composable
private fun OrderGrid(entries: MutableList<ShelfEntry>, state: LazyGridState,
    pins: MutableMap<String, Boolean>, children: Map<String, List<ShelfEntry>>, enabled: Boolean,
    modifier: Modifier, open: (ShelfEntry.Group) -> Unit) {
    val p = LocalInkPalette.current
    val feedback = LocalHapticFeedback.current
    var drag by remember { mutableStateOf<String?>(null) }
    var center by remember { mutableStateOf(Offset.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var original by remember { mutableIntStateOf(-1) }
    fun move() {
        val id = drag ?: return
        val from = entries.indexOfFirst { it.key == id }
        val target = state.layoutInfo.visibleItemsInfo.firstOrNull {
            center.x >= it.offset.x && center.x < it.offset.x + it.size.width &&
                center.y >= it.offset.y && center.y < it.offset.y + it.size.height
        }?.index ?: return
        if (from < 0 || target !in entries.indices || from == target || pins[id] != pins[entries[target].key]) return
        val first = state.firstVisibleItemIndex
        if (from == first || target == first) state.requestScrollToItem(first, state.firstVisibleItemScrollOffset)
        entries.add(target, entries.removeAt(from))
    }
    LaunchedEffect(drag) {
        if (drag != null) while (isActive) {
            val info = state.layoutInfo
            val edge = minOf(info.viewportEndOffset * .18f, (info.visibleItemsInfo.firstOrNull()?.size?.height ?: 0) * .4f)
            val speed = when {
                center.y < edge -> -edge / 7
                center.y > info.viewportEndOffset - edge -> edge / 7
                else -> 0f
            }
            if (speed != 0f) { state.scrollBy(speed); move() }
            delay(20)
        }
    }
    LazyVerticalGrid(GridCells.Fixed(3), modifier.fillMaxWidth().pointerInput(enabled) {
        if (enabled) awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val row = state.layoutInfo.visibleItemsInfo.firstOrNull {
                down.position.x >= it.offset.x && down.position.x < it.offset.x + it.size.width &&
                    down.position.y >= it.offset.y && down.position.y < it.offset.y + it.size.height
            } ?: return@awaitEachGesture
            val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            origin = Offset(row.offset.x + row.size.width / 2f, row.offset.y + row.size.height / 2f)
            val delta = origin - held.position
            center = origin
            original = row.index
            drag = row.key as String
            feedback.performHapticFeedback(HapticFeedbackType.LongPress)
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == held.id } ?: break
                    change.consume()
                    val next = change.position + delta
                    center = Offset(next.x.coerceIn(1f, size.width.toFloat() - 1), next.y.coerceIn(1f, size.height.toFloat() - 1))
                    move()
                    if (!change.pressed) break
                }
            } finally { drag = null }
        }
    }, state = state, horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
        itemsIndexed(entries, key = { _, item -> item.key }) { index, item ->
            val active = drag == item.key
            val pin = pins[item.key] == true
            val label = stringResource(if (pin) R.string.unpin_book else R.string.pin_book)
            val shape = RoundedCornerShape(7.dp)
            Box(Modifier.zIndex(if (active) 2f else 0f).then(if (active) Modifier else Modifier.animateItem())) {
                if (drag != null && index == original) Box(Modifier.fillMaxWidth().aspectRatio(.7f).border(1.dp, p.accent.copy(alpha = .4f), shape))
                Column(Modifier.fillMaxWidth().graphicsLayer {
                    if (active) {
                        val pos = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == item.key }
                        if (pos != null) {
                            translationX = center.x - pos.offset.x - pos.size.width / 2f
                            translationY = center.y - pos.offset.y - pos.size.height / 2f
                        }
                        scaleX = 1.08f; scaleY = 1.08f
                        shadowElevation = 8.dp.toPx()
                        this.shape = shape
                        clip = false
                    }
                }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(.7f)) {
                        when (item) {
                            is ShelfEntry.Single -> BookCover(item.book, Modifier.fillMaxSize())
                            is ShelfEntry.Group -> GroupCover(children[item.key].orEmpty().take(4).map { it.books.first() },
                                Modifier.fillMaxSize().clickable(enabled = enabled && drag == null) { open(item) })
                        }
                        Box(Modifier.align(Alignment.TopEnd).size(42.dp).clickable(enabled = enabled && drag == null) {
                            pins[item.key] = !pin
                            entries.remove(item)
                            entries.add(if (pin) entries.count { pins[it.key] == true } else 0, item)
                        }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                            Box(Modifier.size(29.dp).background(if (pin) p.accent else p.surfaceHigh.copy(alpha = .9f), CircleShape),
                                contentAlignment = Alignment.Center) {
                                Glyph(OrderIcon.PIN, if (pin) p.surfaceHigh else p.textPrimary, pin)
                            }
                        }
                    }
                    Text(item.title, Modifier.fillMaxWidth().padding(top = 4.dp)
                        .clickable(enabled = enabled && item is ShelfEntry.Group && drag == null) { open(item as ShelfEntry.Group) },
                        color = p.textPrimary, fontSize = 12.sp, lineHeight = 16.sp, minLines = 2, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
