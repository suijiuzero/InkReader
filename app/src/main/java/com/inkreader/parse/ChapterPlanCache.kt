package com.inkreader.parse

import com.inkreader.data.model.SplitOptions
import java.io.File
import java.security.MessageDigest

/** Bounded, session-local recognition results. Never retains book bodies or trusts timestamps. */
class ChapterPlanCache {
    private data class Key(val digest: String, val characters: Int, val lines: Int,
        val indexedLongLines: Boolean, val options: SplitOptions)
    private val entries = object : LinkedHashMap<Key, ChapterPlan>(4, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, ChapterPlan>?) = size > 2
    }
    var hits: Int = 0; private set

    fun plan(lines: List<String>, characters: Int, options: SplitOptions, fingerprint: () -> String): ChapterPlan {
        // Indexed lines intentionally expose only a bounded prefix of long paragraphs.
        // Share with full-text planning only when every input line is identical.
        val indexedLong = lines is SizedLines && (0 until lines.size).any { lines.characters(it) > 256 }
        val key = Key(fingerprint(), characters, lines.size, indexedLong, options.copy(
            textEncoding = "", cleanWatermark = false, rememberCorrections = false,
            useSavedCorrections = false, sourceFingerprint = "", stripLeadingTitle = false,
            reconstructedFirstTitle = if (options.detectUnnumberedTitles) options.reconstructedFirstTitle else "",
            ignoredHeadingLines = options.ignoredHeadingLines.toSet(), forcedHeadingLines = options.forcedHeadingLines.toSet(),
            reconstructedHeadingOrdinals = options.reconstructedHeadingOrdinals.toSet(),
            reconstructedVolumes = options.reconstructedVolumes.toMap()))
        synchronized(entries) { entries[key]?.let { hits++; return it } }
        val result = if (options.mode == com.inkreader.data.model.SplitMode.SMART && options.reconstructedHeadingOrdinals.isNotEmpty() &&
            !options.reconstructedTrustedStructure) {
            val automatic = plan(lines, characters, options.copy(reconstructedHeadingOrdinals = emptySet(), reconstructedTrustedStructure = false)) { key.digest }
            ReconstructedHeadings.plan(lines, options.reconstructedHeadingOrdinals, options, automatic)
        } else ChapterSplitter.plan(lines, characters, options)
        val points = result.headings.size + result.decisions.size + result.reviewLines.size +
            result.doubtLines.size + result.modelLines.size + result.omittedHeadingLines.size +
            result.gaps.sumOf { it.missing.size + 1 }
        val labels = result.headingVolumes.values.sumOf { it.length } + result.decisions.sumOf { it.title.length } + result.gaps.sumOf { it.after.length + it.before.length }
        if (points <= 25000 && labels <= 200000 && options.customPattern.length <= 4096)
            synchronized(entries) { entries[key] = result }
        return result
    }

    companion object {
        private fun hex(digest: MessageDigest): String = buildString(64) {
            val digits = "0123456789abcdef"
            for (byte in digest.digest()) { val n = byte.toInt() and 255; append(digits[n ushr 4]); append(digits[n and 15]) }
        }
        /** IndexedText is normalized UTF-16LE without a BOM. */
        fun fingerprint(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(32768)
                while (true) { ParseCancellation.checkpoint(); val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
            }
            return hex(digest)
        }
        fun fingerprint(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256"); val buffer = ByteArray(32768)
            var position = 0
            while (position < text.length) {
                ParseCancellation.checkpoint()
                val count = minOf(buffer.size / 2, text.length - position)
                for (i in 0 until count) { val c = text[position + i].code; buffer[i * 2] = c.toByte(); buffer[i * 2 + 1] = (c ushr 8).toByte() }
                digest.update(buffer, 0, count * 2); position += count
            }
            return hex(digest)
        }
    }
}
