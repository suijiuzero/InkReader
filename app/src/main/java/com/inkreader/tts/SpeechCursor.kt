package com.inkreader.tts

/** The slot after the last sentence is EOF, never a wrap to the first sentence. */
internal object SpeechCursor {
    fun seek(sentences: List<IntRange>, offset: Int): Int {
        if (offset < 0) return sentences.lastIndex.coerceAtLeast(0) // previous chapter
        var left = 0
        var right = sentences.size
        while (left < right) {
            val mid = (left + right) ushr 1
            if (sentences[mid].last < offset) left = mid + 1 else right = mid
        }
        return left
    }

    fun offset(sentences: List<IntRange>, slot: Int, textLength: Int): Int =
        sentences.getOrNull(slot)?.first ?: if (slot >= sentences.size) textLength else 0
}

/** Snapshot the chapter lengths once per book, not on every sentence/ticker. */
internal class SpeechBookProgress(count: Int, lengthAt: (Int) -> Int) {
    private val prefix = LongArray(count + 1)
    init { for (i in 0 until count) prefix[i + 1] = prefix[i] + lengthAt(i).coerceAtLeast(0) }
    fun fraction(chapter: Int, offset: Int): Float {
        if (chapter < 0 || chapter >= prefix.lastIndex || prefix.last() == 0L) return 0f
        val here = offset.toLong().coerceIn(0L, prefix[chapter + 1] - prefix[chapter])
        return ((prefix[chapter] + here).toDouble() / prefix.last()).toFloat()
    }
}
