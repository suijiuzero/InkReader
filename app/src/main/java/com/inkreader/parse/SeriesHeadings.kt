package com.inkreader.parse

/** Repeated book/series labels require an ordered, body-backed sequence, never a known book name. */
internal object SeriesHeadings {
    data class Result(val headings: List<Int> = emptyList(), val omitted: Set<Int> = emptySet())
    private data class Candidate(val line: Int, val family: String, val topic: String, val number: Int, val title: String)
    private val decorated = Regex("^[★☆◆◇※●○▲△■□✦✧❖]{1,3}[、.:\\s-]*[【\\[]([^】\\]\\r\\n]{2,32})[】\\]]\\s*([0-9]{1,7})(?=\\s|[:、.]|$).{0,160}$")
    private val counter = Regex("^([^()【】\\[\\]《》:：。！？；，,\\r\\n]{2,32}?)\\(([^()0-9\\r\\n]{0,16})([0-9]{1,7})\\).{0,160}$")
    private val exportSection = Regex("^第\\s*[0-9０-９]{1,7}\\s*[节節]$")
    private fun candidate(line: Int, raw: String): Candidate? {
        if (raw.length !in 4..200 || raw.first() in "“\"「『*`~") return null
        val decoration = raw.first() in "★☆◆◇※●○▲△■□✦✧❖"
        if (!decoration && '(' !in raw && '（' !in raw) return null
        val text = HeadingNumbers.digits(raw)
        if (decoration) decorated.matchEntire(text)?.let {
            return Candidate(line, "decorated:${it.groupValues[1]}", "", it.groupValues[2].toInt(), raw)
        }
        val match = counter.matchEntire(text) ?: return null
        val label = match.groupValues[1].trim()
        if (label.length < 2 || label.any { it in "。！？；，,：:" } || label.startsWith("附")) return null
        val topic = match.groupValues[2].trim()
        if (topic.isNotEmpty() && !topic.endsWith("篇") && !topic.endsWith("部") &&
            listOf("番外", "外传", "外傳", "特典").none { it in topic }) return null
        return Candidate(line, "counter:$label", topic, match.groupValues[3].toInt(), raw)
    }
    fun find(lines: List<String>, fenced: BooleanArray, prefix: LongArray): Result {
        val candidates = ArrayList<Candidate>()
        for (i in lines.indices) {
            if (i and 511 == 0) ParseCancellation.checkpoint()
            if (fenced[i] || ChapterSplitter.lineCharacters(lines, i, true) !in 4..200 ||
                (i > 0 && ChapterSplitter.lineCharacters(lines, i - 1, true) > 0 &&
                    i < lines.lastIndex && ChapterSplitter.lineCharacters(lines, i + 1, true) > 0)) continue
            candidate(i, lines[i].trim())?.let(candidates::add)
        }
        var best = Result(); var bestCoverage = 0L
        for ((_, group) in candidates.groupBy { it.family }) {
            val main = group.filter { it.topic.isEmpty() }
            val unique = ArrayList<Candidate>(); val omitted = HashSet<Int>()
            for (item in main) {
                val previous = unique.lastOrNull()
                if (previous != null && previous.number == item.number && previous.title == item.title &&
                    item.line - previous.line <= 12 && (previous.line + 1 until item.line).all {
                        lines[it].isBlank() || exportSection.matches(lines[it].trim())
                    }) omitted += item.line else unique += item
            }
            if (unique.size < 3 || unique.first().number !in 0..20 ||
                unique.zipWithNext().any { it.second.number != it.first.number + 1 }) continue
            val extras = group.filter { it.topic.isNotEmpty() && it.line > unique.last().line }
                .groupBy { it.topic }.values.filter { topic -> topic.first().number in 0..1 &&
                    topic.zipWithNext().all { it.second.number == it.first.number + 1 } }.flatten()
            val selected = (unique + extras).sortedBy { it.line }
            if (selected.withIndex().any { (i, item) ->
                    val end = selected.getOrNull(i + 1)?.line ?: lines.size
                    prefix[end] - prefix[item.line + 1] < if (i == selected.lastIndex) 80 else 160
                }) continue
            val coverage = prefix.last() - prefix[selected.first().line]
            if (coverage > bestCoverage) { bestCoverage = coverage; best = Result(selected.map { it.line }, omitted) }
        }
        return best
    }
}
