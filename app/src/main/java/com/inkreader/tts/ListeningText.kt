package com.inkreader.tts

// A very large single line can otherwise produce an unbounded TextLayout.
// Normal paragraphs are kept intact; exceptional chunks retain every character
// and are flagged as continuations so they don't acquire paragraph spacing.
internal const val MAX_LYRIC_LAYOUT_CHARS = 4096

internal data class LyricSpan(
    val start: Int,
    val endExclusive: Int,
    val speechStart: Int?,
    val continued: Boolean = false,
    val continues: Boolean = false
)

internal fun lyricSpans(body: String): List<LyricSpan> = buildList {
    var paragraphStart = 0
    while (paragraphStart < body.length) {
        var paragraphEnd = paragraphStart
        while (paragraphEnd < body.length && body[paragraphEnd] != '\r' && body[paragraphEnd] != '\n') paragraphEnd++

        var start = paragraphStart
        do {
            var end = minOf(paragraphEnd, start + MAX_LYRIC_LAYOUT_CHARS)
            if (end < paragraphEnd && body[end].isLowSurrogate()) end--
            // Display the source slice verbatim, including ordinary/full-width
            // spaces, tabs, and real user-authored numeric list markers.
            // Only the speech cursor skips leading whitespace.
            var speech = start
            while (speech < end && body[speech].isWhitespace()) speech++
            add(LyricSpan(start, end, speech.takeIf { it < end },
                continued = start != paragraphStart, continues = end != paragraphEnd))
            start = end
        } while (start < paragraphEnd)

        // CRLF is one original line break; LF and lone CR are supported too.
        paragraphStart = when {
            paragraphEnd >= body.length -> body.length
            body[paragraphEnd] == '\r' && body.getOrNull(paragraphEnd + 1) == '\n' -> paragraphEnd + 2
            else -> paragraphEnd + 1
        }
    }
}

internal fun lyricStarts(body: String): List<Int> = lyricSpans(body).map { it.start }

// Manual seeking stays in the selected chapter, including the end of the track.
internal fun listeningSlot(sentences: List<IntRange>, offset: Int): Int =
    SpeechCursor.seek(sentences, offset.coerceAtLeast(0)).coerceAtMost(sentences.lastIndex.coerceAtLeast(0))

// Prefer the block containing the viewport center; in spacing between blocks,
// choose the nearest boundary. The selected index is only a preview location.
internal fun lyricFocusDistance(anchor: Int, top: Int, size: Int): Int =
    when {
        anchor < top -> top - anchor
        anchor > top + size -> anchor - top - size
        else -> 0
    }
