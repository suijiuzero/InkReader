package com.inkreader.ui.reader

import org.junit.Assert.*
import org.junit.Test

class BookPageSeekTest {
    @Test fun everyPageRoundTripsAcrossUnevenChapterBoundaries() {
        val counts = listOf(1, 17, 2, 31, 1)
        val prefix = intArrayOf(0, 1, 18, 20, 51, 52)
        val map = BookPageSeekMap.create(counts, prefix)
        assertTrue(map.exact)
        assertEquals(52, map.totalPages)
        counts.forEachIndexed { chapter, size -> repeat(size) { page ->
            val fraction = map.fractionOf(chapter, page, 0f)
            assertEquals(BookPageTarget(chapter, page), map.targetAt(fraction))
        } }
        assertEquals(BookPageTarget(0, 0), map.targetAt(-1f))
        assertEquals(BookPageTarget(4, 0), map.targetAt(2f))
        prefix.fill(0) // caller changes cannot mutate an in-flight gesture's map
        assertEquals(BookPageTarget(4, 0), map.targetAt(1f))
    }

    @Test fun singleChapterSupportsInternalPagesAndSingleEmptyPage() {
        val map = BookPageSeekMap.create(listOf(100), intArrayOf(0, 5))
        assertEquals(BookPageTarget(0, 2), map.targetAt(.5f))
        val emptyPage = BookPageSeekMap.create(listOf(0), intArrayOf(0, 1))
        assertEquals(BookPageTarget(0, 0), emptyPage.targetAt(1f))
        assertEquals(0f, emptyPage.fractionOf(0, 10, 1f))
        assertNull(BookPageSeekMap.create(emptyList()).targetAt(.5f))
    }

    @Test fun unfinishedCountsUseWeightsAndResolveToRealLocalPages() {
        val map = BookPageSeekMap.create(listOf(100, 300))
        assertFalse(map.exact)
        assertNull(map.totalPages)
        assertNull(map.pagesInChapter(0))
        val middle = map.targetAt(.625f)!!
        assertEquals(1, middle.chapterIndex)
        assertEquals(.5f, middle.chapterFraction)
        assertNull(middle.pageIndex)
        assertEquals(4, middle.resolvePage(9))
        assertEquals(0, map.targetAt(0f)!!.resolvePage(9))
        assertEquals(8, map.targetAt(1f)!!.resolvePage(9))
        val empty = BookPageSeekMap.create(listOf(0, -4, Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(0, empty.targetAt(0f)!!.chapterIndex)
        assertEquals(3, empty.targetAt(1f)!!.chapterIndex)
    }

    @Test fun corruptOrStaleCountsFallBackWithoutInventingPages() {
        for (prefix in listOf(intArrayOf(), intArrayOf(0), intArrayOf(1, 2, 3),
            intArrayOf(0, 1, 1), intArrayOf(0, 5, 4), intArrayOf(0, -1, 9))) {
            val map = BookPageSeekMap.create(listOf(10, 10), prefix)
            assertFalse(map.exact)
            assertEquals(1, map.targetAt(1f)!!.chapterIndex)
        }
        val map = BookPageSeekMap.create(listOf(10, 10), intArrayOf(0, 1, 10))
        assertEquals(BookPageTarget(0, 0), map.targetAt(Float.NaN))
        assertEquals(BookPageTarget(0, 0), map.targetAt(Float.POSITIVE_INFINITY))
        assertEquals(0, BookPageTarget(0, chapterFraction = Float.NaN).resolvePage(10))
        assertEquals(0, BookPageTarget(0, 200).resolvePage(0))
        assertEquals(8, BookPageTarget(0, 200).resolvePage(9))
    }
}
