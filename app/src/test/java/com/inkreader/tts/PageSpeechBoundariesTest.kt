package com.inkreader.tts

import org.junit.Assert.*
import org.junit.Test

class PageSpeechBoundariesTest {
    @Test fun longSentenceCrossesSeveralRealPageEnds() {
        val text = "Ancient clouds drift across the lake and daylight slowly returns."
        val input = listOf(text.indices)
        val cuts = intArrayOf(12, 32, 47, 32, -4, text.length, text.length + 3)
        val actual = PageSpeechBoundaries.split(text, input, cuts)
        assertEquals(listOf(0 until 12, 12 until 32, 32 until 47, 47 until text.length), actual)
        assertEquals(text, actual.joinToString("") { text.substring(it) })
    }

    @Test fun viewportChangeReplansFromOriginalNotOldCuts() {
        val text = "Morning rises above the quiet valley."
        val original = listOf(text.indices)
        val old = PageSpeechBoundaries.split(text, original, intArrayOf(7, 20))
        val fresh = PageSpeechBoundaries.split(text, original, intArrayOf(13, 25))
        assertNotEquals(old, fresh)
        assertEquals(listOf(0 until 13, 13 until 25, 25 until text.length), fresh)
        assertEquals(original, PageSpeechBoundaries.split(text, original, intArrayOf()))
    }

    @Test fun blankPiecesDoNotBecomeEmptyRequestsAndPreserveCoverage() {
        val text = "A.    B.\n  C."
        val input = listOf(text.indices)
        val actual = PageSpeechBoundaries.split(text, input, intArrayOf(2, 4, 6, 8, 10, 11))
        assertTrue(actual.all { text.substring(it).isNotBlank() })
        assertEquals(text, actual.joinToString("") { text.substring(it) })
        assertEquals(input, PageSpeechBoundaries.split(text, input, intArrayOf(0, text.length)))
    }

    @Test fun neverBreakSurrogatePairOrChangeSentenceGaps() {
        val text = "A\uD83D\uDE80B.  C."
        val input = listOf(0 until 5, 7 until text.length)
        val actual = PageSpeechBoundaries.split(text, input, intArrayOf(2, 4, 6))
        assertEquals(listOf(0 until 3, 3 until 4, 4 until 5, 7 until text.length), actual)
        assertEquals(input.flatMap { it.toList() }, actual.flatMap { it.toList() })
    }

    @Test fun visualEndMarkersAndDuplicateOffsetsAreNotSpeakablePages() {
        assertEquals(listOf(10, 20), PageSpeechBoundaries.fromPageEnds(listOf(0, 10, 10, 20, 30, 30), 30))
        assertTrue(PageSpeechBoundaries.fromPageEnds(listOf(0), 0).isEmpty())
    }
}
