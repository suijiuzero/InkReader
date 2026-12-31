package com.inkreader.ui.reader

import org.junit.Assert.*
import org.junit.Test

class CosyVoiceTitleSizingTest {
    @Test fun wideCardUsesOnlySmallReduction() {
        assertEquals(14f, fitCosyTitleSp(15f, 100) { (it * 5).toInt() }, 0f)
    }
    @Test fun narrowCardFitsWholeWordWithoutEllipsis() {
        val measured: (Float) -> Int = { (it * 6.4f).toInt() }
        for (width in listOf(48, 55, 64, 70, 80)) {
            val result = fitCosyTitleSp(15f, width, measured)
            assertTrue(measured(result) <= width)
            assertTrue(result in 7f..14f)
        }
    }
    @Test fun measurementIncludesFontScale() {
        val normal = fitCosyTitleSp(15f, 75) { (it * 5.4f).toInt() }
        val large = fitCosyTitleSp(15f, 75) { (it * 7.0f).toInt() }
        assertTrue(large < normal)
        assertTrue((large * 7f).toInt() <= 75)
    }
}
