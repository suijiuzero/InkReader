package com.inkreader.ui.component

import androidx.compose.ui.graphics.Color
import com.inkreader.ui.theme.InkPalette

/** 章节相对当前阅读位置的状态（章节行阅读状态样式，阅读器目录与章节管理共用）：已读完 / 正在读 / 未读 */
enum class ChapterReadState { READ, CURRENT, UNREAD }

/**
 * 按章节真实序号与当前阅读章序号推导状态。
 * 墨阅没有逐章已读标记，状态一律按位置推导：序号小于当前章为已读完、
 * 等于当前章为正在读、大于当前章为未读。判定只认真实序号，不认显示行号。
 */
fun chapterReadStateOf(index: Int, currentIndex: Int): ChapterReadState = when {
    index < currentIndex -> ChapterReadState.READ
    index == currentIndex -> ChapterReadState.CURRENT
    else -> ChapterReadState.UNREAD
}

/**
 * 章节行标题色（阅读器目录与章节管理共用同一口径，别在两处各写一份）：
 * 正在读 = accent 高亮；未读 = textPrimary 原样；已读完 = textSecondary 再叠
 * 0.78 alpha 向背景压一档。纯 textSecondary 不够灰（纸白下与底色对比约 6.8:1，
 * 未读的 textPrimary 约 16.7:1，真机上区分不明显），而 textFaint 又淡过头
 * （纸白约 2.9:1，13.5sp 标题会看不清）；叠 alpha 后纸白约 4.0:1，
 * 其余主题约 3.7～4.9:1，一眼能分已读/未读、标题仍清楚可读。
 */
fun InkPalette.chapterTitleColor(state: ChapterReadState): Color = when (state) {
    ChapterReadState.CURRENT -> accent
    ChapterReadState.READ -> textSecondary.copy(alpha = 0.78f)
    ChapterReadState.UNREAD -> textPrimary
}
