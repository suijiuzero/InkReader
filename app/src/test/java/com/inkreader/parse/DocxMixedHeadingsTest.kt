package com.inkreader.parse

import org.junit.Assert.*
import org.junit.Test

class DocxMixedHeadingsTest {
    private val body = "清晨出发后，同行者记录沿途的景色和见闻。".repeat(24)
    private fun paras(titles: List<String>, levels: List<Int>) = titles.flatMapIndexed { i, title ->
        listOf(ChapterAssembler.Para(levels[i], title), ChapterAssembler.Para(-1, body))
    }
    @Test fun missingTailStylesExtendTheExistingChapterSequence() {
        val titles = (1..18).map { "第${it}章 旅途" }
        val input = paras(titles, (1..18).map { if (it <= 10) 0 else -1 })
        val fixed = DocxMixedHeadings.complete(input)
        assertEquals(titles, ChapterAssembler.assemble(fixed).map { it.title })
        assertEquals(input.map { it.text }, fixed.map { it.text })
    }
    @Test fun missingMiddleAndZeroChaptersKeepOriginalTitles() {
        val titles = listOf("第000章 序曲", "第一章 出发", "第002章 重逢", "第三章 归来")
        assertEquals(titles, ChapterAssembler.assemble(DocxMixedHeadings.complete(
            paras(titles, listOf(0, -1, -1, 0)))).map { it.title })
    }
    @Test fun referencesAndDisconnectedSequencesDoNotBecomeStyledChapters() {
        val input = paras(listOf("第一章 起点", "第二章 终点", "第200章 引用", "第201章 示例"), listOf(0, 0, -1, -1))
        assertEquals(input, DocxMixedHeadings.complete(input))
        val reference = paras(listOf("第一章 起点", "第二章 里提到的事情", "第二章 终点"), listOf(0, -1, 0))
        assertEquals(reference, DocxMixedHeadings.complete(reference))
    }
    @Test fun documentStructureAndUnnumberedTitlesKeepTheirPriority() {
        val input = paras(listOf("第一章 起点", "第二章 终点"), listOf(0, 0)) +
            listOf(ChapterAssembler.Para(1, "第三章 小节"), ChapterAssembler.Para(-1, body))
        assertEquals(input, DocxMixedHeadings.complete(input))
        val unnumbered = paras(listOf("春天", "第二章 引用", "秋天"), listOf(0, -1, 0))
        assertEquals(unnumbered, DocxMixedHeadings.complete(unnumbered))
    }
}
