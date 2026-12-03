package com.inkreader.parse

import com.inkreader.data.model.SplitOptions
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ZeroChapterHeadingsTest {
    private val body = "正文独立标记，完整保留每段叙述和原文顺序。".repeat(24)
    private fun both(raw: String, expected: List<String>, options: SplitOptions = SplitOptions(cleanWatermark = false)) {
        val parts = ChapterSplitter.split(raw, options = options)
        assertEquals(expected, parts.map { it.title })
        assertTrue(parts.none { it.content.isBlank() })
        val dir = Files.createTempDirectory("zero-headings").toFile()
        try {
            val index = IndexedText.build(raw.reader(), dir.resolve("index"))
            PreparedTxt(index, CharsetDetector.inspect(raw.toByteArray()), "zero", options).use { doc ->
                assertEquals(expected, doc.sections.map { it.title })
                assertEquals(parts.map { it.content }, doc.sections.map(doc::body))
            }
        } finally { dir.deleteRecursively() }
    }
    @Test fun zeroBasedRepeatedHeadersCollapseAsOtherNumberedHeadersDo() {
        for (heads in listOf(listOf("第000章 初始", "第001章 启程", "第002章 归来"),
            listOf("第零章 初始", "第一章 启程", "第二章 归来"),
            listOf("第０００章 初始", "第００１章 启程", "第００２章 归来"),
            listOf("Chapter ٠ Opening", "Chapter ١ Departure", "Chapter ٢ Return"),
            listOf("Chapter 0 Opening", "Chapter 1 Departure", "Chapter 2 Return"))) {
            val raw = heads.joinToString("\n\n") { "$it\n\n$it\n\n$body" }
            both(raw, heads)
        }
    }
    @Test fun zeroBasedContentsWithPageNumbersDoNotBecomeExtraChapters() {
        val heads = (0..4).map { "第%03d章 章节题名".format(it) }
        val toc = "目录\n" + heads.mapIndexed { i, h -> "$h …… ${i + 1}" }.joinToString("\n")
        both(toc + "\n\n" + heads.joinToString("\n\n") { "$it\n\n$body" }, heads)
    }
    @Test fun zeroBasedHeadingOnlyContentsRecognizedWhileExplicitChoicesAndNarrativeStay() {
        val heads = (0..4).map { "第%03d章 章节题名".format(it) }
        val raw = "目录\n" + heads.joinToString("\n")
        val plan = ChapterSplitter.plan(raw.lines(), raw.length, SplitOptions())
        assertEquals(5, plan.skippedTocEntries)
        assertTrue(plan.headings.isEmpty())
        val lines = listOf(heads[0], "", heads[0], "", body)
        val protected = DuplicateChapterHeadings.resolve(lines, listOf(0, 2), SplitOptions(forcedHeadingLines = setOf(1, 3)))
        assertEquals(listOf(0, 2), protected.headings)
        assertTrue(protected.omitted.isEmpty())
    }
    @Test fun gluedZeroHeadingStaysInBodyWithoutCreatingAnExtraChapter() {
        val glued = "第000章 起点他翻过山间的小路，终于看见了远处的灯光"
        val raw = "第000章 起点\n$glued\n$body\n\n第001章 归来\n$body"
        both(raw, listOf("第000章 起点", "第001章 归来"))
        assertTrue(ChapterSplitter.split(raw).first().content.contains(glued))
    }

    @Test fun contentsAndRepeatedZeroHeadersKeepTheSameBodyAcrossBothPaths() {
        for (first in listOf(0, 1)) {
            val heads = (first..first + 4).map { "第%03d章 章节题名".format(java.util.Locale.ROOT, it) }
            val contents = "目录\n" + heads.mapIndexed { i, h -> "$h …… ${i + 1}" }.joinToString("\n")
            val bodies = heads.indices.map { "ZERO_BODY_$it\n\n$body" }
            val raw = contents + "\n\n" + heads.indices.joinToString("\n\n") { "${heads[it]}\n\n${heads[it]}\n\n${bodies[it]}" }
            val expected = bodies.mapIndexed { i, b -> if (i == 0) "$contents\n\n$b" else b }
            assertEquals(expected, ChapterSplitter.split(raw).map { it.content })
            both(raw, heads)
        }
    }

    @Test fun strictResplitRetainsOuterHeadingAndDoesNotSplitItsEmbeddedContents() {
        for (first in listOf(0, 1)) {
            val heads = (first..first + 4).map { "第%03d章 章节题名".format(java.util.Locale.ROOT, it) }
            val contents = "目录\n" + heads.mapIndexed { i, h -> "$h …… ${i + 1}" }.joinToString("\n")
            val raw = heads.mapIndexed { i, h -> "$h\n\n" + (if (i == 0) "$contents\n\n" else "") + body }.joinToString("\n\n")
            val options = SplitOptions(mode = com.inkreader.data.model.SplitMode.STRICT_CHAP, cleanWatermark = false)
            both(raw, heads, options)
            assertEquals("$contents\n\n$body", ChapterSplitter.split(raw, options = options).first().content)
        }
    }

    @Test fun aFencedContentsLabelCannotReclassifyLaterShortChapters() {
        val lines = mutableListOf("第1章 开篇", body, "```", "目录", "```")
        val headings = mutableListOf(0)
        for (number in 2..5) {
            headings += lines.size
            lines += "第${number}章 短章"
            lines += if (number == 5) body else "原文短段落应当保留。"
        }
        for (number in 2..5) {
            headings += lines.size
            lines += "第${number}章 短章"
            lines += body
        }
        // The code fence's label was deliberately excluded from the title candidates.
        assertEquals(headings, LeadingContents.withoutRepeatedEntries(lines, headings))
    }

}
