package com.inkreader.tts

import org.junit.Assert.*
import org.junit.Test

class ThreePreparationPlanTest {
    @Test fun startsAfterRequestedChapterNotBeginningOfBook() {
        val p = ThreePreparationPlan.start(122, 400, 3000, 300)
        assertEquals(ThreeCursor(122, 400), p.origin)
        assertEquals(ThreeCursor(123), p.cursor)
        assertFalse(p.backfilling)
        p.stayAhead(ThreeCursor(126, 100))
        assertEquals(ThreeCursor(126, 100), p.cursor)
        assertFalse(p.backfilling)
    }
    @Test fun longChapterAndSeekHaveRelativeLead() {
        val p = ThreePreparationPlan.start(122, 1500, 50_000, 300)
        assertEquals(ThreeCursor(122, 4500), p.cursor)
        val nearEnd = ThreePreparationPlan.start(122, 49_000, 50_000, 300)
        assertEquals(ThreeCursor(123), nearEnd.cursor)
    }
    @Test fun backfillsOnlyAfterForwardScanAndTerminates() {
        val p = ThreePreparationPlan.start(2, 0, 3000, 4)
        p.advance(ThreeCursor(4))
        assertTrue(p.backfilling)
        assertEquals(ThreeCursor(0), p.cursor)
        p.stayAhead(ThreeCursor(3, 1000))
        assertEquals(ThreeCursor(0), p.cursor)
        p.advance(ThreeCursor(4))
        assertTrue(p.finished)
    }
    @Test fun lastChapterCanStillPrepareLaterInSameChapter() {
        val p = ThreePreparationPlan.start(99, 20, 3000, 100)
        assertEquals(ThreeCursor(99, 620), p.cursor)
    }
}
