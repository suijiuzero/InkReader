package com.inkreader.parse

import com.inkreader.data.model.SplitMode
import com.inkreader.data.model.SplitOptions
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class PreparedBodyReadTest {
    private fun document(source: String, clean: Boolean, block: (PreparedTxt) -> Unit) {
        val directory = Files.createTempDirectory("ink-body-read").toFile()
        try {
            val index = IndexedText.build(source.reader(), directory.resolve("index.bin"))
            PreparedTxt(index, CharsetDetector.inspect(source.toByteArray()), "body-test",
                SplitOptions(mode = SplitMode.PER_FILE, cleanWatermark = clean)).use(block)
        } finally { directory.deleteRecursively() }
    }

    @Test fun boundedAndLargeBodiesMatchReadersAcrossPagesAndUnicode() {
        for (clean in listOf(false, true)) for (length in listOf(0, 1, 255, 8191, 8192, 8193, 119999, 120000, 120001)) {
            val source = "甲🐉乙".repeat((length + 3) / 4).take(length)
            document(source, clean) { doc ->
                val section = PreparedTxt.Section("test", listOf(PreparedTxt.Piece(0, doc.text.length)))
                assertEquals(doc.reader(section).use { it.readText() }, doc.body(section))
                assertEquals(doc.text.read(0, doc.text.length), doc.body(section))
            }
        }
    }

    @Test fun multipleRangesLiteralsAndWatermarkCleaningKeepChunkBoundaryNewlines() {
        document("abc\n\ndef", true) { doc ->
            val pieces = listOf(PreparedTxt.Piece(0, 0, "\n\n"), PreparedTxt.Piece(0, 3),
                PreparedTxt.Piece(0, 0, "\n\n"), PreparedTxt.Piece(5, 8), PreparedTxt.Piece(0, 0, "\n"))
            val chunk = PreparedTxt.Section("chunk", pieces, chunked = true)
            assertEquals("\n\nabc\n\ndef\n", doc.body(chunk))
            assertEquals(doc.reader(chunk).use { it.readText() }, doc.body(chunk))
            val ordinary = chunk.copy(chunked = false)
            assertEquals("abc\n\ndef", doc.body(ordinary))
            val watermark = ordinary.copy(pieces = pieces + PreparedTxt.Piece(0, 0, "\nwww.example.com\n"))
            assertEquals(ChapterSplitter.cleanBodyWatermarks("\n\nabc\n\ndef\n\nwww.example.com\n"), doc.body(watermark))
            assertEquals(doc.reader(watermark).use { it.readText() }, doc.body(watermark))
        }
    }

    @Test fun compositeSectionsKeepTheirExistingChildCleaningAndHeadingRules() {
        for (clean in listOf(false, true)) document("alpha\n\nbeta", clean) { doc ->
            val first = PreparedTxt.Section("第一章", listOf(PreparedTxt.Piece(0, 5)))
            val second = PreparedTxt.Section("第二章", listOf(PreparedTxt.Piece(7, 11)))
            for (headings in listOf(false, true)) {
                val parent = PreparedTxt.Section("merged", emptyList(), children = listOf(first, second), includeHeadings = headings)
                val expected = if (headings) "第一章\n\nalpha\n\n第二章\n\nbeta" else "alpha\n\nbeta"
                assertEquals(expected, doc.body(parent))
                assertEquals(doc.reader(parent).use { it.readText() }, doc.body(parent))
            }
        }
    }
}
