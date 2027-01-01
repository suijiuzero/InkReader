package com.inkreader.tts

import org.junit.Assert.*
import org.junit.Test

class BreezeSpeechUnitsTest {
    private fun units(text: String, cuts: IntArray = intArrayOf(), resume: Int = -1) =
        BreezeSpeechUnits.split(text, SentenceSplitter.split(text), cuts, resume)

    @Test fun shortSentencesKeepNaturalContext() {
        val text = "哎呀，你可算忙完啦。外面下雪了，先歇一会儿，听我讲个故事吧。"
        assertEquals(listOf(text.indices), units(text))
    }

    @Test fun neverMergesAcrossPageParagraphOrResume() {
        val text = "第一句。第二句。第三句。\n第四句。"
        val grouped = units(text, intArrayOf(4), 8)
        assertEquals(listOf("第一句。", "第二句。", "第三句。", "第四句。"), grouped.map { text.substring(it).trim() })
        assertEquals(8, grouped[SpeechCursor.seek(grouped, 8)].first)
    }

    @Test fun hardResumeWithinAFormerGroupDoesNotReplayEarlierText() {
        val text = "一二三四五六。下一句。"
        val grouped = units(text, resume = 3)
        val slot = SpeechCursor.seek(grouped, 3)
        assertEquals(3, grouped[slot].first)
        assertEquals(text.substring(3), text.substring(grouped[slot]))
    }

    @Test fun longSentenceBoundedAndSurrogatesIntact() {
        val text = "字".repeat(69) + "😀" + "句".repeat(150) + "。"
        val chunks = units(text)
        assertTrue(chunks.size > 2)
        assertTrue(chunks.all { it.last - it.first + 1 <= 70 })
        assertEquals(text, chunks.joinToString("") { text.substring(it) })
        assertTrue(chunks.none { Character.isLowSurrogate(text[it.first]) || Character.isHighSurrogate(text[it.last]) })
    }

    @Test fun noNonblankCharacterOmittedOrRepeated() {
        val text = "  第一段。  第二句。\r\n 下一段！" + "长".repeat(230) + "。"
        val result = units(text, intArrayOf(8, 100), 12)
        assertEquals(text.filterNot(Char::isWhitespace), result.joinToString("") { text.substring(it) }.filterNot(Char::isWhitespace))
        assertTrue(result.zipWithNext().all { (a, b) -> a.last < b.first })
    }

    @Test fun breezeCannotBeSilentlySubstituted() {
        assertTrue(breezeSourceMatches("breeze", "pc_breeze", "breeze"))
        assertFalse(breezeSourceMatches("breeze", "pc_xiaoxiao", "breeze"))
        assertFalse(breezeSourceMatches("breeze", "pc_breeze", "xiaoxiao"))
        assertFalse(breezeSourceMatches("breeze", null, null))
        assertTrue(breezeSourceMatches("xiaoxiao", null, null))
    }

    @Test fun oneNextUnitRequiresStablePlaybackRecipe() {
        val key = ComputerPrefetchKey(1, 2, 3, "breeze", 1f, 1f)
        assertEquals(key, key.copy())
        assertNotEquals(key, key.copy(generation = 2))
        assertNotEquals(key, key.copy(chapter = 3))
        assertNotEquals(key, key.copy(index = 4))
        assertNotEquals(key, key.copy(model = "xiaoxiao"))
        assertNotEquals(key, key.copy(rate = 1.1f))
        assertNotEquals(key, key.copy(pitch = .9f))
        assertTrue(canPrefetchComputer(2, 3, true, false))
        assertFalse(canPrefetchComputer(3, 3, true, false))
        assertFalse(canPrefetchComputer(2, 3, false, false))
        assertFalse(canPrefetchComputer(2, 3, true, true))
    }
}
