package com.inkreader.ui.component

import org.junit.Assert.*
import org.junit.Test

class ChapterReadStateTest {
    @Test fun skippedChaptersStayUnreadOnEitherSideOfCurrentPosition() {
        assertEquals(ChapterReadState.READ, chapterReadStateOf(0, 4, 1f))
        assertEquals(ChapterReadState.READ, chapterReadStateOf(1, 4, 1f))
        assertEquals(ChapterReadState.UNREAD, chapterReadStateOf(2, 4, 0f))
        assertEquals(ChapterReadState.UNREAD, chapterReadStateOf(3, 4, 0f))
        assertEquals(ChapterReadState.CURRENT, chapterReadStateOf(4, 4, .15f))
        assertEquals(ChapterReadState.UNREAD, chapterReadStateOf(5, 4, 0f))
    }

    @Test fun completedChapterStaysGreyEvenWhileRereadingIt() {
        assertEquals(ChapterReadState.READ, chapterReadStateOf(1, 1, 1f))
        assertNull(chapterReadPercent(1f))
        assertNull(chapterReadPercent(0f))
        assertEquals(15, chapterReadPercent(.15f))
        assertEquals(99, chapterReadPercent(.999999f))
        assertNull(chapterReadPercent(Float.NaN))
    }
}
