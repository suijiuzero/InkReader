package com.inkreader.parse

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import com.inkreader.data.model.SplitOptions

class FileChapterHintsTest {
    @Test fun hashFileNumbersDoNotChangeBodyHeadingRecognition() {
        assertEquals(listOf(12), FileChapterHints.number("#12 A long file title"))
        assertEquals(listOf(2), FileChapterHints.number("＃２ Second file"))
        assertNull(FileChapterHints.number("#2026edition"))
        assertNull(FileChapterHints.number("Afterword 2"))
        assertEquals("Real chapter", FileChapterHints.mergedTitle("unrelated", "Real chapter"))
        assertEquals("#1 Opening", FileChapterHints.mergedTitle("#1 Opening", "正文"))
        assertEquals("Other file", FileChapterHints.mergedTitle("Other file", "第 1 节"))
    }
    @Test fun inferMissingFirstSuffixOnlyWithEnoughSiblings() {
        assertEquals(listOf(listOf(3), listOf(1), listOf(2)), FileChapterHints.numbers(listOf("Series3", "Series", "Series2")))
        assertNull(FileChapterHints.numbers(listOf("Series", "Series2026"))[0])
        assertNull(FileChapterHints.numbers(listOf("后日谈", "后日谈2", "后日谈3"))[0])
        assertFalse(FileChapterHints.keepInnerChapters("后日谈2", listOf("后日谈2", "一", "二", "三")))
        assertTrue(FileChapterHints.keepInnerChapters("后日谈2", listOf("第一章 开篇", "第二章 结尾")))
        assertTrue(FileChapterHints.keepInnerChapters("Unnumbered collection", listOf("一", "二", "三")))
    }
    @Test fun smartIndexedMergedUnitsPreferFileNamesOverFallbackTitlesButKeepRealChapters() {
        val body = "原文完整保留，所有段落和标点均不能遗失。".repeat(1200)
        val dir = Files.createTempDirectory("file-chapter-hints").toFile()
        try {
            val index = IndexedText.build(body.reader(), dir.resolve("index"))
            PreparedTxt(index, CharsetDetector.inspect(body.toByteArray()), "fixture", SplitOptions()).use { doc ->
                val units = doc.units("#1 Opening.txt")
                assertEquals(listOf("#1 Opening"), units.map { it.title })
                assertEquals(body, doc.body(units.single()))
            }
            val raw = "第一章 开始\n\n$body\n\n第二章 归来\n\n$body"
            val other = IndexedText.build(raw.reader(), dir.resolve("other"))
            PreparedTxt(other, CharsetDetector.inspect(raw.toByteArray()), "fixture", SplitOptions()).use { doc ->
                assertEquals(listOf("第一章 开始", "第二章 归来"), doc.units("#1 Opening.txt").map { it.title })
            }
        } finally { dir.deleteRecursively() }
    }
}
