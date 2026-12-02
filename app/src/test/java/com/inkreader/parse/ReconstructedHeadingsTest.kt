package com.inkreader.parse

import com.inkreader.data.model.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ReconstructedHeadingsTest {
    @Test fun coarseFilenamesAndGeneratedSizeChunksAreNotTreatedAsMetadataHeadings() {
        assertFalse(ReconstructedHeadings.canPreserve(listOf("文件01", "文件02"), false))
        assertFalse(ReconstructedHeadings.canPreserve(listOf("第1节", "第2节"), false))
        assertFalse(ReconstructedHeadings.canPreserve(listOf("第1章 起点", "第2章 归来", "第1节"), false))
        assertTrue(ReconstructedHeadings.canPreserve(listOf("说明", "第000章 起点", "第001章 归来"), false))
        assertTrue(ReconstructedHeadings.canPreserve(listOf("第七幕 起点", "第八幕 归来"), false))
        assertTrue(ReconstructedHeadings.canPreserve(listOf("春", "夏"), true))
    }
    private val titles = listOf("目录", "第000章 起点", "第001章 远方")
    private val bodies = listOf("第000章 起点\n\n第001章 远方", "第000章 起点\n\n正文中的同名引用必须保留。", "归来。")
    private fun source(): Pair<String, Set<Int>> {
        val counter = ReconstructedHeadings.Counter(); val ordinals = HashSet<Int>(); val text = StringBuilder()
        fun append(value: String) { text.append(value); counter.append(value) }
        titles.indices.forEach { i ->
            if (i > 0) append("\n\n")
            ordinals += counter.nextOrdinal; append(titles[i] + "\n\n"); append(bodies[i])
        }
        return text.toString() to ordinals
    }
    @Test fun metadataKeepsContentsPageAndDuplicateBodyHeadingIntact() {
        val (raw, ordinals) = source()
        val parts = ChapterSplitter.split(raw, "正文", SplitOptions(cleanWatermark = false, reconstructedHeadingOrdinals = ordinals))
        assertEquals(titles, parts.map { it.title }); assertEquals(bodies, parts.map { it.content })
    }
    @Test fun indexedAndMemoryNormalizationUseTheSameOrdinals() {
        val raw = "\uFEFF\r\n　\u200B\r\n目录\r\n\r\n第000章 起点\r\n\r\n\u200B\r\n第000章 起点\r\n\r\n正文。"
        val directory = Files.createTempDirectory("structure").toFile()
        try {
            val count = ReconstructedHeadings.Counter(); count.append(raw.substringBeforeLast("第000章 起点"))
            val options = SplitOptions(cleanWatermark = false, reconstructedHeadingOrdinals = setOf(1, count.nextOrdinal))
            val normalized = ChapterSplitter.normalize(raw)
            val memory = ChapterSplitter.plan(normalized.split('\n'), normalized.length, options)
            IndexedText.build(raw.reader(), directory.resolve("text")).use { index ->
                assertEquals(memory.headings, ChapterSplitter.plan(index.lines, index.length, options).headings)
                assertEquals(listOf("目录", "第000章 起点"), memory.headings.map { normalized.split('\n')[it] })
            }
        } finally { directory.deleteRecursively() }
    }
    @Test fun explicitRulesStillReinterpretTheSource() {
        val (raw, ordinals) = source()
        for (mode in listOf(SplitMode.STRICT_CHAP, SplitMode.NUMBERED, SplitMode.FIXED_SIZE, SplitMode.CUSTOM, SplitMode.PER_FILE)) {
            val options = SplitOptions(mode = mode, customPattern = "第", cleanWatermark = false)
            assertEquals(ChapterSplitter.split(raw, "正文", options), ChapterSplitter.split(raw, "正文", options.copy(reconstructedHeadingOrdinals = ordinals)))
        }
    }
    @Test fun manualChoicesOverrideMetadataAndDoNotReuseAnOldPlan() {
        val (raw, ordinals) = source(); val lines = raw.split('\n')
        val options = SplitOptions(cleanWatermark = false, reconstructedHeadingOrdinals = ordinals)
        val cache = ChapterPlanCache()
        val first = cache.plan(lines, raw.length, options) { ChapterPlanCache.fingerprint(raw) }
        val added = lines.indexOf("正文中的同名引用必须保留。") + 1
        val changed = options.copy(ignoredHeadingLines = setOf(first.headings[1] + 1), forcedHeadingLines = setOf(added))
        val second = cache.plan(lines, raw.length, changed) { ChapterPlanCache.fingerprint(raw) }
        assertFalse(first.headings[1] in second.headings); assertTrue(added - 1 in second.headings); assertEquals(0, cache.hits)
    }
    @Test fun trustedLongChaptersAndTrailingVolumeLinesKeepTheirExactBoundaries() {
        val first = "正文。".repeat(50000) + "\n\n第二卷 这仍是正文的末行"
        val raw = "第一章 起点\n\n$first\n\n第二章 归来\n\n归来。"
        val counter = ReconstructedHeadings.Counter(); counter.append("第一章 起点\n\n$first\n\n")
        val options = SplitOptions(cleanWatermark = false, reconstructedHeadingOrdinals = setOf(1, counter.nextOrdinal), reconstructedTrustedStructure = true)
        val memory = ChapterSplitter.split(raw, "正文", options)
        assertEquals(2, memory.size); assertEquals(first, memory[0].content)
        val directory = Files.createTempDirectory("long-structure").toFile()
        try {
            IndexedText.build(raw.reader(), directory.resolve("text")).use { index ->
                PreparedTxt(index, CharsetDetector.Result(Charsets.UTF_8, 0), "test", options).use { document ->
                    assertEquals(memory.map { it.content }, document.sections.map { document.body(it) })
                }
            }
        } finally { directory.deleteRecursively() }
    }
    @Test fun ignoringTheFirstMetadataHeadingMergesItsBodyIntoTheNextChapter() {
        val (raw, ordinals) = source()
        val parts = ChapterSplitter.split(raw, "正文", SplitOptions(cleanWatermark = false,
            reconstructedHeadingOrdinals = ordinals, ignoredHeadingLines = setOf(1)))
        assertEquals(titles.drop(1), parts.map { it.title })
        assertTrue(parts.first().content.startsWith("目录\n\n" + bodies.first()))
    }
    @Test fun reconstructedTextCanDiscoverNewTitlesWithoutRecuttingKnownTitleCopies() {
        val first = "第一章 旅途\n\n" + "人物整理行李继续赶路。".repeat(50) + "\n\n第二章 新的一天\n\n" + "人物在山间停下脚步。".repeat(50)
        val prefix = "第一章 旅途\n\n$first\n\n"
        val raw = prefix + "第三章 归来\n\n" + "人物返回家乡。".repeat(50)
        val counter = ReconstructedHeadings.Counter(); counter.append(prefix)
        val options = SplitOptions(cleanWatermark = false, reconstructedHeadingOrdinals = setOf(1, counter.nextOrdinal))
        val actual = ChapterSplitter.split(raw, "正文", options)
        assertEquals(listOf("第一章 旅途", "第二章 新的一天", "第三章 归来"), actual.map { it.title })
        assertTrue(actual.first().content.startsWith("第一章 旅途\n\n"))
        val trusted = ChapterSplitter.split(raw, "正文", options.copy(reconstructedTrustedStructure = true))
        assertEquals(2, trusted.size); assertTrue(trusted.first().content.contains("第二章 新的一天"))
    }
    @Test fun contentsLabelInsideAnExistingPrefaceDoesNotBecomeANewChapter() {
        val prefix = "说明\n\n书前说明。\n\n目录\n\n第一章 起点\n\n第二章 归来\n\n"
        val counter = ReconstructedHeadings.Counter(); counter.append(prefix)
        val firstOrdinal = counter.nextOrdinal
        val middle = "第一章 起点\n\n" + "这里是完整的故事正文。".repeat(50) + "\n\n"
        counter.append(middle)
        val raw = prefix + middle + "第二章 归来\n\n" + "人物在黄昏回到故乡。".repeat(50)
        val options = SplitOptions(cleanWatermark = false, reconstructedHeadingOrdinals = setOf(1, firstOrdinal, counter.nextOrdinal))
        val automatic = ChapterPlan(listOf(4), emptyList(), emptyList(), 0, false, false)
        val plan = ReconstructedHeadings.plan(raw.split('\n'), options.reconstructedHeadingOrdinals, options, automatic)
        assertFalse(4 in plan.headings)
        val manual = ReconstructedHeadings.plan(raw.split('\n'), options.reconstructedHeadingOrdinals,
            options.copy(forcedHeadingLines = setOf(5)), automatic)
        assertTrue(4 in manual.headings)
        val actual = ChapterSplitter.split(raw, "正文", options)
        assertEquals(listOf("说明", "第一章 起点", "第二章 归来"), actual.map { it.title })
        assertTrue(actual.first().content.contains("目录"))
    }
}
