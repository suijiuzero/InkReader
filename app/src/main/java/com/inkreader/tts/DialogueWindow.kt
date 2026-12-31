package com.inkreader.tts

/** Computed from original UTF-16 offsets used by playback/seek. No text is persisted here. */
internal object DialogueWindow {
    fun around(text: String, range: IntRange, enabled: Boolean, supported: Boolean): Pair<String, String>? {
        if (!enabled || !supported || range.isEmpty() || range.first < 0 || range.last >= text.length) return null
        var a = maxOf(0, range.first - 384)
        var b = minOf(text.length, range.last + 1 + 384)
        if (a < range.first && Character.isLowSurrogate(text[a])) a++
        if (b < text.length && b > range.last + 1 && Character.isHighSurrogate(text[b - 1])) b--
        return text.substring(a, range.first) to text.substring(range.last + 1, b)
    }
}
