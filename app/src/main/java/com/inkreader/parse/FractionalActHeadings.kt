package com.inkreader.parse

/** A body-backed 1 / 1.5 / 2 sequence establishes acts as the book's chapter level. */
internal object FractionalActHeadings {
    private val title = Regex("^第\\s*([0-9零〇一二三四五六七八九十百千万萬两兩壹贰貳叁參肆伍陆陸柒捌玖拾佰仟]{1,10})((?:\\.[0-9]{1,6}){0,5})\\s*([幕折])(?:\\s*[:：]\\s*|\\s+|$)(.*)$")
    fun matches(raw: String): Boolean = title.matches(raw)
    fun isFractional(raw: String): Boolean = title.matchEntire(raw)?.groupValues?.get(2)?.isNotEmpty() == true
    fun find(lines: List<String>, canonical: List<String>, fenced: BooleanArray, lengths: () -> LongArray): List<Int> {
        val candidates = ArrayList<Int>()
        var fractional = false
        for (i in lines.indices) {
            if (i and 511 == 0) ParseCancellation.checkpoint()
            if (fenced[i] || ChapterSplitter.lineCharacters(lines, i, true) !in 3..180) continue
            val raw = lines[i].trim()
            if (!raw.startsWith('第')) continue
            val value = canonical[i]
            val match = title.matchEntire(value) ?: continue
            if (ChapterSplitter.looksLikeChapterReference(value) ||
                (i > 0 && lines[i - 1].isNotBlank()) || (i < lines.lastIndex && lines[i + 1].isNotBlank())) continue
            candidates += i
            fractional = fractional || match.groupValues[2].isNotEmpty()
        }
        if (!fractional || candidates.size < 3) return emptyList()
        val prefix = lengths()
        val backed = candidates.filterIndexed { i, line ->
            prefix[candidates.getOrNull(i + 1) ?: lines.size] - prefix[line + 1] >= 160
        }
        if (backed.size < 3) return emptyList()
        val numbers = backed.map { ChapterSplitter.ordinaryChapterSortNumber(canonical[it]) ?: return emptyList() }
        if (numbers.zipWithNext().any { (a, b) -> ChapterSplitter.compareChapterNumbers(a, b) >= 0 }) return emptyList()
        val integers = numbers.filter { it.size == 1 }.mapTo(HashSet()) { it.first() }
        if (numbers.none { it.size > 1 && it.first() in integers && it.first() + 1 in integers }) return emptyList()
        return backed
    }
}
