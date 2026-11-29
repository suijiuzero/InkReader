package com.inkreader.ui.shelf

import com.inkreader.data.model.Book
import com.inkreader.data.model.BookGroup
import com.inkreader.data.model.ShelfSort
import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfEntriesTest {
    @Test fun recentInterleavesGroupsAndSinglesWithoutCountingImportsAsReads() {
        val groups = listOf(BookGroup(1, "Older"), BookGroup(2, "Newest"), BookGroup(3, "Empty"))
        val books = listOf(
            Book(1, "Group read", groupId = 1, lastReadAt = 50, createdAt = 10),
            Book(2, "Group import", groupId = 1, lastReadAt = 0, createdAt = 100),
            Book(3, "Single read", lastReadAt = 60, createdAt = 20),
            Book(4, "Latest read", groupId = 2, lastReadAt = 80, createdAt = 5),
            Book(5, "Single import", lastReadAt = 0, createdAt = 110)
        )
        assertEquals(listOf("g2", "b3", "g1", "b5", "g3"), shelfEntries(books, groups, ShelfSort.RECENT).map { it.key })
        assertEquals(listOf("b5", "g1", "b3", "g2", "g3"), shelfEntries(books, groups, ShelfSort.ADDED).map { it.key })
    }

    @Test fun filtersKeepMatchingGroupMembersAndEmptyGroupsOnlyInGroupView() {
        val groups = listOf(BookGroup(1, "Mixed"), BookGroup(2, "Empty"))
        val books = listOf(
            Book(1, "Unread", totalChars = 100, groupId = 1),
            Book(2, "Reading", totalChars = 100, groupId = 1, progress = .5f, lastReadAt = 10),
            Book(3, "Finished", totalChars = 100, progress = 1f, lastReadAt = 20),
            Book(4, "Opened at start", totalChars = 100, lastReadAt = 30))
        fun filtered(filter: ShelfFilter) = filteredShelfEntries(books, groups, ShelfSort.TITLE, filter)
        assertEquals(listOf(1L), filtered(ShelfFilter.UNREAD).flatMap { it.books }.map { it.id })
        assertEquals(setOf(2L, 4L), filtered(ShelfFilter.READING).flatMap { it.books }.map { it.id }.toSet())
        assertEquals(listOf(3L), filtered(ShelfFilter.FINISHED).flatMap { it.books }.map { it.id })
        assertEquals(setOf("g1", "g2"), filtered(ShelfFilter.GROUPS).map { it.key }.toSet())
        assertEquals(4L, latestReadBook(books)!!.id)
        assertEquals(null, latestReadBook(books.filter { it.lastReadAt == 0L }))
        assertEquals(books.toSet(), filtered(ShelfFilter.ALL).flatMap { it.books }.toSet())
    }
}
