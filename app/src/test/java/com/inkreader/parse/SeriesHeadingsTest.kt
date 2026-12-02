package com.inkreader.parse

import com.inkreader.data.model.SplitOptions
import org.junit.Assert.*
import org.junit.Test

class SeriesHeadingsTest {
    private val body = "普通正文应当完整保留，人物继续赶路。".repeat(30)
    @Test fun decoratedSeriesNumbersReplaceExportSectionMarkersAndCollapseHeaderCopies() {
        val titles = (1..7).map { "☆、【原创故事】$it 原创章节标题" }
        val source = titles.mapIndexed { i, title ->
            (if (i in listOf(0, 4, 6)) "第 ${i / 2 + 1} 节\n\n" else "") +
                title + (if (i == 0) "\n\n$title" else "") + "\n" + body
        }.joinToString("\n\n")
        val parts = ChapterSplitter.split(source)
        assertEquals(titles, parts.map { it.title })
        assertEquals(7, parts.sumOf { Regex(Regex.escape(body)).findAll(it.content).count() })
        assertEquals(0, parts.sumOf { Regex(Regex.escape(titles.first())).findAll(it.content).count() })
    }
    @Test fun manualChoicesCanRetainAnOtherwiseDuplicateHeader() {
        val titles = (1..4).map { "☆、【原创系列】$it 原创标题" }
        val text = titles.joinToString("\n\n") { "$it\n\n$body" }
            .replace(titles.first() + "\n\n", titles.first() + "\n\n" + titles.first() + "\n\n")
        val options = SplitOptions(forcedHeadingLines = setOf(3))
        val plan = ChapterSplitter.plan(text.lines(), text.length, options)
        assertTrue(2 in plan.headings)
        assertFalse(2 in plan.omittedHeadingLines)
    }
    @Test fun repeatedSeriesCountersAllowLongTitlesAndABodyBackedExtra() {
        val titles = (1..5).map { "原创故事APP（$it）" + "很长但确实是章节标题".repeat(5) } + "原创故事APP(另一个故事篇1) 原创番外"
        val source = titles.joinToString("\n\n") { "$it\n\n$body" }
        val parts = ChapterSplitter.split(source)
        assertEquals(titles, parts.map { it.title })
        assertTrue(parts.all { it.content == body })
    }
    @Test fun isolatedListItemsAndCountersInsideExistingChaptersRemainBody() {
        val counters = (1..3).joinToString("\n\n") { "计数示例（$it）内容\n\n$body" }
        val titles = listOf("第一章 开始", "第二章 归来")
        val source = titles.joinToString("\n\n") { "$it\n\n$counters" }
        assertEquals(titles, ChapterSplitter.split(source).map { it.title })
        val short = (1..5).joinToString("\n\n") { "列表示例（$it）内容\n\n几行短列表" }
        assertEquals(1, ChapterSplitter.split(short).size)
        val quoted = (1..4).joinToString("\n\n") { "“引用示例（$it）章节”\n\n$body" }
        assertEquals(1, ChapterSplitter.split(quoted).size)
        val custom = ChapterSplitter.split(source, options = SplitOptions(mode = com.inkreader.data.model.SplitMode.STRICT_CHAP))
        assertEquals(titles, custom.map { it.title })
    }
}
