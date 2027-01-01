package com.inkreader.tts

import java.util.TreeSet

/** Breeze benefits from some context, unlike sentence-oriented phone/cloud TTS.
 * Keep its requests small enough for a rolling one-unit lookahead, combining
 * adjacent short sentences only inside a paragraph and a real reader page.
 * All indices are original UTF-16 offsets; never cut a surrogate pair or
 * consume an unspoken prefix after seek/resume. */
internal object BreezeSpeechUnits {
    private const val MAX_CHARS = 70
    private val SOFT_ENDS = "。！？；，、：.!?;,:"

    fun split(text: String, sentences: List<IntRange>, pageCuts: IntArray, resumeOffset: Int = -1): List<IntRange> {
        if (text.isEmpty() || sentences.isEmpty()) return emptyList()
        val cuts = TreeSet<Int>()
        fun safe(i: Int, forward: Boolean): Int {
            if (i !in 1 until text.length) return i
            return if (Character.isHighSurrogate(text[i - 1]) && Character.isLowSurrogate(text[i]))
                if (forward) i + 1 else i - 1
            else i
        }
        pageCuts.asSequence().filter { it in 1 until text.length }.map { safe(it, true) }
            .filter { it in 1 until text.length }.forEach { cuts.add(it) }
        if (resumeOffset in 1 until text.length) cuts.add(safe(resumeOffset, false))
        // SentenceSplitter primarily terminates on LF. A lone CR is also a paragraph.
        for (i in text.indices) if (text[i] == '\n' || (text[i] == '\r' && text.getOrNull(i + 1) != '\n'))
            if (i + 1 < text.length) cuts.add(i + 1)

        val result = ArrayList<IntRange>()
        fun append(part: IntRange) {
            if (part.isEmpty() || part.all { text[it].isWhitespace() }) return
            val prior = result.lastOrNull()
            val canJoin = prior != null && prior.last < part.first &&
                part.last - prior.first + 1 <= MAX_CHARS &&
                (cuts.higher(prior.first) ?: Int.MAX_VALUE) > part.last &&
                (prior.last + 1 until part.first).all { text[it].isWhitespace() } &&
                (prior.last until part.first).none { text[it] == '\n' || text[it] == '\r' }
            if (canJoin) result[result.lastIndex] = prior!!.first..part.last
            else result += part
        }
        for (range in sentences) {
            if (range.isEmpty()) continue
            require(range.first >= 0 && range.last < text.length)
            var start = range.first
            val end = range.last + 1
            while (start < end) {
                val boundary = minOf(end, cuts.higher(start) ?: end)
                var stop = minOf(boundary, start + MAX_CHARS)
                if (stop < boundary) {
                    // Prefer a natural pause near the end, but do not produce a
                    // stream of very short comma-separated fragments.
                    val natural = (stop - 1 downTo start + MAX_CHARS / 2)
                        .firstOrNull { text[it] in SOFT_ENDS }
                    if (natural != null) stop = natural + 1
                }
                stop = safe(stop, false)
                // page/cap normalization above means this is defensive only.
                if (stop <= start) stop = minOf(end, start + Character.charCount(text.codePointAt(start)))
                append(start until stop)
                start = stop
            }
        }
        return result
    }
}

internal data class ComputerPrefetchKey(
    val generation: Long, val chapter: Int, val index: Int, val model: String,
    val rate: Float, val pitch: Float
)

/** A pending seek/layout/voice/route change invalidates speculative work. */
internal fun canPrefetchComputer(index: Int, unitCount: Int, playing: Boolean, pendingChange: Boolean): Boolean =
    playing && !pendingChange && index in 0 until unitCount

/** The Breeze protocol explicitly identifies its output; legacy models retain
 * compatibility with earlier desktop versions that did not advertise a source. */
internal fun breezeSourceMatches(selected: String, source: String?, model: String?): Boolean =
    selected != "breeze" || (source == "pc_breeze" && model == selected)
