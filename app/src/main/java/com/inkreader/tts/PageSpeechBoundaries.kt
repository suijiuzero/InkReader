package com.inkreader.tts

/**
 * Paginator offsets and sentence ranges refer to the same chapter UTF-16 text.
 * Split only at supplied real page boundaries; no estimated timings or text edits.
 * Inclusive input/output ranges retain precisely the original range coverage.
 */
object PageSpeechBoundaries {
    fun split(text: String, ranges: List<IntRange>, pageBoundaries: IntArray): List<IntRange> {
        if (text.isEmpty() || ranges.isEmpty() || pageBoundaries.isEmpty()) return ranges
        val cuts = pageBoundaries.asSequence()
            .filter { it > 0 && it < text.length }
            .map { cut ->
                // Layout normally never divides a surrogate pair. Defend against
                // obsolete/externally supplied offsets rather than breaking a character.
                if (Character.isHighSurrogate(text[cut - 1]) && Character.isLowSurrogate(text[cut]))
                    cut + 1 else cut
            }
            .filter { it < text.length }
            .distinct().sorted().toList()
        if (cuts.isEmpty()) return ranges
        val out = ArrayList<IntRange>(ranges.size)
        for (range in ranges) {
            if (range.isEmpty()) continue
            require(range.first >= 0 && range.last < text.length)
            val end = range.last + 1
            var start = range.first
            val pieces = ArrayList<IntRange>()
            var i = cuts.binarySearch(start)
            i = if (i >= 0) i + 1 else -i - 1
            while (i < cuts.size && cuts[i] < end) {
                val cut = cuts[i++]
                pieces += start until cut
                start = cut
            }
            pieces += start until end

            // A visual boundary can divide an inter-paragraph blank run. Preserve
            // every character but do not issue a separate blank remote TTS request.
            val merged = ArrayList<IntRange>(pieces.size)
            var leadingStart: Int? = null
            for (piece in pieces) {
                if ((piece.first..piece.last).all { text[it].isWhitespace() }) {
                    if (merged.isEmpty()) {
                        if (leadingStart == null) leadingStart = piece.first
                    } else {
                        merged[merged.lastIndex] = merged.last().first..piece.last
                    }
                } else {
                    merged += (leadingStart ?: piece.first)..piece.last
                    leadingStart = null
                }
            }
            if (merged.isEmpty()) out += range else out.addAll(merged)
        }
        return out
    }

    /** End offsets at which Paginator.pageForOffset promotes the next page. */
    fun fromPageEnds(pageEnds: List<Int>, textLength: Int): List<Int> =
        pageEnds.asSequence().filter { it in 1 until textLength }.distinct().sorted().toList()
}
