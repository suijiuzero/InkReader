package com.inkreader

import android.app.Instrumentation
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.inkreader.data.export.BookExporter
import com.inkreader.data.export.ExportFormat
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.parse.DocumentImages
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Production repository APIs and disposable SQLite storage; never opens the user's library. */
object ChapterPositionChecks {
    private data class State(val chapters: List<Chapter>, val hashes: Map<Long, String>, val marks: List<Mark>, val book: Book)
    private data class Case(val name: String, val titles: List<String>, val expected: List<Int>, val volumes: List<String>? = null)

    suspend fun run(runner: Instrumentation, context: Context, benchmarkOnly: Boolean): JSONObject {
        val repo = BookRepository(context)
        val checks = ArrayList<String>()
        val exportedSessions = ArrayList<File>()
        var serial = 0
        fun seed(titles: List<String>, volumes: List<String> = List(titles.size) { "" }, shared: Boolean = false,
            type: SourceType = SourceType.TXT, source: String = "source.txt"): Long {
            val sharedName = if (shared) repo.files.newFileName().also { repo.files.write(it, "同一份基准正文。".repeat(30)) } else null
            val id = repo.db.inTransaction {
                val book = repo.db.insertBook(Book(title = "Position audit ${serial++}", sourceType = type))
                var chars = 0
                titles.forEachIndexed { index, title ->
                    val body = if (shared) "同一份基准正文。".repeat(30) else "样本 $index 的完整正文，不得改写或丢失。".repeat(35)
                    val file = sharedName ?: repo.files.newFileName().also { repo.files.write(it, body) }
                    check(repo.db.insertChapter(Chapter(bookId = book, indexInBook = index, title = title,
                        fileName = file, charCount = body.length, volume = volumes[index], sourceName = source)) > 0)
                    chars += body.length
                }
                repo.db.updateBookStats(book, titles.size, chars); book
            }
            return id
        }
        suspend fun decorate(id: Long) {
            val chapters = repo.chapters(id)
            MarkType.entries.forEachIndexed { i, kind -> repo.addMark(Mark(bookId = id, chapterIndex = i % chapters.size,
                startOffset = 2, endOffset = if (kind == MarkType.BOOKMARK || kind == MarkType.TAG) 2 else 8,
                type = kind, note = "note-$i", snippet = "text-$i", color = 0x336699, createdAt = 1000L + i)) }
            repo.updateProgress(id, chapters.size / 2, 7, .4f)
        }
        suspend fun snapshot(id: Long): State {
            val chapters = repo.chapters(id); val files = HashMap<String, String>()
            return State(chapters, chapters.associate { chapter -> chapter.id to files.getOrPut(chapter.fileName) {
                DocumentImages.hash(repo.files.read(chapter.fileName).toByteArray())
            } }, repo.marks(id), checkNotNull(repo.book(id)))
        }
        suspend fun unchanged(id: Long, before: State, appended: Boolean = false) {
            val after = repo.chapters(id); val byId = after.associateBy { it.id }
            check(if (appended) byId.keys.containsAll(before.hashes.keys) else byId.keys == before.hashes.keys)
            val hashes = HashMap<String, String>()
            before.chapters.forEach { old ->
                val current = checkNotNull(byId[old.id])
                check(current.copy(indexInBook = old.indexInBook) == old) { "Chapter identity, volume or metadata changed" }
                check(hashes.getOrPut(current.fileName) { DocumentImages.hash(repo.files.read(current.fileName).toByteArray()) } == before.hashes[old.id])
            }
            val marks = repo.marks(id); check(marks.size == before.marks.size)
            val oldMarks = before.marks.associateBy { it.id }
            marks.forEach { mark ->
                val old = checkNotNull(oldMarks[mark.id])
                check(mark.copy(chapterIndex = old.chapterIndex) == old)
                check(after[mark.chapterIndex].id == before.chapters[old.chapterIndex].id)
            }
            val book = checkNotNull(repo.book(id))
            check(after[book.lastChapterIndex].id == before.chapters[before.book.lastChapterIndex].id)
            check(book.lastCharOffset == before.book.lastCharOffset && book.progress == before.book.progress)
            check(after.map { it.indexInBook } == after.indices.toList())
        }
        suspend fun timed(block: suspend () -> Unit): JSONObject {
            System.gc(); Thread.sleep(40)
            val heap = HeapSample(); val allocation = android.os.Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
            val start = SystemClock.elapsedRealtime(); val cpu = android.os.Process.getElapsedCpuTime()
            var elapsed = 0L; var cpuMs = 0L
            try { block(); elapsed = SystemClock.elapsedRealtime() - start; cpuMs = android.os.Process.getElapsedCpuTime() - cpu }
            finally { heap.close() }
            return JSONObject().put("elapsedMs", elapsed).put("cpuMs", cpuMs).put("heap", heap.report())
                .put("allocatedBytes", android.os.Debug.getRuntimeStat("art.gc.bytes-allocated").toLong() - allocation)
        }
        try {
            if (!benchmarkOnly) {
                val cases = listOf(
                    Case("middle extra", listOf("第一章", "第二章", "番外·往事", "第三章"), listOf(0, 1, 2, 3)),
                    Case("ordinary disorder", listOf("第一章", "第三章", "第二章", "番外·往事", "第四章"), listOf(0, 2, 3, 1, 4)),
                    Case("multiple groups", listOf("第一章", "番外一", "第二章", "番外二", "第三章"), listOf(0, 1, 2, 3, 4)),
                    Case("consecutive group", listOf("第三章", "第一章", "番外一", "番外二", "第二章"), listOf(1, 2, 3, 4, 0)),
                    Case("original edges", listOf("后记", "第三章", "第一章", "序章"), listOf(0, 2, 1, 3)),
                    Case("reversed anchors", listOf("第三章", "番外", "第一章", "第二章"), listOf(2, 3, 0, 1)),
                    Case("duplicate names", listOf("第三章", "说明", "第一章", "说明", "第二章"), listOf(2, 3, 4, 0, 1)),
                    Case("duplicate numbers", listOf("第二章 甲", "番外", "第一章", "第二章 乙", "后记", "第三章"), listOf(2, 0, 1, 3, 4, 5)),
                    Case("missing numbers", listOf("第七章", "番外", "第一章", "第三章"), listOf(2, 3, 0, 1)),
                    Case("all specials", listOf("尾声", "序章", "说明", "Extra 2", "Interlude 3"), listOf(0, 1, 2, 3, 4)),
                    Case("special independent numbers", listOf("第一章", "Extra 99", "番外第1章", "第二章", "Special 8"), listOf(0, 1, 2, 3, 4)),
                    Case("decorated specials", listOf("第一章", "◆ Extra 99", "第二章", "★【Special 4】★", "第三章"), listOf(0, 1, 2, 3, 4)),
                    Case("volumes", listOf("第三章", "番外·A", "第一章", "第二章", "第三章", "番外·B", "第一章", "第二章"),
                        listOf(2, 3, 0, 1, 6, 7, 4, 5), List(4) { "卷A" } + List(4) { "卷B" })
                )
                for (case in cases) for (automatic in listOf(false, true)) {
                    val id = seed(case.titles, case.volumes ?: List(case.titles.size) { "" }); decorate(id)
                    val before = snapshot(id)
                    if (automatic) repo.autoSortChapters(id) else repo.sortChaptersByTitle(id)
                    val expected = case.expected.map { before.chapters[it].id }
                    check(repo.chapters(id).map { it.id } == expected) { "${case.name}: unexpected special chapter position (automatic=$automatic)" }
                    unchanged(id, before)
                    repeat(3) { if (automatic) repo.autoSortChapters(id) else repo.sortChaptersByTitle(id); check(repo.chapters(id).map { it.id } == expected) }
                    checks += "${case.name}: ${if (automatic) "automatic" else "explicit"}, identity/body/volume/marks/progress and idempotence"
                    repo.deleteBook(id)
                }
                val body = "追加的独立正文，保持全部段落与字符。".repeat(45)
                fun file(name: String, text: String) = File(context.cacheDir, name).apply { parentFile?.mkdirs(); writeText(text) }
                val batchFiles = listOf("batch-a.txt", "batch-b.txt").map { name ->
                    file(name, listOf("第三章", "第一章", "番外·批次", "第二章").joinToString("\n\n") { "$it\n\n$body" })
                }
                val directBatch = repo.importDocuments(batchFiles.map(Uri::fromFile), ImportMode.SEPARATE, null,
                    splitOptions = SplitOptions(cleanWatermark = false), fileOrder = ImportOrder.AUTO) { _, _ -> }
                check(directBatch.failed.isEmpty() && directBatch.bookIds.size == 2)
                for (id in directBatch.bookIds) {
                    val chapters = repo.chapters(id)
                    check(chapters.map { it.title } == listOf("第一章", "番外·批次", "第二章", "第三章"))
                    check(chapters.all { repo.chapterText(it) == body })
                }
                checks += "direct no-preview indexed TXT batch applies the same automatic anchors to each book"
                val chapterFiles = listOf("第三章.txt", "第一章.txt", "番外·文件.txt", "第二章.txt").map { file("file-order/$it", body) }
                val byName = repo.importDocuments(chapterFiles.map(Uri::fromFile), ImportMode.MERGE, "File order audit",
                    splitOptions = SplitOptions(mode = SplitMode.PER_FILE, cleanWatermark = false), fileOrder = ImportOrder.AUTO) { _, _ -> }
                check(byName.failed.isEmpty())
                check(repo.chapters(byName.bookIds.single()).map { it.title } == listOf("第一章", "番外·文件", "第二章", "第三章"))
                checks += "automatic mixed filename ordering restores special groups between their ordinary file anchors"
                val source = file("append-batch.txt", listOf("第二章", "番外·往事", "第四章").joinToString("\n\n") { "$it\n\n$body" })
                val appended = seed(listOf("第一章", "第三章")); decorate(appended); val old = snapshot(appended)
                check(repo.appendFilesAsChapters(appended, listOf(Uri.fromFile(source)), splitOptions = SplitOptions(cleanWatermark = false)).isEmpty())
                check(repo.chapters(appended).map { it.title } == listOf("第一章", "第二章", "番外·往事", "第三章", "第四章")); unchanged(appended, old, appended = true)
                checks += "mixed append retains same-batch anchors and all existing associations"

                val scoped = seed(listOf("第一章", "第三章", "第一章", "第三章"), listOf("卷A", "卷A", "卷B", "卷B"))
                decorate(scoped); val scopedBefore = snapshot(scoped)
                val addedIds = ArrayList<Long>()
                repo.db.inTransaction {
                    listOf("第二章" to "卷A", "番外·A" to "卷A", "第二章" to "卷B", "番外·B" to "卷B").forEachIndexed { i, item ->
                        val name = repo.files.newFileName(); repo.files.write(name, body)
                        addedIds += repo.db.insertChapter(Chapter(bookId = scoped, indexInBook = 4 + i, title = item.first,
                            volume = item.second, fileName = name, charCount = body.length, sourceName = "new.txt"))
                    }
                    val all = repo.db.chaptersOf(scoped); repo.db.updateBookStats(scoped, all.size, all.sumOf { it.charCount })
                }
                repo.finishImportOrder(scoped, addedIds)
                check(repo.chapters(scoped).map { it.id } == listOf(scopedBefore.chapters[0].id, addedIds[0], addedIds[1], scopedBefore.chapters[1].id,
                    scopedBefore.chapters[2].id, addedIds[2], addedIds[3], scopedBefore.chapters[3].id))
                unchanged(scoped, scopedBefore, appended = true)
                checks += "known-volume append resolves its own scope, duplicate numbers and batch-special anchors"

                val unknownScope = seed(listOf("第三章", "第一章"), listOf("卷A", "卷A"))
                val unknownBefore = repo.chapters(unknownScope).map { it.id }
                check(repo.appendFilesAsChapters(unknownScope, listOf(Uri.fromFile(file("unknown/第二章.txt", body))),
                    splitOptions = SplitOptions(mode = SplitMode.PER_FILE, cleanWatermark = false)).isEmpty())
                check(repo.chapters(unknownScope).take(2).map { it.id } == unknownBefore)
                check(repo.chapters(unknownScope).last().volume.isBlank())
                checks += "append with no reliable volume destination stays at the end without changing manual order"

                val specialFiles = listOf("后记.txt", "番外第1章.txt", "序章.txt").map { Uri.fromFile(file(it, body)) }
                val specialMerge = repo.importResumable(specialFiles, ImportMode.MERGE, "All specials",
                    SplitOptions(mode = SplitMode.PER_FILE, cleanWatermark = false), ImportOrder.AUTO) { _, _ -> }
                check(specialMerge.failed.isEmpty() && repo.chapters(specialMerge.bookIds.single()).map { it.title } == listOf("后记", "番外第1章", "序章"))
                checks += "automatic filename ordering retains all-special source order without sentinel weights"

                val selectedTitles = listOf("第三章", "番外·原位", "第一章", "第二章")
                val selectedFile = file("selection-order.txt", selectedTitles.joinToString("\n\n") { "$it\n\n$body" })
                val selected = repo.importResumable(listOf(Uri.fromFile(selectedFile)), ImportMode.SEPARATE, null,
                    SplitOptions(cleanWatermark = false), ImportOrder.SELECTION) { _, _ -> }
                check(selected.failed.isEmpty() && repo.chapters(selected.bookIds.single()).map { it.title } == selectedTitles)
                checks += "selection-order imports do not silently sort ordinary or special chapters"

                val manual = seed(listOf("序章", "第一章", "番外·往事", "第二章", "后记")); decorate(manual)
                val manualBefore = snapshot(manual); val extra = manualBefore.chapters[2]
                repo.moveChapter(manual, extra.id, -2)
                val dragged = repo.chapters(manual).map { it.id }
                BookRepository(context).let { reopened -> try { check(reopened.chapters(manual).map { it.id } == dragged) } finally { reopened.db.close() } }
                unchanged(manual, manualBefore); repo.autoSortChapters(manual); check(repo.chapters(manual).map { it.id } == dragged)
                val beforeResplit = repo.chapters(manual).map { it.title to DocumentImages.hash(repo.chapterText(it).toByteArray()) }
                val marksBefore = repo.marks(manual); val progressBefore = checkNotNull(repo.book(manual))
                repeat(2) {
                    repo.resplitBook(manual, SplitOptions(cleanWatermark = false))
                    check(repo.chapters(manual).map { it.title to DocumentImages.hash(repo.chapterText(it).toByteArray()) } == beforeResplit)
                    check(repo.marks(manual) == marksBefore)
                    check(repo.book(manual)!!.let { it.lastChapterIndex == progressBefore.lastChapterIndex && it.lastCharOffset == progressBefore.lastCharOffset })
                }
                checks += "manual move persists on reopen and repeated resplit preserves position, text, marks and progress"

                val current = repo.chapters(manual)
                for (format in listOf(ExportFormat.TXT, ExportFormat.EPUB)) {
                    val result = BookExporter.export(runner.targetContext, checkNotNull(repo.book(manual)), current, false,
                        repo::chapterText, format, saveToDownloads = false)
                    val exported = File(runner.targetContext.cacheDir, "exports/${result.shareUri.pathSegments.dropLast(1).last()}/${result.fileName}")
                    check(exported.isFile)
                    exportedSessions += exported.parentFile!!
                    val imported = repo.importResumable(listOf(Uri.fromFile(exported)), ImportMode.SEPARATE, null,
                        SplitOptions(cleanWatermark = false), ImportOrder.AUTO) { _, _ -> }
                    check(imported.failed.isEmpty())
                    check(repo.chapters(imported.bookIds.single()).map { it.title to DocumentImages.hash(repo.chapterText(it).toByteArray()) } == beforeResplit)
                }
                checks += "actual TXT/EPUB exports and automatic reimport retain current special chapter order and body hashes"

                val native = seed(listOf("第三章", "说明", "第一章", "第二章"), type = SourceType.EPUB, source = "Rebuilt book")
                val nativeIds = repo.chapters(native).map { it.id }; repo.autoSortChapters(native)
                check(repo.chapters(native).map { it.id } == nativeIds)
                checks += "EPUB source type preserves trusted structure after source filenames have been reconstructed"

                val sameA = File(context.cacheDir, "a").apply { mkdirs() }; val sameB = File(context.cacheDir, "b").apply { mkdirs() }
                val mergedSources = listOf(sameA, sameB).mapIndexed { index, directory -> File(directory, "same.txt").apply {
                    writeText(listOf("第一章", "番外·来源$index", "第二章").joinToString("\n\n") { "$it\n\n$body" })
                } }
                val merged = repo.importResumable(mergedSources.map(Uri::fromFile), ImportMode.MERGE, "Merged audit",
                    SplitOptions(cleanWatermark = false), ImportOrder.AUTO) { _, _ -> }
                check(merged.failed.isEmpty())
                check(repo.chapters(merged.bookIds.single()).map { it.title } == listOf("第一章", "番外·来源0", "第二章", "第一章", "番外·来源1", "第二章"))
                checks += "same filename/number sources merge without cross-source anchor collisions or guessed volume sorting"

                val recovery = seed(listOf("第一章", "第五章")); decorate(recovery); val recoveryBefore = snapshot(recovery)
                val recoveryFiles = listOf(file("第二章.txt", body), file("番外·恢复.txt", body), file("第三章.txt", body))
                var stopped = false
                try { repo.importResumable(recoveryFiles.map(Uri::fromFile), ImportMode.SEPARATE, null,
                    SplitOptions(mode = SplitMode.PER_FILE, cleanWatermark = false), ImportOrder.AUTO, recovery) { _, fraction ->
                    if (!stopped && fraction > .4f) { stopped = true; throw CancellationException("Intentional recovery checkpoint") }
                } } catch (_: CancellationException) { }
                check(stopped && repo.hasIncompleteImport()); check(repo.resumeImport { _, _ -> }.failed.isEmpty())
                check(!repo.hasIncompleteImport())
                check(repo.chapters(recovery).map { it.title } == listOf("第一章", "第二章", "番外·恢复", "第三章", "第五章"))
                unchanged(recovery, recoveryBefore, appended = true)
                checks += "cancel/resume preserves batch anchors, original identities and marks without duplicate chapters"
            }

            // Same public APIs and fixtures execute in baseline APKs too. No new production helper is referenced here.
            val performance = JSONObject()
            for (kind in listOf("explicit10000", "automatic10000", "append2000")) {
                val count = if (kind == "append2000") 2000 else 10000
                val titles = (0 until count).map { i ->
                    if (i % 100 == 50) "番外第${i + 1}章 独立附录"
                    else when (kind) {
                        "explicit10000" -> "第${count - i}章 基准"
                        "append2000" -> "第${10 + (i % 1000) * 2 + if (i < 1000) 0 else 1}章 基准"
                        else -> "第${i + 1}章 基准"
                    }
                }
                val id = seed(titles, shared = true); decorate(id); val before = snapshot(id)
                val time = timed { when (kind) {
                    "explicit10000" -> repo.sortChaptersByTitle(id)
                    "append2000" -> repo.finishImportOrder(id, before.chapters.drop(1000).map { it.id })
                    else -> repo.autoSortChapters(id)
                }; Unit }
                unchanged(id, before); performance.put(kind, time.put("chapters", count)); repo.deleteBook(id)
            }
            return JSONObject().put("passed", true).put("checks", JSONArray(checks)).put("performance", performance)
        } finally {
            repo.db.close()
            val exportRoot = File(runner.targetContext.cacheDir, "exports").canonicalFile
            exportedSessions.forEach { directory ->
                check(directory.canonicalFile.parentFile == exportRoot)
                directory.deleteRecursively()
            }
        }
    }
}
