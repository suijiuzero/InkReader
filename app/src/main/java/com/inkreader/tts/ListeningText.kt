package com.inkreader.tts

// Bound each layout even when a book contains one very long paragraph.
internal fun lyricStarts(body: String): List<Int> = buildList {
    var start = 0
    while (start < body.length) {
        add(start)
        var end = start
        while (end < body.length && end - start < 160 && body[end] != '\n') end++
        if (end < body.length && body[end] == '\n') end++
        else if (end < body.length && body[end].isLowSurrogate()) end--
        start = end
    }
}

// Manual seeking stays in the selected chapter, including the end of the track.
internal fun listeningSlot(sentences: List<IntRange>, offset: Int): Int =
    SpeechCursor.seek(sentences, offset.coerceAtLeast(0)).coerceAtMost(sentences.lastIndex.coerceAtLeast(0))
