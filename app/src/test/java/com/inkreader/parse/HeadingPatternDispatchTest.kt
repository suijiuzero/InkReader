package com.inkreader.parse

import org.junit.Assert.assertEquals
import org.junit.Test

class HeadingPatternDispatchTest {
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
