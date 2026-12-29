package com.inkreader.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningTextTest {
    @Test fun originalOffsetsSurviveBlankLinesAndWindowsNewlines() {
        assertEquals(emptyList<Int>(), lyricStarts(""))
        assertEquals(listOf(0, 4, 5, 8), lyricStarts("第一\r\n\n第二\r末尾"))
    }

    @Test fun ordinaryLongParagraphIsNotArtificiallySplit() {
        val body = "甲".repeat(159) + "\uD840\uDC00" + "乙".repeat(330)
        val spans = lyricSpans(body)
        assertEquals(1, spans.size)
        assertEquals(body, body.substring(spans.single().start, spans.single().endExclusive))
    }

    @Test fun hugeParagraphsDoNotSplitSurrogatePairsOrLoseCharacters() {
        val body = "甲".repeat(MAX_LYRIC_LAYOUT_CHARS - 1) + "\uD840\uDC00" + "乙".repeat(4200)
        val spans = lyricSpans(body)
        assertTrue(spans.size > 1)
        assertTrue(spans.first().continues)
        assertTrue(spans.last().continued)
        spans.forEach { assertFalse(body[it.start].isLowSurrogate()) }
        assertEquals(body, spans.joinToString("") { body.substring(it.start, it.endExclusive) })
    }

    @Test fun originalIndentAndAuthorNumberingArePreservedButSpeechSkipsIndent() {
        val body = "　　第一段  \r\n\n\t 第二段\n不缩进\n  1. 原文编号\n "
        val spans = lyricSpans(body)
        assertEquals(listOf("　　第一段  ", "", "\t 第二段", "不缩进", "  1. 原文编号", " "),
            spans.map { body.substring(it.start, it.endExclusive) })
        assertEquals(listOf(body.indexOf("第一段"), null, body.indexOf("第二段"), body.indexOf("不缩进"),
            body.indexOf("1. 原文编号"), null), spans.map { it.speechStart })
        val sentences = SentenceSplitter.split(body)
        for (span in spans.filter { it.speechStart != null }) {
            val target = requireNotNull(span.speechStart)
            assertTrue(target in sentences[listeningSlot(sentences, target)])
        }
    }

    @Test fun draggingToEndDoesNotStartNextChapter() {
        val spans = listOf(2..4, 7..11)
        assertEquals(0, listeningSlot(spans, -1))
        assertEquals(1, listeningSlot(spans, 5))
        assertEquals(1, listeningSlot(spans, 99))
        assertEquals(2, SpeechCursor.seek(spans, 99))
    }

    @Test fun visibleCenterPrefersContainingOrNearestParagraph() {
        assertEquals(0, lyricFocusDistance(50, 10, 100))
        assertEquals(10, lyricFocusDistance(50, 60, 100))
        assertEquals(9, lyricFocusDistance(50, 10, 31))
        assertEquals(0, lyricFocusDistance(110, 10, 100))
    }
}
