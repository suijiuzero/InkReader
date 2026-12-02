package com.inkreader.data.model

import org.junit.Assert.*
import org.junit.Test

class BookCoverDesignTest {
    @Test fun existingAutomaticSeedsKeepTheirOriginalAppearance() {
        repeat(100) { i ->
            val seed = "existing-$i"
            assertEquals(Math.floorMod(seed.hashCode(), 6), BookCoverDesign.style(seed, -1))
        }
    }
    @Test fun newSelectionsCoverTwelveStylesWithoutChangingExplicitLegacyChoices() {
        assertEquals((0 until 12).toSet(), (0 until 1000).map { BookCoverDesign.initialStyle("new-$it") }.toSet())
        for (style in 0 until 12) assertEquals(style, BookCoverDesign.style("seed", style))
    }
}
