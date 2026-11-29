package com.inkreader.data.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookProgressTest {

    @Test
    fun unreadBookShowsZeroPercent() {
        val unread = Book(title = "Unread", totalChars = 10000, lastReadAt = 0L, progress = 0f)
        assertFalse(unread.hasStartedReading())
        assertFalse(unread.isUnderOnePercent())
    }

    @Test
    fun startedBookUnderOnePercentShowsUnderOne() {
        val opened = Book(title = "Opened", totalChars = 10000, lastReadAt = 1234L, progress = 0f)
        val tinyOffset = Book(title = "Offset", totalChars = 100000, lastCharOffset = 50, progress = 0.0005f)
        val subOne = Book(title = "SubOne", totalChars = 100000, lastReadAt = 5678L, progress = 0.0099f)
        assertTrue(opened.hasStartedReading())
        assertTrue(opened.isUnderOnePercent())
        assertTrue(tinyOffset.isUnderOnePercent())
        assertTrue(subOne.isUnderOnePercent())
    }

    @Test
    fun onePercentOrMoreAndFinishedShowExactPercent() {
        val onePercent = Book(title = "One", totalChars = 10000, lastReadAt = 1L, progress = 0.01f)
        val mid = Book(title = "Mid", totalChars = 10000, lastReadAt = 1L, progress = 0.42f)
        val done = Book(title = "Done", totalChars = 10000, lastReadAt = 1L, progress = 1f)
        assertFalse(onePercent.isUnderOnePercent())
        assertFalse(mid.isUnderOnePercent())
        assertFalse(done.isUnderOnePercent())
    }

    @Test
    fun standaloneHelperRespectsStartedAndBoundary() {
        assertFalse(isUnderOnePercent(0f, started = false))
        assertTrue(isUnderOnePercent(0f, started = true))
        assertTrue(isUnderOnePercent(0.009f, started = true))
        assertFalse(isUnderOnePercent(0.01f, started = true))
        assertFalse(isUnderOnePercent(1f, started = true))
    }
}
