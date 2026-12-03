package com.inkreader.parse

import com.inkreader.data.model.SplitMode
import com.inkreader.data.model.SplitOptions
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class SourceLabelHeadingsTest {
    private val body = "独立正文保留，人物沿着河岸前行，看见了远方的灯火。".repeat(32)

    @Test fun sourceLabelChaptersAndPrologueWorkInBothImportPathsAndResplit() {
        val titles = listOf("章节目录 序", "章节目录 第一章 起点", "章节目录 第二章 归来", "章节目录 第三章 远行")
        val raw = titles.joinToString("\n\n") { "$it\n\n$body" }
        for (mode in listOf(SplitMode.SMART, SplitMode.STRICT_CHAP)) {
            val options = SplitOptions(mode = mode, cleanWatermark = false)
            val parts = ChapterSplitter.split(raw, options = options)
            assertEquals(titles, parts.map { it.title })
            assertEquals(List(4) { body }, parts.map { it.content })
            val dir = Files.createTempDirectory("source-label-headings").toFile()
            try {
                val index = IndexedText.build(raw.reader(), dir.resolve("index"))
                PreparedTxt(index, CharsetDetector.inspect(raw.toByteArray()), "fixture", options).use { doc ->
                    assertEquals(titles, doc.sections.map { it.title })
                    assertEquals(parts.map { it.content }, doc.sections.map(doc::body))
                }
            } finally { dir.deleteRecursively() }
            val rebuilt = parts.joinToString("\n\n") { "${it.title}\n\n${it.content}" }
            assertEquals(parts, ChapterSplitter.split(rebuilt, options = options))
        }
    }

    @Test fun labelDoesNotTurnOrdinarySentencesIntoHeadings() {
        for (line in listOf("章节目录 是用来查找段落的。", "章节目录第一章 起点", "章节目录 序言说明了这本书的来源。")) {
            assertEquals(line, ChapterSplitter.headingText(line))
        }
        assertEquals(12, ChapterSplitter.chapterOrderFromTitle("章节目录 第十二章 起点"))
        assertEquals("序", ChapterSplitter.headingText("章节目录\t序"))
    }

    @Test fun repeatedExportLabelsKeepUnnumberedAndMalformedEndMatterInPlace() {
        val titles = listOf("章节目录 序", "章节目录 第一章 起点", "章节目录 第二章 归来", "章节目录 第三章 远行",
            "章节目录 声尾声.", "章节目录 终幕（（1）", "章节目录 幕终幕（3）", "章节目录 后后记", "章节目录 的后记与相关的一切")
        val raw = titles.joinToString("\n\n") { "$it\n\n$body" }
        for (mode in listOf(SplitMode.SMART, SplitMode.STRICT_CHAP)) {
            val parts = ChapterSplitter.split(raw, options = SplitOptions(mode = mode))
            assertEquals(titles, parts.map { it.title })
            assertEquals(List(titles.size) { body }, parts.map { it.content })
        }
        val narrative = "章节目录 是用来查找段落的。"
        val fenced = "```\n\n章节目录 引用内容\n\n```"
        val parts = ChapterSplitter.split(raw.replace(body, "$body\n\n$narrative\n\n$fenced"))
        assertEquals(titles, parts.map { it.title })
        assertTrue(parts.all { narrative in it.content && fenced in it.content })
    }
}
