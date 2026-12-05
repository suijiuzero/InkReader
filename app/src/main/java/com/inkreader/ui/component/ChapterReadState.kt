package com.inkreader.ui.component

import androidx.compose.ui.graphics.Color
import com.inkreader.ui.theme.InkPalette

/** 目录与章节管理共用的阅读状态；读完优先于当前位置高亮。 */
enum class ChapterReadState { READ, CURRENT, UNREAD }

fun chapterReadStateOf(index: Int, currentIndex: Int, progress: Float): ChapterReadState = when {
    progress >= 1f -> ChapterReadState.READ
    index == currentIndex -> ChapterReadState.CURRENT
    else -> ChapterReadState.UNREAD
}

/** 完成后只保留灰色样式；避免 99.9% 四舍五入成已读100%。 */
fun chapterReadPercent(progress: Float): Int? =
    if (!progress.isFinite() || progress <= 0f || progress >= 1f) null
    else (progress * 100).toInt().coerceIn(0, 99)

/**
 * 章节行标题色（阅读器目录与章节管理共用同一口径，别在两处各写一份）：
 * 已有阅读进度（含未读完）= textSecondary 再叠；未读 = textPrimary 原样。
 * 当前章节的位置标记单独保留，不影响已读标题的灰色。灰色使用
 * 0.78 alpha 向背景压一档。纯 textSecondary 不够灰（纸白下与底色对比约 6.8:1，
 * 未读的 textPrimary 约 16.7:1，真机上区分不明显），而 textFaint 又淡过头
 * （纸白约 2.9:1，13.5sp 标题会看不清）；叠 alpha 后纸白约 4.0:1，
 * 其余主题约 3.7～4.9:1，一眼能分已读/未读、标题仍清楚可读。
 */
fun InkPalette.chapterTitleColor(state: ChapterReadState, partiallyRead: Boolean = false): Color = when {
    partiallyRead || state == ChapterReadState.READ -> textSecondary.copy(alpha = 0.78f)
    state == ChapterReadState.CURRENT -> accent
    else -> textPrimary
}
