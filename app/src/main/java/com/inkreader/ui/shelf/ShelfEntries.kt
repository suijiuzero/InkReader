package com.inkreader.ui.shelf

import com.inkreader.data.model.Book
import com.inkreader.data.model.BookGroup
import com.inkreader.data.model.ShelfSort

internal sealed interface ShelfEntry {
    val key: String
    val title: String
    val books: List<Book>
    // Zero is the legacy group order. Signed, one-based positions preserve both
    // pinning and rank in old-format backups, even for groups without members.
    val pinned: Boolean get() = when (this) {
        is Single -> book.pinned
        is Group -> if (group.sortOrder == 0) books.any { it.pinned } else group.sortOrder < 0
    }
    val position: Long get() = when (this) {
        is Single -> book.shelfRank.toLong()
        is Group -> if (group.sortOrder == 0) books.minOfOrNull { it.shelfRank.toLong() } ?: Long.MAX_VALUE
            else kotlin.math.abs(group.sortOrder.toLong()) - 1
    }

    data class Single(val book: Book) : ShelfEntry {
        override val key get() = "b${book.id}"
        override val title get() = book.title
        override val books get() = listOf(book)
    }

    data class Group(val group: BookGroup, override val books: List<Book>) : ShelfEntry {
        override val key get() = "g${group.id}"
        override val title get() = group.name
    }
}

internal fun shelfEntries(books: List<Book>, groups: List<BookGroup>, sort: ShelfSort): List<ShelfEntry> {
    val byGroup = books.groupBy { it.groupId }
    val entries = groups.map { ShelfEntry.Group(it, byGroup[it.id].orEmpty()) } +
        byGroup[0L].orEmpty().map { ShelfEntry.Single(it) }
    // Rank groups by their best member using the same order as single books.
    // Keep empty groups visible and place them after populated entries for numeric sorts.
    val bookOrder = when (sort) {
        ShelfSort.RECENT -> compareByDescending(Book::lastReadAt).thenByDescending(Book::createdAt)
        ShelfSort.ADDED -> compareByDescending(Book::createdAt)
        ShelfSort.PROGRESS -> compareByDescending(Book::displayProgress).thenByDescending(Book::lastReadAt)
        ShelfSort.CUSTOM -> compareBy<Book> { !it.pinned }.thenBy { it.shelfRank }.thenByDescending { it.createdAt }
        ShelfSort.TITLE -> null
    }
    val comparison = if (bookOrder == null) {
        compareBy(String.CASE_INSENSITIVE_ORDER) { entry: ShelfEntry -> entry.title }
    } else {
        val ranked = entries.associate { it.key to it.books.minWithOrNull(bookOrder) }
        compareBy(nullsLast(bookOrder)) { entry: ShelfEntry -> ranked[entry.key] }
    }
    val primary = compareBy<ShelfEntry> { !it.pinned }
    val order = if (sort == ShelfSort.CUSTOM) primary.thenBy { it.position } else primary
    return entries.sortedWith(order.then(comparison).thenBy { it.key })
}

internal enum class ShelfFilter { ALL, UNREAD, READING, FINISHED, GROUPS }

internal fun filteredShelfEntries(books: List<Book>, groups: List<BookGroup>, sort: ShelfSort,
    filter: ShelfFilter): List<ShelfEntry> {
    if (filter == ShelfFilter.ALL) return shelfEntries(books, groups, sort)
    if (filter == ShelfFilter.GROUPS) return shelfEntries(books, groups, sort).filterIsInstance<ShelfEntry.Group>()
    val matching = books.filter { book ->
        when (filter) {
            ShelfFilter.UNREAD -> book.lastReadAt == 0L && book.displayProgress == 0f
            ShelfFilter.FINISHED -> book.displayProgress >= 1f
            ShelfFilter.READING -> (book.lastReadAt > 0L || book.displayProgress > 0f) && book.displayProgress < 1f
            else -> true
        }
    }
    val groupIds = matching.map { it.groupId }.toSet()
    return shelfEntries(matching, groups.filter { it.id in groupIds }, sort)
}

internal fun latestReadBook(books: List<Book>): Book? = books.filter { it.lastReadAt > 0 }
    .maxWithOrNull(compareBy<Book> { it.lastReadAt }.thenBy { it.id })
