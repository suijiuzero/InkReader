package com.inkreader.parse

/** Nonblank line ordinals survive the same newline/whitespace normalization as IndexedText. */
object ReconstructedHeadings {
    fun canPreserve(titles: List<String>, trusted: Boolean): Boolean = titles.size > 1 &&
        titles.all { it.isNotBlank() && '\n' !in it && '\r' !in it } &&
        (trusted || titles.none(ChapterSplitter::isFallbackSectionTitle) && titles.count(ChapterSplitter::hasExplicitNumberedHeading) >= 2)

    class Counter {
        private var completed = 0
        private var nonblank = false
        private var previousCr = false
        val nextOrdinal get() = completed + 1
        fun append(text: CharSequence) {
            for (i in text.indices) {
                if (i and 16383 == 0) ParseCancellation.checkpoint()
                val c = text[i]
                if (c == '\n' && previousCr) { previousCr = false; continue }
                previousCr = c == '\r'
                if (c == '\r' || c == '\n') {
                    if (nonblank) completed++
                    nonblank = false
                } else if (c != '\uFEFF' && c != '\u200B' && !c.isWhitespace()) nonblank = true
            }
        }
    }

    fun plan(lines: List<String>, ordinals: Set<Int>, options: com.inkreader.data.model.SplitOptions,
        automatic: ChapterPlan? = null): ChapterPlan {
        var ordinal = 0
        val structural = ArrayList<Int>()
        val volumes = HashMap<Int, String>()
        for (i in lines.indices) {
            if (i and 511 == 0) ParseCancellation.checkpoint()
            if (lines[i].isNotBlank() && ++ordinal in ordinals) {
                structural += i
                options.reconstructedVolumes[ordinal]?.let { volumes[i] = it }
            }
        }
        val forced = options.forcedHeadingLines.map { it - 1 }.filter { it in lines.indices && lines[it].isNotBlank() }
        // A reconstructed TXT has already identified titles. Repeated copies in its
        // contents/prose are not fresh chapters; genuinely new titles may still split.
        val known = structural.mapTo(HashSet()) { lines[it].trim() }
        val structuralSet = structural.toHashSet()
        val numbers = structural.mapNotNullTo(HashSet()) { ChapterSplitter.chapterLevelOrderFromTitle(lines[it]) }
        val additions = automatic?.headings.orEmpty().filter { i ->
            i in structuralSet || (!LeadingContents.isLabel(ChapterSplitter.headingText(lines[i])) && lines[i].trim() !in known &&
                ChapterSplitter.chapterLevelOrderFromTitle(lines[i])?.let { it !in numbers } != false)
        }
        val reviewed = (structural + additions + forced).distinct().sorted()
        val selected = reviewed.filterNot { it + 1 in options.ignoredHeadingLines }
        val inheritedVolumes = if (volumes.isEmpty()) emptyMap() else {
            var active = ""
            reviewed.associateWith { line ->
                volumes[line]?.let { active = it }
                active
            }
        }
        val decisions = reviewed.take(500).map { i ->
            val reason = when {
                i + 1 in options.ignoredHeadingLines -> HeadingReason.USER_IGNORED
                i + 1 in options.forcedHeadingLines -> HeadingReason.USER_CONFIRMED
                else -> HeadingReason.TITLE_SHAPE
            }
            HeadingDecision(i + 1, lines[i].trim(), 100, setOf(reason), reason != HeadingReason.USER_IGNORED)
        }
        return ChapterPlan(selected, decisions, emptyList(), 0,
            reviewed.firstOrNull()?.let { it + 1 in options.ignoredHeadingLines } == true, reviewed.size > 500, reviewed,
            headingVolumes = inheritedVolumes)
    }
}
