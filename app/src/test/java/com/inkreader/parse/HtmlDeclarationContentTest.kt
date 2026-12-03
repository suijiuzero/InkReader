package com.inkreader.parse

import org.junit.Assert.*
import org.junit.Test

class HtmlDeclarationContentTest {
    @Test fun cdataKeepsEntitiesAndMarkupLiteral() {
        val literal = "&amp; &#65; &#x41; <span> raw 🐉"
        assertEquals(literal, HtmlTextExtractor.extract("<p><![CDATA[$literal]]></p>").paragraphs.single().text)
    }

    @Test fun cdataInTitleStaysMetadata() {
        val parsed = HtmlTextExtractor.extract("<head><title><![CDATA[书名 &amp; <卷>]]></title></head><p>正文</p>")
        assertEquals("书名 &amp; <卷>", parsed.title)
        assertEquals(listOf("正文"), parsed.paragraphs.map { it.text })
    }

    @Test fun preformattedCdataKeepsIndentationAndEntities() {
        val literal = "if (a < b && c > d) {\n  value = \"&amp;\";\n}"
        assertEquals(literal, HtmlTextExtractor.extract("<pre><![CDATA[$literal]]></pre>").paragraphs.single().text)
    }

    @Test fun quotedDoctypeSystemIdentifierCannotLeakIntoChapterText() {
        val html = "<!DOCTYPE html SYSTEM \"unused>schema\"><h1>第000章 起点</h1><p>正文</p>"
        assertEquals(listOf("第000章 起点", "正文"), HtmlTextExtractor.extract(html).paragraphs.map { it.text })
        assertEquals("第000章 起点正文", HtmlTextExtractor.stripTags(html))
    }

    @Test fun internalSubsetQuotesCommentsAndDeclarationsAreSkippedTogether() {
        val html = "<!DOCTYPE html [<!ENTITY unused \"one > two\"><!-- ] > ' --> <!ELEMENT html ANY> ]><p>正文</p>"
        assertEquals(listOf("正文"), HtmlTextExtractor.extract(html).paragraphs.map { it.text })
        assertEquals("正文", HtmlTextExtractor.stripTags(html))
    }

    @Test fun processingInstructionsUseTheirTerminatorAndKeepHtmlFallback() {
        for (prefix in listOf("<?layout compare=\"1 > 0\"?>", "<?layout>")) {
            assertEquals(listOf("正文"), HtmlTextExtractor.extract(prefix + "<p>正文</p>").paragraphs.map { it.text })
            assertEquals("正文", HtmlTextExtractor.stripTags(prefix + "<p>正文</p>"))
        }
    }

    @Test fun inlineStrippingDecodesOnlyTextOutsideCdata() {
        val html = "甲<![CDATA[<b>&amp;</b>]]>乙&amp;丙"
        assertEquals("甲<b>&amp;</b>乙&丙", HtmlTextExtractor.stripTags(html))
        assertEquals("甲<b>&amp;</b>乙&丙", HtmlTextExtractor.extract(html).paragraphs.single().text)
    }

    @Test fun removingMarkupDoesNotCreateANewEntityAcrossTextNodes() {
        val html = "<p>&am<span></span>p;</p>"
        assertEquals("&amp;", HtmlTextExtractor.stripTags(html))
        assertEquals("&amp;", HtmlTextExtractor.extract(html).paragraphs.single().text)
    }

    @Test fun incompleteCdataRetainsItsLiteralRemainder() {
        val html = "甲<![CDATA[&amp; <x>"
        assertEquals("甲&amp; <x>", HtmlTextExtractor.stripTags(html))
        assertEquals("甲&amp; <x>", HtmlTextExtractor.extract(html).paragraphs.single().text)
    }

    @Test fun cdataSpellingInsideACommentRemainsHidden() {
        val html = "甲<!-- <![CDATA[&amp; -->乙"
        assertEquals("甲乙", HtmlTextExtractor.stripTags(html))
        assertEquals("甲乙", HtmlTextExtractor.extract(html).paragraphs.single().text)
    }

    @Test fun doctypePrefixInsideAnUnknownDeclarationKeepsTheExistingHtmlFallback() {
        val html = "<!DOCTYPEnote data='x > y'>正文"
        assertEquals(" y'>正文", HtmlTextExtractor.stripTags(html))
        assertEquals("y'>正文", HtmlTextExtractor.extract(html).paragraphs.single().text)
    }
}
