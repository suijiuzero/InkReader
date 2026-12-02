package com.inkreader.parse

import com.inkreader.data.model.SplitOptions
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ChapterPlanCacheTest {
    private val text = (1..3).joinToString("\n\n") { "第${it}章 起程\n\n" + "这一段普通正文保持原有内容。".repeat(6) }
    @Test fun identicalNormalizedBytesReusePlanAndChangedBytesOrChoicesDoNot() {
        val cache = ChapterPlanCache(); val options = SplitOptions()
        fun plan(value: String, opts: SplitOptions = options) = cache.plan(value.split('\n'), value.length, opts) { ChapterPlanCache.fingerprint(value) }
        val first = plan(text)
        assertEquals(first, plan(text, options.copy(cleanWatermark = false, stripLeadingTitle = false,
            sourceFingerprint = "validated-elsewhere", reconstructedFirstTitle = "第1章 起程")))
        assertEquals(1, cache.hits)
        val changed = text.replace("第2章", "第9章")
        assertEquals(ChapterSplitter.plan(changed.split('\n'), changed.length, options), plan(changed))
        assertEquals(1, cache.hits)
        val ignored = options.copy(ignoredHeadingLines = setOf(1))
        assertEquals(ChapterSplitter.plan(text.split('\n'), text.length, ignored), plan(text, ignored))
        assertEquals(1, cache.hits)
    }
    @Test fun normalizedIndexedAndFullShortLinesShareButLongLineInputsStaySeparate() {
        val directory = Files.createTempDirectory("plan-cache").toFile()
        try {
            for (value in listOf(text, text + "\n\n" + "非常长的正文。".repeat(80))) {
                val cache = ChapterPlanCache(); val options = SplitOptions()
                val plain = value.split('\n')
                cache.plan(plain, value.length, options) { ChapterPlanCache.fingerprint(value) }
                IndexedText.build(value.reader(), directory.resolve("index")).use { index ->
                    assertEquals(ChapterPlanCache.fingerprint(value), ChapterPlanCache.fingerprint(index.file))
                    val actual = cache.plan(index.lines, index.length, options) { ChapterPlanCache.fingerprint(index.file) }
                    assertEquals(ChapterSplitter.plan(index.lines, index.length, options), actual)
                    assertEquals(if (value == text) 1 else 0, cache.hits)
                }
            }
        } finally { directory.deleteRecursively() }
    }
    @Test fun mutableChoicesAndUnnumberedContextCannotReuseAnOlderKey() {
        val cache = ChapterPlanCache(); val choices = hashSetOf<Int>()
        val options = SplitOptions(ignoredHeadingLines = choices, detectUnnumberedTitles = true)
        fun plan(opts: SplitOptions) = cache.plan(text.split('\n'), text.length, opts) { ChapterPlanCache.fingerprint(text) }
        plan(options); choices += 1; plan(options)
        assertEquals(0, cache.hits)
        plan(options.copy(reconstructedFirstTitle = "另一篇名"))
        assertEquals(0, cache.hits)
    }
    @Test fun cachedFullAndIndexedPlansMatchAcrossSyntheticLayouts() {
        val directory = Files.createTempDirectory("plan-parity").toFile()
        val random = java.util.Random(61927)
        val titles = listOf("第一章 起程", "第002章 途中", "Chapter III Return", "第4章 归来")
        try {
            repeat(60) { n ->
                val raw = titles.joinToString("\n\n") { title ->
                    "$title\n\n" + "普通正文继续向前。".repeat(1 + random.nextInt(38)) + "\n\n" +
                        if (n % 3 == 0) "他们在书中引用第一章的内容。" else "夜色里的人物没有停步。"
                }
                val normalized = ChapterSplitter.normalize(raw)
                val options = SplitOptions(detectUnnumberedTitles = n % 2 == 0, modelSuggestions = n % 5 == 0,
                    mode = com.inkreader.data.model.SplitMode.entries.filter { it in listOf(
                        com.inkreader.data.model.SplitMode.SMART, com.inkreader.data.model.SplitMode.STRICT_CHAP,
                        com.inkreader.data.model.SplitMode.NUMBERED) }[n % 3])
                val cache = ChapterPlanCache()
                val full = cache.plan(normalized.split('\n'), normalized.length, options) { ChapterPlanCache.fingerprint(normalized) }
                assertEquals(ChapterSplitter.plan(normalized.split('\n'), normalized.length, options), full)
                IndexedText.build(normalized.reader(), directory.resolve("index")).use { index ->
                    val actual = cache.plan(index.lines, index.length, options) { ChapterPlanCache.fingerprint(index.file) }
                    assertEquals("layout $n", ChapterSplitter.plan(index.lines, index.length, options), actual)
                }
            }
        } finally { directory.deleteRecursively() }
    }
}
