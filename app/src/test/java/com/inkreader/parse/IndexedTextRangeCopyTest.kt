package com.inkreader.parse

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class IndexedTextRangeCopyTest {
    @Test fun readsMatchUtf16SlicesAcrossPagesEvictionsAndPartialFinalPage() {
        val dir = Files.createTempDirectory("ink-indexed-range").toFile()
        try {
            val source = buildString {
                repeat(200003) { i ->
                    append(when (i % 43) { 0 -> '\uD83D'; 1 -> '\uDC09'; else -> (0x4E00 + i % 2000).toChar() })
                }
            }
            IndexedText.build(source.reader(), dir.resolve("index.bin")).use { text ->
                val points = listOf(0, 1, 8191, 8192, 8193, 16383, 16384, 199999, source.length)
                for (start in points) for (end in points.filter { it >= start })
                    assertEquals(source.substring(start, end), text.read(start, end))
                val random = java.util.Random(927)
                repeat(1000) {
                    val start = random.nextInt(source.length + 1)
                    val end = minOf(source.length, start + random.nextInt(20000))
                    val expected = source.substring(start, end)
                    assertEquals(expected, text.read(start, end))
                    val target = CharArray(expected.length + 8) { '\uFFFF' }
                    text.readInto(start, end, target, 4)
                    assertEquals(expected, String(target, 4, expected.length))
                    assertTrue(target.take(4).all { it == '\uFFFF' })
                    assertTrue(target.takeLast(4).all { it == '\uFFFF' })
                }
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun returnedStringsRemainIntactAfterReadsAndReopening() {
        val dir = Files.createTempDirectory("ink-indexed-copy").toFile()
        try {
            val source = "第000章 初始\n\n" + "甲乙丙丁🐉".repeat(40000)
            IndexedText.build(source.reader(), dir.resolve("index.bin")).use { text ->
                val retained = text.read(0, 20)
                for (start in 0 until text.length step 8192) text.read(start, minOf(start + 10, text.length))
                assertEquals(source.substring(0, 20), retained)
                text.reopen().use { assertEquals(source.substring(8191, 8194), it.read(8191, 8194)) }
                assertEquals("", text.read(text.length, text.length))
                try { text.read(-1, 0); fail("Negative range accepted") } catch (_: IllegalArgumentException) { }
                try { text.read(0, text.length + 1); fail("Oversized range accepted") } catch (_: IllegalArgumentException) { }
            }
        } finally { dir.deleteRecursively() }
    }
}
