package com.inkreader.parse

import com.inkreader.data.model.SplitOptions
import org.junit.Assert.*
import org.junit.Test

class DecoratedHeadingAndTitleTest {
    private val body = "清晨出发，同行者记录沿途的景色与见闻。".repeat(30)
    @Test fun balancedEqualsDecorationsRecognizeChineseAndEnglishChapters() {
        for (titles in listOf(listOf("===第一章 出发===", "===第二章 归来==="),
            listOf("==Chapter 1 Departure==", "==Chapter 2 Return=="))) {
            val raw = titles.joinToString("\n\n") { "$it\n\n$body" }
            assertEquals(titles, ChapterSplitter.split(raw).map { it.title })
        }
    }
    @Test fun dividersDoNotBecomeBookTitlesOrConsumeTheFollowingFragment() {
        for (divider in listOf("------------", "======", "＊＊＊＊", "———"))
            assertNull(TxtParser.detectTitle(sequenceOf(divider, "短篇", "第一章 出发")))
        assertEquals("真实书名", TxtParser.detectTitle(sequenceOf("真实书名", "作者：某某")))
        val parsed = TxtParser.parse("------------\n\n短篇\n\n第一章 出发\n\n$body".toByteArray(), "实际文件名.txt", SplitOptions(cleanWatermark = false))
        assertNull(parsed.title)
        assertTrue(parsed.parts.any { "短篇" in it.content })
    }
    @Test fun equationsReferencesAndCodeRemainBody() {
        val raw = "第一章 出发\n\n$body\n\n=== x + y ===\n\n===第二章里提到的内容===\n\n```\n===第三章 示例===\n```\n\n第二章 归来\n\n$body"
        assertEquals(listOf("第一章 出发", "第二章 归来"), ChapterSplitter.split(raw).map { it.title })
    }
}
