package com.inkreader.parse

import com.inkreader.data.model.SplitOptions

/** Complete lost Word heading styles only along a body-backed sequence anchored in real styles. */
internal object DocxMixedHeadings {
    fun complete(paragraphs: List<ChapterAssembler.Para>): List<ChapterAssembler.Para> {
        val styled = paragraphs.indices.filter {
            paragraphs[it].level >= 0 && ChapterSplitter.isNumberedChapterTitle(paragraphs[it].text)
        }
        val level = styled.groupingBy { paragraphs[it].level }.eachCount()
            .filterValues { it >= 2 }.keys.minOrNull() ?: return paragraphs
        val anchors = styled.filterTo(HashSet()) { paragraphs[it].level == level }
        val missing = paragraphs.indices.filterTo(HashSet()) {
            paragraphs[it].level < 0 && paragraphs[it].text.length in 3..180 &&
                '\n' !in paragraphs[it].text && ChapterSplitter.isNumberedChapterTitle(paragraphs[it].text)
        }
        if (missing.isEmpty()) return paragraphs
        val lines = ArrayList<String>()
        val starts = HashMap<Int, Int>()
        for ((index, para) in paragraphs.withIndex()) {
            starts[lines.size] = index
            lines.addAll(para.text.split('\n')); lines.add("")
        }
        val plan = ChapterSplitter.plan(lines, lines.sumOf { it.length + 1 }, SplitOptions(cleanWatermark = false))
        val selected = plan.headings.mapNotNull { starts[it] }.sorted()
        val lengths = LongArray(paragraphs.size + 1)
        paragraphs.forEachIndexed { index, para -> lengths[index + 1] = lengths[index] + para.text.trim().length }
        val candidates = selected.filterIndexed { index, para ->
            para in missing && lengths[selected.getOrNull(index + 1) ?: paragraphs.size] - lengths[para + 1] >= 160
        }.toHashSet()
        val ordered = (anchors + candidates).sorted()
        val accepted = HashSet<Int>()
        var run = ArrayList<Int>()
        fun number(index: Int) = ChapterSplitter.ordinaryChapterSortNumber(paragraphs[index].text)
            ?.takeIf { it.size == 1 }?.first()
        fun finish() {
            if (run.size >= 2 && run.any { it in anchors }) accepted.addAll(run.filter { it in candidates })
        }
        for (index in ordered) {
            if (run.isNotEmpty() && (number(run.last())?.plus(1) != number(index) || number(index) == null)) {
                finish(); run = ArrayList()
            }
            run += index
        }
        finish()
        if (accepted.isEmpty()) return paragraphs
        return paragraphs.mapIndexed { index, para -> if (index in accepted) para.copy(level = level) else para }
    }
}
