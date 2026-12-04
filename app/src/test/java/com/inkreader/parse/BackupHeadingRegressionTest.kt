package com.inkreader.parse

import com.inkreader.data.model.SplitOptions
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class BackupHeadingRegressionTest {
    private val body = "清晨出发，同行者记录沿途的见闻，正文及原有段落必须完整保留。".repeat(12)
    private fun both(raw: String, options: SplitOptions = SplitOptions(cleanWatermark = false)): List<ChapterSplitter.Part> {
        val parts = TxtParser.parse(raw.toByteArray(), "sample.txt", options).parts
        val root = Files.createTempDirectory("backup-headings").toFile()
        try {
            IndexedTxtStore(root).withDocument("sample.txt", options, { raw.byteInputStream() }) { document ->
                assertEquals(parts, document.sections.map { ChapterSplitter.Part(it.title, document.body(it), it.volume) })
            }
        } finally { root.deleteRecursively() }
        return parts
    }
    @Test fun imageObjectBetweenMatchingHeadersKeepsOneBoundaryAndTheObject() {
        val raw = (1..3).joinToString("\n\n") { "第${it}章\n\n\uFFFC\n\n第${it}章\n\n$body" }
        val parts = both(raw)
        assertEquals(listOf("第1章", "第2章", "第3章"), parts.map { it.title })
        assertTrue(parts.all { it.content.contains('\uFFFC') && it.content.contains(body) })
    }
    @Test fun exactPunctuatedAndSpecialHeaderCopiesAlsoKeepOnlyOneBoundary() {
        val titles = listOf("第1章 出发？", "第2章 重逢？", "第3章 归来？", "番外篇", "完本感言")
        val parts = both(titles.joinToString("\n\n") { "$it\n\n\uFFFC\n\n$it\n\n$body" })
        assertEquals(titles, parts.map { it.title })
        assertTrue(parts.all { it.content.contains(body) && it.content.contains('\uFFFC') })
        assertEquals(2, both("番外篇\n\n$body\n\n番外篇\n\n$body").size)
    }
    @Test fun finalNamedCaptionNeedsRepeatedImageExportEvidenceAndRemainsReadable() {
        val final = "第三章\n\n\uFFFC\n\n大结局\n\n$body"
        val prefix = (1..2).joinToString("\n\n") { "第${it}章\n\n\uFFFC\n\n第${it}章\n\n$body" }
        val parts = both("$prefix\n\n$final")
        assertEquals(listOf("第1章", "第2章", "第三章"), parts.map { it.title })
        assertTrue(parts.last().content.contains("大结局") && parts.last().content.contains(body))
        assertEquals(2, both(final).size)
        val extra = both("$prefix\n\n第三章\n\n\uFFFC\n\n番外篇\n\n$body")
        assertEquals(listOf("第1章", "第2章", "第三章", "番外篇"), extra.map { it.title })
        val counter = ReconstructedHeadings.Counter(); val ordinals = HashSet<Int>()
        val source = buildString {
            for (part in parts) {
                val segment = "${part.title}\n\n${part.content}\n\n"
                ordinals += counter.nextOrdinal; append(segment); counter.append(segment)
            }
        }
        assertEquals(parts, both(source, SplitOptions(cleanWatermark = false, stripLeadingTitle = false,
            reconstructedHeadingOrdinals = ordinals, reconstructedFirstTitle = parts.first().title)))
    }
    @Test fun sameNumberDifferentCaptionsInsideContentsDoNotTruncateItsDetection() {
        val titles = listOf("第一章 出发", "第二章 重逢", "第三章 晨光", "第三章 夜色", "第五章 归来", "第六章 尾声")
        val raw = "目录\n\n" + titles.joinToString("\n\n") + "\n\n" + titles.joinToString("\n\n") { "$it\n\n$body" }
        val parts = both(raw)
        assertEquals(titles, parts.map { it.title })
        assertTrue(parts.all { it.content.contains(body) })
        assertTrue(parts.none { it.content.isBlank() })
    }
    @Test fun bareContentsEntriesStillMatchDescriptiveBodyHeadersAndKeepRealEmptyChapter() {
        val raw = "目录\n\n第一章\n\n第二章\n\n第三章\n\n第四章\n\n" +
            "第1章 开端\n\n第2章 出发\n\n$body\n\n第3章 重逢\n\n$body\n\n第4章 归来\n\n$body"
        val parts = both(raw)
        assertEquals(listOf("第1章 开端", "第2章 出发", "第3章 重逢", "第4章 归来"), parts.map { it.title })
    }
    @Test fun closingMarkersStayInBodyInsteadOfBecomingEmptyChapters() {
        val raw = "第一章 开端\n\n$body\n\n【第一章 完】\n\n第二章 归来\n\n$body\n\n【第二章 完】"
        val parts = both(raw)
        assertEquals(listOf("第一章 开端", "第二章 归来"), parts.map { it.title })
        assertTrue(parts[0].content.endsWith("【第一章 完】"))
        assertTrue(parts[1].content.endsWith("【第二章 完】"))
        val line = raw.lines().indexOf("【第二章 完】") + 1
        assertEquals(3, both(raw, SplitOptions(cleanWatermark = false, forcedHeadingLines = setOf(line))).size)
    }
    @Test fun emptyFinalChapterWithADifferentNumberIsStillAChapter() {
        val parts = both("第一章 开端\n\n$body\n\n第二章 完")
        assertEquals(2, parts.size)
        assertTrue(parts.last().content.isEmpty())
    }
    @Test fun adjacentStaleMetadataLabelNeedsBothSequentialAnchorsAndKeepsItsText() {
        val raw = "第一章 起点\n\n$body\n\n第二章 旧标题\n\n第2章 新标题\n\n$body\n\n第三章 终点\n\n$body"
        val parts = both(raw)
        assertEquals(listOf("第一章 起点", "第2章 新标题", "第三章 终点"), parts.map { it.title })
        assertTrue(parts.first().content.endsWith("第二章 旧标题"))
        assertEquals(2, both("第一章（上）\n\n第一章（下）\n\n$body").size)
    }
    @Test fun isolatedPunctuatedChapterTitlesNeedSequenceAndSubstantialBody() {
        val titles = listOf("第一章 起点", "第2章 约定，启程。", "第3章 暂别，再会。", "第四章 归来")
        assertEquals(titles, both(titles.joinToString("\n\n") { "$it\n\n$body" }).map { it.title })
        val raw = "第一章 起点\n\n$body\n\n第200章 远方。\n\n$body\n\n第二章 归来\n\n$body"
        assertFalse(both(raw).any { it.title == "第200章 远方。" })
        val reference = "第一章 起点\n\n$body\n\n第二章 里提到的约定。\n\n$body\n\n第二章 归来\n\n$body"
        assertEquals(listOf("第一章 起点", "第二章 归来"), both(reference).map { it.title })
    }
    @Test fun coherentFractionalActsPreserveLongTitlesAndOverrideInnerChapterLabels() {
        val titles = listOf("第一幕：启程", "第１．５幕：插曲", "第二幕：远行", "第2.5幕：短歌", "第三幕：归来" + "完整的长标题".repeat(10))
        val raw = titles.joinToString("\n\n") { "$it\n\n$body\n\n第一章 内部段落\n\n$body" }
        val parts = both(raw)
        assertEquals(titles, parts.map { it.title })
        assertTrue(parts.all { it.volume.isEmpty() && it.content.contains("第一章 内部段落") })
    }
    @Test fun loneFractionalActDoesNotOverrideMainChaptersAndCodeExamplesStayBody() {
        val raw = "第一章 起点\n\n$body\n\n第1.5幕：讨论中的示例\n\n$body\n\n第二章 归来\n\n$body"
        assertEquals(listOf("第一章 起点", "第二章 归来"), both(raw).map { it.title })
        val example = "```\n第一幕：起点\n\n$body\n\n第1.5幕：插曲\n\n$body\n\n第二幕：终点\n\n$body\n```"
        assertEquals(2, both("第一章 起点\n\n$body\n\n$example\n\n第二章 归来\n\n$body").size)
    }
}
