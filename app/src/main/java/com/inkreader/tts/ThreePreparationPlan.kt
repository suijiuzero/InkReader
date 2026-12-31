package com.inkreader.tts

/** A source-coordinate cursor; no private text, tokens or filenames are stored in the plan. */
internal data class ThreeCursor(val chapter: Int, val offset: Int = 0) : Comparable<ThreeCursor> {
    override fun compareTo(other: ThreeCursor): Int =
        compareValuesBy(this, other, ThreeCursor::chapter, ThreeCursor::offset)
}

/** Forward preparation starts from the listening location, then scans remaining gaps in source order.
 *  This is a bounded live planner, not an unconditional model batch job.
 */
internal class ThreePreparationPlan private constructor(
    val origin: ThreeCursor, val chapterCount: Int, start: ThreeCursor
) {
    var cursor: ThreeCursor = start
        private set
    var backfilling: Boolean = false
        private set
    var finished: Boolean = false
        private set

    /** Do not keep preparing a prefix which the listener has already passed. */
    fun stayAhead(live: ThreeCursor, reserve: ThreeCursor = live) {
        if (!backfilling && !finished && cursor < live) cursor = maxOf(live, reserve)
    }

    fun advance(next: ThreeCursor) {
        if (finished || next <= cursor) return
        cursor = next
        if (cursor.chapter < chapterCount) return
        if (!backfilling && chapterCount > 0) {
            backfilling = true
            cursor = ThreeCursor(0)
        } else finished = true
    }

    companion object {
        fun start(chapter: Int, offset: Int, length: Int, chapterCount: Int): ThreePreparationPlan {
            val origin = ThreeCursor(chapter, offset.coerceIn(0, length))
            val remaining = length - origin.offset
            // Typical chapters give the next chapter a useful head start. Long/late
            // chapters use a source-character lead instead of waiting 4–5万字.
            val start = when {
                remaining > 6000 -> ThreeCursor(chapter, origin.offset + 3000)
                chapter + 1 < chapterCount -> ThreeCursor(chapter + 1)
                else -> ThreeCursor(chapter, minOf(length, origin.offset + minOf(600, remaining / 4)))
            }
            return ThreePreparationPlan(origin, chapterCount, start)
        }
    }
}
