package com.inkreader.ui.component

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
