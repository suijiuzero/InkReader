package com.inkreader.parse

import org.junit.Assert.assertEquals
import org.junit.Test

class HeadingPatternDispatchTest {
    @Test fun dialogueQuotesCannotMatchBuiltInTitlesAndCustomQuotedTitlesStillWork() {
        val patterns = listOf("strong", "strongChapter", "strongChapOnly", "weak").flatMap { name ->
            ChapterSplitter::class.java.getDeclaredField(name).apply { isAccessible = true }.get(null) as List<*>
        }.filterIsInstance<Regex>().distinct()
        val forms = listOf("第一章 开篇", "第０章 开始", "正文 第一章 标题", "上卷 风起", "序章", "番外", "1. Heading", "一、开篇",
            "（三）归来", "【第一章】归来", "〔序章〕", "Chapter 1 Return", "Volume IV Home", "Ｃｈａｐｔｅｒ ２", "제１２장 시작", "☆ 第一章 ☆")
        for (quote in "\"'“”‘’") for (form in forms) {
            val raw = quote + form
            assertEquals(false, ChapterSplitter.mayBeHeading(raw))
            val canonical = ChapterSplitter.headingText(raw)
            org.junit.Assert.assertTrue(patterns.none { it.matches(canonical) })
        }
        val titles = listOf("“第一章”", "“第二章”")
        val source = titles.joinToString("\n\n") { "$it\n\n" + "普通正文保持完整。".repeat(20) }
        val options = com.inkreader.data.model.SplitOptions(mode = com.inkreader.data.model.SplitMode.CUSTOM,
            customPattern = "^“第[一二]章”$")
        assertEquals(titles, ChapterSplitter.split(source, options = options).map { it.title })
    }
    @Test fun volumeStartGuardKeepsTheOriginalResultForEveryBmpInitial() {
        val original = ChapterSplitter::class.java.getDeclaredField("upperTitle").apply { isAccessible = true }.get(null) as Regex
        fun expected(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || !ChapterSplitter.mayBeHeading(trimmed)) return null
            val text = ChapterSplitter.headingText(trimmed)
            return trimmed.takeIf { text.length in 1..44 && "。！？，；：".indexOf(text.last()) < 0 && original.matches(text) }
        }
        for (cp in 0..0xFFFF) {
            val raw = cp.toChar().toString() + "1卷 原创分卷"
            assertEquals("U+${cp.toString(16)}", expected(raw), ChapterSplitter.extractVolumeTitle(raw))
        }
        for (raw in listOf("第一卷 起程", "下部 归来", "Ｂｏｏｋ Ⅳ Return", "Ⓑook IV Return", "【第1卷】", "「Volume 2」", "☆ Volume 3 ☆",
            "“第一卷中的引文。”", "普通正文提及第一卷的内容。", "\u0085Volume 3 Return"))
            assertEquals(expected(raw), ChapterSplitter.extractVolumeTitle(raw))
    }
    @Test fun parallelPlansKeepTheirMatcherInputsIndependent() {
        val workers = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 24).map { book -> workers.submit<Boolean> {
                val titles = (1..6).map { "第${it}章 原创标题${book}" }
                val text = titles.joinToString("\n\n") { "$it\n\n" + "普通正文保留完整。".repeat(40) }
                ChapterSplitter.split(text).map { it.title } == titles
            } }
            tasks.forEach { org.junit.Assert.assertTrue(it.get(10, java.util.concurrent.TimeUnit.SECONDS)) }
        } finally { workers.shutdownNow() }
    }
    @Test fun dispatchMatchesTheOriginalExpressionsAcrossTitleFormsAndUnicodeInitials() {
        val patterns = listOf("strong", "strongChapter", "strongChapOnly", "weak").flatMap { name ->
            ChapterSplitter::class.java.getDeclaredField(name).apply { isAccessible = true }.get(null) as List<*>
        }.filterIsInstance<Regex>().distinct() + Regex("^◆.*$")
        val titles = listOf("第一章 开篇", "第０章 开始", "正文 第一章 标题", "VIP: 第2章 标题", "上卷 风起", "卷三 归来",
            "上部", "终章", "番外一", "序章", "作者的话", "目录", "I Dawn", "Chapter 1 Start", "EPISODE 3 Home",
            "Volume IV Home", "Prologue", "Interlude", "エピローグ", "まえがき", "1. Heading", "一、开篇", "（三）归来",
            "12 Heading", "【第一章】 归来", "〔序章〕", "「番外」", "(Chapter 1)", "◆ Chapter 1", "上山的人继续前行。",
            "一位少年走进大厅。", "普通正文保持完整。", "", " ")
        val initials = listOf("", " ", "\t", "\u0085", "İ", "ı", "ſ", "K", "\u00A0", "\u3000", "\uFEFF")
        for (pattern in patterns) for (title in titles) for (prefix in initials) {
            val text = prefix + title
            assertEquals("${pattern.pattern}: $text", pattern.matches(text), ChapterSplitter.matchesHeadingPattern(pattern, text))
        }
        val random = java.util.Random(721)
        repeat(15000) {
            val text = random.nextInt(65536).toChar().toString() + titles[random.nextInt(titles.size)]
            for (pattern in patterns) assertEquals(pattern.matches(text), ChapterSplitter.matchesHeadingPattern(pattern, text))
        }
    }
}
