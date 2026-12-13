package com.inkreader.ui.shelf

import com.inkreader.data.model.*
import org.junit.Assert.*
import org.junit.Test

class LibraryOrderTest {
    @Test fun pinnedAndGroupedBooksRespectOrder() {
        val books = listOf(Book(1, "A", shelfRank = 3), Book(2, "B", groupId = 7, shelfRank = 1),
            Book(3, "C", pinned = true, shelfRank = 2))
        val groups = listOf(BookGroup(7, "Group"))
        assertEquals(listOf("b3", "g7", "b1"), shelfEntries(books, groups, ShelfSort.CUSTOM).map { it.key })
        assertEquals("b3", shelfEntries(books, groups, ShelfSort.TITLE).first().key)
        assertEquals(listOf(0, 2), duplicateCandidates(listOf("《A》.txt", "D.txt", "D【校对版】.txt"), books, null).map { it.index })
    }
}
