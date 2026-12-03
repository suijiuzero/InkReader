package com.inkreader.ui.reader

import kotlin.math.roundToInt

/** Page indices are zero based. A fraction is used only while whole-book counts are pending. */
data class BookPageTarget(val chapterIndex: Int, val pageIndex: Int? = null, val chapterFraction: Float = 0f) {
    fun resolvePage(pageCount: Int): Int {
        val last = (pageCount - 1).coerceAtLeast(0)
        return pageIndex?.coerceIn(0, last) ?: (unitFraction(chapterFraction) * last).roundToInt()
    }
}

/** Immutable, metadata-only map. Build once per chapter list/count result, never per drag frame. */
class BookPageSeekMap private constructor(private val prefix: LongArray, val exact: Boolean) {
    val chapterCount: Int get() = prefix.size - 1
    val totalPages: Int? get() = if (exact) prefix.last().toInt() else null

    fun pagesInChapter(chapter: Int): Int? =
        if (exact && chapter in 0 until chapterCount) (prefix[chapter + 1] - prefix[chapter]).toInt() else null

    fun targetAt(fraction: Float): BookPageTarget? {
        if (chapterCount == 0) return null
        val f = unitFraction(fraction)
        val position = if (exact) (f.toDouble() * (prefix.last() - 1)).toLongRounded()
            else (f.toDouble() * prefix.last()).toLong().coerceAtMost(prefix.last() - 1)
        var low = 0
        var high = chapterCount
        while (low + 1 < high) {
            val mid = (low + high) ushr 1
            if (prefix[mid] <= position) low = mid else high = mid
        }
        return if (exact) BookPageTarget(low, (position - prefix[low]).toInt())
            else BookPageTarget(low, chapterFraction = if (f == 1f) 1f else
                ((f.toDouble() * prefix.last() - prefix[low]) / (prefix[low + 1] - prefix[low])).toFloat().coerceIn(0f, 1f))
    }

    fun fractionOf(chapter: Int, page: Int, chapterFraction: Float): Float {
        if (chapterCount == 0) return 0f
        val index = chapter.coerceIn(0, chapterCount - 1)
        val weight = prefix[index + 1] - prefix[index]
        return if (exact) {
            if (prefix.last() <= 1) 0f else
                ((prefix[index] + page.coerceIn(0, weight.toInt() - 1)).toDouble() / (prefix.last() - 1)).toFloat()
        } else ((prefix[index] + unitFraction(chapterFraction).toDouble() * weight) / prefix.last()).toFloat()
    }

    companion object {
        fun create(charCounts: List<Int>, pagesBefore: IntArray? = null): BookPageSeekMap {
            val valid = pagesBefore != null && pagesBefore.size == charCounts.size + 1 &&
                pagesBefore.first() == 0 && (1 until pagesBefore.size).all { pagesBefore[it] > pagesBefore[it - 1] }
            if (valid) return BookPageSeekMap(LongArray(pagesBefore!!.size) { pagesBefore[it].toLong() }, true)
            val weights = LongArray(charCounts.size + 1)
            charCounts.forEachIndexed { i, count -> weights[i + 1] = weights[i] + count.coerceAtLeast(1) }
            return BookPageSeekMap(weights, false)
        }
    }
}

private fun Double.toLongRounded(): Long = kotlin.math.floor(this + .5).toLong()
private fun unitFraction(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
