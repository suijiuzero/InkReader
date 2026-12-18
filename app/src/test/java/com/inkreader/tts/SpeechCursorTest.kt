package com.inkreader.tts

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechCursorTest {
    private val spans = listOf(2..4, 7..11)
    @Test fun seekHandlesSpacesAndThePreviousChapterSentinel() {
        assertEquals(1, SpeechCursor.seek(spans, -1))
        assertEquals(0, SpeechCursor.seek(spans, 0))
        assertEquals(0, SpeechCursor.seek(spans, 4))
        assertEquals(1, SpeechCursor.seek(spans, 5))
    }
    @Test fun trailingWhitespaceAndEofDoNotRestartTheChapter() {
        for (offset in listOf(12, 16, 99)) {
            val slot = SpeechCursor.seek(spans, offset)
            assertEquals(2, slot)
            assertEquals(16, SpeechCursor.offset(spans, slot, 16))
        }
        assertEquals(0, SpeechCursor.seek(emptyList(), 8))
        assertEquals(8, SpeechCursor.offset(emptyList(), 0, 8))
    }
    @Test fun wholeBookProgressHandlesLargeTotalsAndTheLastSentence() {
        var lengthReads = 0
        val book = SpeechBookProgress(3) { lengthReads++; 2_000_000_000 }
        repeat(10) { assertEquals(.5f, book.fraction(1, 1_000_000_000), .000001f) }
        assertEquals(3, lengthReads)
        assertEquals(1f, book.fraction(2, 2_000_000_000), 0f)
        assertEquals(0f, SpeechBookProgress(0) { 0 }.fraction(0, 1), 0f)
    }
}
