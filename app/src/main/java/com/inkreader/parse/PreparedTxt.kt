package com.inkreader.parse

import com.inkreader.data.model.SplitMode
import com.inkreader.data.model.SplitOptions
import java.io.Closeable
import java.io.Reader

/** Chapter bodies are ranges, not retained Strings. Consumers materialize at most one bounded chapter. */
class PreparedTxt(val text: IndexedText, val encoding: CharsetDetector.Result, val fingerprint: String,
    val options: SplitOptions, existing: List<Section>? = null, previousPlan: ChapterPlan? = null,
    planCache: ChapterPlanCache? = null) : Closeable {
    data class Piece(val start: Int, val end: Int, val literal: String? = null) {
        val length get() = literal?.length ?: end - start
    }
    data class Section(val title: String, val pieces: List<Piece>, val volume: String = "", val chunked: Boolean = false,
        val children: List<Section>? = null, val includeHeadings: Boolean = false) {
        val length: Int get() = children?.let { entries -> entries.sumOf { it.length + if (includeHeadings && !ChapterSplitter.isFallbackSectionTitle(it.title)) it.title.length + 2 else 0 } +
            ((entries.size - 1).coerceAtLeast(0)) * 2 } ?: pieces.sumOf { it.length }
    }
    val plan: ChapterPlan = previousPlan ?: if (options.mode in listOf(SplitMode.PER_FILE, SplitMode.FIXED_SIZE))
        ChapterPlan(emptyList(), emptyList(), emptyList(), 0, false, false)
        else planCache?.plan(text.lines, text.length, options) { ChapterPlanCache.fingerprint(text.file) }
            ?: ChapterSplitter.plan(text.lines, text.length, options)
    val title: String? = TxtParser.detectTitle(text.lines.asSequence())
    val sections: List<Section> by lazy {
        val all = existing ?: assemble()
        val first = all.firstOrNull()
        if (!options.stripLeadingTitle || existing != null || first == null || title == null || first.length - title.length >= 60) all
        else {
            val content = readPieces(first.pieces, 0, first.length).trim()
            if (!content.startsWith(title)) all
            else {
                val rest = content.removePrefix(title).trim()
                if (rest.isEmpty()) all.drop(1).ifEmpty { all }
                else listOf(first.copy(pieces = listOf(literal(rest)))) + all.drop(1)
            }
        }
    }
    val analysis get() = ChapterAnalysis(emptyList(), plan.decisions, plan.gaps, plan.skippedTocEntries,
        plan.headings.isEmpty() && options.mode != SplitMode.PER_FILE || sections.any { ChapterSplitter.isFallbackSectionTitle(it.title) }, plan.truncated)

    fun analysisFor(entries: List<Section>): ChapterAnalysis {
        val original = analysis
        if (entries.size == sections.size && entries.indices.all { entries[it].title == sections[it].title }) return original
        val titles = entries.mapTo(HashSet()) { it.title }
        return original.copy(
            decisions = original.decisions.map { it.copy(accepted = it.accepted && it.title in titles) },
            gaps = original.gaps.filter { it.after in titles && it.before in titles },
            usedSizeFallback = entries.any { it.chunked && ChapterSplitter.isFallbackSectionTitle(it.title) })
    }

    fun reader(section: Section): Reader {
        if (section.children != null) {
            val sources = buildList<() -> Reader> {
                section.children.forEachIndexed { i, child ->
                    if (i > 0) add { java.io.StringReader("\n\n") }
                    if (section.includeHeadings && child.title.isNotBlank() && !ChapterSplitter.isFallbackSectionTitle(child.title))
                        add { java.io.StringReader(child.title + "\n\n") }
                    add { reader(child) }
                }
            }.iterator()
            return object : Reader() {
                var active: Reader? = null
                override fun read(buffer: CharArray, offset: Int, count: Int): Int {
                    if (count == 0) return 0
                    while (true) {
                        ParseCancellation.checkpoint()
                        if (active == null) { if (!sources.hasNext()) return -1; active = sources.next()() }
                        val n = active!!.read(buffer, offset, count); if (n >= 0) return n
                        active!!.close(); active = null
                    }
                }
                override fun close() { active?.close(); active = null }
            }
        }
        if (!options.cleanWatermark) return rawReader(section)
        if (section.length <= 120000) {
            val raw = rawReader(section).use { it.readText() }
            return java.io.StringReader(cleanShortBody(section, raw))
        }
        // Keep the section's own ranges and literal separators. Rebuilding ranges
        // from the entire index duplicates other chapters when boundaries are preserved.
        val kept = ArrayList<Piece>()
        for (piece in section.pieces) {
            if (piece.literal != null) { kept += piece; continue }
            var cursor = piece.start
            var low = 0; var high = watermarkCuts.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (watermarkCuts[mid].second <= cursor) low = mid + 1 else high = mid
            }
            for (i in low until watermarkCuts.size) {
                val (start, end) = watermarkCuts[i]
                if (start >= piece.end) break
                if (start > cursor) kept += Piece(cursor, start)
                cursor = maxOf(cursor, end).coerceAtMost(piece.end)
            }
            if (cursor < piece.end) kept += Piece(cursor, piece.end)
        }
        return object : Reader() {
            val source = rawReader(section.copy(pieces = kept)).buffered()
            var started = false; var pending = 0; var held = -1
            override fun read(buffer: CharArray, offset: Int, count: Int): Int {
                var written = 0
                while (written < count) {
                    if (held >= 0) {
                        if (pending > 0) { buffer[offset + written++] = '\n'; pending--; continue }
                        buffer[offset + written++] = held.toChar(); held = -1; continue
                    }
                    val value = source.read(); if (value < 0) return if (written == 0) -1 else written
                    val c = value.toChar()
                    if (!started && c.isWhitespace()) continue
                    if (c == '\n') { pending = minOf(2, pending + 1); continue }
                    started = true; held = value
                }
                return written
            }
            override fun close() = source.close()
        }
    }
    private val watermarkCuts by lazy {
        text.starts.indices.mapNotNull { i ->
            ParseCancellation.checkpoint()
            val length = text.ends[i] - text.starts[i]
            if (length in 1..90 && ChapterSplitter.cleanBodyWatermarks(text.lines[i]).isEmpty())
                text.starts[i] to minOf(text.ends[i] + 1, text.length) else null
        }
    }
    private fun rawReader(section: Section): Reader = object : Reader() {
        var pieceIndex = 0; var offset = 0
        override fun read(buffer: CharArray, start: Int, count: Int): Int {
            if (count == 0) return 0
            while (pieceIndex < section.pieces.size) {
                val piece = section.pieces[pieceIndex]
                if (offset == piece.length) { pieceIndex++; offset = 0; continue }
                val n = minOf(count, piece.length - offset)
                if (piece.literal != null) piece.literal.toCharArray(buffer, start, offset, offset + n)
                else text.readInto(piece.start + offset, piece.start + offset + n, buffer, start)
                offset += n
                return n
            }
            return -1
        }
        override fun close() = Unit
    }
    private fun cleanShortBody(section: Section, raw: String): String {
        if (!options.cleanWatermark) return raw
        val clean = ChapterSplitter.cleanBodyWatermarks(raw)
        // Size splitting preserves boundary newlines when no watermark was removed.
        return if (section.chunked && clean == raw.trim()) raw else clean
    }
    fun body(section: Section): String {
        if (section.children != null || section.length > 120000) return reader(section).use { it.readText() }
        // Materialize a bounded leaf once. Going through StringReader.readText() here
        // used to copy the already-cleaned body and allocate another set of buffers.
        val raw = if (section.pieces.size == 1) section.pieces.single().let { it.literal ?: text.read(it.start, it.end) }
        else {
            val chars = CharArray(section.length); var position = 0
            for (piece in section.pieces) {
                ParseCancellation.checkpoint()
                if (piece.literal != null) piece.literal.toCharArray(chars, position, 0, piece.literal.length)
                else text.readInto(piece.start, piece.end, chars, position)
                position += piece.length
            }
            String(chars)
        }
        return cleanShortBody(section, raw)
    }
    fun readRange(section: Section, start: Int, end: Int): String {
        require(start >= 0 && end >= start && end <= section.length && end - start <= 120000)
        return readPieces(section.pieces, start, end)
    }
    /** 合并/追加仍按原语义每个文件判断分章；正文用读取器拼接，不拼整本字符串。 */
    fun entrySections(fileName: String): List<Section> =
        if (options.mode == SplitMode.SMART && FileChapterHints.hasFileStructure(ChapterSplitter.titleFromFileName(fileName))) units(fileName)
        else sections

    fun units(fileName: String): List<Section> {
        val fileTitle = ChapterSplitter.titleFromFileName(fileName)
        if (options.mode == SplitMode.PER_FILE) return sections.map { it.copy(title = if (options.cleanWatermark) ChapterSplitter.cleanChapterTitle(fileTitle) else fileTitle) }
        if (options.mode != SplitMode.SMART || options.forcedHeadingLines.isNotEmpty() ||
            FileChapterHints.keepInnerChapters(fileTitle, sections.map { it.title }, sections.map { it.length })) {
            val volume = if (options.mode == SplitMode.SMART) FileChapterHints.volumeTitle(fileTitle) else null
            return if (volume != null && sections.size > 1) sections.map { it.copy(volume = it.volume.ifBlank { volume }) } else sections
        }
        val only = sections.firstOrNull() ?: return emptyList()
        val title = FileChapterHints.mergedTitle(fileTitle, only.title)
        // Size-only fallback chunks are ranges of one source, not separate paragraphs.
        // Read the original indexed range rather than injecting separators at artificial cuts.
        if (sections.size > 1 && plan.headings.isEmpty()) return listOf(Section(
            if (options.cleanWatermark) ChapterSplitter.cleanChapterTitle(fileTitle) else fileTitle,
            listOf(Piece(0, text.length)), only.volume))
        return listOf(Section(if (options.cleanWatermark) ChapterSplitter.cleanChapterTitle(title) else title,
            if (sections.size == 1) only.pieces else emptyList(), only.volume,
            children = if (sections.size > 1) sections else null, includeHeadings = sections.size > 1))
    }
    fun normalizedReader(section: Section): Reader {
        if (section.length <= 120000) return java.io.StringReader(ChapterSplitter.normalize(body(section)))
        val file = java.io.File.createTempFile("body-", ".index", text.file.parentFile)
        val index = try { reader(section).use { IndexedText.build(it, file) } } catch (t: Throwable) { file.delete(); throw t }
        return object : Reader() {
            var position = 0
            override fun read(buffer: CharArray, offset: Int, count: Int): Int {
                if (count == 0) return 0
                val n = minOf(count, index.length - position); if (n <= 0) return -1
                index.readInto(position, position + n, buffer, offset); position += n; return n
            }
            override fun close() { index.close(); file.delete() }
        }
    }
    private fun literal(value: String) = Piece(0, 0, value)
    private fun range(first: Int, end: Int): Piece? = text.trimmedLines(first, end)?.let { Piece(it.first, it.last + 1) }
    private fun joined(parts: List<Piece>, separator: String = "\n\n"): List<Piece> = buildList {
        parts.filter { it.length > 0 }.forEach { if (isNotEmpty()) add(literal(separator)); add(it) }
    }
    private val duplicateHeaderCuts by lazy {
        plan.omittedHeadingLines.sorted().map { index ->
            val following = index + if (index < text.lines.lastIndex && text.lines[index + 1].isBlank()) 2 else 1
            text.starts[index] to (text.starts.getOrNull(following) ?: text.ends[index])
        }
    }
    private fun omitDuplicateHeaders(pieces: List<Piece>): List<Piece> {
        if (plan.omittedHeadingLines.isEmpty()) return pieces
        val cuts = duplicateHeaderCuts
        val kept = ArrayList<Piece>()
        for (piece in pieces) {
            if (piece.literal != null) { kept += piece; continue }
            var cursor = piece.start
            var low = 0; var high = cuts.size
            while (low < high) { val mid = (low + high) ushr 1
                if (cuts[mid].second <= cursor) low = mid + 1 else high = mid }
            for (index in low until cuts.size) {
                val (start, end) = cuts[index]
                if (end <= cursor) continue
                if (start >= piece.end) break
                if (start > cursor) kept += Piece(cursor, start)
                cursor = maxOf(cursor, end).coerceAtMost(piece.end)
            }
            if (cursor < piece.end) kept += Piece(cursor, piece.end)
        }
        while (kept.isNotEmpty()) {
            val first = kept.first()
            if (first.literal != null) { if (first.literal.isBlank()) kept.removeAt(0) else break }
            else { val bounds = text.trimmedRange(first.start, first.end)
                if (bounds == null) kept.removeAt(0) else { kept[0] = Piece(bounds.first, first.end); break } }
        }
        while (kept.isNotEmpty()) {
            val last = kept.last()
            if (last.literal != null) { if (last.literal.isBlank()) kept.removeAt(kept.lastIndex) else break }
            else { val bounds = text.trimmedRange(last.start, last.end)
                if (bounds == null) kept.removeAt(kept.lastIndex) else { kept[kept.lastIndex] = Piece(last.start, bounds.last + 1); break } }
        }
        return kept
    }
    private fun assemble(): List<Section> {
        val preserveBoundaries = options.mode == SplitMode.SMART && options.reconstructedHeadingOrdinals.isNotEmpty()
        if (text.length == 0) return emptyList()
        if (options.mode == SplitMode.PER_FILE) return listOf(Section("正文", listOf(Piece(0, text.length))))
        if (options.mode == SplitMode.FIXED_SIZE || plan.headings.isEmpty())
            return chunks(Section("正文", listOf(Piece(0, text.length))), if (options.mode == SplitMode.FIXED_SIZE) options.fixedChunkChars.coerceIn(2000, 50000) else 18000, false)
        val result = ArrayList<Section>()
        val head = range(0, plan.headings.first())
        var volume = ""
        for (i in 0 until plan.headings.first()) ChapterSplitter.extractVolumeTitle(text.lines[i])?.let { volume = it }
        if (head != null && head.length >= 200 && !plan.mergeLeadingBody) {
            val first = text.lines.firstOrNull { it.isNotBlank() }.orEmpty().trim()
            result += Section(first.takeIf { it.length <= 20 } ?: "前言", omitDuplicateHeaders(listOf(head)), volume)
        }
        var carry = emptyList<Piece>()
        // 分卷：章号从 1 重新开始即换卷（有些书没有卷标题，只有「第N部完」这类标记）
        val volumeLabels = ChapterSplitter.volumeLabelsFor(text.lines.size, plan.headings) { text.lines[it] }
        val useRestartLabels = volumeLabels.any { it.isNotEmpty() }
        for ((position, start) in plan.headings.withIndex()) {
            ParseCancellation.checkpoint()
            val end = plan.headings.getOrNull(position + 1) ?: text.lines.size
            var stop = end
            val peeled = ArrayList<Int>()
            if (position < plan.headings.lastIndex && !preserveBoundaries) {
                while (stop > start + 1) {
                    val value = text.lines[stop - 1].trim()
                    if (value.isBlank()) { stop--; continue }
                    if (ChapterSplitter.extractVolumeTitle(value) == null) break
                    peeled.add(0, --stop)
                }
                if (peeled.isEmpty() || stop == start + 1) { stop = end; peeled.clear() }
            }
            val rawTitle = text.lines[start].trim()
            if (useRestartLabels) {
                volume = volumeLabels[position]
            } else {
                ChapterSplitter.extractVolumeTitle(rawTitle)?.let { volume = it }
                carry.forEach { ChapterSplitter.extractVolumeTitle(text.read(it.start, it.end))?.let { value -> volume = value } }
            }
            val pieces = ArrayList<Piece>()
            if (position == 0 && head != null && (head.length < 200 || plan.mergeLeadingBody)) pieces += head
            if (carry.isNotEmpty()) {
                if (pieces.isNotEmpty()) pieces += literal("\n\n")
                pieces += joined(carry, "\n")
            }
            range(start + 1, stop)?.let { bodyRange ->
                // A leading preface/volume is joined after the body is trimmed, as in
                // assembleParts. Removing a repeated header after joining left its
                // following blank line inside the concatenation and shifted offsets.
                val body = if (pieces.isEmpty()) listOf(bodyRange) else omitDuplicateHeaders(listOf(bodyRange))
                if (body.isNotEmpty()) {
                    if (pieces.isNotEmpty()) pieces += literal("\n\n")
                    pieces += body
                }
            }
            val section = Section(if (options.cleanWatermark) ChapterSplitter.cleanChapterTitle(rawTitle) else rawTitle, omitDuplicateHeaders(pieces), plan.headingVolumes[start] ?: volume)
            result += if (preserveBoundaries) listOf(section) else chunks(section, ChapterSplitter.MAX_CHAPTER_CHARS, true)
            carry = peeled.map { Piece(text.starts[it], text.ends[it]) }
        }
        return result
    }
    private fun chunks(section: Section, size: Int, named: Boolean): List<Section> {
        if (section.length <= size) return listOf(section)
        val result = ArrayList<Section>(); var position = 0
        while (position < section.length) {
            ParseCancellation.checkpoint()
            val hard = minOf(position + size, section.length)
            val window = readPieces(section.pieces, position, minOf(hard + 1, section.length))
            var count = hard - position
            if (hard < section.length) {
                val paragraph = window.lastIndexOf("\n\n", count - 1)
                val line = window.lastIndexOf('\n', count - 1)
                count = when { paragraph >= size / 2 -> minOf(paragraph + 2, count); line >= size / 2 -> line + 1; else -> count }
                if (count > 0 && Character.isHighSurrogate(window[count - 1]) && Character.isLowSurrogate(window[count])) count--
            }
            val title = if (named) if (result.isEmpty()) section.title else "${section.title}（${result.size + 1}）" else "第 ${result.size + 1} 节"
            result += Section(title, slicePieces(section.pieces, position, position + count), section.volume, chunked = true)
            position += count
        }
        return result
    }
    private fun slicePieces(pieces: List<Piece>, start: Int, end: Int): List<Piece> {
        var cursor = 0
        return pieces.mapNotNull { piece ->
            val a = maxOf(start - cursor, 0); val b = minOf(end - cursor, piece.length); cursor += piece.length
            if (b <= a) null else if (piece.literal != null) literal(piece.literal.substring(a, b)) else Piece(piece.start + a, piece.start + b)
        }
    }
    private fun readPieces(pieces: List<Piece>, start: Int, end: Int) = slicePieces(pieces, start, end).joinToString("") { it.literal ?: text.read(it.start, it.end) }
    override fun close() = text.close()
}
