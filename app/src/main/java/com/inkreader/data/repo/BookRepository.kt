package com.inkreader.data.repo

import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.inkreader.R
import com.inkreader.data.db.InkDb
import com.inkreader.data.file.FileStore
import com.inkreader.data.model.Book
import com.inkreader.data.model.BookGroup
import com.inkreader.data.model.Chapter
import com.inkreader.data.model.ImportMode
import com.inkreader.data.model.ImportOrder
import com.inkreader.data.model.Mark
import com.inkreader.data.model.MarkType
import com.inkreader.data.model.SearchHit
import com.inkreader.data.model.ShelfSort
import com.inkreader.data.model.SourceType
import com.inkreader.data.model.SplitMode
import com.inkreader.data.model.SplitOptions
import com.inkreader.parse.ChapterSplitter
import com.inkreader.parse.ChapterPositionOrder
import com.inkreader.parse.IndexedTxtStore
import com.inkreader.parse.PreparedTxt
import com.inkreader.parse.ChapterCorrections
import com.inkreader.parse.ChapterAnalysis
import com.inkreader.parse.TxtParser
import com.inkreader.parse.CharsetDetector
import com.inkreader.parse.DocumentFormat
import com.inkreader.parse.DocumentParsers
import com.inkreader.parse.ParseErrorCode
import com.inkreader.parse.ParseErrors
import com.inkreader.parse.ParseException
import com.inkreader.parse.RichChapter
import com.inkreader.parse.RichBlock
import com.inkreader.parse.RichKind
import com.inkreader.parse.RichTransforms
import com.inkreader.parse.RichMarkdown
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.IOException

/**
 * 书籍仓库：负责导入解析、预扫描预览、增删改查、章节合并/拆分（批注无损迁移）、整书重分章、全文搜索。
 * 所有耗时操作都在 IO 线程执行，UI 只拿结果。
 */
class BookRepository(context: Context) {

    private val appContext = context.applicationContext
    val db = InkDb(appContext)
    val files = FileStore(appContext)
    val readerBackgrounds = ReaderBackgroundRepository(appContext, db, files)
    private val chapterPlans = com.inkreader.parse.ChapterPlanCache()
    private val indexedTxt = IndexedTxtStore(File(appContext.cacheDir, "indexed-txt"), chapterPlans)
    val chapterPlanCacheHits: Int get() = chapterPlans.hits
    private val corrections = ChapterCorrectionStore(appContext)
    private val archive = LibraryArchive(appContext, db, files)
    private val undo = BookUndoStore(appContext, archive)
    private val searchIndex = ChapterSearchIndex(File(appContext.cacheDir, "chapter-search"))
    val searchSkippedChapters: Int get() = searchIndex.skippedChapters
    suspend fun writeBackup(uri: Uri) = withContext(Dispatchers.IO) { runInterruptible {
        val staged = File.createTempFile("library-", ".inkbackup", appContext.cacheDir)
        try { staged.outputStream().use { archive.write(it) }
            appContext.contentResolver.openOutputStream(uri, "w")!!.use { output -> staged.inputStream().use { input ->
                val buffer = ByteArray(32768)
                while (true) { if (Thread.currentThread().isInterrupted) throw CancellationException()
                    val count = input.read(buffer); if (count < 0) break; output.write(buffer, 0, count) }
            } }
        } finally { staged.delete() }
    } }
    suspend fun restoreBackup(uri: Uri): Int = withContext(Dispatchers.IO) { runInterruptible {
        appContext.contentResolver.openInputStream(uri)!!.use { archive.restore(it) }
    } }
    suspend fun undoAvailable(bookId: Long): Boolean = withContext(Dispatchers.IO) { undo.available(bookId) }
    suspend fun undoBookChange(bookId: Long): Int = bookWrite(bookId, changesText = true) { runInterruptible { undo.restore(bookId) } }
    val recognitionCacheHits: Int get() = indexedTxt.cacheHits
    suspend fun recognitionPage(uri: Uri, options: SplitOptions, query: String, page: Int, doubtsOnly: Boolean,
        snapshot: String = ""): com.inkreader.parse.RecognitionBrowser.Page = withContext(Dispatchers.IO) {
        runInterruptible {
            val name = displayName(uri).orEmpty()
            val render: (PreparedTxt) -> com.inkreader.parse.RecognitionBrowser.Page = {
                com.inkreader.parse.RecognitionBrowser.page(it, query, page, doubtsOnly, name)
            }
            (if (snapshot.isNotEmpty()) indexedTxt.withSnapshot(snapshot, options, render) else null)
                ?: indexedTxt.withDocument(name, options, { openIndexedSource(uri) }, render)
                ?: error("TXT required")
        }
    }
    data class ResplitSource(val source: BookSource, val options: SplitOptions) : java.io.Closeable {
        val uri: Uri get() = Uri.fromFile(source.file)
        override fun close() = source.close()
    }
    suspend fun prepareResplitSource(bookId: Long, options: SplitOptions): ResplitSource {
        var created: BookSource? = null
        try {
            return bookWrite(bookId) {
                runInterruptible {
                    val chapters = db.chaptersOf(bookId)
                    val book = checkNotNull(db.getBook(bookId))
                    val source = BookSource.create(File(appContext.cacheDir, "resplit-source"), bookId, chapters, files,
                        BookSource.preserveStructure(book, chapters))
                    created = source
                    var selected = options.copy(
                        stripLeadingTitle = false,
                        textEncoding = "UTF-8",
                        sourceFingerprint = source.fingerprint,
                        reconstructedFirstTitle = chapters.firstOrNull()?.title.orEmpty(),
                        reconstructedHeadingOrdinals = source.headingOrdinals,
                        reconstructedVolumes = source.headingVolumes,
                        reconstructedTrustedStructure = BookSource.trustedStructure(book, chapters)
                    )
                    if (options.useSavedCorrections) {
                        indexedTxt.withDocument(source.file.name, selected, { source.file.inputStream() }) { document ->
                            val memory = ChapterCorrections.resolve(document.text.lines, corrections.load(bookId))
                            selected = selected.copy(
                                ignoredHeadingLines = (memory.ignored - options.forcedHeadingLines) + options.ignoredHeadingLines,
                                forcedHeadingLines = (memory.confirmed - options.ignoredHeadingLines) + options.forcedHeadingLines
                            )
                        }
                    }
                    ResplitSource(source, selected)
                }
            }
        } catch (t: Throwable) {
            created?.close()
            throw t
        }
    }
    suspend fun savedCorrectionCount(bookId: Long): Int = withContext(Dispatchers.IO) { corrections.load(bookId).size }
    suspend fun clearRecognitionMemory(bookId: Long) = bookWrite(bookId) { corrections.clear(bookId) }
    private val writes = BookWriteGate()
    private val progressClock = ProgressClock()
    fun newProgressToken(bookId: Long): Long = progressClock.next(bookId)
    // Installed only for the lifetime of the service. The returned callback runs
    // after the file and SQL changes (or rollback), before the next writer.
    internal data class PlaybackEdit(
        val chapter: Chapter?, val offset: Int, val progress: Float, val reload: () -> Unit
    )
    @Volatile internal var pausePlaybackForEdit: ((Long) -> PlaybackEdit?)? = null

    internal suspend fun playbackSnapshot(id: Long) = withContext(Dispatchers.IO) {
        writes.write(id) { db.getBook(id) to chapters(id) }
    }

    private suspend fun <T> bookWrite(bookId: Long, changesText: Boolean = false, block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            writes.write(bookId) {
                progressClock.next(bookId)
                if (!changesText || pausePlaybackForEdit == null) return@write block()
                var paused: PlaybackEdit? = null
                try {
                    // Assign within the dispatched block so cancellation during the
                    // handoff cannot leave the service suspended indefinitely.
                    withContext(Dispatchers.Main.immediate) {
                        paused = pausePlaybackForEdit?.invoke(bookId)
                    }
                    paused?.let { snapshot ->
                        val chapter = snapshot.chapter
                        if (chapter != null && matchesChapter(bookId, chapter.indexInBook, chapter)) {
                            db.updateProgress(bookId, chapter.indexInBook, snapshot.offset, snapshot.progress, recordRead = false)
                        }
                    }
                    block()
                } finally {
                    paused?.let { snapshot ->
                        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) { snapshot.reload() }
                    }
                }
            }
        }

    private fun matchesChapter(bookId: Long, index: Int, expected: Chapter): Boolean =
        db.chapterOf(bookId, expected.id)?.let { it.indexInBook == index && it.fileName == expected.fileName } == true

    private fun chapterBook(id: Long): Long? = db.readableDatabase.rawQuery(
        "SELECT book_id FROM chapters WHERE id=?", arrayOf(id.toString())
    ).use { if (it.moveToFirst()) it.getLong(0) else null }
    private fun markBook(id: Long): Long? = db.readableDatabase.rawQuery(
        "SELECT book_id FROM marks WHERE id=?", arrayOf(id.toString())
    ).use { if (it.moveToFirst()) it.getLong(0) else null }


    /** 单个文件的导入结果：批量导入时要逐个说清楚「成没成、为什么没成」 */
    data class ImportFileResult(
        val name: String,
        val ok: Boolean,
        val reason: String = "",
        val bookId: Long = 0,
        val chapterCount: Int = 0
    )

    data class ImportResult(
        val bookIds: List<Long> = emptyList(),
        val files: List<ImportFileResult> = emptyList()
    ) {
        val failed: List<ImportFileResult> get() = files.filter { !it.ok }
        val succeeded: List<ImportFileResult> get() = files.filter { it.ok }

        /** 「文件名：原因」形式的失败清单 */
        fun errors(context: Context): List<String> =
            failed.map { context.getString(R.string.err_file_reason, it.name, it.reason) }
    }

    private fun openIndexedSource(uri: Uri): InputStream {
        if ((declaredSize(uri) ?: 0L) > MAX_IMPORT_BYTES) throw ParseException(ParseErrorCode.TOO_LARGE)
        if (uri.scheme == "file") {
            val file = File(uri.path ?: throw IOException("Missing path"))
            return file.inputStream()
        }
        return appContext.contentResolver.openInputStream(uri) ?: throw IOException("Cannot read source")
    }
    private suspend fun <T> withIndexed(uri: Uri, name: String, options: SplitOptions, block: (PreparedTxt) -> T): T? =
        runInterruptible { indexedTxt.withDocument(name, options, { openIndexedSource(uri) }, block) }

    private fun commitIndexed(document: PreparedTxt, name: String, customTitle: String?, options: SplitOptions,
        cancellation: CoroutineContext, receipt: String = "", onSaved: (Int, Int) -> Unit = { _, _ -> }): Pair<Long, Int> {
        val identity = com.inkreader.parse.BookIdentity.resolve(name, document.title,
            head = document.text.read(0, minOf(document.text.length, 600)))
        val title = customTitle?.takeIf { it.isNotBlank() } ?: identity.title
        val entries = document.entrySections(name)
        val staged = ArrayList<String>()
        val result = try { ImportWriteQueue(files::write) { cancellation.ensureActive() }.use { writer -> db.inTransaction {
            val id = db.insertBook(Book(title = title, author = identity.author, sourceType = SourceType.TXT, coverHue = hueFromString(title), createdAt = now()))
            check(id > 0)
            var chars = 0
            var lastProgress = android.os.SystemClock.elapsedRealtime()
            onSaved(0, entries.size)
            for ((i, section) in entries.withIndex()) {
                cancellation.ensureActive()
                val fileName = files.newFileName(); staged += fileName
                val count = if (entries.size >= 16 && section.length <= 120000) {
                    val body = document.body(section)
                    writer.submit(fileName, body); body.length
                } else document.reader(section).use { files.write(fileName, it) }
                chars += count
                val heading = if (options.mode == SplitMode.PER_FILE) ChapterSplitter.titleFromFileName(name) else section.title
                check(db.insertChapter(Chapter(bookId = id, indexInBook = i, title = heading, fileName = fileName,
                    charCount = count, sourceName = name, volume = section.volume)) > 0)
                val now = android.os.SystemClock.elapsedRealtime()
                if (i == entries.lastIndex || now - lastProgress >= 100) {
                    onSaved(i + 1, entries.size); lastProgress = now
                }
            }
            writer.finish(); cancellation.ensureActive()
            check(entries.isNotEmpty())
            if (chars == 0) throw ParseException(ParseErrorCode.NO_CONTENT)
            db.updateBookStats(id, entries.size, chars)
            recordImportReceipt(receipt, id)
            id to entries.size
        } } } catch (t: Throwable) { staged.forEach { files.deleteChapter(it) }; throw t }
        if (options.rememberCorrections && (options.ignoredHeadingLines.isNotEmpty() || options.forcedHeadingLines.isNotEmpty())) {
            runCatching { corrections.save(result.first, document.fingerprint,
                ChapterCorrections.captureChoices(document.text.lines, options.ignoredHeadingLines, options.forcedHeadingLines)) }
                .onFailure { Log.w(TAG, "Recognition memory could not be saved", it) }
        }
        return result
    }

    /** 合并与追加共用按范围写入逻辑；每个源文件单独提交，取消保留先前完整文件。 */
    private fun appendIndexed(document: PreparedTxt, name: String, bookId: Long, firstIndex: Int,
        cancellation: CoroutineContext, receipt: String = "", onSaved: (Int, Int) -> Unit = { _, _ -> }): List<Pair<Long, String>> {
        val staged = ArrayList<String>(); val inserted = ArrayList<Pair<Long, String>>()
        val units = document.units(name)
        try { db.inTransaction {
            val book = db.getBook(bookId) ?: error("Book unavailable")
            var totalChars = book.totalChars.toLong()
            var lastProgress = android.os.SystemClock.elapsedRealtime()
            onSaved(0, units.size)
            for ((i, section) in units.withIndex()) {
                cancellation.ensureActive()
                val file = files.newFileName(); staged += file
                val count = document.normalizedReader(section).use { files.write(file, it) }
                totalChars += count; if (totalChars > Int.MAX_VALUE) throw ParseException(ParseErrorCode.TOO_LARGE)
                val id = db.insertChapter(Chapter(bookId = bookId, indexInBook = firstIndex + i, title = section.title,
                    fileName = file, charCount = count, sourceName = name, volume = section.volume))
                check(id > 0); inserted += id to section.title
                val now = android.os.SystemClock.elapsedRealtime()
                if (i == units.lastIndex || now - lastProgress >= 100) {
                    onSaved(i + 1, units.size); lastProgress = now
                }
            }
            cancellation.ensureActive(); check(units.isNotEmpty())
            if (totalChars == book.totalChars.toLong()) throw ParseException(ParseErrorCode.NO_CONTENT)
            db.updateBookStats(bookId, firstIndex + inserted.size, totalChars.toInt())
            recordImportReceipt(receipt, bookId, inserted.map { it.first })
        } } catch (t: Throwable) { staged.forEach { files.deleteChapter(it) }; throw t }
        return inserted
    }

    /**
     * 导入前实时预分章预览数据：
     * 在 ImportDialog 中展示预计拆分的章数、识别到的卷数及前几章标题预览。
     */
    data class ImportPreview(
        val estimatedChapters: Int,
        val volumeCount: Int,
        val sampleTitles: List<String>,
        val sampleVolumes: List<String> = emptyList(),
        val analysis: ChapterAnalysis? = null,
        val encoding: CharsetDetector.Result? = null,
        val sampledFiles: Int = 0,
        val failedFiles: Int = 0,
        val totalFiles: Int = 0,
        val identity: com.inkreader.parse.BookIdentity? = null,
        val textPreview: String = ""
    )

    // ==================== 导入前实时预分章预览 ====================

    suspend fun previewImport(
        uris: List<Uri>,
        mode: ImportMode,
        options: SplitOptions,
        fileOrder: ImportOrder = ImportOrder.AUTO
    ): ImportPreview = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext ImportPreview(0, 0, emptyList())
        if (uris.size == 1) {
            val name = displayName(uris.single()).orEmpty()
            try {
                val indexed = withIndexed(uris.single(), name, options) { document ->
                    val entries = document.entrySections(name)
                    val valid = entries.any { section -> document.reader(section).use { it.read() >= 0 } }
                    if (!valid) throw ParseException(ParseErrorCode.NO_CONTENT)
                    val headings = entries.take(4).map { if (options.mode == SplitMode.PER_FILE) ChapterSplitter.titleFromFileName(name) else it.title }
                    ImportPreview(entries.size, entries.map { it.volume }.filter { it.isNotBlank() }.distinct().size,
                        headings, analysis = document.analysisFor(entries), encoding = document.encoding, sampledFiles = 1,
                        identity = com.inkreader.parse.BookIdentity.resolve(name, document.title,
                            head = document.text.read(0, minOf(600, document.text.length))),
                        totalFiles = 1, textPreview = document.text.read(0, minOf(180, document.text.length)))
                }
                if (indexed != null) return@withContext indexed
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return@withContext ImportPreview(0, 0, emptyList(), failedFiles = 1, totalFiles = 1) }
        }
        val ordered = if (fileOrder == ImportOrder.AUTO && uris.size > 1) orderByFileName(uris) else uris
        var identity: com.inkreader.parse.BookIdentity? = null
        val sampleTitles = ArrayList<String>()
        val volumes = LinkedHashSet<String>()
        var totalChapters = 0
        var firstAnalysis: ChapterAnalysis? = null
        var firstEncoding: CharsetDetector.Result? = null
        var firstText = ""
        var inspected = 0
        var failed = 0

        // 预览最多采样前 5 个文件，兼顾响应速度与准确性
        val inspectUris = ordered.take(5)
        for ((i, uri) in inspectUris.withIndex()) {
            val name = displayName(uri) ?: appContext.getString(R.string.repo_fallback_file_n, i + 1)
            val fileTitle = ChapterSplitter.titleFromFileName(name)
            currentCoroutineContext().ensureActive()
            try {
                val indexed = withIndexed(uri, name, options) { document ->
                    val units = if (mode == ImportMode.MERGE && ordered.size > 1) document.units(name) else document.entrySections(name).map {
                        if (options.mode == SplitMode.PER_FILE) it.copy(title = fileTitle) else it
                    }
                    if (units.none { document.reader(it).use { reader -> reader.read() >= 0 } }) throw ParseException(ParseErrorCode.NO_CONTENT)
                    totalChapters += units.size
                    units.forEach { unit ->
                        if (unit.volume.isNotBlank()) volumes += unit.volume
                        if (sampleTitles.size < 4) sampleTitles += if (unit.volume.isNotBlank()) "[${unit.volume}] ${unit.title}" else unit.title
                    }
                    if (i == 0) { firstAnalysis = document.analysisFor(units); firstEncoding = document.encoding
                        firstText = document.text.read(0, minOf(180, document.text.length)) }
                    true
                }
                if (indexed != null) { inspected++; continue }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed++; continue }
            val cancellation = currentCoroutineContext()
            val parsed = try {
                runInterruptible {
                    openParsedFile(uri, name, options, cancellation, diagnostics = i == 0).use {
                        it.copy(images = emptyMap(), release = {})
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            if (parsed == null) { failed++; continue }
            inspected++
            if (i == 0) {
                if (uris.size == 1) identity = com.inkreader.parse.BookIdentity.resolve(name, parsed.metaTitle, parsed.author,
                    parsed.parts.firstOrNull()?.content.orEmpty().take(600))
                firstAnalysis = parsed.analysis?.copy(parts = emptyList())
                firstEncoding = parsed.encoding
                firstText = parsed.textPreview
            }
            currentCoroutineContext().ensureActive()
            // 与 importSingle 一致：各自成书沿用解析器分章；明确的智能文件角色及按文件策略使用文件单位。
            val units = if (mode == ImportMode.SEPARATE &&
                options.mode != SplitMode.PER_FILE && !(options.mode == SplitMode.SMART && parsed.sourceType != SourceType.EPUB &&
                    com.inkreader.parse.FileChapterHints.hasFileStructure(fileTitle))
            ) {
                parsed.parts.map { ChapterSplitter.Part(it.title, it.content, it.volume) }
            } else {
                splitUnitsWithVolume(parsed, fileTitle, options)
            }
            totalChapters += units.size
            for (u in units) {
                if (u.volume.isNotBlank()) volumes += u.volume
                if (sampleTitles.size < 4) {
                    val label = if (u.volume.isNotBlank()) "[${u.volume}] ${u.title}" else u.title
                    sampleTitles += label
                }
            }
        }
        if (ordered.size > inspectUris.size && inspected > 0) {
            val avg = totalChapters.toDouble() / inspected
            totalChapters += (avg * (ordered.size - inspectUris.size)).toInt()
        }
        ImportPreview(
            estimatedChapters = if (inspected == 0) 0 else totalChapters.coerceAtLeast(1),
            volumeCount = volumes.size,
            sampleTitles = sampleTitles, identity = identity,
            sampleVolumes = volumes.take(3),
            analysis = firstAnalysis, encoding = firstEncoding,
            sampledFiles = inspected, failedFiles = failed, totalFiles = ordered.size, textPreview = firstText
        )
    }

    data class Comparison(val incoming: Int, val existing: Int, val first: Int, val excerpts: String)

    /** Compare the actual import text one chapter at a time, without writing a second book. */
    suspend fun compareImport(uri: Uri, options: SplitOptions, bookId: Long): Comparison = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        val existing = db.chaptersOf(bookId)
        check(existing.isNotEmpty())
        val name = displayName(uri).orEmpty()
        val base = ChapterSplitter.titleFromFileName(name)
        fun compare(size: Int, read: (Int) -> Pair<String, String>): Comparison {
            for (i in 0 until maxOf(size, existing.size)) {
                ctx.ensureActive()
                val new = if (i < size) read(i) else null
                val old = existing.getOrNull(i)
                val text = old?.let { files.read(it.fileName) }
                if (new?.first == old?.title && new?.second == text) continue
                val a = new?.second.orEmpty()
                val b = text.orEmpty()
                var at = 0
                while (at < minOf(a.length, b.length) && a[at] == b[at]) at++
                fun excerpt(title: String?, value: String): String {
                    if (title == null) return "—"
                    val start = (at - 32).coerceAtLeast(0)
                    return title + "\n" + value.substring(start, minOf(value.length, at + 70))
                }
                return Comparison(size, existing.size, i + 1,
                    excerpt(new?.first, a) + "\n\n" + excerpt(old?.title, b))
            }
            return Comparison(size, existing.size, 0, "")
        }
        withIndexed(uri, name, options) { document ->
            val entries = document.entrySections(name)
            compare(entries.size) { i ->
                val entry = entries[i]
                (if (options.mode == SplitMode.PER_FILE) base else entry.title) to document.body(entry)
            }
        } ?: runInterruptible {
            openParsedFile(uri, name, options, ctx).use { parsed ->
                val parts = if (options.mode == SplitMode.PER_FILE || options.mode == SplitMode.SMART &&
                    parsed.sourceType != SourceType.EPUB && com.inkreader.parse.FileChapterHints.hasFileStructure(base))
                    splitUnitsWithVolume(parsed, base, options) else parsed.parts
                compare(parts.size) { i ->
                    val part = parts[i]
                    part.title to prepareBody(parsed.sourceType, part.content, parsed.images).text
                }
            }
        }
    }

    private fun recordImportReceipt(key: String, bookId: Long, chapters: List<Long>? = null) {
        if (key.isEmpty()) return
        check(db.writableDatabase.inTransaction())
        val value = android.content.ContentValues().apply {
            put("key", key); put("book_id", bookId); put("chapters", org.json.JSONArray(chapters ?: db.chaptersOf(bookId).map { it.id }).toString())
        }
        db.writableDatabase.insertOrThrow("import_receipts", null, value)
    }
    internal fun importReceipt(key: String): Pair<Long, List<Long>>? = db.readableDatabase.rawQuery(
        "SELECT book_id,chapters FROM import_receipts WHERE key=?", arrayOf(key)).use { cursor ->
        if (!cursor.moveToFirst()) null else {
            val array = org.json.JSONArray(cursor.getString(1))
            cursor.getLong(0) to (0 until array.length()).map { array.getLong(it) }
        }
    }
    internal fun clearImportReceipts(job: String) { db.writableDatabase.delete("import_receipts", "key LIKE ?", arrayOf("$job:%")) }
    internal fun createImportTarget(job: String, title: String): Long = db.inTransaction {
        importReceipt("$job:target")?.first ?: db.insertBook(Book(title = title, sourceType = SourceType.MERGED,
            coverHue = hueFromString(title))).also { check(it > 0); recordImportReceipt("$job:target", it, emptyList()) }
    }
    internal suspend fun removeEmptyImportTarget(bookId: Long): Boolean = bookWrite(bookId) {
        if (db.getBook(bookId) == null || db.chaptersOf(bookId).isNotEmpty()) false
        else { deleteBook(bookId); true }
    }
    internal suspend fun restoreImportSourceOrder(bookId: Long, chapterIds: List<Long>) = bookWrite(bookId) {
        val chapters = db.chaptersOf(bookId)
        val current = chapters.map { it.id }
        val currentIds = current.toSet()
        val tracked = chapterIds.distinct().filter { it in currentIds }
        val trackedIds = tracked.toSet()
        val ordered = current.filter { it !in trackedIds } + tracked
        if (ordered != current) reorderChapters(bookId, ordered)
    }
    internal suspend fun finishImportOrder(bookId: Long, chapterIds: List<Long>) = bookWrite(bookId) {
        val selected = chapterIds.toSet()
        insertByChapterOrder(bookId, db.chaptersOf(bookId).filter { it.id in selected }.map { it.id to it.title })
    }
    private val importJobs = ImportJournal(appContext, this)
    suspend fun hasIncompleteImport(): Boolean = withContext(Dispatchers.IO) { importJobs.pending() }
    suspend fun discardIncompleteImport() = withContext(Dispatchers.IO) { importJobs.discard() }
    suspend fun importResumable(uris: List<Uri>, mode: ImportMode, title: String?, options: SplitOptions,
        order: ImportOrder, target: Long = 0L, onProgress: (String, Float) -> Unit): ImportResult =
        importJobs.start(uris, mode, title, options, order, target, onProgress)
    suspend fun resumeImport(onProgress: (String, Float) -> Unit): ImportResult = importJobs.resume(onProgress)

    // ==================== 导入 ====================

    suspend fun importDocuments(
        uris: List<Uri>,
        mode: ImportMode,
        customTitle: String?,
        splitMode: SplitMode = SplitMode.SMART,
        splitOptions: SplitOptions = SplitOptions(mode = splitMode),
        fileOrder: ImportOrder = ImportOrder.AUTO,
        receipt: String = "",
        onProgress: (stage: String, fraction: Float) -> Unit
    ): ImportResult = withContext(Dispatchers.IO) {
        require(receipt.isEmpty() || uris.size == 1)
        val cancellation = currentCoroutineContext()
        cancellation.ensureActive()
        val ids = ArrayList<Long>()
        val results = ArrayList<ImportFileResult>()
        val ordered = if (fileOrder == ImportOrder.AUTO && uris.size > 1) orderByFileName(uris) else uris
        val total = ordered.size.coerceAtLeast(1)

        if (mode == ImportMode.MERGE && ordered.size > 1) {
            val title = customTitle?.takeIf { it.isNotBlank() }
                ?: guessMergedTitle(ordered.mapNotNull { displayName(it) })
            onProgress(appContext.getString(R.string.repo_stage_prepare_merge), 0.02f)
            cancellation.ensureActive()

            val hue = hueFromString(title)
            val bookId = db.insertBook(
                Book(title = title, sourceType = SourceType.MERGED, coverHue = hue, createdAt = now())
            )
            check(bookId > 0) { "insertBook failed" }
            ids += bookId

            var index = 0
            var totalChars = 0
            try {
            for ((i, uri) in ordered.withIndex()) {
                val name = displayName(uri) ?: appContext.getString(R.string.repo_fallback_file_n, i + 1)
                onProgress(appContext.getString(R.string.repo_stage_parse, name), (i.toFloat() / total) * 0.95f + 0.02f)
                cancellation.ensureActive()
                try {
                    val appended = withIndexed(uri, name, splitOptions) { appendIndexed(it, name, bookId, index, cancellation) }
                    if (appended != null) {
                        index += appended.size; totalChars = db.getBook(bookId)!!.totalChars
                        results += ImportFileResult(name, true, bookId = bookId, chapterCount = appended.size)
                        continue
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    results += ImportFileResult(name, false, if (e is ParseException) ParseErrors.reason(appContext, e) else e.message.orEmpty())
                    continue
                }
                val parsed = try {
                    openParsedFile(uri, name, splitOptions, cancellation)
                } catch (e: ParseException) {
                    results += ImportFileResult(name, false, ParseErrors.reason(appContext, e))
                    continue
                }
                var fileAdded = 0
                val staged = ArrayList<String>()
                val previousIndex = index
                val previousChars = totalChars
                try {
                val fileTitle = ChapterSplitter.titleFromFileName(name)
                val units = splitUnitsWithVolume(parsed, fileTitle, splitOptions)
                db.inTransaction {
                for (u in units) {
                    cancellation.ensureActive()
                    val body = prepareBody(parsed.sourceType, u.content, parsed.images)
                    val fileName = files.newFileName()
                    staged += fileName
                    writeChapter(fileName, body)
                    val vol = ChapterSplitter.detectVolumeFromChapter(u.title, body.text, u.volume, name)
                    val newId = db.insertChapter(
                        Chapter(
                            bookId = bookId,
                            indexInBook = index,
                            title = u.title,
                            fileName = fileName,
                            charCount = body.text.length,
                            sourceName = name,
                            volume = vol
                        )
                    )
                    check(newId > 0) { "insertChapter failed" }
                    index++
                    fileAdded++
                    totalChars += body.text.length
                }
                db.updateBookStats(bookId, index, totalChars)
                }
                } catch (e: Exception) {
                    staged.forEach { files.deleteChapter(it) }
                    index = previousIndex
                    totalChars = previousChars
                    if (e is CancellationException) throw e
                    results += ImportFileResult(name, false, e.localizedMessage ?: appContext.getString(R.string.action_unknown_error))
                    continue
                } finally {
                    parsed.close()
                }
                results += ImportFileResult(name, true, bookId = bookId, chapterCount = fileAdded)
            }
            if (index == 0) {
                db.deleteBook(bookId).forEach { files.deleteChapter(it) }
                ids.clear()
                if (results.none { !it.ok }) {
                    results += ImportFileResult(title, false, appContext.getString(R.string.repo_no_content))
                }
            } else {
                db.updateBookStats(bookId, index, totalChars)
                if (fileOrder == ImportOrder.AUTO && splitOptions.mode == SplitMode.SMART && index > 1) {
                    val namedFiles = ordered.asSequence().filter {
                        com.inkreader.parse.FileChapterHints.number(ChapterSplitter.titleFromFileName(displayName(it).orEmpty())) != null
                    }.take(2).count()
                    if (namedFiles < 2) {
                        onProgress(appContext.getString(R.string.repo_stage_sort), 0.97f)
                        autoSortChapters(bookId)
                    }
                }
            }
            onProgress(appContext.getString(R.string.repo_stage_done), 1f)
            return@withContext ImportResult(ids, results)
            } catch (cancelled: CancellationException) {
                // Earlier files committed atomically remain valid; never leave an empty merge shell.
                if (index == 0) db.deleteBook(bookId).forEach { files.deleteChapter(it) }
                throw cancelled
            }
        }

        if (mode == ImportMode.SEPARATE && ordered.size == 1) {
            val uri = ordered.single()
            val name = displayName(uri).orEmpty()
            try {
                val imported = withIndexed(uri, name, splitOptions) { document ->
                    commitIndexed(document, name, customTitle, splitOptions, cancellation, receipt) { done, count ->
                        onProgress(appContext.getString(R.string.repo_stage_save_chapters, done, count),
                            .15f + .8f * done / count.coerceAtLeast(1))
                    }
                }
                if (imported != null) {
                    if (fileOrder == ImportOrder.AUTO && splitOptions.mode == SplitMode.SMART) autoSortChapters(imported.first)
                    onProgress(appContext.getString(R.string.repo_stage_done), 1f)
                    return@withContext ImportResult(listOf(imported.first), listOf(ImportFileResult(name, true, bookId = imported.first, chapterCount = imported.second)))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                return@withContext ImportResult(files = listOf(ImportFileResult(name, false,
                    if (e is ParseException) ParseErrors.reason(appContext, e) else e.message.orEmpty())))
            }
        }

        // 各自成书（含单文件导入）
        for ((i, uri) in ordered.withIndex()) {
            val name = displayName(uri) ?: appContext.getString(R.string.repo_fallback_doc_n, i + 1)
            onProgress(appContext.getString(R.string.repo_stage_parse, name), (i.toFloat() / total) * 0.9f + 0.03f)
            currentCoroutineContext().ensureActive()
            try {
                val imported = withIndexed(uri, name, splitOptions) { document ->
                    commitIndexed(document, name, customTitle, splitOptions, cancellation, receipt) { done, count ->
                        onProgress(appContext.getString(R.string.repo_stage_save_chapters, done, count),
                            .03f + .9f * (i + .15f + .8f * done / count.coerceAtLeast(1)) / total)
                    }
                }
                if (imported != null) {
                    ids += imported.first; results += ImportFileResult(name, true, bookId = imported.first, chapterCount = imported.second)
                    if (fileOrder == ImportOrder.AUTO && splitOptions.mode == SplitMode.SMART) autoSortChapters(imported.first)
                    continue
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                results += ImportFileResult(name, false, if (e is ParseException) ParseErrors.reason(appContext, e) else e.message.orEmpty())
                continue
            }
            val before = ids.size
            val chapters = try {
                openParsedFile(uri, name, splitOptions, cancellation).use { parsed ->
                    importSingle(parsed, name, customTitle, ids, splitOptions, cancellation, receipt)
                }
            } catch (e: ParseException) {
                results += ImportFileResult(name, false, ParseErrors.reason(appContext, e))
                continue
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                results += ImportFileResult(
                    name, false,
                    appContext.getString(
                        R.string.repo_import_failed,
                        t.message ?: appContext.getString(R.string.action_unknown_error)
                    )
                )
                continue
            }
            results += ImportFileResult(
                name = name,
                ok = true,
                bookId = ids.lastOrNull() ?: 0L,
                chapterCount = chapters
            )
            if (fileOrder == ImportOrder.AUTO && ids.size > before && splitOptions.mode == SplitMode.SMART) {
                onProgress(appContext.getString(R.string.repo_stage_sort), (i.toFloat() / total) * 0.9f + 0.08f)
                autoSortChapters(ids.last())
            }
        }
        onProgress(appContext.getString(R.string.repo_stage_done), 1f)
        ImportResult(ids, results)
    }

    /** 单个文件的解析结果 */
    private data class FileParse(
        val parts: List<ChapterSplitter.Part>,
        val metaTitle: String?,
        val author: String,
        val sourceType: SourceType,
        val analysis: ChapterAnalysis? = null,
        val encoding: CharsetDetector.Result? = null,
        val textPreview: String = "",
        val sourceText: String? = null,
        val images: Map<String, com.inkreader.parse.DocumentImage> = emptyMap(),
        val sourceParts: List<String>? = null,
        private val release: () -> Unit = {}
    ) : java.io.Closeable {
        override fun close() = release()
    }

    private data class ParsedKey(val digest: String, val name: String, val options: SplitOptions)
    private data class ParsedEntry(val key: ParsedKey, val value: FileParse)
    @Volatile private var preparedDocument: ParsedEntry? = null
    @Volatile var preparedDocumentCacheHits: Int = 0; private set

    /** One bounded preview result; detached images cannot reference a closed ZIP. */
    private fun retainDocument(key: ParsedKey, parsed: FileParse, cancellation: CoroutineContext) {
        val imageBytes = parsed.images.values.sumOf { it.size.toLong() }
        val chars = parsed.parts.sumOf { it.content.length.toLong() + it.title.length + it.volume.length } +
            parsed.sourceParts.orEmpty().sumOf { it.length.toLong() } + (parsed.sourceText?.length ?: 0) +
            (parsed.metaTitle?.length ?: 0) + parsed.author.length + parsed.textPreview.length
        val choiceBytes = (key.name.length.toLong() + key.options.customPattern.length + key.options.sourceFingerprint.length +
            key.options.textEncoding.length + key.options.reconstructedFirstTitle.length) * 2 +
            (key.options.ignoredHeadingLines.size.toLong() + key.options.forcedHeadingLines.size + key.options.reconstructedHeadingOrdinals.size) * 64
        val estimate = optionsVolumeBytes(key.options) + chars * 2 + imageBytes + parsed.parts.size * 256L +
            parsed.sourceParts.orEmpty().size * 64L + parsed.images.size * 256L + choiceBytes
        if (imageBytes > 4L * 1024 * 1024 || estimate > 32L * 1024 * 1024) return
        val detached = parsed.images.mapValues { (_, image) ->
            cancellation.ensureActive(); com.inkreader.parse.ParseCancellation.checkpoint()
            val bytes = image.readBytes()
            check(bytes.size == image.size && com.inkreader.parse.DocumentImages.hash(bytes) == image.key)
            com.inkreader.parse.DocumentImage(image.key, bytes, image.width, image.height)
        }
        preparedDocument = ParsedEntry(key, parsed.copy(parts = parsed.parts.toList(), sourceParts = parsed.sourceParts?.toList(),
            images = detached, release = {}))
    }
    private fun optionsVolumeBytes(options: SplitOptions): Long = options.reconstructedVolumes.entries.sumOf { 64L + it.value.length * 2L }

    private fun parsedKey(digest: String, name: String, options: SplitOptions) = ParsedKey(digest, name, options.copy(
        ignoredHeadingLines = options.ignoredHeadingLines.toSet(), forcedHeadingLines = options.forcedHeadingLines.toSet(),
        reconstructedHeadingOrdinals = options.reconstructedHeadingOrdinals.toSet(),
        reconstructedVolumes = options.reconstructedVolumes.toMap()))
    private fun cachedDocument(key: ParsedKey): FileParse? = preparedDocument?.takeIf { it.key == key }?.let {
        preparedDocumentCacheHits++; it.value.copy(release = {})
    }

    /** 章节正文定稿：正文（纯文本）+ 可选的样式覆盖 */
    private class ChapterBody(val text: String, val rich: RichChapter?,
        val images: Map<String, com.inkreader.parse.DocumentImage> = emptyMap())

    private fun prepareBody(sourceType: SourceType, content: String,
        images: Map<String, com.inkreader.parse.DocumentImage> = emptyMap()): ChapterBody =
        if (sourceType == SourceType.MD) {
            val rendered = RichMarkdown.render(content)
            ChapterBody(rendered.text, rendered.rich)
        } else {
            val rendered = com.inkreader.parse.DocumentImages.render(content, images)
            ChapterBody(rendered.text, rendered.rich, images)
        }

    private fun writeChapter(fileName: String, body: ChapterBody) = files.withMediaWrite {
        com.inkreader.parse.DocumentImages.references(body.rich).forEach { key -> body.images[key]?.let(files::writeImage) }
        files.write(fileName, body.text)
        val rich = body.rich
        if (rich != null) files.writeRich(fileName, rich.encode()) else files.deleteRich(fileName)
    }

    /**
     * 统一解析入口：交给 [DocumentParsers] 识别格式并分派解析器。
     * 当为纯文本 TXT 且用户指定了自定义切分策略 / 净网清洗时，直接按 [options] 切分。
     */
    private fun parseFile(
        bytes: ByteArray,
        name: String,
        options: SplitOptions = SplitOptions(mode = SplitMode.SMART, cleanWatermark = false),
        diagnostics: Boolean = false
    ): FileParse {
        if (DocumentParsers.detect(bytes, name) == DocumentFormat.TXT) {
            if (bytes.isEmpty()) throw ParseException(ParseErrorCode.EMPTY, DocumentFormat.TXT)
            val parsed = TxtParser.parse(bytes, name, options, diagnostics)
            if (parsed.parts.isEmpty() || parsed.parts.all { it.content.isBlank() })
                throw ParseException(ParseErrorCode.NO_CONTENT, DocumentFormat.TXT)
            return FileParse(parsed.parts, parsed.title, "", SourceType.TXT, parsed.analysis, parsed.encoding, parsed.textPreview)
        }
        val key = parsedKey(com.inkreader.parse.DocumentImages.hash(bytes), name, options)
        cachedDocument(key)?.let { return it }
        preparedDocument = null
        val parsed = parseDocument(DocumentParsers.parse(bytes, name), options)
        retainDocument(key, parsed, EmptyCoroutineContext)
        return parsed
    }

    private fun parseDocument(doc: com.inkreader.parse.ParsedDoc, options: SplitOptions): FileParse {
        val sourceType = DocumentParsers.sourceTypeOf(doc.format)
        // 显式档位（强制按章 / 按编号 / 固定字数 / 自定义前缀）：**任何格式**都按提取出来的纯文本重切。
        // 以前这段只在 TXT 上生效 —— docx / epub / pdf 选了这些档位其实什么都不做，和界面承诺不符。
        val ruleMode = options.mode == SplitMode.STRICT_CHAP ||
            options.mode == SplitMode.NUMBERED ||
            options.mode == SplitMode.FIXED_SIZE ||
            options.mode == SplitMode.CUSTOM
        val parts = if (ruleMode) {
            val raw = doc.sourceText ?: doc.sourceParts?.joinToString("\n\n") ?: flatten(doc.parts)
            val norm = ChapterSplitter.normalize(raw)
            var splitParts = ChapterSplitter.split(norm, "正文", options)
            val title = doc.title
            if (splitParts.isNotEmpty() && title != null) {
                val first = splitParts.first().content.trim()
                if (first.startsWith(title) && first.length - title.length < 60) {
                    val rest = first.removePrefix(title).trim()
                    splitParts = if (rest.isEmpty()) splitParts.drop(1).ifEmpty { splitParts }
                    else listOf(splitParts.first().copy(content = rest)) + splitParts.drop(1)
                }
            }
            splitParts
        } else if (options.cleanWatermark) {
            doc.parts.map { p ->
                p.copy(
                    title = ChapterSplitter.cleanChapterTitle(p.title),
                    content = ChapterSplitter.cleanBodyWatermarks(p.content),
                    volume = ChapterSplitter.detectVolumeFromChapter(p.title, p.content, p.volume,
                        if (sourceType == SourceType.EPUB) "source.epub" else "")
                )
            }
        } else {
            doc.parts
        }
        // 水印净网有可能把整篇清空（纯导航页 / 纯水印文本）。DocumentParsers 的「无正文」校验
        // 发生在清洗之前，所以这里要再验一次 —— 否则会导入成一堆只有标题、正文为空的空章。
        if (parts.all { it.content.isBlank() }) {
            throw ParseException(ParseErrorCode.NO_CONTENT)
        }
        return FileParse(
            parts = parts,
            metaTitle = doc.title,
            author = doc.author,
            sourceType = sourceType,
            textPreview = com.inkreader.parse.DocumentImages.preview(
                doc.sourceParts?.asSequence()?.take(3)?.joinToString("\n\n") { it.take(180) }
                    ?: doc.sourceText?.take(180) ?: parts.firstOrNull()?.content?.take(180).orEmpty()).take(180),
            sourceText = doc.sourceText,
            images = doc.images,
            sourceParts = doc.sourceParts
        )
    }

    private fun splitUnitsWithVolume(
        parsed: FileParse,
        fileTitle: String,
        options: SplitOptions
    ): List<ChapterSplitter.Part> {
        val parts = parsed.parts
        val mode = options.mode
        val units = when {
            mode == SplitMode.IN_FILE ||
                mode == SplitMode.STRICT_CHAP ||
                mode == SplitMode.NUMBERED ||
                mode == SplitMode.FIXED_SIZE ||
                mode == SplitMode.CUSTOM ->
                parts.map {
                    ChapterSplitter.Part(
                        title = it.title.ifBlank { fileTitle },
                        content = ChapterSplitter.normalize(it.content),
                        volume = it.volume
                    )
                }

            mode == SplitMode.PER_FILE ->
                listOf(
                    ChapterSplitter.Part(
                        title = if (options.cleanWatermark) ChapterSplitter.cleanChapterTitle(fileTitle) else fileTitle,
                        content = ChapterSplitter.normalize((parsed.sourceText ?: parsed.sourceParts?.joinToString("\n\n"))?.let {
                            if (options.cleanWatermark) ChapterSplitter.cleanBodyWatermarks(it) else it
                        } ?: flatten(parts)),
                        volume = ""
                    )
                )

            options.forcedHeadingLines.isNotEmpty() || parsed.sourceType == SourceType.EPUB || com.inkreader.parse.FileChapterHints.keepInnerChapters(fileTitle, parts.map { it.title }, parts.map { it.content.length }) ->
                parts.map {
                    ChapterSplitter.Part(
                        title = it.title.ifBlank { fileTitle },
                        content = ChapterSplitter.normalize(it.content),
                        volume = it.volume
                    )
                }

            else -> {
                val only = parts.firstOrNull()
                val title = com.inkreader.parse.FileChapterHints.mergedTitle(fileTitle, only?.title.orEmpty())
                val body = when {
                    parts.size == 1 -> parts[0].content
                    parts.all { ChapterSplitter.isFallbackSectionTitle(it.title) } && parsed.sourceText != null ->
                        if (options.cleanWatermark) ChapterSplitter.cleanBodyWatermarks(parsed.sourceText) else parsed.sourceText
                    else -> flatten(parts)
                }
                listOf(
                    ChapterSplitter.Part(
                        title = if (options.cleanWatermark) ChapterSplitter.cleanChapterTitle(title) else title,
                        content = ChapterSplitter.normalize(body),
                        volume = only?.volume.orEmpty()
                    )
                )
            }
        }
        val volume = if (mode == SplitMode.SMART && parsed.sourceType != SourceType.EPUB)
            com.inkreader.parse.FileChapterHints.volumeTitle(fileTitle) else null
        return if (volume != null && units.size > 1) units.map { it.copy(volume = it.volume.ifBlank { volume }) } else units
    }

    private fun looksLikeRealChapters(parts: List<ChapterSplitter.Part>): Boolean {
        if (parts.size < 2) return false
        val distinct = parts
            .mapNotNull { ChapterSplitter.chapterLevelOrderFromTitle(it.title) }
            .distinct()
            .size
        return distinct >= 2
    }

    private fun flatten(parts: List<ChapterSplitter.Part>): String =
        parts.joinToString("\n\n") {
            val realTitle = it.title.isNotBlank() && !ChapterSplitter.isFallbackSectionTitle(it.title)
            if (realTitle && it.content.isNotBlank()) "${it.title}\n\n${it.content}"
            else it.content
        }

    internal fun orderByFileName(uris: List<Uri>): List<Uri> {
        val names = uris.map { displayName(it).orEmpty() }
        val numbers = com.inkreader.parse.FileChapterHints.numbers(names.map(ChapterSplitter::titleFromFileName))
        val ordinary = uris.indices.filter { numbers[it] != null }
        // Unnumbered book filenames still use the existing alphabetical file-picker policy.
        // Once chapter numbers are available, unnumbered/special chapter files retain anchors.
        if (ordinary.isEmpty()) {
            if (names.all { ChapterSplitter.isPositionPreservingSpecialTitle(ChapterSplitter.titleFromFileName(it)) }) return uris
            return uris.indices.sortedWith(compareBy({ names[it] }, { it })).map { uris[it] }
        }
        val keys = names.map { ChapterSplitter.fileOrderKey(it) }
        val ranked = ordinary.sortedWith { a, b ->
            ChapterSplitter.compareChapterNumbers(numbers[a]!!, numbers[b]!!).takeIf { it != 0 }
                ?: compareValuesBy(a, b, { keys[it].family }, { keys[it].segment }, { names[it] }, { it })
        }
        return ChapterPositionOrder.restore(numbers.map { it != null }, ranked).map { uris[it] }
    }

    /** 导入单个文件为一本书，返回章节数 */
    private fun importSingle(
        parsedFile: FileParse,
        name: String,
        customTitle: String?,
        ids: MutableList<Long>,
        splitOptions: SplitOptions = SplitOptions(),
        cancellation: CoroutineContext = EmptyCoroutineContext,
        receipt: String = ""
    ): Int {
        val fileTitle = ChapterSplitter.titleFromFileName(name)
        val parts = if (splitOptions.mode == SplitMode.PER_FILE || splitOptions.mode == SplitMode.SMART &&
            parsedFile.sourceType != SourceType.EPUB && com.inkreader.parse.FileChapterHints.hasFileStructure(fileTitle)) {
            splitUnitsWithVolume(parsedFile, fileTitle, splitOptions)
        } else {
            parsedFile.parts
        }
        val identity = com.inkreader.parse.BookIdentity.resolve(name, parsedFile.metaTitle, parsedFile.author,
            parsedFile.parts.firstOrNull()?.content.orEmpty().take(600))
        val author = identity.author
        val sourceType = parsedFile.sourceType
        val title = customTitle?.takeIf { it.isNotBlank() } ?: identity.title

        val staged = ArrayList<String>()
        val result = try { ImportWriteQueue(files::write) { cancellation.ensureActive() }.use { writer -> db.inTransaction {
        val bookId = db.insertBook(
            Book(
                title = title,
                author = author,
                sourceType = sourceType,
                coverHue = hueFromString(title),
                createdAt = now()
            )
        )
        check(bookId > 0) { "insertBook failed" }

        var totalChars = 0
        var inserted = 0
        for ((i, p) in parts.withIndex()) {
            cancellation.ensureActive()
            val body = prepareBody(sourceType, p.content, parsedFile.images)
            val fileName = files.newFileName()
            staged += fileName
            if (parts.size >= 16 && body.rich == null && body.text.length <= 120000) writer.submit(fileName, body.text)
            else writeChapter(fileName, body)
            val chTitle = p.title.ifBlank { appContext.getString(R.string.label_chapter_n, i + 1) }
            val vol = ChapterSplitter.detectVolumeFromChapter(chTitle, body.text, p.volume, name)
            val newId = db.insertChapter(
                Chapter(
                    bookId = bookId,
                    indexInBook = inserted,
                    title = chTitle,
                    fileName = fileName,
                    charCount = body.text.length,
                    sourceName = name,
                    volume = vol
                )
            )
            check(newId > 0) { "insertChapter failed" }
            inserted++
            totalChars += body.text.length
        }
        writer.finish(); cancellation.ensureActive()
        db.updateBookStats(bookId, inserted, totalChars)
        check(inserted > 0) { "no chapters imported" }
        recordImportReceipt(receipt, bookId)
        bookId to inserted
        } } } catch (t: Throwable) {
            staged.forEach { files.deleteChapter(it) }
            throw t
        }
        ids += result.first
        return result.second
    }

    internal fun guessMergedTitle(names: List<String>): String {
        if (names.isEmpty()) return appContext.getString(R.string.repo_merged_collection)
        if (names.size == 1) return appContext.getString(
            R.string.repo_collection_named, ChapterSplitter.titleFromFileName(names[0])
        )
        val base = names.map { ChapterSplitter.titleFromFileName(it) }
        val common = commonPrefix(base)
        return if (common.length >= 2) appContext.getString(R.string.repo_collection_named, common)
        else appContext.getString(R.string.repo_collection_etc, base.first(), names.size)
    }

    private fun commonPrefix(list: List<String>): String {
        if (list.isEmpty()) return ""
        var prefix = list.first()
        for (s in list) {
            while (!s.startsWith(prefix)) {
                prefix = prefix.dropLast(1)
                if (prefix.isEmpty()) return ""
            }
        }
        return prefix.trim()
    }

    // ==================== 新建 / 手写 ====================

    suspend fun createManualBook(title: String, author: String): Long = withContext(Dispatchers.IO) {
        val t = title.ifBlank { appContext.getString(R.string.repo_untitled_book) }
        val fileName = files.newFileName()
        try {
            db.inTransaction {
                val id = db.insertBook(Book(title = t, author = author, sourceType = SourceType.MANUAL,
                    coverHue = hueFromString(t), createdAt = now()))
                check(id > 0)
                files.write(fileName, "")
                check(db.insertChapter(Chapter(bookId = id, indexInBook = 0,
                    title = appContext.getString(R.string.repo_first_chapter), fileName = fileName)) > 0)
                db.updateBookStats(id, 1, 0)
                id
            }
        } catch (error: Throwable) { files.deleteChapter(fileName); throw error }
    }

    suspend fun addEmptyChapter(bookId: Long, title: String): Long = bookWrite(bookId, changesText = true) {
        val fileName = files.newFileName()
        try {
            db.inTransaction {
                check(db.getBook(bookId) != null) { "Book no longer exists" }
                val chapters = db.chaptersOf(bookId)
                files.write(fileName, "")
                val id = db.insertChapter(Chapter(bookId = bookId, indexInBook = chapters.size,
                    title = title.ifBlank { appContext.getString(R.string.label_chapter_n, chapters.size + 1) },
                    fileName = fileName))
                check(id > 0)
                refreshStats(bookId)
                id
            }
        } catch (error: Throwable) { files.deleteChapter(fileName); throw error }
    }

    /**
     * 往已有书籍追加文件。
     */
    suspend fun appendFilesAsChapters(
        bookId: Long,
        uris: List<Uri>,
        splitMode: SplitMode = SplitMode.SMART,
        splitOptions: SplitOptions = SplitOptions(mode = splitMode),
        fileOrder: ImportOrder = ImportOrder.AUTO,
        receipt: String = "",
        onProgress: (String, Float) -> Unit = { _, _ -> }
    ): List<String> = bookWrite(bookId, changesText = true) {
        require(receipt.isEmpty() || uris.size == 1)
        val cancellation = currentCoroutineContext()
        val errors = ArrayList<String>()
        var index = checkNotNull(db.getBook(bookId)).totalChapters
        val total = uris.size.coerceAtLeast(1)
        val inserted = ArrayList<Pair<Long, String>>()
        for ((i, uri) in uris.withIndex()) {
            val name = displayName(uri) ?: appContext.getString(R.string.repo_fallback_file_n, i + 1)
            onProgress(appContext.getString(R.string.repo_stage_parse, name), i.toFloat() / total)
            currentCoroutineContext().ensureActive()
            try {
                val appended = withIndexed(uri, name, splitOptions) { document ->
                    appendIndexed(document, name, bookId, index, cancellation, receipt) { done, count ->
                        onProgress(appContext.getString(R.string.repo_stage_save_chapters, done, count),
                            (i + .15f + .8f * done / count.coerceAtLeast(1)) / total)
                    }
                }
                if (appended != null) { index += appended.size; inserted += appended; continue }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                errors += appContext.getString(R.string.err_file_reason, name, if (e is ParseException) ParseErrors.reason(appContext, e) else e.message.orEmpty())
                continue
            }
            val parsed = try {
                openParsedFile(uri, name, splitOptions, cancellation)
            } catch (e: ParseException) {
                errors += appContext.getString(R.string.err_file_reason, name, ParseErrors.reason(appContext, e)); continue
            }
            val staged = ArrayList<String>()
            val pendingInserted = ArrayList<Pair<Long, String>>()
            val previousIndex = index
            try {
            val fileTitle = ChapterSplitter.titleFromFileName(name)
            val units = splitUnitsWithVolume(parsed, fileTitle, splitOptions)
            db.inTransaction {
            var totalChars = checkNotNull(db.getBook(bookId)).totalChars.toLong()
            for (u in units) {
                cancellation.ensureActive()
                val body = prepareBody(parsed.sourceType, u.content, parsed.images)
                totalChars += body.text.length
                if (totalChars > Int.MAX_VALUE) throw ParseException(ParseErrorCode.TOO_LARGE)
                val fileName = files.newFileName()
                staged += fileName
                writeChapter(fileName, body)
                val vol = ChapterSplitter.detectVolumeFromChapter(u.title, body.text, u.volume, name)
                val newId = db.insertChapter(
                    Chapter(
                        bookId = bookId, indexInBook = index++,
                        title = u.title, fileName = fileName,
                        charCount = body.text.length, sourceName = name,
                        volume = vol
                    )
                )
                check(newId > 0) { "insertChapter failed" }
                pendingInserted += newId to u.title
            }
            db.updateBookStats(bookId, index, totalChars.toInt())
            recordImportReceipt(receipt, bookId, pendingInserted.map { it.first })
            }
            inserted += pendingInserted
            } catch (e: Exception) {
                staged.forEach { files.deleteChapter(it) }
                index = previousIndex
                if (e is CancellationException) throw e
                errors += appContext.getString(R.string.err_file_reason, name, e.localizedMessage ?: appContext.getString(R.string.action_unknown_error))
            } finally {
                parsed.close()
            }
        }
        if (fileOrder == ImportOrder.AUTO) insertByChapterOrder(bookId, inserted)
        onProgress(appContext.getString(R.string.repo_stage_done), 1f)
        errors
    }

    private suspend fun insertByChapterOrder(bookId: Long, inserted: List<Pair<Long, String>>) {
        if (inserted.isEmpty()) return
        val all = db.chaptersOf(bookId)
        if (hasStructuredOrder(bookId, all)) return
        val newIds = inserted.map { it.first }.toSet()
        val byId = all.associateBy { it.id }
        val incoming = inserted.map { it.first }.distinct().mapNotNull(byId::get)
        val existing = all.filter { it.id !in newIds }
        val runs = ArrayList<List<Chapter>>()
        var start = 0
        while (start < existing.size) {
            var end = start + 1
            while (end < existing.size && existing[end].volume == existing[start].volume) end++
            runs += existing.subList(start, end)
            start = end
        }
        val scopes = runs.indices.groupBy { runs[it].first().volume }
        val additions = Array(runs.size) { ArrayList<Chapter>() }
        val remaining = ArrayList<Chapter>()
        for (chapter in incoming) {
            val scope = scopes[chapter.volume]?.singleOrNull()
            if (scope == null) remaining += chapter else additions[scope] += chapter
        }
        val order = ArrayList<Long>(all.size)
        fun appendScope(old: List<Chapter>, added: List<Chapter>) {
            val scope = old + added
            val numbers = scope.map { ChapterSplitter.ordinaryChapterSortNumber(it.title) }
            val indexes = if (ChapterSplitter.hasChapterNumberReset(numbers.map { it?.firstOrNull() })) scope.indices.toList()
                else ChapterPositionOrder.appended(numbers, old.size)
            indexes.forEach { order += scope[it].id }
        }
        runs.forEachIndexed { i, run -> appendScope(run, additions[i]) }
        start = 0
        while (start < remaining.size) {
            var end = start + 1
            while (end < remaining.size && remaining[end].volume == remaining[start].volume) end++
            appendScope(emptyList(), remaining.subList(start, end))
            start = end
        }
        if (order.size == all.size && order != all.map { it.id }) reorderChaptersLocked(bookId, order, null)
    }

    /** Conservative ordering for automatic import. */
    suspend fun autoSortChapters(bookId: Long): Int = bookWrite(bookId, changesText = true) {
        val all = db.chaptersOf(bookId)
        if (all.size <= 1 || hasStructuredOrder(bookId, all)) return@bookWrite all.size
        val numbers = all.map { ChapterSplitter.ordinaryChapterSortNumber(it.title) }
        val order = all.map { it.id }.toMutableList()
        var start = 0
        while (start < all.size) {
            var end = start + 1
            while (end < all.size && all[end].volume == all[start].volume) end++
            val scope = numbers.subList(start, end)
            if (!ChapterSplitter.hasChapterNumberReset(scope.map { it?.firstOrNull() }))
                ChapterPositionOrder.sorted(scope).forEachIndexed { i, index -> order[start + i] = all[start + index].id }
            start = end
        }
        if (order != all.map { it.id }) reorderChaptersLocked(bookId, order, null)
        all.size
    }

    private fun hasStructuredOrder(bookId: Long, chapters: List<Chapter>): Boolean =
        db.getBook(bookId)?.sourceType == SourceType.EPUB || chapters.any {
            it.sourceName.endsWith(".epub", ignoreCase = true) ||
                (ChapterSplitter.hierarchicalNumber(it.title)?.size ?: 0) > 1
        }

    enum class ChapterSortResult { SORTED, ALREADY_SORTED, NOT_ENOUGH_NUMBERS, AMBIGUOUS_NUMBERING }

    /** User-requested sorting preserves volume runs and anchors special/unnumbered chapter groups. */
    suspend fun sortChaptersByTitle(bookId: Long): ChapterSortResult = bookWrite(bookId, changesText = true) {
        val chapters = db.chaptersOf(bookId).map {
            it.copy(volume = ChapterSplitter.storedVolumeForChapter(it.title, it.volume, it.sourceName))
        }
        val order = chapters.map { it.id }.toMutableList()
        val numbers = chapters.map { ChapterSplitter.ordinaryChapterSortNumber(it.title) }
        var sortable = false
        var start = 0
        while (start < chapters.size) {
            val volume = chapters[start].volume
            var end = start + 1
            while (end < chapters.size && chapters[end].volume == volume) end++
            val slots = (start until end).filter { numbers[it] != null }
            if (slots.size >= 2) {
                if (volume.isBlank() && ChapterSplitter.hasRepeatedChapterNumbers(numbers.subList(start, end)))
                    return@bookWrite ChapterSortResult.AMBIGUOUS_NUMBERING
                sortable = true
                ChapterPositionOrder.sorted(numbers.subList(start, end)).forEachIndexed { i, index ->
                    order[start + i] = chapters[start + index].id
                }
            }
            start = end
        }
        if (!sortable) return@bookWrite ChapterSortResult.NOT_ENOUGH_NUMBERS
        if (chapters.indices.all { chapters[it].id == order[it] }) return@bookWrite ChapterSortResult.ALREADY_SORTED
        reorderChaptersLocked(bookId, order, null)
        ChapterSortResult.SORTED
    }

    // ==================== 补救层：合并章节 / 拆分章节（批注无损迁移） / 整书重新分章 ====================

    /**
     * 将 [chapterId] 并入上一章末尾，并把本章内的所有书签、标签、高亮、笔记无损平移到上一章
     * （偏移自动加上 `上一章字数 + 2`）。后续章节的批注章号同步 -1。
     */
    suspend fun mergeChapterWithPrev(bookId: Long, chapterId: Long): Boolean = bookWrite(bookId, changesText = true) { runInterruptible {
        val all = db.chaptersOf(bookId)
        val currIdx = all.indexOfFirst { it.id == chapterId }
        if (currIdx <= 0) return@runInterruptible false
        undo.prepare(bookId).use { pending ->
        val prev = all[currIdx - 1]
        val curr = all[currIdx]

        val prevText = files.read(prev.fileName)
        val currText = files.read(curr.fileName)
        val shift = when { prevText.isEmpty() -> 0; currText.isEmpty() -> prevText.length; else -> prevText.length + 2 }
        val mergedText = when {
            prevText.isEmpty() -> currText
            currText.isEmpty() -> prevText
            else -> "$prevText\n\n$currText"
        }

        val mergedFile = files.newFileName()
        // 旧文件保持不动；新文件与数据库提交失败都不会破坏原正文。
        val deletedFile = try {
            val rich = RichTransforms.merge(mergedText,
                RichChapter.decode(files.readRich(prev.fileName)),
                RichChapter.decode(files.readRich(curr.fileName)), shift)
            writeChapter(mergedFile, ChapterBody(mergedText, rich))
            db.inTransaction {
                db.updateChapterFile(prev.id, mergedFile, mergedText.length)
                // 平移规则抽在 MarkShifts 里（纯函数、有单测）：算错会静默弄坏用户批注
                val allMarks = db.marksOf(bookId)
                MarkShifts.forMergeWithPrev(allMarks, currIdx, shift).forEachIndexed { i, m ->
                    if (m != allMarks[i]) db.updateMark(m)
                }
                val del = db.deleteChapter(curr.id)
                val remaining = all.filter { it.id != curr.id }
                db.reindexChapters(bookId, remaining.map { it.id })
                db.getBook(bookId)?.let { book ->
                    when {
                        book.lastChapterIndex == currIdx -> db.updateProgress(bookId, currIdx - 1, book.lastCharOffset + shift, book.progress, recordRead = false)
                        book.lastChapterIndex > currIdx -> db.updateProgress(bookId, book.lastChapterIndex - 1, book.lastCharOffset, book.progress, recordRead = false)
                    }
                }
                refreshStats(bookId)
                del
            }
        } catch (t: Throwable) {
            files.deleteChapter(mergedFile)
            throw t
        }
        files.deleteChapter(prev.fileName)
        if (deletedFile != null) runCatching { files.deleteChapter(deletedFile) }
        pending.commit()
        true
        }
    } }

    /**
     * 将 [chapterId] 并入下一章开头（等价于把下一章并入本章末尾），批注无损迁移。
     */
    suspend fun mergeChapterWithNext(bookId: Long, chapterId: Long): Boolean = bookWrite(bookId, changesText = true) {
        val all = db.chaptersOf(bookId)
        val currIdx = all.indexOfFirst { it.id == chapterId }
        if (currIdx < 0 || currIdx >= all.lastIndex) return@bookWrite false
        val next = all[currIdx + 1]
        mergeChapterWithPrev(bookId, next.id)
    }

    /**
     * 从 [chapterId] 的字符偏移 [splitOffset] 处拆分为两章，批注无损迁移：
     *  · 位于 [splitOffset] 之前的批注留在原章；
     *  · 位于 [splitOffset] 之后的批注自动迁移到新拆出的下一章，并扣减前半章长度；
     *  · 若拆出段落的第一行是短标题行，自动提取为新章标题。
     * @return 新章节的 id，失败返回 null
     */
    suspend fun splitChapterAt(
        bookId: Long,
        chapterId: Long,
        splitOffset: Int,
        customNewTitle: String? = null
    ): Long? = bookWrite(bookId, changesText = true) { runInterruptible {
        val all = db.chaptersOf(bookId)
        val currIdx = all.indexOfFirst { it.id == chapterId }
        if (currIdx < 0) return@runInterruptible null
        val curr = all[currIdx]
        val fullText = files.read(curr.fileName)
        if (splitOffset <= 0 || splitOffset >= fullText.length) return@runInterruptible null

        val firstRaw = fullText.substring(0, splitOffset)
        val firstText = firstRaw.trimEnd()
        val secondRaw = fullText.substring(splitOffset)
        val leadingTrimmed = secondRaw.length - secondRaw.trimStart().length
        val secondTrimmed = secondRaw.trimStart()
        if (firstText.isEmpty() || secondTrimmed.isEmpty()) return@runInterruptible null
        undo.prepare(bookId).use { pending ->

        // 推断新章标题：如果未手工指定且后半段首行是短行，则用首行做标题
        val firstLineEnd = secondTrimmed.indexOf('\n')
        val candidateLine = if (firstLineEnd >= 0) secondTrimmed.substring(0, firstLineEnd).trim() else secondTrimmed.trim()
        val autoHeadingUsed = customNewTitle.isNullOrBlank() &&
            candidateLine.length in 1..38 &&
            firstLineEnd > 0 &&
            secondTrimmed.substring(firstLineEnd + 1).isNotBlank()

        val newTitle = when {
            !customNewTitle.isNullOrBlank() -> customNewTitle.trim()
            autoHeadingUsed -> ChapterSplitter.cleanChapterTitle(candidateLine)
            candidateLine.length in 1..28 -> ChapterSplitter.cleanChapterTitle(candidateLine)
            else -> "${curr.title}（续）"
        }

        val secondBody: String
        val bodyShiftFromSplit: Int
        if (autoHeadingUsed) {
            val afterFirstLine = secondTrimmed.substring(firstLineEnd + 1)
            val blankTrim = afterFirstLine.length - afterFirstLine.trimStart().length
            secondBody = afterFirstLine.trimStart()
            bodyShiftFromSplit = splitOffset + leadingTrimmed + firstLineEnd + 1 + blankTrim
        } else {
            secondBody = secondTrimmed
            bodyShiftFromSplit = splitOffset + leadingTrimmed
        }

        val firstFileName = files.newFileName()
        val newFileName = files.newFileName()

        val newVol = ChapterSplitter.detectVolumeFromChapter(newTitle, secondBody, curr.volume)

        val newChapterId = try {
            val oldRich = RichChapter.decode(files.readRich(curr.fileName))
            writeChapter(firstFileName, ChapterBody(firstText, RichTransforms.slice(oldRich, fullText, 0, firstText.length)))
            writeChapter(newFileName, ChapterBody(secondBody, RichTransforms.slice(oldRich, fullText, bodyShiftFromSplit, fullText.length)))
            db.inTransaction {
            db.updateChapterFile(curr.id, firstFileName, firstText.length)
            // 平移规则抽在 MarkShifts 里（纯函数、有单测）
            val allMarks = db.marksOf(bookId)
            MarkShifts.forSplitAt(
                allMarks,
                currIdx = currIdx,
                splitOffset = splitOffset,
                bodyShiftFromSplit = bodyShiftFromSplit,
                firstTextLength = firstText.length,
                secondBodyLength = secondBody.length
            ).forEachIndexed { i, m ->
                if (m != allMarks[i]) db.updateMark(m)
            }

            MarkShifts.splitTails(allMarks, currIdx, splitOffset, bodyShiftFromSplit, secondBody.length).forEach {
                check(db.insertMark(it) > 0) { "insertMark failed" }
            }

            val insertedId = db.insertChapter(
                Chapter(
                    bookId = bookId,
                    indexInBook = currIdx + 1,
                    title = newTitle,
                    fileName = newFileName,
                    charCount = secondBody.length,
                    sourceName = curr.sourceName,
                    volume = newVol
                )
            )
            // 插入失败（-1）不能继续往下：下面还要把这个 id 写进章节顺序表
            check(insertedId > 0) { "insertChapter failed" }
            val reordered = ArrayList<Long>(all.size + 1)
            for ((i, c) in all.withIndex()) {
                reordered += c.id
                if (i == currIdx) reordered += insertedId
            }
            db.reindexChapters(bookId, reordered)
            refreshStats(bookId)
            db.getBook(bookId)?.let { b ->
                when {
                    b.lastChapterIndex > currIdx -> db.updateProgress(bookId, b.lastChapterIndex + 1, b.lastCharOffset, b.progress, recordRead = false)
                    b.lastChapterIndex == currIdx && b.lastCharOffset >= splitOffset ->
                        db.updateProgress(bookId, currIdx + 1, (b.lastCharOffset - bodyShiftFromSplit).coerceIn(0, secondBody.length), b.progress, recordRead = false)
                    b.lastChapterIndex == currIdx -> db.updateProgress(bookId, currIdx, b.lastCharOffset.coerceAtMost(firstText.length), b.progress, recordRead = false)
                }
            }
            insertedId
            }
        } catch (t: Throwable) {
            files.deleteChapter(firstFileName)
            files.deleteChapter(newFileName)
            throw t
        }
        files.deleteChapter(curr.fileName)
        pending.commit()
        newChapterId
        }
    } }

    /**
     * 对已导入的整本书按新策略 [options] 重新分章，并无损迁移全书批注（按全文片段或全局字符坐标定位）。
     * @return 重新切分后的总章数；-1 表示正文超过 [MAX_RESPLIT_CHARS]、为避免 OOM 直接拒绝
     */
    suspend fun resplitBook(
        bookId: Long,
        options: SplitOptions,
        onProgress: (Float) -> Unit = {}
    ): Int = bookWrite(bookId, changesText = true) { runInterruptible { resplitInternal(bookId, options, onProgress) } }

    private fun resplitInternal(bookId: Long, options: SplitOptions, onProgress: (Float) -> Unit): Int {
        val book = db.getBook(bookId) ?: return 0
        // The current index is the book's order. Inserted and split chapters can have newer IDs
        // than the chapters that follow them; preview and apply must use the same sequence.
        val oldChapters = db.chaptersOf(bookId)
        if (oldChapters.isEmpty()) return 0
        val charBudget = minOf(MAX_RESPLIT_CHARS.toLong(), Runtime.getRuntime().maxMemory() / 48).coerceAtLeast(1)

        val estimated = oldChapters.sumOf { it.charCount.toLong() + it.title.length + 4 }
        if (options.sourceFingerprint.isNotEmpty() || estimated > charBudget || oldChapters.any { files.file(it.fileName).length() > charBudget * 4 }) {
            return undo.prepare(bookId).use { pending ->
                StreamingResplit(appContext, db, files, corrections, chapterPlans).run(book, oldChapters, options, pending::commit, onProgress)
            }
        }

        // 旧锚点以实际正文为基准，标题的插入也计入坐标；上限在每次追加前检查。
        val oldMarks = db.marksOf(bookId)
        val fullSb = StringBuilder()
        val preserveStructure = BookSource.preserveStructure(book, oldChapters)
        val headingOrdinals = HashSet<Int>()
        val headingVolumes = HashMap<Int, String>()
        val sourceCounter = com.inkreader.parse.ReconstructedHeadings.Counter()
        fun appendSource(value: String) { fullSb.append(value); if (preserveStructure) sourceCounter.append(value) }
        val oldChapterGlobalStarts = IntArray(oldChapters.size)
        val oldLengths = IntArray(oldChapters.size)
        val oldPlain = BooleanArray(oldChapters.size)
        val oldMetadata = arrayOfNulls<RichChapter>(oldChapters.size)
        val oldRich = ArrayList<Pair<Int, RichChapter>>()
        for ((i, ch) in oldChapters.withIndex()) {
            com.inkreader.parse.ParseCancellation.checkpoint()
            if (files.file(ch.fileName).length() > charBudget * 4L) return -1
            val body = files.read(ch.fileName)
            val realTitle = ch.title.isNotBlank() && !ChapterSplitter.isFallbackSectionTitle(ch.title)
            val heading = if (preserveStructure || realTitle && !body.trim().startsWith(ch.title.trim())) "${ch.title.trim()}\n\n" else ""
            if (fullSb.length.toLong() + body.length + heading.length + 2 > charBudget) return -1
            if (fullSb.isNotEmpty()) appendSource("\n\n")
            if (preserveStructure) {
                headingOrdinals += sourceCounter.nextOrdinal
                headingVolumes[sourceCounter.nextOrdinal] = ch.volume
            }
            appendSource(heading)
            oldChapterGlobalStarts[i] = fullSb.length
            oldLengths[i] = body.length
            oldPlain[i] = !files.hasRich(ch.fileName)
            if (!oldPlain[i]) {
                RichChapter.decode(files.readRich(ch.fileName))?.takeIf { it.len == body.length }?.let {
                    oldMetadata[i] = it
                    oldRich += fullSb.length to it
                }
            }
            appendSource(body)
        }
        val fullText = fullSb.toString()
        if (fullText.isBlank()) return oldChapters.size
        // 整本重分章得把全文读进内存（切分还会再复制几份），超大书直接把 App 撑爆。
        // 这是手机上的硬上限，超过就拒绝（返回 -1，由界面给提示），不要硬跑。
        if (fullText.length > MAX_RESPLIT_CHARS) {
            Log.w(TAG, "resplit refused: ${fullText.length} chars > $MAX_RESPLIT_CHARS")
            return -1
        }

        onProgress(.06f)
        // 2. 用新策略重新切分
        val normalized = ChapterSplitter.normalize(fullText)
        val saved = if (options.useSavedCorrections) corrections.load(bookId) else emptyList()
        val memory = if (saved.isEmpty()) null else ChapterCorrections.resolve(normalized.split('\n'), saved)
        val effectiveOptions = options.copy(
            reconstructedFirstTitle = oldChapters.first().title,
            reconstructedHeadingOrdinals = headingOrdinals,
            reconstructedVolumes = headingVolumes,
            reconstructedTrustedStructure = BookSource.trustedStructure(book, oldChapters),
            ignoredHeadingLines = (memory?.ignored.orEmpty() - options.forcedHeadingLines) + options.ignoredHeadingLines,
            forcedHeadingLines = (memory?.confirmed.orEmpty() - options.ignoredHeadingLines) + options.forcedHeadingLines)
        onProgress(.12f)
        val newParts = ChapterSplitter.splitForResplit(normalized, book.title, effectiveOptions, chapterPlans) { onProgress(.16f) }
        if (newParts.isEmpty()) return oldChapters.size
        onProgress(.20f)
        val outputBodies = newParts.map { it.content }
        val sameStructure = preserveStructure && options.mode == SplitMode.SMART && newParts.size == oldChapters.size &&
            newParts.indices.all { i -> newParts[i].title == oldChapters[i].title &&
                newParts[i].content.length == oldLengths[i] &&
                fullText.regionMatches(oldChapterGlobalStarts[i], newParts[i].content, 0, oldLengths[i]) }
        val oldPosition = oldChapterGlobalStarts.getOrElse(book.lastChapterIndex) { 0 } + book.lastCharOffset
        val mappings = if (!sameStructure && (oldMarks.isNotEmpty() || oldRich.isNotEmpty())) TextRemap.align(fullText, outputBodies) else null
        val (safeLastChap, safeOffset) = if (sameStructure) {
            val chapter = book.lastChapterIndex.coerceIn(oldChapters.indices)
            chapter to book.lastCharOffset.coerceIn(0, oldLengths[chapter])
        } else if (mappings == null) {
            TextRemap.locateAligned(fullText, outputBodies, oldPosition)
        } else TextRemap.locate(mappings, oldPosition)
        onProgress(.24f)

        // Original chapter ranges are ordered and disjoint. Restrict style/link
        // migration to overlapping chapters, and locate blocks by source position.
        val richStarts = IntArray(oldRich.size) { oldRich[it].first }
        val richEnds = IntArray(oldRich.size) { oldRich[it].first + oldRich[it].second.len }
        fun sourceBlockAt(position: Int): RichBlock? {
            val (base, rich) = oldRich.getOrNull(TextRemap.lowerBound(richEnds, position + 1)) ?: return null
            if (position < base) return null
            return rich.blocks.firstOrNull { position in (base + it.start) until (base + it.end) }
        }

        fun mappedRich(text: String, map: IntArray): RichChapter? {
            if (map.isEmpty() || oldRich.isEmpty()) return null
            val first = TextRemap.lowerBound(richEnds, map.first() + 1)
            val last = TextRemap.lowerBound(richStarts, map.last() + 1)
            val relevant = oldRich.subList(first, maxOf(first, last))
            val spans = relevant.flatMap { (base, rich) -> rich.spans.mapNotNull { s ->
                val start = TextRemap.lowerBound(map, base + s.start)
                val end = TextRemap.lowerBound(map, base + s.end)
                if (end > start) s.copy(start = start, end = end) else null
            } }
            val links = relevant.flatMap { (base, rich) -> rich.links.mapNotNull { s ->
                val start = TextRemap.lowerBound(map, base + s.start)
                val end = TextRemap.lowerBound(map, base + s.end)
                if (end > start) s.copy(start = start, end = end) else null
            } }
            val blocks = ArrayList<RichBlock>()
            var start = 0
            while (start < text.length) {
                val end = text.indexOf("\n\n", start).let { if (it < 0) text.length else it }
                if (end > start) {
                    val sourcePos = map[start]
                    val sourceBlock = sourceBlockAt(sourcePos)
                    blocks += sourceBlock?.copy(start = start, end = end)
                        ?: RichBlock(RichKind.BODY, 0, "", start, end)
                }
                start = end + 2
            }
            return RichChapter(text.length, blocks, spans, links)
        }

        return undo.prepare(bookId).use { pending ->
        // 3. 写入新章节文件，计算新章节的全局区间以迁移批注
        data class NewChapData(
            val title: String,
            val fileName: String,
            val charCount: Int,
            val volume: String
        )

        val newChapList = ArrayList<NewChapData>(newParts.size)
        val stagedFiles = ArrayList<String>()
        val retainedFiles = HashSet<String>()
        try {
        for ((i, p) in newParts.withIndex()) {
            com.inkreader.parse.ParseCancellation.checkpoint()
            onProgress(.3f + .55f * i / newParts.size)
            // 已落盘的是显示正文，绝不能再次解释为 Markdown。
            val body = ChapterBody(p.content, if (sameStructure) oldMetadata[i] else mappings?.let { mappedRich(p.content, it[i]) })
            // Reuse only when both the complete body and its image/style metadata
            // are identical. Retained files must never enter rollback cleanup.
            // Retained files never enter the rollback list for newly staged writes.
            val sameFile = oldChapters.getOrNull(i)?.fileName?.takeIf {
                ((body.rich == null && oldPlain[i]) || (body.rich != null && body.rich == oldMetadata[i])) &&
                    oldLengths[i] == body.text.length &&
                    fullText.regionMatches(oldChapterGlobalStarts[i], body.text, 0, body.text.length) &&
                    retainedFiles.add(it)
            }
            val fn = sameFile ?: files.newFileName().also {
                stagedFiles += it
                writeChapter(it, body)
            }
            val chTitle = p.title.ifBlank { appContext.getString(R.string.label_chapter_n, i + 1) }
            val vol = if (sameStructure) oldChapters[i].volume else ChapterSplitter.detectVolumeFromChapter(chTitle, body.text, p.volume)
            newChapList += NewChapData(chTitle, fn, body.text.length, vol)
        }
        onProgress(.85f)

        // 4. 在单个事务中替换章节并迁移所有批注
        db.inTransaction {
            com.inkreader.parse.ParseCancellation.checkpoint()
            val wdb = db.writableDatabase
            wdb.delete("chapters", "book_id=?", arrayOf(bookId.toString()))
            var totalChars = 0
            newChapList.forEachIndexed { i, nc ->
                com.inkreader.parse.ParseCancellation.checkpoint()
                val newId = db.insertChapter(
                    Chapter(
                        bookId = bookId,
                        indexInBook = i,
                        title = nc.title,
                        fileName = nc.fileName,
                        charCount = nc.charCount,
                        sourceName = if (sameStructure && book.sourceType == SourceType.MERGED) oldChapters[i].sourceName else book.title,
                        volume = nc.volume
                    )
                )
                check(newId > 0) { "insertChapter failed" }
                totalChars += nc.charCount
            }
            db.updateBookStats(bookId, newChapList.size, totalChars)

            // 跨新章的选区按实际来源拆成多个片段，首段保留原批注ID。
            for (m in oldMarks) {
                com.inkreader.parse.ParseCancellation.checkpoint()
                if (sameStructure) continue
                val markMappings = checkNotNull(mappings)
                val base = oldChapterGlobalStarts.getOrElse(m.chapterIndex) { 0 }
                val ranges = TextRemap.ranges(markMappings, base + m.startOffset, base + m.endOffset)
                if (ranges.isEmpty()) {
                    val (chapter, offset) = TextRemap.locate(markMappings, base + m.startOffset)
                    db.updateMark(m.copy(chapterIndex = chapter, startOffset = offset, endOffset = offset))
                } else ranges.forEachIndexed { i, range ->
                    val moved = m.copy(chapterIndex = range.chapter, startOffset = range.start, endOffset = range.end)
                    if (i == 0) db.updateMark(moved) else check(db.insertMark(moved.copy(id = 0)) > 0)
                }
            }

            db.updateProgress(bookId, safeLastChap, safeOffset, book.progress, recordRead = false)
            com.inkreader.parse.ParseCancellation.checkpoint()
        }
        } catch (t: Throwable) {
            // 事务没成：新章节都还没入库，它们刚写下的正文文件全是孤儿，清掉
            stagedFiles.forEach { files.deleteChapter(it) }
            throw t
        }

        pending.commit()
        oldChapters.forEach { if (it.fileName !in retainedFiles) files.deleteChapter(it.fileName) }
        if (options.rememberCorrections && (options.ignoredHeadingLines.isNotEmpty() || options.forcedHeadingLines.isNotEmpty())) runCatching { corrections.save(bookId, "",
            ChapterCorrections.captureChoices(normalized.split('\n'), effectiveOptions.ignoredHeadingLines, effectiveOptions.forcedHeadingLines)) }
        onProgress(1f)
        newChapList.size
        }
    }

    // ==================== 查询 ====================
    suspend fun books(sort: ShelfSort): List<Book> = withContext(Dispatchers.IO) { db.getBooks(sort) }
    suspend fun book(id: Long): Book? = withContext(Dispatchers.IO) { db.getBook(id) }

    // ==================== 分组 ====================

    suspend fun groups(): List<BookGroup> = withContext(Dispatchers.IO) { db.groups() }

    suspend fun createGroup(name: String, bookIds: List<Long> = emptyList()): Long = withContext(Dispatchers.IO) {
        db.inTransaction {
            val id = db.insertGroup(name.trim().ifBlank { appContext.getString(R.string.repo_untitled_group) })
            check(id > 0) { appContext.getString(R.string.action_unknown_error) }
            db.setBooksGroup(bookIds, id)
            id
        }
    }

    suspend fun renameGroup(id: Long, name: String) = withContext(Dispatchers.IO) {
        db.updateGroupName(id, name.trim().ifBlank { appContext.getString(R.string.repo_untitled_group) })
    }

    suspend fun deleteGroup(id: Long) = withContext(Dispatchers.IO) { db.deleteGroup(id) }

    suspend fun moveBooksToGroup(ids: List<Long>, groupId: Long) = withContext(Dispatchers.IO) {
        db.setBooksGroup(ids, groupId)
    }

    suspend fun chapters(bookId: Long): List<Chapter> = withContext(Dispatchers.IO) {
        db.chaptersOf(bookId).map { chapter ->
            val volume = ChapterSplitter.storedVolumeForChapter(chapter.title, chapter.volume, chapter.sourceName)
            if (volume == chapter.volume) chapter else chapter.copy(volume = volume)
        }
    }

    suspend fun chaptersByIds(bookId: Long, ids: List<Long>): List<Chapter> = withContext(Dispatchers.IO) {
        val all = db.chaptersOf(bookId)
        if (ids.isEmpty()) all else {
            val byId = all.associateBy { it.id }
            ids.mapNotNull(byId::get)
        }
    }

    suspend fun createExportSnapshot(bookId: Long, ids: List<Long>): com.inkreader.data.export.ExportSnapshot =
        withContext(Dispatchers.IO) { writes.write(bookId) {
            val book = db.getBook(bookId) ?: throw IOException("Book no longer exists")
            val current = db.chaptersOf(bookId).associateBy { it.id }
            val selected = ids.distinct().map { current[it] ?: throw IOException("Chapters changed; reopen the book") }
            require(selected.isNotEmpty())
            val parent = File(appContext.cacheDir, "export-snapshots").apply { mkdirs() }
            parent.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86400000L }?.forEach { it.deleteRecursively() }
            val dir = File(parent, java.util.UUID.randomUUID().toString()).apply { check(mkdirs()) }
            val job = currentCoroutineContext()
            try {
                files.withMediaWrite {
                    for (chapter in selected) {
                        job.ensureActive()
                        val text = files.read(chapter.fileName)
                        File(dir, "${chapter.id}.txt").writeText(text)
                        val raw = files.readRich(chapter.fileName)
                        val rich = RichChapter.decode(raw)?.takeIf { it.len == text.length }
                        if (rich != null) {
                            File(dir, "${chapter.id}.rich").writeText(rich.encode())
                            for (key in com.inkreader.parse.DocumentImages.references(rich)) {
                                val target = File(dir, "$key.img")
                                if (!target.exists()) files.imageFile(key).inputStream().use { input -> target.outputStream().use { out ->
                                    val buffer = ByteArray(65536)
                                    while (true) { job.ensureActive(); val n = input.read(buffer); if (n < 0) break; out.write(buffer, 0, n) }
                                } }
                            }
                        }
                    }
                }
                com.inkreader.data.export.ExportSnapshot(book, selected, dir)
            } catch (t: Throwable) { dir.deleteRecursively(); throw t }
        } }

    suspend fun chapterText(chapter: Chapter): String =
        withContext(Dispatchers.IO) { writes.write(chapter.bookId) {
            val current = db.chapterOf(chapter.bookId, chapter.id)
                ?: throw IOException("章节已更新，请重新打开")
            files.read(current.fileName)
        } }

    suspend fun chapterRich(chapter: Chapter, textLength: Int): RichChapter? =
        withContext(Dispatchers.IO) {
            writes.write(chapter.bookId) {
                val current = db.chapterOf(chapter.bookId, chapter.id)
                    ?: return@write null
                val raw = files.readRich(current.fileName)
                if (raw.isBlank()) null else RichChapter.decode(raw)?.takeIf { it.len == textLength }
            }
        }

    suspend fun updateProgress(bookId: Long, chapterIndex: Int, offset: Int, progress: Float,
                               token: Long = newProgressToken(bookId),
                               chapterReads: Map<Long, com.inkreader.data.model.ChapterRead> = emptyMap(),
                               expected: Chapter? = null) = withContext(Dispatchers.IO) {
        writes.write(bookId) {
            db.inTransaction {
                // History is monotonic even if a newer navigation token supersedes this position.
                db.recordChapterReads(bookId, chapterReads)
                if (progressClock.isLatest(bookId, token) && (expected == null ||
                    matchesChapter(bookId, chapterIndex, expected))) {
                    db.updateProgress(bookId, chapterIndex, offset, progress)
                }
            }
        }
    }

    suspend fun updateBookMeta(bookId: Long, title: String, author: String) =
        bookWrite(bookId) { db.updateBookMeta(bookId, title, author) }

    suspend fun deleteBook(bookId: Long) = bookWrite(bookId, changesText = true) {
        val cover = db.getBook(bookId)?.coverPath.orEmpty()
        files.deleteChapters(db.deleteBook(bookId))
        files.deleteCover(cover)
        corrections.clear(bookId)
        undo.clear(bookId)
        files.pruneImagesIfDirty()
        com.inkreader.ui.component.CoverCache.invalidate()
    }

    suspend fun deleteChapter(bookId: Long, chapterId: Long) = bookWrite(bookId, changesText = true) {
        val (curId, curIdx) = currentChapterId(bookId)
        // Never delete a chapter from another book when a stale/mismatched ID reaches this call.
        val ch = db.chapterOf(bookId, chapterId) ?: return@bookWrite
        val file = db.inTransaction {
            val deleted = db.deleteChapter(chapterId)
            ch.let {
                db.deleteMarksInChapter(bookId, it.indexInBook)
                db.marksOf(bookId).filter { m -> m.chapterIndex > it.indexInBook }.forEach { m ->
                    db.updateMark(m.copy(chapterIndex = m.chapterIndex - 1))
                }
                // 章节编号重排也放进同一个事务：批注的章号已经按新编号移好了，
                // 这一步要是失败，库里的 idx 和批注就对不上
                reindex(bookId)
            }
            deleted
        }
        if (file != null) runCatching { files.deleteChapter(file) }
        reanchorLastChapter(bookId, curId, curIdx)
        refreshStats(bookId)
    }

    suspend fun setVolumeOfChapter(chapterId: Long, volume: String) = withContext(Dispatchers.IO) {
        chapterBook(chapterId)?.let { id -> bookWrite(id) { db.updateChapterVolume(chapterId, volume) } }
    }

    /** Rename or merge a named volume without exposing partial membership updates. */
    suspend fun setChapterVolume(bookId: Long, from: String, to: String): Int = bookWrite(bookId) {
        val targets = db.chaptersOf(bookId).filter { it.volume == from }
        db.inTransaction { targets.forEach { db.updateChapterVolume(it.id, to) } }
        targets.size
    }

    /** Move all runs of the named volume as a unit. Null moves it to the end. */
    suspend fun moveVolumeBefore(bookId: Long, volume: String, target: String?) = bookWrite(bookId, changesText = true) {
        if (volume == target) return@bookWrite
        val all = db.chaptersOf(bookId)
        val moved = all.filter { it.volume == volume }
        if (moved.isEmpty()) return@bookWrite
        val remaining = all.filterNot { it.volume == volume }.toMutableList()
        val at = if (target == null) remaining.size else remaining.indexOfFirst { it.volume == target }
        if (at < 0) return@bookWrite
        remaining.addAll(at, moved)
        reorderChaptersLocked(bookId, remaining.map { it.id }, null)
    }

    suspend fun renameChapter(chapterId: Long, title: String) = withContext(Dispatchers.IO) {
        chapterBook(chapterId)?.let { id -> bookWrite(id) { db.updateChapterTitle(chapterId, title) } }
    }

    suspend fun moveChapter(bookId: Long, chapterId: Long, delta: Int) = bookWrite(bookId, changesText = true) {
        val order = db.chaptersOf(bookId).map { it.id }.toMutableList()
        val from = order.indexOf(chapterId)
        if (from < 0) return@bookWrite
        val to = from + delta
        if (to !in order.indices || to == from) return@bookWrite
        order.add(to, order.removeAt(from))
        reorderChaptersLocked(bookId, order, null)
    }

    suspend fun reorderChapters(
        bookId: Long, orderedIds: List<Long>, volumeChange: Pair<Long, String>? = null
    ) = bookWrite(bookId, changesText = true) { reorderChaptersLocked(bookId, orderedIds, volumeChange) }

    private fun reorderChaptersLocked(bookId: Long, orderedIds: List<Long>, volumeChange: Pair<Long, String>?) {
        val (curId, curIdx) = currentChapterId(bookId)
        val old = db.chaptersOf(bookId).associate { it.id to it.indexInBook }
        require(orderedIds.size == old.size && orderedIds.toSet() == old.keys) { "Chapter order must contain this book exactly once" }
        val newPos = orderedIds.withIndex().associate { (i, id) -> (old[id] ?: -1) to i }
        require(volumeChange == null || volumeChange.first in old) { "Chapter must belong to this book" }
        // 同上：编号与批注章号必须同一事务
        db.inTransaction {
            volumeChange?.let { (id, volume) -> db.updateChapterVolume(id, volume) }
            db.reindexChapters(bookId, orderedIds)
            db.marksOf(bookId).forEach { m ->
                val np = newPos[m.chapterIndex]
                if (np != null && np != m.chapterIndex) db.updateMark(m.copy(chapterIndex = np))
            }
            reanchorLastChapter(bookId, curId, curIdx)
        }
    }

    /** 保存章节正文（编辑器） */
    suspend fun saveChapterText(chapter: Chapter, text: String, expectedText: String? = null) = bookWrite(chapter.bookId, changesText = true) {
        val current = db.chapterOf(chapter.bookId, chapter.id)
            ?: throw IOException("章节已被删除，无法保存")
        val before = files.read(current.fileName)
        if (expectedText != null && before != expectedText) throw IOException("章节已在别处更新，请重新打开后编辑")
        if (before == text) return@bookWrite
        val change = TextEditMap(before, text)
        val rich = RichTransforms.edit(RichChapter.decode(files.readRich(current.fileName)), change)
        val nextFile = files.newFileName()
        try {
            writeChapter(nextFile, ChapterBody(text, rich))
            db.inTransaction {
                db.updateChapterFile(current.id, nextFile, text.length)
                db.marksOf(chapter.bookId, current.indexInBook).forEach { mark ->
                    val (start, end) = change.range(mark.startOffset, mark.endOffset)
                    db.updateMark(mark.copy(startOffset = start, endOffset = end,
                        snippet = if (end > start) text.substring(start, end).take(200) else mark.snippet))
                }
                db.getBook(chapter.bookId)?.takeIf { it.lastChapterIndex == current.indexInBook }?.let { book ->
                    db.updateProgress(book.id, book.lastChapterIndex, change.offset(book.lastCharOffset), book.progress, recordRead = false)
                }
                refreshStats(chapter.bookId)
            }
        } catch (t: Throwable) {
            files.deleteChapter(nextFile)
            throw t
        }
        files.deleteChapter(current.fileName)
    }

    private fun reindex(bookId: Long) {
        val list = db.chaptersOf(bookId)
        db.reindexChapters(bookId, list.map { it.id })
    }

    /**
     * 改动前先记下「上次读到的那一章」是谁（id + 编号）。
     * 章节增删移之后再用 [reanchorLastChapter] 把它找回来。
     */
    private fun currentChapterId(bookId: Long): Pair<Long?, Int> {
        val idx = db.getBook(bookId)?.lastChapterIndex ?: 0
        val id = db.chaptersOf(bookId).firstOrNull { it.indexInBook == idx }?.id
        return id to idx
    }

    /**
     * 章节数量 / 顺序变化后，把「上次读到第几章」重新指到**同一章**上。
     *
     * 按章节 id 认章，而不是按编号做 +1/-1 推算：删除、移动、重排之后编号都会变，
     * 只按编号推在「删掉的正是正在读的那一章」这类情况上会算歪 —— 重新打开书就落到隔壁章去了。
     * 认不出原来那一章（已被删）时，落到原编号位置并把字符偏移清零。
     */
    private fun reanchorLastChapter(bookId: Long, prevChapterId: Long?, fallbackIndex: Int) {
        val b = db.getBook(bookId) ?: return
        val list = db.chaptersOf(bookId)
        if (list.isEmpty()) return
        val idx = prevChapterId?.let { id -> list.indexOfFirst { it.id == id } } ?: -1
        if (idx >= 0) {
            if (idx != b.lastChapterIndex) db.updateProgress(bookId, idx, b.lastCharOffset, b.progress, recordRead = false)
        } else {
            db.updateProgress(bookId, fallbackIndex.coerceIn(0, list.lastIndex), 0, b.progress, recordRead = false)
        }
    }

    fun refreshStats(bookId: Long) {
        val list = db.chaptersOf(bookId)
        db.updateBookStats(bookId, list.size, list.sumOf { it.charCount })
    }

    // ==================== 自定义封面 ====================

    suspend fun decodeCoverSource(uri: Uri, maxDim: Int = 1600): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            appContext.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            appContext.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        }.getOrNull()
    }

    suspend fun saveCover(bookId: Long, jpeg: ByteArray): String = bookWrite(bookId) {
        val previous = db.getBook(bookId)?.coverPath ?: throw IOException("Book no longer exists")
        // Write a new payload first; failed database updates must leave the old cover intact.
        val name = "cover_${bookId}_${java.util.UUID.randomUUID()}.jpg"
        try {
            files.writeCover(name, jpeg)
            db.updateBookCover(bookId, name)
        } catch (error: Throwable) {
            files.deleteCover(name)
            throw error
        }
        files.deleteCover(previous)
        name
    }

    suspend fun clearCover(bookId: Long) = bookWrite(bookId) {
        val previous = db.getBook(bookId)?.coverPath ?: return@bookWrite
        db.updateBookCover(bookId, "")
        files.deleteCover(previous)
    }

    suspend fun updateCoverDesign(bookId: Long, seed: String, style: Int, palette: Int) = bookWrite(bookId) {
        db.updateCoverDesign(bookId, seed, style, palette)
    }

    // ==================== 标记 ====================

    suspend fun marks(bookId: Long, chapterIndex: Int = -1): List<Mark> =
        withContext(Dispatchers.IO) { db.marksOf(bookId, chapterIndex) }

    suspend fun addMark(mark: Mark): Long = bookWrite(mark.bookId) { db.insertMark(mark) }

    suspend fun updateMark(mark: Mark) = bookWrite(mark.bookId) { db.updateMark(mark) }

    suspend fun deleteMark(id: Long) = withContext(Dispatchers.IO) { markBook(id)?.let { bookWrite(it) { db.deleteMark(id) } } }

    suspend fun toggleBookmark(bookId: Long, chapterIndex: Int, offset: Int): Boolean =
        bookWrite(bookId) {
            val existing = db.findMark(bookId, chapterIndex, offset, offset, MarkType.BOOKMARK)
            if (existing != null) {
                db.deleteMark(existing.id); false
            } else {
                db.insertMark(
                    Mark(
                        bookId = bookId, chapterIndex = chapterIndex,
                        startOffset = offset, endOffset = offset, type = MarkType.BOOKMARK
                    )
                ); true
            }
        }

    // ==================== 搜索 ====================

    suspend fun searchInBook(
        bookId: Long,
        keyword: String,
        maxHits: Int = 300,
        onProgress: (Float) -> Unit = {}
    ): List<SearchHit> = withContext(Dispatchers.IO) {
        if (keyword.isBlank() || maxHits <= 0) return@withContext emptyList()
        val chapters = db.chaptersOf(bookId)
        val out = ArrayList<SearchHit>()
        for ((i, ch) in chapters.withIndex()) {
            currentCoroutineContext().ensureActive()
            onProgress(chapters.size.toFloat().let { (i.toFloat() / it) })
            currentCoroutineContext().ensureActive()
            val cancellation = currentCoroutineContext()
            val hits = runInterruptible { searchIndex.search(files.file(ch.fileName), keyword, maxHits - out.size,
                open = { android.util.AtomicFile(files.file(ch.fileName)).openRead().reader(Charsets.UTF_8) }) {
                cancellation.ensureActive()
                com.inkreader.parse.ParseCancellation.checkpoint()
            } }
            hits.forEach { out += SearchHit(ch.indexInBook, ch.title, it.offset, it.context) }
            if (out.size >= maxHits) break
        }
        onProgress(1f)
        out
    }

    // ==================== 工具 ====================

    fun displayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        var name: String? = null
        runCatching {
            appContext.contentResolver.query(uri, null, null, null, null)?.use { c: Cursor ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) name = c.getString(idx)
            }
        }
        return name ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun openParsedFile(
        uri: Uri, name: String, options: SplitOptions, cancellation: CoroutineContext, diagnostics: Boolean = false
    ): FileParse {
        if (!name.endsWith(".epub", ignoreCase = true)) {
            val bytes = readBytes(uri, cancellation) ?: throw ParseException(ParseErrorCode.READ_FAILED)
            return parseFile(bytes, name, options, diagnostics)
        }

        val staged = try { File.createTempFile("epub-import-", ".zip", appContext.cacheDir) }
        catch (e: IOException) { throw ParseException(ParseErrorCode.READ_FAILED, DocumentFormat.EPUB, e.message) }
        var zip: java.util.zip.ZipFile? = null
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        fun release() {
            runCatching { zip?.close() }
            staged.delete()
        }
        try {
            try {
                openIndexedSource(uri).use { input ->
                    staged.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var size = 0L
                        while (true) {
                            cancellation.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            size += count
                            if (size > MAX_IMPORT_BYTES) throw ParseException(ParseErrorCode.TOO_LARGE, DocumentFormat.EPUB)
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                        if (size == 0L) throw ParseException(ParseErrorCode.EMPTY, DocumentFormat.EPUB)
                    }
                }
            } catch (e: IOException) {
                throw ParseException(ParseErrorCode.READ_FAILED, DocumentFormat.EPUB, e.message)
            }
            val fingerprint = digest.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) }
            val key = parsedKey(fingerprint, name, options)
            cachedDocument(key)?.let {
                release()
                return it
            }
            preparedDocument = null
            fun parseOther(extension: String? = null): FileParse {
                val actualName = extension?.let { name.substringBeforeLast('.') + "." + it } ?: name
                val bytes = staged.inputStream().use { readBounded(it, MAX_IMPORT_BYTES, cancellation) }
                val parsed = parseFile(bytes, actualName, options, diagnostics)
                release()
                return parsed
            }
            val signature = ByteArray(2).also { bytes -> staged.inputStream().use { it.read(bytes) } }
            val archive = try { java.util.zip.ZipFile(staged).also { zip = it } }
                catch (error: java.util.zip.ZipException) {
                    // A damaged ZIP must stay rejected rather than bypass its missing central directory.
                    if (signature[0] == 0x50.toByte() && signature[1] == 0x4b.toByte()) throw error
                    return parseOther()
                }
            // The streaming EPUB path must retain content-based container detection.
            val alternate = when {
                archive.getEntry("word/document.xml") != null || archive.getEntry("word/document2.xml") != null -> "docx"
                archive.getEntry("xl/workbook.xml") != null -> "xlsx"
                archive.getEntry("ppt/presentation.xml") != null -> "pptx"
                else -> null
            }
            if (alternate != null) return parseOther(alternate)
            val entries = com.inkreader.parse.EpubArchive.Reader(archive) { cancellation.ensureActive() }
            val doc = com.inkreader.parse.EpubParser().parse(entries, name)
            val parsed = parseDocument(doc, options)
            retainDocument(key, parsed, cancellation)
            return parsed.copy(release = ::release)
        } catch (e: Throwable) {
            release()
            if (e is ParseException || e is CancellationException || e !is Exception) throw e
            throw ParseException(ParseErrorCode.CORRUPTED, DocumentFormat.EPUB, e.message)
        }
    }

    private fun readBytes(uri: Uri, cancellation: CoroutineContext = EmptyCoroutineContext): ByteArray? {
        cancellation.ensureActive()
        declaredSize(uri)?.let { if (it > MAX_IMPORT_BYTES) throw ParseException(ParseErrorCode.TOO_LARGE) }
        val stream = try {
            appContext.contentResolver.openInputStream(uri)
        } catch (t: Throwable) {
            null
        }
        if (stream != null) {
            stream.use { return readBounded(it, MAX_IMPORT_BYTES, cancellation) }
        }
        if (uri.scheme == "file") {
            val path = uri.path ?: return null
            val f = File(path)
            if (f.length() > MAX_IMPORT_BYTES) throw ParseException(ParseErrorCode.TOO_LARGE)
            val fs = try {
                f.inputStream().buffered()
            } catch (t: Throwable) {
                return null
            }
            fs.use { return readBounded(it, MAX_IMPORT_BYTES, cancellation) }
        }
        return null
    }

    private fun declaredSize(uri: Uri): Long? {
        if (uri.scheme == "file") {
            return runCatching { uri.path?.let { File(it).length() } }.getOrNull()
        }
        return runCatching {
            appContext.contentResolver.query(
                uri, arrayOf(OpenableColumns.SIZE), null, null, null
            )?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.SIZE)
                if (i >= 0 && c.moveToFirst() && !c.isNull(i)) c.getLong(i) else null
            }
        }.getOrNull()
    }

    private fun readBounded(input: InputStream, limit: Long, cancellation: CoroutineContext): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            cancellation.ensureActive()
            val n = try { input.read(buf) } catch (e: IOException) {
                throw ParseException(ParseErrorCode.READ_FAILED, detail = e.message)
            }
            if (n < 0) break
            if (out.size() + n.toLong() > limit) throw ParseException(ParseErrorCode.TOO_LARGE)
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun now(): Long = System.currentTimeMillis()

    private companion object {
        const val MAX_IMPORT_BYTES = 200L * 1024 * 1024

        /** 整本重分章的字符数上限（全文要读进内存，切分还会再复制几份） */
        const val MAX_RESPLIT_CHARS = 20_000_000

        const val TAG = "BookRepo"
    }
}

/** 由字符串稳定生成一个 0..359 的色相，用于自动封面配色 */
fun hueFromString(s: String): Int {
    if (s.isEmpty()) return 32
    var h = 7
    for (c in s) h = (h * 31 + c.code) % 100000
    return h % 360
}
