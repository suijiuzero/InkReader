package com.inkreader.parse

import com.inkreader.data.model.SplitOptions
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class JointChapterRecognitionTest {
    private val body = "人物沿着河岸继续前行，原始段落和全部叙述保持完整。".repeat(60)
    private fun indexed(raw: String, name: String, options: SplitOptions = SplitOptions(cleanWatermark = false),
        check: (PreparedTxt, List<PreparedTxt.Section>) -> Unit) {
        val dir = Files.createTempDirectory("joint-recognition").toFile()
        try {
            val index = IndexedText.build(raw.reader(), dir.resolve("index"))
            PreparedTxt(index, CharsetDetector.inspect(raw.toByteArray()), "test", options).use { check(it, it.entrySections(name)) }
        } finally { dir.deleteRecursively() }
    }
    @Test fun volumeAndRangeFilesRetainWeakInnerChaptersAndVolumeNames() {
        val titles = listOf("一", "二", "三")
        val raw = titles.joinToString("\n\n") { "$it\n\n$body" }
        for (file in listOf("第一卷.txt", "Series 第二卷.txt", "Volume 1.txt", "上卷.txt", "第1-3章.txt")) {
            assertTrue(file, FileChapterHints.keepInnerChapters(ChapterSplitter.titleFromFileName(file), titles))
            indexed(raw, file) { doc, sections ->
                assertEquals(file, titles, sections.map { it.title })
                assertEquals(List(3) { body }, sections.map(doc::body))
                val volume = FileChapterHints.volumeTitle(ChapterSplitter.titleFromFileName(file))
                if (volume != null) assertEquals(List(3) { volume }, sections.map { it.volume })
                assertEquals(sections, doc.units(file))
            }
        }
    }
    @Test fun explicitChapterFilenameUsesSameBoundariesForSingleAndMergedImports() {
        val raw = "一\n\n$body\n\n二\n\n$body"
        for (file in listOf("第3章 归来.txt", "#3 Return.txt", "后日谈2.txt")) indexed(raw, file) { doc, sections ->
            assertEquals(1, sections.size)
            assertEquals(ChapterSplitter.titleFromFileName(file), sections.single().title)
            assertEquals(ChapterSplitter.normalize(raw), doc.normalizedReader(sections.single()).use { it.readText() })
            assertEquals(sections, doc.units(file))
            val review = RecognitionBrowser.page(doc, "", 0, false, file)
            assertEquals(1, review.chapters)
            assertTrue(review.rows.none { it.selected })
        }
    }
    @Test fun continuedBookPartsNeedStrongBodyEvidenceWhileAfterwordsKeepTheirSmallSections() {
        val titles = listOf("一", "二", "三")
        assertTrue(FileChapterHints.keepInnerChapters("Story2", titles, listOf(5000, 5000, 5000)))
        assertFalse(FileChapterHints.keepInnerChapters("Story2", titles, listOf(100, 100, 100)))
        assertFalse(FileChapterHints.keepInnerChapters("Story2", listOf("一", "三", "四"), listOf(5000, 5000, 5000)))
        assertFalse(FileChapterHints.keepInnerChapters("后日谈2", titles, listOf(5000, 5000, 5000)))
    }
    @Test fun siblingFamiliesAndUpperMiddleLowerVolumesDoNotInterleaveCounters() {
        assertEquals(listOf(listOf(3), listOf(1), listOf(2)), FileChapterHints.numbers(listOf("下卷", "上卷", "中卷")))
        assertEquals(listOf(listOf(0, 2), listOf(1, 2), listOf(0, 1), listOf(1, 1)),
            FileChapterHints.numbers(listOf("StoryB2", "StoryA2", "StoryB", "StoryA")))
        assertNull(FileChapterHints.numbers(listOf("Series", "Series2024", "Series2025"))[0])
    }
    @Test fun userConfirmedWeakBoundariesOverrideFilenameHints() {
        val raw = "一\n\n$body\n\n二\n\n$body"
        val lines = raw.lines(); val forced = setOf(1, lines.indexOf("二") + 1)
        indexed(raw, "后日谈.txt", SplitOptions(cleanWatermark = false, forcedHeadingLines = forced)) { _, sections ->
            assertEquals(listOf("一", "二"), sections.map { it.title })
        }
    }
    @Test fun longDecoratedChapterTitlesUseCoherentSequencesAndKeepAllBodies() {
        val titles = (1..3).map { "#%03d ".format(it) + "这是足够长且完整的章节题名，用来验证识别不再被旧有的短标题上限截断" }
        val raw = titles.joinToString("\n\n") { "$it\n\n$body" }
        assertEquals(titles, ChapterSplitter.split(raw).map { it.title })
        indexed(raw, "collection.txt") { doc, sections ->
            assertEquals(titles, sections.map { it.title })
            assertEquals(List(3) { body }, sections.map(doc::body))
        }
        val fenced = "```\n\n$raw\n\n```"
        assertTrue(ChapterSplitter.plan(fenced.lines(), fenced.length, SplitOptions()).headings.isEmpty())
        val sparse = raw.replace("#002", "#019")
        assertFalse(ChapterSplitter.plan(sparse.lines(), sparse.length, SplitOptions()).headings.size == 3)
    }
    @Test fun reconstructionPreservesCustomAndEmptyVolumesAndForcedTitlesInheritTheirSourceVolume() {
        val first = "第一章 开始\n\n$body\n\n插入标题\n\n$body\n\n"
        val raw = first + "第二章 归来\n\n$body"
        val counter = ReconstructedHeadings.Counter(); counter.append(first)
        val forced = raw.lines().indexOf("插入标题") + 1
        val options = SplitOptions(cleanWatermark = false, reconstructedHeadingOrdinals = setOf(1, counter.nextOrdinal),
            reconstructedTrustedStructure = true, reconstructedVolumes = mapOf(1 to "手动卷名", counter.nextOrdinal to ""),
            forcedHeadingLines = setOf(forced))
        val parts = ChapterSplitter.split(raw, options = options)
        assertEquals(listOf("第一章 开始", "插入标题", "第二章 归来"), parts.map { it.title })
        assertEquals(listOf("手动卷名", "手动卷名", ""), parts.map { it.volume })
        indexed(raw, "source.txt", options) { _, sections -> assertEquals(parts.map { it.volume }, sections.map { it.volume }) }
    }
}
