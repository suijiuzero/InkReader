package com.inkreader.parse

import org.junit.Assert.*
import org.junit.Test

class NestedHtmlHeadingTest {
    @Test fun imageAndBlocksInsideHeadingKeepZeroPaddedNumber() {
        val extracted = HtmlTextExtractor.extract("<h2><img src='ornament.png'/><div><span>第000章</span><br/><span>起点</span></div></h2><p>正文</p>") { "ILLUSTRATION" }
        assertEquals(listOf(-1, 1, -1), extracted.paragraphs.map { it.level })
        assertEquals("第000章 起点", extracted.paragraphs[1].text)
        assertEquals(0, ChapterSplitter.chapterOrderFromTitle(extracted.paragraphs[1].text))
        assertEquals(1, ChapterSplitter.chapterOrderFromTitle("第001章 后续"))
    }

    @Test fun nestedParagraphsStopBeingHeadingsAtClosingTag() {
        val p = HtmlTextExtractor.extract("<h1><div>书名</div></h1><p>序言</p><h2><div>第0000章 开端</div></h2><p>正文甲</p><h2><div>第0001章 继续</div></h2><p>正文乙</p>").paragraphs
        assertEquals(listOf(0, -1, 1, -1, 1, -1), p.map { it.level })
        val parts = ChapterAssembler.assemble(p)
        assertEquals(listOf("第0000章 开端", "第0001章 继续"), parts.takeLast(2).map { it.title })
        assertEquals(listOf("正文甲", "正文乙"), parts.takeLast(2).map { it.content })
    }

    @Test fun inlineHeadingAndLaterBodyRemainSeparate() {
        val p = HtmlTextExtractor.extract("<h3>第001章 <b>加粗</b><span>标题</span></h3><div>正文<br/>后文</div>").paragraphs
        assertEquals(listOf(2, -1, -1), p.map { it.level })
        assertEquals("第001章 加粗标题", p.first().text)
    }
}
