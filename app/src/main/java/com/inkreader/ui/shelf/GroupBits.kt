@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.inkreader.ui.shelf

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkreader.R
import com.inkreader.data.model.Book
import com.inkreader.data.model.BookGroup
import com.inkreader.ui.component.BookCover
import com.inkreader.ui.component.CardShape
import com.inkreader.ui.component.InkDialogShell
import com.inkreader.ui.component.InkIcon
import com.inkreader.ui.component.InkTextField
import com.inkreader.ui.component.InkTextButton
import com.inkreader.ui.component.SingleLineAutoFitText
import com.inkreader.ui.theme.InkType
import com.inkreader.ui.theme.LocalInkPalette
import com.inkreader.ui.theme.groupCoverBackground
import com.inkreader.ui.theme.groupCoverBorder

/** Group preview adapts to its members and the active theme. */
@Composable
fun GroupCover(books: List<Book>, modifier: Modifier = Modifier) {
    val p = LocalInkPalette.current
    val shown = books.take(4)
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier.clip(CardShape).background(groupCoverBackground(p)).border(1.dp, groupCoverBorder(p), CardShape),
        contentAlignment = Alignment.Center
    ) {
        val inset = maxWidth * .08f
        val shift = maxWidth * .12f
        when (shown.size) {
            0 -> InkIcon(R.drawable.ic_folder, null, tint = lerp(p.textSecondary, p.accent, 0.25f), size = 24)
            1 -> BookCover(shown[0], Modifier.fillMaxWidth(.64f).aspectRatio(.70f))
            2 -> {
                BookCover(shown[1], Modifier.fillMaxWidth(.56f).aspectRatio(.70f)
                    .graphicsLayer { rotationZ = 8f; translationX = shift.toPx() })
                BookCover(shown[0], Modifier.fillMaxWidth(.56f).aspectRatio(.70f)
                    .graphicsLayer { rotationZ = -7f; translationX = -shift.toPx() })
            }
            3 -> Row(Modifier.fillMaxSize().padding(inset), horizontalArrangement = Arrangement.spacedBy(inset / 2)) {
                BookCover(shown[0], Modifier.weight(1f).fillMaxSize())
                Column(Modifier.weight(1f).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(inset / 2)) {
                    BookCover(shown[1], Modifier.weight(1f).fillMaxWidth())
                    BookCover(shown[2], Modifier.weight(1f).fillMaxWidth())
                }
            }
            else -> Column(Modifier.fillMaxSize().padding(inset), verticalArrangement = Arrangement.spacedBy(inset / 2)) {
                repeat(2) { row ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(inset / 2)) {
                        repeat(2) { col -> BookCover(shown[row * 2 + col], Modifier.weight(1f).fillMaxSize()) }
                    }
                }
            }
        }
    }
}

/** 网格里的分组卡片：尺寸和书籍卡片一致 */
@Composable
fun GroupCard(
    group: BookGroup,
    books: List<Book>,
    onClick: () -> Unit
) {
    val p = LocalInkPalette.current
    Column(
        Modifier
            .clip(CardShape)
            .combinedClickable(onClick = onClick, onLongClick = onClick)
            .padding(0.dp)
    ) {
        GroupCover(books, Modifier.fillMaxWidth().aspectRatio(0.70f))
        Column(Modifier.padding(start = 3.dp, end = 3.dp, top = 8.dp, bottom = 3.dp)) {
            Text(
                text = group.name,
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                fontSize = 12.5.sp,
                color = p.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(5.dp))
            SingleLineAutoFitText(
                text = pluralStringResource(R.plurals.shelf_group_books_count, books.size, books.size),
                style = InkType.Caption.copy(fontSize = 10.sp),
                color = p.textFaint,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** 列表里的分组行：左侧小封面拼图 + 名字 + 本数 */
@Composable
fun GroupRow(group: BookGroup, books: List<Book>, onClick: () -> Unit) {
    val p = LocalInkPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(p.surface)
            .border(1.dp, p.divider, CardShape)
            .combinedClickable(onClick = onClick, onLongClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GroupCover(books, Modifier.width(46.dp).aspectRatio(0.70f))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = group.name,
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
                color = p.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = pluralStringResource(R.plurals.shelf_group_row_hint, books.size, books.size),
                style = InkType.Caption.copy(fontSize = 11.sp),
                color = p.textFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        InkIcon(R.drawable.ic_right, null, tint = p.textFaint, size = 16)
    }
}

/** 新建 / 重命名分组的输入框 */
@Composable
fun GroupNameDialog(
    title: String,
    initial: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(initial) }
    InkDialogShell(title = title, onDismiss = onDismiss) {
        InkTextField(
            value = name,
            onValueChange = { name = it },
            placeholder = stringResource(R.string.shelf_group_name_hint),
            singleLine = true
        )
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            InkTextButton(stringResource(R.string.action_cancel), color = LocalInkPalette.current.textSecondary, onClick = onDismiss)
            Spacer(Modifier.width(6.dp))
            InkTextButton(confirmText, color = LocalInkPalette.current.accent) {
                onConfirm(name.trim())
            }
        }
    }
}

/** 选择目标分组（用于「移动到分组」）；list 里不含「当前所在分组」 */
@Composable
fun GroupPickerDialog(
    groups: List<BookGroup>,
    count: Int,
    onDismiss: () -> Unit,
    onCreateNew: () -> Unit,
    onPick: (Long) -> Unit
) {
    val p = LocalInkPalette.current
    InkDialogShell(title = pluralStringResource(R.plurals.shelf_move_to_group, count, count), onDismiss = onDismiss) {
        if (groups.isEmpty()) {
            Text(
                text = stringResource(R.string.shelf_no_groups),
                style = InkType.Caption.copy(fontSize = 12.sp),
                color = p.textFaint
            )
            Spacer(Modifier.height(12.dp))
        } else {
            Column(Modifier.fillMaxWidth()) {
                groups.forEach { g ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .combinedClickable(onClick = { onPick(g.id) }, onLongClick = { onPick(g.id) })
                            .padding(vertical = 11.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        InkIcon(R.drawable.ic_folder, null, tint = p.textSecondary, size = 17)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = g.name,
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 14.sp,
                            color = p.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            InkTextButton(stringResource(R.string.shelf_new_group), color = p.accent, onClick = onCreateNew)
            Spacer(Modifier.width(6.dp))
            InkTextButton(stringResource(R.string.action_cancel), color = p.textSecondary, onClick = onDismiss)
        }
    }
}

/** 一小块透明占位，避免 import 未使用告警 */
