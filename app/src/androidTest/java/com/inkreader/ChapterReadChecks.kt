package com.inkreader

import android.content.Context
import com.inkreader.data.db.InkDb
import com.inkreader.data.file.FileStore
import com.inkreader.data.model.Book
import com.inkreader.data.model.Chapter
import com.inkreader.data.model.ChapterRead
import com.inkreader.data.repo.BookRepository
import com.inkreader.data.repo.LibraryArchive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.json.JSONObject

/** Real SQLite migration, stale navigation saves, stable IDs and logical archive round trips. */
object ChapterReadChecks {
    suspend fun run(context: Context): JSONObject {
        val db = InkDb(context)
        val files = FileStore(context)
        val id = db.insertBook(Book(title = "Read history fixture", lastReadAt = 100, lastChapterIndex = 4, lastCharOffset = 150))
        val ids = (0..5).map { index ->
            val name = files.newFileName()
            files.write(name, "x".repeat(1000))
            db.insertChapter(Chapter(bookId = id, indexInBook = index, title = "Chapter $index", fileName = name, charCount = 1000))
        }
        db.updateBookStats(id, 6, 6000)
        // Rebuild the former schema to exercise SQLiteOpenHelper's real 7 -> 8 migration.
        db.writableDatabase.apply {
            execSQL("CREATE TABLE chapters_v7(id INTEGER PRIMARY KEY AUTOINCREMENT,book_id INTEGER NOT NULL,idx INTEGER NOT NULL,title TEXT DEFAULT '',file TEXT DEFAULT '',chars INTEGER DEFAULT 0,source TEXT DEFAULT '',volume TEXT DEFAULT '')")
            execSQL("INSERT INTO chapters_v7 SELECT id,book_id,idx,title,file,chars,source,volume FROM chapters")
            execSQL("DROP TABLE chapters")
            execSQL("ALTER TABLE chapters_v7 RENAME TO chapters")
            execSQL("CREATE INDEX idx_chapters_book ON chapters(book_id,idx)")
            version = 7
        }
        db.close()
        val migrated = InkDb(context)
        check(migrated.chaptersOf(id).map { it.readProgress } == listOf(0f, 0f, 0f, 0f, .15f, 0f))
        migrated.close()
        val repo = BookRepository(context)
        val chapterFiles = repo.chapters(id).associate { it.id to it.fileName }
        fun reads(vararg values: Pair<Long, Float>) = values.associate { (key, value) -> key to ChapterRead(chapterFiles.getValue(key), value) }
        val oldToken = repo.newProgressToken(id)
        val latest = repo.newProgressToken(id)
        repo.updateProgress(id, 4, 150, .7f, latest, reads(ids[4] to .15f))
        repo.updateProgress(id, 1, 800, .3f, oldToken, reads(ids[0] to 1f, ids[1] to 1f))
        repo.updateProgress(id, 4, 50, .68f, chapterReads = reads(ids[4] to .05f))
        check(repo.chapters(id).map { it.readProgress } == listOf(1f, 1f, 0f, 0f, .15f, 0f))
        check(repo.book(id)!!.lastChapterIndex == 4)
        repo.moveChapter(id, ids[4], -1)
        check(repo.chapters(id).single { it.id == ids[4] }.readProgress == .15f)
        check(repo.chapters(id).single { it.id == ids[3] }.readProgress == 0f)
        repo.moveChapter(id, ids[4], 1)
        val reopen = InkDb(context)
        check(reopen.chaptersOf(id).map { it.readProgress } == listOf(1f, 1f, 0f, 0f, .15f, 0f))
        val archive = LibraryArchive(context, reopen, files)
        val payload = ByteArrayOutputStream().also { archive.write(it, id) }.toByteArray()
        archive.restore(ByteArrayInputStream(payload))
        val restored = reopen.getBooks(com.inkreader.data.model.ShelfSort.ADDED).first { it.id != id }
        check(reopen.chaptersOf(restored.id).map { it.readProgress } == listOf(1f, 1f, 0f, 0f, .15f, 0f))
        check(repo.mergeChapterWithPrev(id, ids[1]))
        repo.updateProgress(id, 0, 900, .2f, oldToken, reads(ids[0] to 1f))
        check(repo.chapters(id).first().readProgress == 0f)
        check(repo.undoBookChange(id) > 0)
        check(repo.chapters(id).map { it.readProgress } == listOf(1f, 1f, 0f, 0f, .15f, 0f))
        reopen.close()
        repo.db.close()
        return JSONObject().put("passed", true).put("checks", 10)
    }
}
