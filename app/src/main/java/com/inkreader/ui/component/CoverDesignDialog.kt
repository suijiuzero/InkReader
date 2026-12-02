package com.inkreader.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkreader.R
import com.inkreader.data.model.Book
import com.inkreader.ui.theme.LocalInkPalette

@Composable
fun CoverDesignDialog(book: Book, onDismiss: () -> Unit, onSave: (Book) -> Unit) {
    val p = LocalInkPalette.current
    var draft by remember(book.id) { mutableStateOf(book) }
    val styles = listOf(R.string.cover_style_classic, R.string.cover_style_modern,
        R.string.cover_style_minimal, R.string.cover_style_cosmic, R.string.cover_style_ink, R.string.cover_style_vintage,
        R.string.cover_style_sea, R.string.cover_style_bamboo, R.string.cover_style_floral,
        R.string.cover_style_geometry, R.string.cover_style_portal, R.string.cover_style_snow)
    InkDialogShell(onDismiss = onDismiss, title = stringResource(R.string.cover_design), buttons = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            InkTextButton(stringResource(R.string.action_cancel), color = p.textSecondary, onClick = onDismiss)
            InkTextButton(stringResource(R.string.action_save)) { onSave(draft) }
        }
    }) {
        Column(Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            GeneratedBookCover(draft, Modifier.width(126.dp).aspectRatio(.70f))
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.cover_design_hint), color = p.textSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(12.dp))
            for (row in styles.indices.chunked(3)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (index in row) {
                        val selected = GeneratedCover.style(draft) == index
                        Text(stringResource(styles[index]), color = if (selected) p.accent else p.textPrimary,
                            fontSize = 12.sp, modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                                .background(if (selected) p.accent.copy(alpha = .12f) else p.surfaceHigh)
                                .border(1.dp, if (selected) p.accent else p.textFaint.copy(alpha = .2f), RoundedCornerShape(8.dp))
                                .clickable { draft = draft.copy(coverStyle = index) }.padding(horizontal = 8.dp, vertical = 12.dp))
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            Text(stringResource(R.string.cover_palette), color = p.textSecondary,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp), fontSize = 12.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                repeat(4) { index ->
                    InkTextButton(if (GeneratedCover.palette(draft) == index) "● ${index + 1}" else "○ ${index + 1}") {
                        draft = draft.copy(coverPalette = index)
                    }
                }
            }
            InkTextButton(stringResource(R.string.cover_shuffle)) {
                val seed = java.util.UUID.randomUUID().toString()
                val next = draft.copy(coverSeed = seed, coverStyle = com.inkreader.data.model.BookCoverDesign.initialStyle(seed), coverPalette = -1)
                draft = if (GeneratedCover.style(next) == GeneratedCover.style(draft) &&
                    GeneratedCover.palette(next) == GeneratedCover.palette(draft))
                    next.copy(coverStyle = (GeneratedCover.style(draft) + 1) % GeneratedCover.STYLE_COUNT) else next
            }
        }
    }
}
