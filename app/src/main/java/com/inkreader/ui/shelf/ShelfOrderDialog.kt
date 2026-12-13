package com.inkreader.ui.shelf

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.inkreader.AppContainer
import com.inkreader.R
import com.inkreader.data.model.ShelfSort
import com.inkreader.ui.theme.LocalInkPalette
import kotlinx.coroutines.*

@Composable
internal fun ShelfOrderDialog(container: AppContainer, close: () -> Unit) {
    val p = LocalInkPalette.current
    val scope = rememberCoroutineScope()
    val state = rememberLazyListState()
    val books = remember {
        container.library.books.sortedWith(compareBy<com.inkreader.data.model.Book> { !it.pinned }
            .thenBy { it.shelfRank }).toMutableStateList()
    }
    var pins by remember { mutableStateOf(books.filter { it.pinned }.map { it.id }.toSet()) }
    var drag by remember { mutableStateOf<Long?>(null) }
    var y by remember { mutableFloatStateOf(0f) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    fun move() {
        val id = drag ?: return
        val from = books.indexOfFirst { it.id == id }
        val target = state.layoutInfo.visibleItemsInfo.firstOrNull {
            y >= it.offset && y < it.offset + it.size
        }?.index ?: return
        if (from >= 0 && target in books.indices && from != target &&
            (id in pins) == (books[target].id in pins)) {
            // Keep the viewport fixed when the first visible key moves.
            val first = state.firstVisibleItemIndex
            if (from == first || target == first) state.requestScrollToItem(first, state.firstVisibleItemScrollOffset)
            books.add(target, books.removeAt(from))
        }
    }
    LaunchedEffect(drag) {
        if (drag != null) while (isActive) {
            val info = state.layoutInfo
            val edge = (info.visibleItemsInfo.firstOrNull()?.size ?: 0) * .65f
            val speed = when {
                y < edge -> -edge / 5
                y > info.viewportEndOffset - edge -> edge / 5
                else -> 0f
            }
            if (speed != 0f) { state.scrollBy(speed); move() }
            delay(20)
        }
    }
    AlertDialog(onDismissRequest = { if (!saving) close() }, containerColor = p.surfaceHigh,
        title = { Text(stringResource(R.string.manual_order), color = p.textPrimary) },
        text = {
            Column {
                Text(stringResource(R.string.order_hint), color = p.textSecondary)
                if (error) Text(stringResource(R.string.action_unknown_error), color = p.accent)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)
                    .pointerInput(saving) {
                        if (!saving) awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val row = state.layoutInfo.visibleItemsInfo.firstOrNull {
                                down.position.y >= it.offset && down.position.y < it.offset + it.size
                            } ?: return@awaitEachGesture
                            val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                            val delta = row.offset + row.size / 2f - held.position.y
                            y = held.position.y + delta
                            drag = row.key as Long
                            try {
                                while (true) {
                                    val change = awaitPointerEvent(PointerEventPass.Initial).changes
                                        .firstOrNull { it.id == held.id } ?: break
                                    change.consume()
                                    y = (change.position.y + delta).coerceIn(0f, (size.height - 1).coerceAtLeast(1).toFloat())
                                    move()
                                    if (!change.pressed) break
                                }
                            } finally { drag = null }
                        }
                    }, state = state) {
                    items(books, key = { it.id }) { book ->
                        val active = drag == book.id
                        Row(Modifier.fillMaxWidth().height(60.dp).zIndex(if (active) 1f else 0f)
                            .graphicsLayer {
                                if (active) state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == book.id }?.let {
                                    translationY = y - it.offset - it.size / 2
                                }
                            }.background(if (active) p.accentSoft else p.surfaceHigh), verticalAlignment = Alignment.CenterVertically) {
                            Text("≡  ", color = p.textFaint)
                            Text(book.title, Modifier.weight(1f), color = p.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            TextButton(enabled = !saving && drag == null, onClick = {
                                pins = if (book.id in pins) pins - book.id else pins + book.id
                                books.remove(book)
                                books.add(if (book.id in pins) 0 else pins.size, book)
                            }) { Text(stringResource(if (book.id in pins) R.string.unpin_book else R.string.pin_book), color = p.accent) }
                        }
                    }
                }
            }
        }, dismissButton = { TextButton(enabled = !saving, onClick = close) { Text(stringResource(R.string.action_cancel)) } },
        confirmButton = {
            TextButton(enabled = !saving && drag == null, onClick = {
                saving = true
                val ids = books.map { it.id }
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { container.repo.db.saveShelfOrder(ids, pins) }
                        container.library.applySort(ShelfSort.CUSTOM)
                        close()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = true; saving = false }
                }
            }) { Text(stringResource(R.string.layout_save), color = p.accent) }
        })
}
