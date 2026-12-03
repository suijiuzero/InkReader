package com.inkreader.parse

/** Metadata-only ordering. Snapshot indexes uniquely identify chapters, including duplicate titles/numbers. */
internal object ChapterPositionOrder {
    /** Existing edges stay at the scope edges; appended batches follow their own neighbouring chapters. */
    data class Segment(val start: Int, val end: Int, val pinEdges: Boolean = true)

    fun sorted(numbers: List<List<Int>?>): List<Int> {
        val ranked = numbers.indices.filter { numbers[it] != null }.sortedWith { a, b ->
            ChapterSplitter.compareChapterNumbers(numbers[a]!!, numbers[b]!!)
        }
        if ((1 until ranked.size).all { ranked[it - 1] < ranked[it] }) return numbers.indices.toList()
        return restore(numbers.map { it != null }, ranked)
    }

    fun restore(ordinary: List<Boolean>, ranked: List<Int>,
        segments: List<Segment> = listOf(Segment(0, ordinary.size))): List<Int> {
        if (ranked.isEmpty()) return ordinary.indices.toList()
        val positions = IntArray(ordinary.size) { -1 }
        for ((position, index) in ranked.withIndex()) {
            if (index !in ordinary.indices || !ordinary[index] || positions[index] >= 0) return ordinary.indices.toList()
            positions[index] = position
        }
        // A stale/incomplete snapshot must never drop or duplicate a chapter.
        if (ordinary.indices.any { ordinary[it] && positions[it] < 0 }) return ordinary.indices.toList()
        var covered = 0
        for (segment in segments) {
            if (segment.start != covered || segment.end !in segment.start..ordinary.size) return ordinary.indices.toList()
            covered = segment.end
        }
        if (covered != ordinary.size) return ordinary.indices.toList()
        val buckets = arrayOfNulls<MutableList<IntRange>>(ranked.size + 1)
        for (segment in segments) {
            var index = segment.start
            var previous = -1
            while (index < segment.end) {
                if (ordinary[index]) { previous = index; index++; continue }
                val start = index
                while (index < segment.end && !ordinary[index]) index++
                val following = index.takeIf { it < segment.end } ?: -1
                val slot = when {
                    segment.pinEdges && start == segment.start -> 0
                    segment.pinEdges && index == segment.end -> ranked.size
                    previous >= 0 && positions[previous] >= 0 -> positions[previous] + 1
                    following >= 0 && positions[following] >= 0 -> positions[following]
                    else -> ranked.size // Unanchored appended chapters belong at the destination end.
                }
                val bucket = buckets[slot] ?: ArrayList<IntRange>().also { buckets[slot] = it }
                bucket += start until index
            }
        }
        return buildList(ordinary.size) {
            for (slot in buckets.indices) {
                buckets[slot]?.forEach { group -> group.forEach { add(it) } }
                if (slot < ranked.size) add(ranked[slot])
            }
        }
    }

    /** Insert new ordinary chapters without sorting the user's existing ordinary sequence. */
    fun appended(numbers: List<List<Int>?>, existingCount: Int): List<Int> {
        require(existingCount in 0..numbers.size)
        if (existingCount == 0) return sorted(numbers)
        val incoming = (existingCount until numbers.size).filter { numbers[it] != null }.sortedWith { a, b ->
            ChapterSplitter.compareChapterNumbers(numbers[a]!!, numbers[b]!!)
        }
        val ranked = ArrayList<Int>()
        var next = 0
        for (index in 0 until existingCount) if (numbers[index] != null) {
            while (next < incoming.size && ChapterSplitter.compareChapterNumbers(numbers[index]!!, numbers[incoming[next]]!!) > 0)
                ranked += incoming[next++]
            ranked += index
        }
        while (next < incoming.size) ranked += incoming[next++]
        return restore(numbers.map { it != null }, ranked,
            listOf(Segment(0, existingCount), Segment(existingCount, numbers.size, pinEdges = false)))
    }
}
