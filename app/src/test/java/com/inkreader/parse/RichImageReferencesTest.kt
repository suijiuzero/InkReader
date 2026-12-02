package com.inkreader.parse

import org.junit.Assert.*
import org.junit.Test

class RichImageReferencesTest {
    private val key = "a".repeat(64)
    private fun previous(raw: String): Set<String>? = RichChapter.decode(raw)?.let(DocumentImages::references)

    @Test fun referenceScanRetainsLegacyNumericAndMalformedRecordSemantics() {
        val kinds = listOf("8", "+8", "08", "٨", "８", "0", "99", "", "bad")
        val intervals = listOf("0 1", "-1 2", "+0 +2", "0 999999", "2 1", "a 2", "1 b", "1 1")
        val markers = listOf("$key:24:24", "$key:00024:+24", "$key:0:3", "$key:9_9:3", "bad", "")
        for (kind in kinds) for (interval in intervals) for (marker in markers) {
            val raw = "ikr1 4\nK $kind invalid $interval $marker tail ignored\nS 0 2 1\nL 0 2 https://example.test\n"
            assertEquals(raw, previous(raw), RichChapter.decodeImageReferences(raw))
        }
        for (raw in listOf("", "  \n", "ikr1 0\nK 8 0 0 1 $key:2:3", "unknown 9\n", "ikr1 1 extra\n", "\nikr1 1\n"))
            assertEquals(previous(raw), RichChapter.decodeImageReferences(raw))
    }

    @Test fun generatedStyleHeavyMetadataKeepsOnlyTheSameLiveImages() {
        val random = java.util.Random(83)
        repeat(100) {
            val raw = buildString {
                append("ikr1 9000\r\n")
                repeat(150) { i ->
                    when (random.nextInt(5)) {
                        0 -> append("K 8 0 $i ${i + 1} $key:32:48\r\n")
                        1 -> append("K 0 0 $i ${i + 1} \r\n")
                        2 -> append("S $i ${i + 1} 3\r\n")
                        3 -> append("L $i ${i + 1} https://example.test\r\n")
                        else -> append("unrecognized record\r\n")
                    }
                }
            }
            assertEquals(previous(raw), RichChapter.decodeImageReferences(raw))
        }
    }
}
