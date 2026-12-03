package com.inkreader.parse

import org.junit.Assert.*
import org.junit.Test

class ChapterPositionOrderTest {
    private fun numbers(titles: List<String>) = titles.map(ChapterSplitter::ordinaryChapterSortNumber)
    private fun sorted(titles: List<String>) = ChapterPositionOrder.sorted(numbers(titles)).map { titles[it] }

    @Test fun scatteredSpecialChaptersAndTheirOwnNumbersStayBetweenTheirNeighbours() {
        val source = listOf("第一章 初遇", "第二章 远行", "番外·往事", "第三章 重逢", "第四章 归途", "番外第1章 故乡", "第五章 终局")
        assertEquals(source, sorted(source))
    }

    @Test fun ordinaryDisorderUsesThePrecedingChapterAnchor() {
        assertEquals(listOf("第一章", "第二章", "番外·往事", "第三章", "第四章"),
            sorted(listOf("第一章", "第三章", "第二章", "番外·往事", "第四章")))
        assertEquals(listOf("第一章", "第二章", "第三章", "番外"), sorted(listOf("第三章", "番外", "第一章", "第二章")))
    }

    @Test fun originalEdgesArePreservedIndependentlyOfChapterType() {
        assertEquals(listOf("后记（开头）", "第二章", "第三章", "序章（末尾）"),
            sorted(listOf("后记（开头）", "第三章", "第二章", "序章（末尾）")))
    }

    @Test fun consecutiveGroupsRetainTheirInternalOrder() {
        assertEquals(listOf("第一章", "第二章", "番外一", "番外二", "幕间", "第三章", "第四章"),
            sorted(listOf("第一章", "第三章", "第二章", "番外一", "番外二", "幕间", "第四章")))
    }

    @Test fun allUnnumberedChaptersStayInTheirExactOriginalOrder() {
        val source = listOf("尾声", "序章", "说明", "Interlude", "后记", "Extra 2")
        assertEquals(source, sorted(source))
    }

    @Test fun duplicateTitlesAndNumbersKeepDistinctSnapshotIdentities() {
        val source = listOf("第三章", "说明", "第一章", "说明", "第二章")
        assertEquals(listOf(2, 3, 4, 0, 1), ChapterPositionOrder.sorted(numbers(source)))
        val duplicateNumbers = listOf(listOf(2), null, listOf(1), listOf(2), null, listOf(3))
        assertEquals(listOf(2, 0, 1, 3, 4, 5), ChapterPositionOrder.sorted(duplicateNumbers))
    }

    @Test fun staleOrDuplicateAnchorSnapshotsFallBackWithoutDroppingChapters() {
        val mask = listOf(true, false, true, false, true)
        assertEquals(mask.indices.toList(), ChapterPositionOrder.restore(mask, listOf(4, 0)))
        assertEquals(mask.indices.toList(), ChapterPositionOrder.restore(mask, listOf(0, 0, 2, 4)))
        assertEquals(mask.indices.toList(), ChapterPositionOrder.restore(mask, listOf(0, 2, 99)))
        assertEquals(mask.indices.toList(), ChapterPositionOrder.restore(mask, listOf(4, 2, 0), listOf(ChapterPositionOrder.Segment(1, 5))))
    }

    @Test fun reversedAnchorsDeterministicallyFollowThePreviousIdentity() {
        assertEquals(listOf(4, 2, 3, 0, 1), ChapterPositionOrder.restore(listOf(true, false, true, false, true), listOf(4, 2, 0)))
    }

    @Test fun multilingualAndIndependentlyNumberedSpecialsAreNotOrdinaryNumbers() {
        for (title in listOf("番外第1章 故事", "番外篇 99", "外传：旧事", "特别篇 2", "【Special 4】", "Extra 99",
            "◆ Extra 99", "◆ Extra 99 ◆", "★【Special 4】★", "序章", "楔子", "引子", "Prologue", "Epilogue", "作者的话", "上架感言", "完本感言", "后记", "Interlude 3", "幕間2", "あとがき")) {
            assertNull(title, ChapterSplitter.ordinaryChapterSortNumber(title))
            assertTrue(title, ChapterSplitter.isPositionPreservingSpecialTitle(title))
        }
        assertEquals(ChapterSplitter.ORDER_BACK_MATTER, ChapterSplitter.chapterOrderFromTitle("番外第1章 故事"))
        assertNotNull(ChapterSplitter.ordinaryChapterSortNumber("第一章 番外世界"))
        assertNotNull(ChapterSplitter.ordinaryChapterSortNumber("Specialist 2"))
    }

    @Test fun normalNumbersRetainUnicodeRangesZeroAndHierarchy() {
        for (title in listOf("第000章 开始", "第壹拾章", "Chapter IV", "第１．５幕", "第4-6章", "Глава 3", "ألفصل ٢", "제１２장", "第1.10章", "Episode 4—6")) {
            assertNotNull(title, ChapterSplitter.ordinaryChapterSortNumber(title))
            assertEquals(title, ChapterSplitter.chapterSortNumber(title), ChapterSplitter.ordinaryChapterSortNumber(title))
        }
        assertEquals(listOf("第000章", "Chapter IV", "第十章"), sorted(listOf("第十章", "第000章", "Chapter IV")))
    }

    @Test fun appendedBatchSpecialsFollowTheirOwnNewOrdinaryAnchors() {
        val source = listOf("第一章", "第三章", "第二章", "番外", "第四章")
        assertEquals(listOf(0, 2, 3, 1, 4), ChapterPositionOrder.appended(numbers(source), 2))
        val edges = listOf("序章", "第一章", "第三章", "后记", "番外·之前", "第二章", "番外·之后")
        assertEquals(listOf(0, 1, 4, 5, 6, 2, 3), ChapterPositionOrder.appended(numbers(edges), 4))
    }

    @Test fun appendPreservesExistingManualOrderAndUnanchoredBatchOrder() {
        val source = listOf("第三章", "旁白", "第一章", "第五章", "第二章", "第四章")
        assertEquals(listOf(4, 0, 1, 2, 5, 3), ChapterPositionOrder.appended(numbers(source), 4))
        assertEquals(listOf(0, 1, 2, 3), ChapterPositionOrder.appended(listOf(listOf(1), listOf(2), null, null), 2))
        assertEquals(listOf(2, 1, 0, 3), ChapterPositionOrder.appended(listOf(listOf(3), listOf(2), listOf(1), null), 0))
    }

    @Test fun sortClassificationDoesNotAddNewTextBoundaries() {
        val body = "人物在清晨整理行李，准备继续前行。".repeat(30)
        val source = "第一章 起点\n\n$body\n\nExtra 99\n\n$body\n\n第二章 终点\n\n$body"
        val parts = ChapterSplitter.split(source)
        assertEquals(listOf("第一章 起点", "第二章 终点"), parts.map { it.title })
        assertTrue(parts.first().content.contains("Extra 99"))
    }

    @Test fun repeatedSortingIsStableAcrossRandomGroupsAndDuplicateNumbers() {
        val random = java.util.Random(9127)
        repeat(1000) {
            val values = List(random.nextInt(100) + 1) { if (random.nextInt(4) == 0) null else listOf(random.nextInt(20)) }
            val first = ChapterPositionOrder.sorted(values)
            val second = ChapterPositionOrder.sorted(first.map { values[it] }).map { first[it] }
            assertEquals(first, second)
            assertEquals(values.indices.toSet(), first.toSet())
            assertEquals(values.size, first.size)
        }
    }

    @Test fun tenThousandMetadataRecordsKeepAllIdentitiesAndStableOrdinaryOrder() {
        val values = (10000 downTo 1).map { if (it % 11 == 0) null else listOf(it) }
        val order = ChapterPositionOrder.sorted(values)
        assertEquals(values.indices.toSet(), order.toSet())
        assertEquals(values.filterNotNull().sortedBy { it.first() }, order.mapNotNull { values[it] })
    }
}
