package com.inkreader.parse

import org.junit.Assert.*
import org.junit.Test

class HtmlAttributeBoundaryTest {
    @Test fun quotedComparisonsStayOutOfHeadingsBodyAndMetadata() {
        for (quote in listOf('"', '\'')) {
            val html = "<meta name=author content=${quote}甲 > 乙${quote}>" +
                "<h1 title=${quote}2 > 1 < 3${quote}>第000章 起点</h1>" +
                "<p data-note=${quote}a > b${quote}>正文甲</p><p>正文乙</p>"
            val parsed = HtmlTextExtractor.extract(html)
            assertEquals("甲 > 乙", parsed.author)
            assertEquals(listOf("第000章 起点", "正文甲", "正文乙"), parsed.paragraphs.map { it.text })
            assertEquals(listOf(0, ChapterAssembler.BODY, ChapterAssembler.BODY), parsed.paragraphs.map { it.level })
        }
    }

    @Test fun imageAttributesKeepTheWholeSourceAndNoAttributeTextLeaks() {
        val sources = ArrayList<String>()
        val html = "<p>前文</p><img alt='wide > small' src=\"image>one.png\"/><p>后文</p>"
        val parsed = HtmlTextExtractor.extract(html) { sources += it; "〔插图〕" }
        assertEquals(listOf("image>one.png"), sources)
        assertEquals(listOf("前文", "〔插图〕", "后文"), parsed.paragraphs.map { it.text })
    }

    @Test fun inlineStrippingKeepsOnlyVisibleTextWithMixedQuotes() {
        val html = "<span title=\"it's > fine\">甲</span><b data-x='say \"a > b\"'>乙&amp;丙</b>"
        assertEquals("甲乙&丙", HtmlTextExtractor.stripTags(html))
        assertEquals("甲乙&丙", HtmlTextExtractor.extract(html).paragraphs.single().text)
    }

    @Test fun unclosedQuotedTagTerminatesWithoutLeakingAttributes() {
        val html = "<p>已完成正文</p><p title=\"unfinished > trailing"
        assertEquals(listOf("已完成正文"), HtmlTextExtractor.extract(html).paragraphs.map { it.text })
        assertEquals("已完成正文", HtmlTextExtractor.stripTags(html))
    }

    @Test fun commentsWithQuotesAndComparisonsDoNotBecomeVisibleMarkdownText() {
        val html = "甲<!-- it's > a comment with an unmatched \" -->乙<!-- hidden > tail -->丙"
        assertEquals("甲乙丙", HtmlTextExtractor.stripTags(html))
        assertEquals("甲乙丙", HtmlTextExtractor.extract(html).paragraphs.single().text)
    }

    @Test fun longQuotedAttributeAndBackslashUseHtmlQuoteRules() {
        val padding = "< > ' ".repeat(20000)
        val html = "<h2 data-note=\"$padding\" title='C:\\'>第001章 后续</h2><p>正文</p>"
        assertEquals(listOf("第001章 后续", "正文"), HtmlTextExtractor.extract(html).paragraphs.map { it.text })
        assertEquals("第001章 后续正文", HtmlTextExtractor.stripTags(html))
    }
}
