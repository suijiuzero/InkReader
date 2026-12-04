package com.inkreader.data.repo

import android.content.Context
import com.inkreader.data.db.InkDb
import com.inkreader.data.file.FileStore
import com.inkreader.data.model.*
import com.inkreader.parse.*
import java.io.File

/** 大书只存行索引与实际批注/样式端点；正文和归一化均在磁盘上处理。 */
class StreamingResplit(private val context: Context, private val db: InkDb,
    private val files: FileStore, private val corrections: ChapterCorrectionStore,
    private val planCache: ChapterPlanCache? = null) {
    private fun checkpoint() = ParseCancellation.checkpoint()
    private fun sameBody(output: PreparedTxt, section: PreparedTxt.Section, name: String): Boolean {
        if (section.length <= ChapterSplitter.MAX_CHAPTER_CHARS) return output.body(section) == files.read(name)
        return output.reader(section).use { expected ->
            android.util.AtomicFile(files.file(name)).openRead().reader(Charsets.UTF_8).use actualUse@ { actual ->
                val left = CharArray(8192); val right = CharArray(8192)
                fun fill(reader: java.io.Reader, buffer: CharArray): Int {
                    var used = 0
                    while (used < buffer.size) { checkpoint(); val n = reader.read(buffer, used, buffer.size - used)
                        if (n < 0) break; used += n }
                    return used
                }
                while (true) {
                    val a = fill(expected, left); val b = fill(actual, right)
                    if (a != b) return@actualUse false
                    if (a == 0) return@actualUse true
                    for (i in 0 until a) if (left[i] != right[i]) return@actualUse false
                }
                @Suppress("UNREACHABLE_CODE") false
            }
        }
    }
    private class Points {
        var values = IntArray(256); var size = 0
        fun add(value: Int) {
            require(size < 1000000) { "Too many annotation endpoints" }
            if (size == values.size) values = values.copyOf(values.size * 2)
            values[size++] = value
        }
        fun array() = values.copyOf(size)
    }
    fun run(
        book: Book, chapters: List<Chapter>, options: SplitOptions,
        onCommitted: () -> Unit = {}, progress: (Float) -> Unit
    ): Int {
        val root = File(context.cacheDir, "resplit-source").apply { mkdirs() }
        val temporary = ArrayList<File>()
        try { BookSource.create(root, book.id, chapters, files, BookSource.preserveStructure(book, chapters)).use { source ->
            require(options.sourceFingerprint.isEmpty() || options.sourceFingerprint == source.fingerprint) { "Source changed; reopen recognition center" }
            progress(.08f)
            val oldMarks = db.marksOf(book.id)
            val oldPlain = BooleanArray(chapters.size)
            val rich = chapters.mapIndexed { i, chapter ->
                oldPlain[i] = !files.hasRich(chapter.fileName)
                if (oldPlain[i]) return@mapIndexed null
                val file = files.file(files.richNameOf(chapter.fileName))
                require(file.length() <= 16L * 1024 * 1024) { "Rich text metadata too large" }
                RichChapter.decode(files.readRich(chapter.fileName))?.takeIf { it.len == source.lengths[i] }
            }
            fun raw(chapter: Int, offset: Int): Int {
                val i = chapter.coerceIn(0, chapters.lastIndex)
                return source.starts[i] + offset.coerceIn(0, source.lengths[i])
            }
            val points = Points()
            oldMarks.forEach { points.add(raw(it.chapterIndex, it.startOffset)); points.add(raw(it.chapterIndex, it.endOffset)) }
            points.add(raw(book.lastChapterIndex, book.lastCharOffset))
            chapters.indices.forEach {
                points.add(raw(it, 0)); points.add(raw(it, source.lengths[it]))
            }
            rich.forEachIndexed { i, r ->
                r?.blocks?.forEach { points.add(raw(i, it.start)); points.add(raw(i, it.end)) }
                r?.spans?.forEach { points.add(raw(i, it.start)); points.add(raw(i, it.end)) }
                r?.links?.forEach { points.add(raw(i, it.start)); points.add(raw(i, it.end)) }
            }
            val originalPoints = points.array()
            val firstMap = NormalizationAnchors(originalPoints)
            fun temp() = File.createTempFile("resplit-", ".index", root).also { temporary += it }
            source.file.reader(Charsets.UTF_8).use { IndexedText.build(it, temp(), firstMap) }.use { original ->
                val memory = if (options.useSavedCorrections) ChapterCorrections.resolve(original.lines, corrections.load(book.id)) else null
                val effective = options.copy(stripLeadingTitle = false,
                    reconstructedFirstTitle = chapters.firstOrNull()?.title.orEmpty(),
                    reconstructedHeadingOrdinals = source.headingOrdinals,
                    reconstructedVolumes = source.headingVolumes,
                    reconstructedTrustedStructure = BookSource.trustedStructure(book, chapters),
                    ignoredHeadingLines = (memory?.ignored.orEmpty() - options.forcedHeadingLines) + options.ignoredHeadingLines,
                    forcedHeadingLines = (memory?.confirmed.orEmpty() - options.ignoredHeadingLines) + options.forcedHeadingLines)
                val document = PreparedTxt(original, CharsetDetector.Result(Charsets.UTF_8, 0), source.fingerprint, effective, planCache = planCache)
                val rawSections = document.sections
                if (rawSections.isEmpty()) return chapters.size
                progress(.3f)
                val cleanedPoints = Points()
                originalPoints.forEach { cleanedPoints.add(firstMap.map(it)) }
                rawSections.forEach { it.pieces.forEach { piece -> if (piece.literal == null) { cleanedPoints.add(piece.start); cleanedPoints.add(piece.end) } } }
                val secondMap = if (options.cleanWatermark) NormalizationAnchors(cleanedPoints.array()) else null
                val clean = if (secondMap != null) original.reader().use { IndexedText.build(it, temp(), secondMap, true) } else original.reopen()
                clean.use {
                    fun normalized(position: Int) = secondMap?.map(position) ?: position
                    fun mapped(chapter: Int, offset: Int) = normalized(firstMap.map(raw(chapter, offset)))
                    val sections = rawSections.map { section ->
                        val pieces = section.pieces.mapNotNull { piece ->
                            if (piece.literal != null) piece else {
                                val a = normalized(piece.start); val b = normalized(piece.end)
                                val range = if (options.cleanWatermark && !section.chunked) clean.trimmedRange(a, b) else a until b
                                range?.takeIf { !it.isEmpty() }?.let { PreparedTxt.Piece(it.first, it.last + 1) }
                            }
                        }.toMutableList()
                        if (options.cleanWatermark) {
                            while (pieces.firstOrNull()?.literal?.isBlank() == true) pieces.removeAt(0)
                            while (pieces.lastOrNull()?.literal?.isBlank() == true) pieces.removeAt(pieces.lastIndex)
                        }
                        section.copy(title = if (options.mode == SplitMode.PER_FILE) book.title else section.title, pieces = pieces)
                    }
                    val output = PreparedTxt(clean, document.encoding, source.fingerprint,
                        effective.copy(cleanWatermark = false), sections, document.plan)
                    val origins = OutputOrigins(sections)
                    val blocks = List(sections.size) { ArrayList<RichBlock>() }
                    val styles = List(sections.size) { ArrayList<InlineStyle>() }
                    val links = List(sections.size) { ArrayList<LinkSpan>() }
                    rich.forEachIndexed { i, r ->
                        checkpoint()
                        r?.blocks?.forEach { block -> origins.intersections(mapped(i, block.start), mapped(i, block.end)).forEach {
                            blocks[it.chapter] += block.copy(start = it.start, end = it.end)
                        } }
                        r?.spans?.forEach { span -> origins.intersections(mapped(i, span.start), mapped(i, span.end)).forEach {
                            styles[it.chapter] += span.copy(start = it.start, end = it.end)
                        } }
                        r?.links?.forEach { span -> origins.intersections(mapped(i, span.start), mapped(i, span.end)).forEach {
                            links[it.chapter] += span.copy(start = it.start, end = it.end)
                        } }
                    }
                    val hasRich = rich.any { it != null }
                    val staged = ArrayList<String>()
                    val retained = HashSet<String>()
                    val outputNames = ArrayList<String>(sections.size)
                    var unchangedStructure = sections.size == chapters.size
                    var committed = false
                    try {
                        sections.forEachIndexed { i, section ->
                            checkpoint(); progress(.35f + .5f * i / sections.size)
                            val old = chapters.getOrNull(i)
                            val bodyMatches = old != null && section.length == source.lengths[i] && sameBody(output, section, old.fileName)
                            val unchanged = bodyMatches && old!!.title == section.title &&
                                (section.pieces.firstOrNull { it.literal == null }?.start ?: mapped(i, 0)) == mapped(i, 0)
                            unchangedStructure = unchangedStructure && unchanged
                            val metadata = if (unchanged) rich[i] else if (hasRich) {
                                // 样式块之外新增的标题/段落也必须覆盖，防止分页器整章退回纯文本。
                                val complete = ArrayList<RichBlock>(); var cursor = 0
                                fun gap(end: Int) {
                                    val start = cursor; var nonBlank = false
                                    while (cursor < end) {
                                        checkpoint()
                                        val next = minOf(cursor + 8192, end)
                                        if (!nonBlank && output.readRange(section, cursor, next).isNotBlank()) nonBlank = true
                                        cursor = next
                                    }
                                    if (nonBlank) complete += RichBlock(RichKind.BODY, 0, "", start, end)
                                }
                                for (block in blocks[i].sortedBy { it.start }) {
                                    if (block.start < cursor || block.end <= block.start) continue
                                    gap(block.start); complete += block; cursor = block.end
                                }
                                gap(section.length)
                                RichChapter(section.length, complete, styles[i], links[i])
                            } else null
                            val previous = chapters.getOrNull(i)?.fileName
                            if (previous != null &&
                                ((metadata == null && oldPlain[i]) || (metadata != null && metadata == rich[i])) &&
                                bodyMatches && previous !in retained) {
                                retained += previous
                                outputNames += previous
                                return@forEachIndexed
                            }
                            val name = files.newFileName(); staged += name
                            outputNames += name
                            val count = output.reader(section).use { files.write(name, it) }
                            check(count == section.length)
                            metadata?.let { files.writeRich(name, it.encode()) }
                        }
                        db.inTransaction {
                            checkpoint()
                            db.writableDatabase.delete("chapters", "book_id=?", arrayOf(book.id.toString()))
                            var total = 0L
                            sections.forEachIndexed { i, section ->
                                checkpoint()
                                val previous = chapters.getOrNull(i)?.takeIf {
                                    options.mode == SplitMode.SMART && book.sourceType == SourceType.MERGED && it.title == section.title &&
                                        (section.pieces.firstOrNull { piece -> piece.literal == null }?.start ?: mapped(i, 0)) == mapped(i, 0)
                                }
                                check(db.insertChapter(Chapter(bookId = book.id, indexInBook = i, title = section.title,
                                    fileName = outputNames[i], charCount = section.length, sourceName = previous?.sourceName ?: book.title,
                                    volume = previous?.volume ?: section.volume)) > 0)
                                total += section.length
                            }
                            require(total <= Int.MAX_VALUE)
                            db.updateBookStats(book.id, sections.size, total.toInt())
                            oldMarks.forEach { mark ->
                                checkpoint()
                                if (unchangedStructure && mark.chapterIndex in sections.indices &&
                                    mark.startOffset in 0..sections[mark.chapterIndex].length &&
                                    mark.endOffset in mark.startOffset..sections[mark.chapterIndex].length) return@forEach
                                val a = mapped(mark.chapterIndex, mark.startOffset)
                                val b = mapped(mark.chapterIndex, mark.endOffset)
                                val ranges = if (b > a) origins.intersections(a, b) else emptyList()
                                if (ranges.isEmpty()) {
                                    val (chapter, offset) = origins.locate(a)
                                    db.updateMark(mark.copy(chapterIndex = chapter, startOffset = offset, endOffset = offset))
                                } else ranges.forEachIndexed { index, range ->
                                    val moved = mark.copy(chapterIndex = range.chapter, startOffset = range.start, endOffset = range.end)
                                    if (index == 0) db.updateMark(moved) else check(db.insertMark(moved.copy(id = 0)) > 0)
                                }
                            }
                            val (chapter, offset) = if (unchangedStructure && book.lastChapterIndex in sections.indices &&
                                book.lastCharOffset in 0..sections[book.lastChapterIndex].length)
                                book.lastChapterIndex to book.lastCharOffset else origins.locate(mapped(book.lastChapterIndex, book.lastCharOffset))
                            db.updateProgress(book.id, chapter, offset, book.progress, recordRead = false)
                            checkpoint()
                        }
                        committed = true
                        onCommitted()
                        chapters.forEach { if (it.fileName !in retained) files.deleteChapter(it.fileName) }
                        if (options.rememberCorrections && (options.ignoredHeadingLines.isNotEmpty() || options.forcedHeadingLines.isNotEmpty())) runCatching { corrections.save(book.id, source.fingerprint,
                            ChapterCorrections.captureChoices(original.lines, effective.ignoredHeadingLines, effective.forcedHeadingLines)) }
                        progress(1f)
                        return sections.size
                    } finally { if (!committed) staged.forEach { files.deleteChapter(it) } }
                }
            }
        } } finally { temporary.forEach { it.delete() } }
    }
}
