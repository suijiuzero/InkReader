package com.inkreader.parse

import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.MessageDigest
import java.util.Random

class WatermarkCleanerReplayTest {
    @Test fun asciiDomainsBesideChineseTextArePortableAndProseSurvives() {
        assertEquals("", ChapterSplitter.cleanBodyWatermarks("手机阅读请访问abc.com阅读"))
        assertEquals("她提到了abc.com阅读。", ChapterSplitter.cleanBodyWatermarks("她提到了abc.com阅读。"))
        assertEquals("最新章节请访问abc.companion", ChapterSplitter.cleanBodyWatermarks("最新章节请访问abc.companion"))
    }

    @Test fun fiveThousandSyntheticInputsKeepThePreOptimizationOutputDigest() {
        val lines = arrayOf("", " ", "\u3000", "他们按约抵达桥边。", "第一章 求月票求收藏", "第二卷 求月票求收藏",
            "手机阅读请访问 https://example.com", "手机阅读请访问隔壁学校的读者", "求月票 求收藏",
            "请记住本站域名 EXAMPLE.ORG", "--- 最新章节 手机阅读 ---", "*** 这是普通装饰 ***",
            "=== 小说网 www.example.com ===", "TXT下载 求收藏", "tXt下载", "--- tXt下载 ---",
            "记住了电子书下载站的名字。".repeat(6), "她说 www.example.com 可以查到资料。",
            "请记住本站域名 这是一条长网址信息".repeat(4) + " https://example.com",
            "  保留文本与空格  ", "abc.com", "最新章节请访问 x.tw", "\ufeff正文", "水印不等于正文",
            "=== ABC.COM ===", "___ txt下载 ___", "https://example.com", "\t\t", "读者要求订阅和求收藏")
        val separators = arrayOf("\n", "\n\n", "\n\n\n\n", "\r\n", "\n \n", "", "\r")
        val random = Random(7782); val hash = MessageDigest.getInstance("SHA-256")
        repeat(5000) {
            val input = buildString { repeat(random.nextInt(18)) { append(lines[random.nextInt(lines.size)]); append(separators[random.nextInt(separators.size)]) } }
            val output = ChapterSplitter.cleanBodyWatermarks(input)
            hash.update(byteArrayOf((output.length ushr 8).toByte(), output.length.toByte())); hash.update(output.toByteArray())
        }
        val digest = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        assertEquals("7a7722f048f44cf97059a0b82ba0919d9ab3cfbe59e52665a36bc6a58ecdfe8f", digest)
    }
}
