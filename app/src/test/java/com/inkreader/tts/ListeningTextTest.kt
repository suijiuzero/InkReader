package com.inkreader.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ListeningTextTest {
    @Test fun originalOffsetsSurviveBlankLinesAndWindowsNewlines() {
        assertEquals(emptyList<Int>(), lyricStarts(""))
        assertEquals(listOf(0, 4, 5), lyricStarts("第一\r\n\n第二"))
    }

    @Test fun longParagraphDoesNotSplitSurrogatePairs() {
        val body = "文".repeat(159) + "\uD840\uDC00" + "字".repeat(330)
        val offsets = lyricStarts(body)
        assertEquals(listOf(0, 159, 319, 479), offsets)
        offsets.forEach { assertFalse(body[it].isLowSurrogate()) }
    }

    @Test fun draggingToEndDoesNotStartNextChapter() {
        val spans = listOf(2..4, 7..11)
        assertEquals(0, listeningSlot(spans, -1))
        assertEquals(1, listeningSlot(spans, 5))
        assertEquals(1, listeningSlot(spans, 99))
        assertEquals(2, SpeechCursor.seek(spans, 99))
    }
}
