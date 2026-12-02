package com.inkreader.parse

import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.Charset
import java.util.concurrent.CancellationException

class HtmlDecodePerformanceRegressionTest {
    @Test fun declaredLegacyEncodingsAndUnknownFallbackKeepTheirText() {
        for ((name, body) in listOf("GB18030" to "山间古道与远方的书卷", "Big5" to "山間古道與遠方的書卷", "windows-31j" to "山の道と遠くの本")) {
            val source = "<meta charset='$name'><h1>1</h1><p>$body</p>"
            assertEquals(source, HtmlTextExtractor.decodeHtml(source.toByteArray(Charset.forName(name))))
        }
        val unknown = "<meta charset='unavailable-encoding'><p>原创正文</p>".toByteArray()
        assertEquals(CharsetDetector.decode(unknown), HtmlTextExtractor.decodeHtml(unknown))
    }
    @Test fun onlyAsciiH1ThroughH6AreHeadingTagsAfterNamespaceHandling() {
        for (level in 1..6) for (tag in listOf("h$level", "H$level", "ns:h$level")) {
            val paras = HtmlTextExtractor.extract("<$tag>原创标题</$tag><p>正文</p>").paragraphs
            assertEquals(listOf(level - 1, ChapterAssembler.BODY), paras.map { it.level })
        }
        for (tag in listOf("h0", "h7", "h10", "heading", "h①"))
            assertEquals(listOf(ChapterAssembler.BODY, ChapterAssembler.BODY),
                HtmlTextExtractor.extract("<$tag>普通文字</$tag><p>正文</p>").paragraphs.map { it.level })
    }
    @Test fun declaredEncodingStillObservesCancellation() {
        val bytes = "<meta charset='gb18030'><p>正文</p>".toByteArray(Charset.forName("GB18030"))
        Thread.currentThread().interrupt()
        try {
            try { HtmlTextExtractor.decodeHtml(bytes); fail("Cancellation ignored") } catch (_: CancellationException) { }
        } finally { Thread.interrupted() }
    }
}
