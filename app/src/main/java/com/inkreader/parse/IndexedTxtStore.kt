package com.inkreader.parse

import com.inkreader.data.model.SplitMode
import com.inkreader.data.model.SplitOptions
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.CodingErrorAction
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock

/** A source is always hashed again; stale provider timestamps cannot reuse the wrong chapter plan. */
class IndexedTxtStore(root: File, private val planCache: ChapterPlanCache? = null,
    private val maxEntries: Int = 5, private val maxDiskBytes: Long = 128L * 1024 * 1024,
    private val maxHeapBytes: Long = minOf(24L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 16).coerceAtLeast(2L * 1024 * 1024)) {
    init { require(maxEntries > 0 && maxDiskBytes > 0 && maxHeapBytes > 0) }
    // Each live repository owns a session. A later process/session removes abandoned files,
    // while concurrent repositories never delete each other's open indexes.
    private val directory: File = synchronized(liveSessions) {
        check(root.isDirectory || root.mkdirs())
        val active = liveSessions.values.toSet()
        root.listFiles()?.filter { it.isDirectory && it.name.matches(sessionName) && it !in active }
            ?.forEach { it.deleteRecursively() }
        File(root, "session-${UUID.randomUUID()}").also { check(it.mkdirs()); liveSessions[this] = it }
    }
    companion object {
        private val sessionName = Regex("session-[0-9a-f-]{36}")
        private val liveSessions = java.util.WeakHashMap<IndexedTxtStore, File>()
    }
    private data class Key(val fingerprint: String, val encodingOverride: String)
    private data class Entry(val index: IndexedText, val encoding: CharsetDetector.Result,
        val options: SplitOptions, val sections: List<PreparedTxt.Section>, val plan: ChapterPlan,
        val diskBytes: Long, val modified: Long, val heapBytes: Long)
    private val gate = ReentrantLock()
    private val cached = LinkedHashMap<Key, Entry>(8, .75f, true)
    var cacheHits: Int = 0; private set
    private fun planning(options: SplitOptions) = options.copy(rememberCorrections = false, useSavedCorrections = false, sourceFingerprint = "")
    private fun snapshot(options: SplitOptions) = options.copy(ignoredHeadingLines = options.ignoredHeadingLines.toSet(),
        forcedHeadingLines = options.forcedHeadingLines.toSet(), reconstructedHeadingOrdinals = options.reconstructedHeadingOrdinals.toSet(),
        reconstructedVolumes = options.reconstructedVolumes.toMap())
    private fun valid(entry: Entry) = entry.index.file.isFile && entry.index.file.length() == entry.diskBytes &&
        entry.diskBytes == entry.index.length * 2L && entry.index.file.lastModified() == entry.modified
    private fun remove(key: Key) { cached.remove(key)?.index?.file?.delete() }
    private fun lookup(key: Key): Entry? = cached[key]?.let { if (valid(it)) it else { remove(key); null } }
    private fun cacheEntry(index: IndexedText, encoding: CharsetDetector.Result, options: SplitOptions, document: PreparedTxt): Entry {
        val plan = document.plan
        val points = plan.headings.size.toLong() + plan.reviewLines.size + plan.doubtLines.size + plan.modelLines.size + plan.omittedHeadingLines.size
        val labels = plan.decisions.sumOf { it.title.length.toLong() * 2 + 192 } + plan.gaps.sumOf { (it.after.length + it.before.length) * 2L + it.missing.size * 32L + 96 }
        val sections = document.sections
        val sectionBytes = sections.sumOf { it.title.length * 2L + it.volume.length * 2L + 128 + it.pieces.sumOf { piece -> 48L + (piece.literal?.length ?: 0) * 2L } }
        val choices = (options.ignoredHeadingLines.size.toLong() + options.forcedHeadingLines.size + options.reconstructedHeadingOrdinals.size) * 64 +
            options.reconstructedVolumes.values.sumOf { 64L + it.length * 2L } + plan.headingVolumes.values.sumOf { 64L + it.length * 2L }
        return Entry(index, encoding, options, sections.toList(), plan, index.file.length(), index.file.lastModified(),
            index.starts.size * 12L + points * 32 + labels + sectionBytes + choices + options.customPattern.length * 2L + 1024)
    }
    private fun remember(key: Key, value: Entry): Boolean {
        if (value.diskBytes > maxDiskBytes || value.heapBytes > maxHeapBytes) return false
        cached.remove(key)?.takeIf { it.index.file != value.index.file }?.index?.file?.delete()
        cached[key] = value
        while (cached.size > maxEntries || cached.values.sumOf { it.diskBytes } > maxDiskBytes || cached.values.sumOf { it.heapBytes } > maxHeapBytes)
            remove(cached.keys.first())
        return key in cached
    }
    private fun <T> reuse(key: Key, entry: Entry, options: SplitOptions, block: (PreparedTxt) -> T): T {
        val same = planning(entry.options) == planning(options)
        val reopened = entry.index.reopen()
        val document = try { PreparedTxt(reopened, entry.encoding, key.fingerprint, options,
            if (same) entry.sections else null, if (same) entry.plan else null, planCache) }
            catch (error: Throwable) { reopened.close(); throw error }
        return document.use {
            val result = block(document)
            remember(key, cacheEntry(entry.index, entry.encoding, options, document))
            result
        }
    }

    /** 校对会话内部只读取已验证快照；实际导入仍重新核验完整源字节。 */
    fun <T> withSnapshot(fingerprint: String, options: SplitOptions, block: (PreparedTxt) -> T): T? {
        gate.lockInterruptibly()
        try {
            val selected = snapshot(options)
            val key = Key(fingerprint, selected.textEncoding)
            val entry = lookup(key) ?: return null
            return reuse(key, entry, selected, block)
        } finally { gate.unlock() }
    }

    fun <T> withDocument(name: String, options: SplitOptions, open: () -> InputStream, block: (PreparedTxt) -> T): T? {
        if (!name.endsWith(".txt", true)) return null
        gate.lockInterruptibly()
        try {
            val selected = snapshot(options)
            check(directory.isDirectory || directory.mkdirs())
            val raw = File(directory, "raw-${UUID.randomUUID()}")
            var normalized: File? = null
            try {
                val sample = ByteArrayOutputStream(65536)
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                open().use { input -> raw.outputStream().buffered().use { output ->
                    val buffer = ByteArray(32768)
                    while (true) {
                        ParseCancellation.checkpoint()
                        val count = input.read(buffer); if (count < 0) break
                        size += count
                        if (size > 200L * 1024 * 1024) throw ParseException(ParseErrorCode.TOO_LARGE)
                        if (sample.size() < 65536) sample.write(buffer, 0, minOf(count, 65536 - sample.size()))
                        digest.update(buffer, 0, count); output.write(buffer, 0, count)
                    }
                } }
                if (size == 0L) throw ParseException(ParseErrorCode.EMPTY)
                val head = sample.toByteArray()
                if (FormatDetector.detect(head.copyOf(minOf(4096, head.size)), name) != DocumentFormat.TXT) {
                    if (selected.sourceFingerprint.isNotEmpty()) throw ParseException(ParseErrorCode.READ_FAILED)
                    return null
                }
                val fingerprint = digest.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) }
                if (selected.sourceFingerprint.isNotEmpty() && selected.sourceFingerprint != fingerprint)
                    throw ParseException(ParseErrorCode.READ_FAILED)
                val key = Key(fingerprint, selected.textEncoding)
                lookup(key)?.let { entry ->
                    cacheHits++
                    return reuse(key, entry, selected, block)
                }
                val validUtf8 = try {
                    java.io.InputStreamReader(raw.inputStream(), Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)).use { reader ->
                        val chars = CharArray(16384)
                        while (reader.read(chars) >= 0) ParseCancellation.checkpoint()
                    }
                    true
                } catch (_: CharacterCodingException) { false }
                val encoding = CharsetDetector.inspect(head, selected.textEncoding, validUtf8)
                normalized = File(directory, "text-${UUID.randomUUID()}")
                val index = raw.inputStream().use { input ->
                    var skip = encoding.bomLength
                    while (skip-- > 0) check(input.read() >= 0)
                    input.reader(encoding.charset).use { IndexedText.build(it, normalized!!) }
                }
                if (index.length == 0) { index.close(); throw ParseException(ParseErrorCode.NO_CONTENT) }
                val document = try { PreparedTxt(index, encoding, fingerprint, selected, planCache = planCache) }
                    catch (error: Throwable) { index.close(); throw error }
                try {
                    val result = block(document)
                    if (remember(key, cacheEntry(index, encoding, selected, document))) normalized = null
                    return result
                } finally { document.close() }
            } finally { raw.delete(); normalized?.delete() }
        } finally { gate.unlock() }
    }
}
