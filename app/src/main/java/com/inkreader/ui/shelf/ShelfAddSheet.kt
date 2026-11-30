package com.inkreader.ui.shelf

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkreader.R
import com.inkreader.ui.component.InkIcon
import com.inkreader.ui.reader.InkSheet
import com.inkreader.ui.theme.LocalInkPalette


/**
 * 书架右下角的「+」浮动按钮：点一下打开 [ShelfAddSheet]。
 *
 * 与旧的内联气泡菜单相比，面板能把每一项说清楚（图标 + 标题 + 说明），
 * 颜色全部取自 [LocalInkPalette]，因此月白/纸黄/竹青/墨黑/夜黑五套主题都自动适配。
 */
@Composable
internal fun ShelfFab(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val p = LocalInkPalette.current
    val description = stringResource(R.string.shelf_add_actions)
    Box(
        modifier.size(60.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(p.accent)
            .semantics { contentDescription = description }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        InkIcon(
            R.drawable.ic_add, null,
            tint = if (p.isDark) p.background else androidx.compose.ui.graphics.Color.White,
            size = 28
        )
    }
}

/** 「+」面板：导入文件 / 新建书籍 / WiFi 传书。 */
@Composable
internal fun ShelfAddSheet(
    onDismiss: () -> Unit,
    onImportFiles: () -> Unit,
    onNewBook: () -> Unit,
    onWifi: () -> Unit
) {
    InkSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.shelf_add_sheet_title),
        // 面板按内容高度收起，不撑满整屏（对齐漫画阅读器那种紧凑抽屉）
        wrapContentHeight = true
    ) {
        AddSheetRow(
            icon = R.drawable.ic_import,
            title = stringResource(R.string.shelf_add_import_title),
            description = stringResource(R.string.shelf_add_import_desc),
            onClick = onImportFiles
        )
        AddSheetRow(
            icon = R.drawable.ic_edit,
            title = stringResource(R.string.shelf_add_new_title),
            description = stringResource(R.string.shelf_add_new_desc),
            onClick = onNewBook
        )
        AddSheetRow(
            icon = R.drawable.ic_wifi,
            title = stringResource(R.string.shelf_add_wifi_title),
            description = stringResource(R.string.shelf_add_wifi_desc),
            onClick = onWifi
        )
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun AddSheetRow(
    icon: Int,
    title: String,
    description: String,
    onClick: () -> Unit
) {
    val p = LocalInkPalette.current
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(23.dp)).background(p.accentSoft),
            contentAlignment = Alignment.Center
        ) {
            InkIcon(icon, null, tint = p.accent, size = 24)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = p.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text(description, color = p.textSecondary, fontSize = 13.sp, lineHeight = 17.sp)
        }
    }
}
