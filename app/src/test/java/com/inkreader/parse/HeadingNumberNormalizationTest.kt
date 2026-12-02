package com.inkreader.parse

import org.junit.Assert.*
import org.junit.Test

class HeadingNumberNormalizationTest {
    @Test fun internationalLabelsKeepTheirCanonicalNumbers() {
        val examples = listOf(
            "ＣＡＰＩＴＯＬＯ Ⅳ Test" to "Chapter IV Test",
            "Kapitel 03 Nacht" to "Chapter 03 Nacht",
            "ГЛАВА 3 Возвращение" to "Chapter 3 Возвращение",
            "Розділ 4 Повернення" to "Chapter 4 Повернення",
            "ROZDZIAŁ 5 Dom" to "Chapter 5 Dom",
            "BÖLÜM 6 Ev" to "Chapter 6 Ev",
            "الفصل ١ البداية" to "Chapter 1 البداية",
            "ألفصل ٢ العودة" to "Chapter 2 العودة",
            "अध्याय ३ आरंभ" to "Chapter 3 आरंभ",
            "บทที่ ๑ เริ่มต้น" to "Chapter 1 เริ่มต้น",
            "제１２장 시작" to "Chapter 12 시작",
            "٢장 시작" to "Chapter 2 시작",
            "Chapitre première Départ" to "Chapter 1 Départ",
            "Capítulo primero Inicio" to "Chapter 1 Inicio")
        examples.forEach { (source, expected) -> assertEquals(source, expected, HeadingNumbers.canonical(source)) }
    }
    @Test fun rangesAndWrappersRetainTheirExistingMeaning() {
        assertEquals("第1章 远行", HeadingNumbers.canonical("第００１－００３章 远行"))
        assertEquals("Chapter 4 Return", HeadingNumbers.canonical("Episode 4—6 Return"))
        assertEquals("【第1章】 远行", HeadingNumbers.canonical("【第００１－００３章】 远行"))
        assertEquals(HeadingNumbers.Interval(1, 3), HeadingNumbers.interval("第００１－００３章 远行"))
        assertEquals(HeadingNumbers.Interval(4, 6), HeadingNumbers.interval("Episode 4—6 Return"))
        assertNull(HeadingNumbers.interval("第3-1章 归来"))
        assertEquals("第一章 开篇", HeadingNumbers.canonical("第一章 开篇"))
    }
}
