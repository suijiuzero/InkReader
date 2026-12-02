package com.inkreader.parse

import com.inkreader.data.model.SplitOptions
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class IndexedTxtCacheTest {
    private fun text(label: String) = (1..3).joinToString("\n\n") { "第${it}章 $label\n\n" + "普通正文保持完整。".repeat(30) }
    @Test fun previewedFilesRemainAvailableInABoundedLru() {
        val dir = Files.createTempDirectory("txt-lru").toFile()
        try {
            val store = IndexedTxtStore(dir, maxEntries = 2); val options = SplitOptions()
            val fingerprints = HashMap<String, String>()
            fun open(name: String) = store.withDocument("$name.txt", options, { text(name).byteInputStream() }) { fingerprints[name] = it.fingerprint; it.sections.size }
            assertEquals(3, open("甲")); assertEquals(3, open("乙")); assertEquals(3, open("甲"))
            assertEquals(1, store.cacheHits)
            open("丙")
            assertNull(store.withSnapshot(fingerprints.getValue("乙"), options) { it.sections.size })
            assertEquals(3, store.withSnapshot(fingerprints.getValue("甲"), options) { it.sections.size })
            assertEquals(2, dir.walkTopDown().count { it.isFile })
        } finally { dir.deleteRecursively() }
    }
    @Test fun callerMutatingChoicesCannotChangeTheCachedOptionsSnapshot() {
        val dir = Files.createTempDirectory("txt-choice-snapshot").toFile()
        try {
            val source = text("旅途"); val ignored = hashSetOf<Int>(); val options = SplitOptions(cleanWatermark = false, ignoredHeadingLines = ignored)
            val store = IndexedTxtStore(dir)
            store.withDocument("book.txt", options, { source.byteInputStream() }) { assertEquals(3, it.sections.size) }
            ignored += 5
            store.withDocument("book.txt", options, { source.byteInputStream() }) {
                val expected = TxtParser.parse(source.toByteArray(), "book.txt", options).parts
                assertEquals(expected, it.sections.map { s -> ChapterSplitter.Part(s.title, it.body(s), s.volume) })
                assertEquals(2, it.sections.size)
            }
        } finally { dir.deleteRecursively() }
    }
    @Test fun truncatedAndModifiedNormalizedCachesAreRebuiltFromSource() {
        val dir = Files.createTempDirectory("txt-cache-damage").toFile()
        try {
            val store = IndexedTxtStore(dir); val source = text("完整正文"); val options = SplitOptions(cleanWatermark = false)
            var cached: java.io.File? = null
            fun read() = store.withDocument("book.txt", options, { source.byteInputStream() }) {
                cached = it.text.file; it.sections.map { s -> it.body(s) }
            }
            val original = read()
            cached!!.writeBytes(byteArrayOf(0, 0))
            assertEquals(original, read()); assertEquals(0, store.cacheHits)
            val file = cached!!; val bytes = file.readBytes(); bytes[0] = 0; bytes[1] = 0
            val modified = file.lastModified(); file.writeBytes(bytes); check(file.setLastModified(modified + 2000))
            assertEquals(original, read()); assertEquals(0, store.cacheHits)
        } finally { dir.deleteRecursively() }
    }
    @Test fun diskAndHeapBudgetsDoNotEvictALiveDocumentBeforeItsCallbackEnds() {
        val dir = Files.createTempDirectory("txt-cache-budget").toFile()
        try {
            val source = text("原文")
            for ((name, disk, heap) in listOf(Triple("disk", 16L, Long.MAX_VALUE), Triple("heap", Long.MAX_VALUE, 16L))) {
                val store = IndexedTxtStore(dir.resolve(name), maxDiskBytes = disk, maxHeapBytes = heap)
                repeat(2) { store.withDocument("book.txt", SplitOptions(), { source.byteInputStream() }) {
                    assertTrue(it.text.file.isFile); assertEquals(3, it.sections.size); assertTrue(it.body(it.sections.first()).isNotBlank())
                } }
                assertEquals(0, store.cacheHits)
            }
            assertEquals(0, dir.walkTopDown().count { it.isFile })
        } finally { dir.deleteRecursively() }
    }
    @Test fun sourceChangesStillInvalidateCacheEvenWithTheSameLength() {
        val dir = Files.createTempDirectory("txt-cache-source").toFile()
        try {
            val store = IndexedTxtStore(dir); var source = text("甲")
            store.withDocument("book.txt", SplitOptions(), { source.byteInputStream() }) { }
            source = text("乙")
            store.withDocument("book.txt", SplitOptions(), { source.byteInputStream() }) { assertTrue(it.sections.first().title.contains("乙")) }
            assertEquals(0, store.cacheHits)
        } finally { dir.deleteRecursively() }
    }
    @Test fun directReadCopiesAcrossPagesAndPreservesReaderOffsets() {
        val dir = Files.createTempDirectory("txt-read-into").toFile()
        try {
            val source = "甲🐉乙。".repeat(20000)
            IndexedText.build(source.reader(), dir.resolve("text")).use { index ->
                val target = CharArray(18010) { '#' }
                index.readInto(8187, 26187, target, 5)
                assertEquals(source.substring(8187, 26187), String(target, 5, 18000))
                assertEquals("#####", String(target, 0, 5)); assertEquals("#####", String(target, 18005, 5))
                val restored = StringBuilder(); val buffer = CharArray(1030)
                index.reader(7, source.length - 3).use { reader ->
                    while (true) { val n = reader.read(buffer, 3, 1024); if (n < 0) break; restored.append(buffer, 3, n) }
                }
                assertEquals(source.substring(7, source.length - 3), restored.toString())
            }
        } finally { dir.deleteRecursively() }
    }
    @Test fun cleaningLongPreservedChaptersNeverReadsOtherChapters() {
        val dir = Files.createTempDirectory("txt-long-chapters").toFile()
        try {
            val first = "第一段正文保持原样。".repeat(13000)
            val second = "第二段正文完全不同。".repeat(14000)
            val source = "第1章 开篇\n\n$first\n\n=== 小说网 www.example.com ===\n\n第2章 归来\n\n$second"
            val options = SplitOptions(cleanWatermark = true, reconstructedHeadingOrdinals = setOf(1, 4),
                reconstructedTrustedStructure = true)
            IndexedTxtStore(dir, ChapterPlanCache()).withDocument("book.txt", options, { source.byteInputStream() }) { document ->
                assertEquals(2, document.sections.size)
                assertEquals(first, document.body(document.sections[0]))
                assertEquals(second, document.body(document.sections[1]))
                assertEquals(first, document.normalizedReader(document.sections[0]).use { it.readText() })
                assertEquals(second, document.normalizedReader(document.sections[1]).use { it.readText() })
            }
        } finally { dir.deleteRecursively() }
    }
}
