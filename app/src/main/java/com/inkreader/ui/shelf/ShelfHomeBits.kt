package com.inkreader.ui.shelf

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkreader.R
import com.inkreader.data.model.Book
import com.inkreader.data.model.hasStartedReading
import com.inkreader.ui.component.*
import com.inkreader.ui.theme.LocalInkPalette

@Composable
internal fun ShelfHomeHeader(recent: Book?, count: Int, filter: ShelfFilter, onFilter: (ShelfFilter) -> Unit,
    onContinue: (Book) -> Unit, sortControl: @Composable () -> Unit) {
    val p = LocalInkPalette.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (recent != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.detail_continue_reading), color = p.textSecondary, fontSize = 14.sp)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.accentSoft)
                    .clickable { onContinue(recent) }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    BookCover(recent, Modifier.width(72.dp).aspectRatio(.70f))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(recent.title, color = p.textPrimary, fontWeight = FontWeight.SemiBold,
                            fontSize = 18.sp, lineHeight = 23.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(R.string.shelf_resume_chapter,
                            (recent.lastChapterIndex + 1).coerceIn(1, recent.totalChapters.coerceAtLeast(1))),
                            color = p.textSecondary, fontSize = 12.sp, lineHeight = 16.sp)
                        Row(Modifier.fillMaxWidth(.8f), verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { recent.displayProgress },
                                modifier = Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp)),
                                color = p.accent, trackColor = p.textSecondary.copy(alpha = .22f),
                                strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                                gapSize = 0.dp, drawStopIndicator = {})
                            Spacer(Modifier.width(10.dp))
                            Text(formatProgressText(recent.displayProgress, recent.hasStartedReading()), color = p.textSecondary, fontSize = 12.sp, lineHeight = 16.sp)
                        }
                        Text(stringResource(R.string.shelf_resume_action), color = p.accent,
                            fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp)
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.shelf_my_library), fontSize = 22.sp, lineHeight = 26.sp,
                        fontWeight = FontWeight.Bold, color = p.textPrimary, maxLines = 2,
                        modifier = Modifier.weight(1f, fill = false), overflow = TextOverflow.Ellipsis)
                    Text(pluralStringResource(R.plurals.shelf_home_book_count, count, count), fontSize = 12.sp,
                        lineHeight = 18.sp, color = p.textSecondary, maxLines = 1)
                }
                sortControl()
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ShelfFilter.entries.forEach { choice ->
                    val label = when (choice) {
                        ShelfFilter.ALL -> R.string.shelf_filter_all
                        ShelfFilter.UNREAD -> R.string.shelf_filter_unread
                        ShelfFilter.READING -> R.string.shelf_filter_reading
                        ShelfFilter.FINISHED -> R.string.shelf_filter_finished
                        ShelfFilter.GROUPS -> R.string.shelf_filter_groups
                    }
                    androidx.compose.material3.FilterChip(selected = filter == choice, onClick = { onFilter(choice) },
                        label = { Text(stringResource(label), maxLines = 1) },
                        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                            containerColor = p.background, labelColor = p.textSecondary,
                            selectedContainerColor = p.accentSoft, selectedLabelColor = p.accent),
                        border = null, shape = RoundedCornerShape(24.dp))
                }
            }
        }
    }
}

@Composable
internal fun ShelfAddMenu(expanded: Boolean, onToggle: () -> Unit, onNew: () -> Unit, onImport: () -> Unit,
    modifier: Modifier = Modifier) {
    val p = LocalInkPalette.current
    Column(modifier.animateContentSize(), horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (expanded) {
            listOf(Triple(R.drawable.ic_edit, R.string.shelf_new_book, onNew),
                Triple(R.drawable.ic_import, R.string.shelf_import_docs, onImport)).forEach { (icon, label, action) ->
                Row(Modifier.clip(RoundedCornerShape(28.dp)).background(p.surfaceHigh)
                    .border(1.dp, p.divider, RoundedCornerShape(28.dp)).clickable(onClick = action)
                    .padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(label), color = p.textPrimary, fontSize = 15.sp)
                    Spacer(Modifier.width(16.dp))
                    InkIcon(icon, null, tint = p.accent, size = 24)
                }
            }
        }
        val icon = if (expanded) R.drawable.ic_close else R.drawable.ic_add
        val description = stringResource(if (expanded) R.string.action_close else R.string.shelf_add_actions)
        Box(Modifier.size(60.dp).clip(RoundedCornerShape(20.dp)).background(p.accent)
            .semantics { contentDescription = description }.clickable(role = Role.Button, onClick = onToggle),
            contentAlignment = Alignment.Center) {
            InkIcon(icon, null, tint = if (p.isDark) p.background else androidx.compose.ui.graphics.Color.White, size = 28)
        }
    }
}
