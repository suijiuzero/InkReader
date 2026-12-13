package com.inkreader.ui.shelf

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.inkreader.AppContainer
import com.inkreader.R
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.parse.BookIdentity
import com.inkreader.ui.component.InkTextButton
import com.inkreader.ui.theme.LocalInkPalette
import kotlinx.coroutines.*

internal data class Duplicate(val index: Int, val name: String, val existing: Book?)

internal fun duplicateCandidates(names: List<String>, books: List<Book>, detected: BookIdentity?): List<Duplicate> {
    val known = books.groupBy { BookIdentity.key(it.title) }
    val seen = hashSetOf<String>()
    return buildList {
        names.forEachIndexed { i, name ->
            val key = BookIdentity.key(BookIdentity.resolve(name).title)
            val matches = (known[key].orEmpty() + if (names.size == 1 && detected != null)
                known[BookIdentity.key(detected.title)].orEmpty() else emptyList()).distinctBy { it.id }
            if (matches.isNotEmpty()) matches.forEach { add(Duplicate(i, name, it)) }
            else if (key in seen) add(Duplicate(i, name, null))
            seen.add(key)
        }
    }
}

@Composable
internal fun DuplicateDialog(container: AppContainer, matches: List<Duplicate>, uris: List<Uri>,
    options: SplitOptions, cancel: () -> Unit, proceed: (List<Uri>) -> Unit) {
    val p = LocalInkPalette.current
    val scope = rememberCoroutineScope()
    val results = remember { mutableStateMapOf<Duplicate, BookRepository.Comparison>() }
    var busy by remember { mutableStateOf<Duplicate?>(null) }
    var failed by remember { mutableStateOf<Duplicate?>(null) }
    val skipped = remember { mutableStateMapOf<Int, Boolean>() }
    AlertDialog(onDismissRequest = cancel, containerColor = p.surfaceHigh,
        title = { Text(stringResource(R.string.duplicate_title), color = p.textPrimary) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(matches) { match ->
                    Column {
                        Text(match.name, color = p.textPrimary)
                        val book = match.existing
                        Text(book?.let { it.title + " · " + it.author + " · " + it.totalChapters } ?:
                            stringResource(R.string.duplicate_batch), color = p.textSecondary)
                        if (book != null) {
                            val result = results[match]
                            if (result == null) {
                                TextButton(enabled = busy == null, onClick = {
                                    busy = match
                                    scope.launch {
                                        try { results[match] = container.repo.compareImport(uris[match.index], options, book.id) }
                                        catch (e: CancellationException) { throw e }
                                        catch (_: Exception) { failed = match }
                                        finally { busy = null }
                                    }
                                }) { Text(stringResource(if (busy == match) R.string.duplicate_busy else R.string.duplicate_compare), color = p.accent) }
                                if (failed == match) Text(stringResource(R.string.action_unknown_error), color = p.textSecondary)
                            } else if (result.first == 0) Text(stringResource(R.string.duplicate_same), color = p.accent)
                            else {
                                Text(stringResource(R.string.duplicate_diff, result.incoming, result.existing, result.first), color = p.accent)
                                Text(stringResource(R.string.duplicate_pair) + "\n" + result.excerpts, color = p.textSecondary)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(skipped[match.index] == true, { skipped[match.index] = it })
                            Text(stringResource(R.string.duplicate_skip), color = p.textSecondary)
                        }
                        HorizontalDivider(color = p.divider)
                    }
                }
            }
        },
        dismissButton = { InkTextButton(stringResource(R.string.action_cancel)) { cancel() } },
        confirmButton = {
            val included = uris.filterIndexed { i, _ -> skipped[i] != true }
            InkTextButton(stringResource(if (included.size == uris.size) R.string.duplicate_keep
                else if (included.isEmpty()) R.string.layout_close else R.string.shelf_start_import)) { proceed(included) }
        })
}
