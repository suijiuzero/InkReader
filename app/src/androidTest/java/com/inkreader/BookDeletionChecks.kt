package com.inkreader

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.parse.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Real repository deletion in disposable storage; compatible with the old production APK. */
object BookDeletionChecks {
    suspend fun run(context: Context): JSONObject {
        val repo = BookRepository(context)
        val checks = JSONArray(); val timings = JSONArray()
        val folder = File(context.filesDir, "chapters")
        fun image(color: Int): DocumentImage {
            val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            bitmap.recycle(); return checkNotNull(DocumentImages.fromBytes(bytes))
        }
        val shared = image(0xff226699.toInt()); val exclusive = image(0xff993322.toInt())
        fun seed(count: Int, picture: DocumentImage? = null): Pair<Long, List<String>> {
            val names = ArrayList<String>()
            if (picture != null) repo.files.writeImage(picture)
            val body = if (picture != null) DocumentImages.token(picture) else "保留全部正文与关联数据。".repeat(10)
            val rich = picture?.let { DocumentImages.render(body, mapOf(it.key to it)).rich!!.encode() }
            val id = repo.db.inTransaction {
                val id = repo.db.insertBook(Book(title = "Deletion audit", sourceType = SourceType.TXT))
                repeat(count) { index ->
                    val name = repo.files.newFileName(); names += name
                    // Setup is outside the timer. Unique physical files, no shared-body shortcut.
                    repo.files.file(name).writeText(body)
                    if (rich != null) repo.files.file(repo.files.richNameOf(name)).writeText(rich)
                    check(repo.db.insertChapter(Chapter(bookId = id, indexInBook = index, title = "第${index + 1}章",
                        fileName = name, charCount = body.length, sourceName = "audit.txt")) > 0)
                }
                repo.db.updateBookStats(id, count, body.length * count); id
            }
            return id to names
        }
        suspend fun absent(id: Long, names: List<String>) {
            check(repo.book(id) == null && repo.chapters(id).isEmpty() && repo.marks(id).isEmpty())
            for (name in names) for (base in listOf(name, repo.files.richNameOf(name)))
                for (suffix in listOf("", ".bak", ".new")) check(!File(folder, base + suffix).exists())
        }
        suspend fun measured(id: Long): JSONObject {
            System.gc(); Thread.sleep(40)
            val heap = HeapSample(); val allocated = android.os.Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
            val start = SystemClock.elapsedRealtime(); val cpu = android.os.Process.getElapsedCpuTime()
            var ms = 0L; var cpuMs = 0L
            try { repo.deleteBook(id); ms = SystemClock.elapsedRealtime() - start; cpuMs = android.os.Process.getElapsedCpuTime() - cpu }
            finally { heap.close() }
            return JSONObject().put("elapsedMs", ms).put("cpuMs", cpuMs).put("heap", heap.report())
                .put("allocatedBytes", android.os.Debug.getRuntimeStat("art.gc.bytes-allocated").toLong() - allocated)
        }
        try {
            val keeper = seed(1000, shared)
            val keptHashes = keeper.second.flatMap { listOf(it, repo.files.richNameOf(it)) }
                .associateWith { DocumentImages.hash(repo.files.file(it).readBytes()) }
            val keptChapters = repo.chapters(keeper.first)
            MarkType.entries.forEach { repo.addMark(Mark(bookId = keeper.first, chapterIndex = 1, startOffset = 0,
                endOffset = 0, type = it, note = "keep")) }
            repo.updateProgress(keeper.first, 1, 0, .2f)
            val keptMarks = repo.marks(keeper.first); val keptBook = repo.book(keeper.first)
            for ((count, picture) in listOf(1 to null, 128 to null, 1024 to null, 10000 to null, 2000 to shared, 2000 to exclusive)) {
                val victim = seed(count, picture)
                MarkType.entries.forEach { repo.addMark(Mark(bookId = victim.first, chapterIndex = 0, startOffset = 0, endOffset = 0, type = it)) }
                if (count == 1) {
                    val name = victim.second.single()
                    for (base in listOf(name, repo.files.richNameOf(name))) for (suffix in listOf(".bak", ".new"))
                        File(folder, base + suffix).writeText("interrupted write")
                    val undo = File(context.filesDir, "book-undo").apply { mkdirs() }
                    File(undo, "book_${victim.first}.zip").writeText("snapshot")
                    File(undo, "book_${victim.first}_pending_test.zip").writeText("pending")
                    val notes = File(context.filesDir, "recognition-notes").apply { mkdirs() }
                    File(notes, "book_${victim.first}.json.bak").writeText("correction")
                    val cover = repo.files.coverNameFor(victim.first); repo.files.writeCover(cover, byteArrayOf(1, 2, 3))
                    repo.db.updateBookCover(victim.first, cover)
                }
                if (count == 1024) {
                    for (name in victim.second.take(3)) for (base in listOf(name, repo.files.richNameOf(name)))
                        for (suffix in listOf(".bak", ".new")) File(folder, base + suffix).writeText("interrupted large-book write")
                    check(repo.files.file(victim.second.last()).delete())
                }
                val result = measured(victim.first).put("chapters", count).put("kind", when (picture) {
                    null -> "plain"; shared -> "shared-image"; else -> "exclusive-image"
                })
                timings.put(result); absent(victim.first, victim.second)
                check(repo.chapters(keeper.first) == keptChapters && repo.marks(keeper.first) == keptMarks && repo.book(keeper.first) == keptBook)
                check(keptHashes.all { (name, hash) -> DocumentImages.hash(repo.files.file(name).readBytes()) == hash })
                check(repo.files.imageFile(shared.key).isFile)
                if (picture == exclusive) check(!repo.files.imageFile(exclusive.key).exists())
                if (count == 1) {
                    check(!repo.files.coverFile(repo.files.coverNameFor(victim.first)).exists())
                    check(File(context.filesDir, "book-undo").list().orEmpty().none { it.startsWith("book_${victim.first}") })
                    check(!File(context.filesDir, "recognition-notes/book_${victim.first}.json.bak").exists())
                }
                checks.put("$count ${result.getString("kind")}: rows/files/backups removed; other book/body/rich/marks/progress unchanged")
            }
            val failing = seed(40)
            repo.db.writableDatabase.execSQL("CREATE TRIGGER reject_delete BEFORE DELETE ON books WHEN OLD.id=${failing.first} BEGIN SELECT RAISE(ABORT,'Injected deletion failure'); END")
            try { check(runCatching { repo.deleteBook(failing.first) }.isFailure) }
            finally { repo.db.writableDatabase.execSQL("DROP TRIGGER reject_delete") }
            check(repo.book(failing.first) != null && repo.chapters(failing.first).size == 40 && failing.second.all { repo.files.file(it).isFile })
            repo.deleteBook(failing.first); absent(failing.first, failing.second)
            checks.put("SQLite deletion failure rolls back before any physical chapter files are removed")
            val malformed = seed(40, exclusive)
            repo.files.file(repo.files.richNameOf(keeper.second.first())).writeText("invalid sidecar")
            repo.deleteBook(malformed.first); absent(malformed.first, malformed.second)
            check(repo.files.imageFile(exclusive.key).isFile && repo.files.imageFile(shared.key).isFile)
            checks.put("unreadable/corrupt surviving metadata conservatively prevents image collection")
            repo.deleteBook(keeper.first); absent(keeper.first, keeper.second)
            check(!repo.files.imageFile(shared.key).exists() && !repo.files.imageFile(exclusive.key).exists())
            repo.deleteBook(keeper.first)
            checks.put("last image reference is collected and repeated deletion remains safe")
            return JSONObject().put("passed", true).put("checks", checks).put("timings", timings)
        } finally { repo.db.close() }
    }
}
