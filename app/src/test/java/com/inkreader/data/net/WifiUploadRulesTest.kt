package com.inkreader.data.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** WiFi 传书的两条纯规则：口令校验、文件名消毒。都不依赖 Android 运行时。 */
class WifiUploadRulesTest {
    @Test fun pendingListExcludesIncompleteUploads() {
        val dir = Files.createTempDirectory("wifi-pending").toFile()
        try {
            File(dir, ".incoming").apply { mkdirs() }.resolve("upload.part").writeText("incomplete")
            val stale = File(dir, ".incoming/old.part").apply { writeText("interrupted") }
            stale.setLastModified(System.currentTimeMillis() - WifiInbox.MAX_AGE_MS - 60_000)
            File(dir, "ready.epub").writeText("complete")
            assertEquals(listOf("ready.epub"), WifiInbox.pendingFiles(dir).map { it.name })
            assertEquals(1, WifiInbox.sweep(dir))
            assertFalse(stale.exists())
            assertTrue(File(dir, ".incoming/upload.part").isFile)
        } finally { dir.deleteRecursively() }
    }
    @Test fun paddedBase64AndMalformedNames() {
        for (name in listOf("a", "ab", "abc", "书名.epub")) {
            val encoded = java.util.Base64.getUrlEncoder().encodeToString(name.toByteArray())
            assertEquals(name, FileNames.decodeUploadName(encoded))
        }
        for (name in listOf("test", "A===", "Y=Q=", "YR==")) {
            assertEquals(name, FileNames.decodeUploadName(name))
        }
    }

    @Test fun unicodeNamesFitAndroidFilesystemByteLimit() {
        val result = FileNames.sanitize("书".repeat(95) + ".epub", "fallback")
        assertTrue(result.toByteArray().size <= 220)
        assertTrue(result.endsWith(".epub"))
        assertTrue(FileNames.sanitize("x." + "a".repeat(500), "fallback").length <= 96)
    }

    private val token = "0123456789abcdef0123456789abcdef"

    @Test
    fun tokenGate_acceptsExactPathAndTrailingSlash() {
        assertTrue(TokenGate.matches("/t/$token", token))
        assertTrue(TokenGate.matches("/t/$token/", token))
    }

    @Test
    fun tokenGate_rejectsWrongOrMissingToken() {
        assertFalse(TokenGate.matches("/", token))
        assertFalse(TokenGate.matches("/t/", token))
        assertFalse(TokenGate.matches("/t/deadbeef", token))
        // 端口/前缀不同也不能放过
        assertFalse(TokenGate.matches("/t/$token/extra", token))
        assertFalse(TokenGate.matches(null, token))
        // 空口令时任何路径都不该通过
        assertFalse(TokenGate.matches("/t/", ""))
        assertFalse(TokenGate.matches("/t/", token))
    }

    @Test
    fun sanitize_stripsDirectoryTraversal() {
        assertEquals("passwd", FileNames.sanitize("../../etc/passwd", "fallback"))
        assertEquals("a.txt", FileNames.sanitize("C:\\temp\\a.txt", "fallback"))
        assertEquals("b.epub", FileNames.sanitize("/sdcard/books/b.epub", "fallback"))
    }

    @Test
    fun sanitize_keepsOrdinaryName() {
        assertEquals("三体.epub", FileNames.sanitize("三体.epub", "fallback"))
        assertEquals("my book.pdf", FileNames.sanitize("my book.pdf", "fallback"))
    }

    @Test
    fun sanitize_rejectsBlankAndDotNames() {
        assertEquals("fallback", FileNames.sanitize("", "fallback"))
        assertEquals("fallback", FileNames.sanitize(null, "fallback"))
        assertEquals("fallback", FileNames.sanitize("   ", "fallback"))
        assertEquals("fallback", FileNames.sanitize(".", "fallback"))
        assertEquals("fallback", FileNames.sanitize("..", "fallback"))
    }

    @Test
    fun sanitize_stripsControlCharactersAndReservedChars() {
        val cleaned = FileNames.sanitize("bad\u0000name\u0007:?*.txt", "fallback")
        assertFalse(cleaned.contains('\u0000'))
        assertFalse(cleaned.contains('\u0007'))
        assertFalse(cleaned.contains(':'))
        assertTrue(cleaned.endsWith(".txt"))
    }

    @Test
    fun sanitize_truncatesLongNamesButKeepsExtension() {
        val longName = "长".repeat(200) + ".epub"
        val cleaned = FileNames.sanitize(longName, "fallback")
        assertTrue("长度应被收敛到 96 以内，实际 ${cleaned.length}", cleaned.length <= 96)
        assertTrue(cleaned.endsWith(".epub"))
    }

    @Test
    fun uniqueDest_doesNotOverwriteExistingFile() {
        val dir = Files.createTempDirectory("wifi-upload").toFile()
        try {
            val first = FileNames.uniqueDest(dir, "a.txt")
            assertEquals("a.txt", first.name)
            first.writeText("1")
            val second = FileNames.uniqueDest(dir, "a.txt")
            assertEquals("a-1.txt", second.name)
            second.writeText("2")
            val third = FileNames.uniqueDest(dir, "a.txt")
            assertEquals("a-2.txt", third.name)
            assertNotEquals(first.name, second.name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun uniqueDest_handlesNameWithoutExtension() {
        val dir = Files.createTempDirectory("wifi-upload").toFile()
        try {
            File(dir, "README").writeText("x")
            assertEquals("README-1", FileNames.uniqueDest(dir, "README").name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun decodeUploadName_handlesBase64UrlAndPlainText() {
        // 网页端：URL-safe Base64（UTF-8，无填充）
        val encoded = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("书名.epub".toByteArray(Charsets.UTF_8))
        assertEquals("书名.epub", FileNames.decodeUploadName(encoded))
        // 直接给明文名的客户端（curl）也能用
        assertEquals("plain.txt", FileNames.decodeUploadName("plain.txt"))
        // 空值/纯空白当作没给
        assertEquals(null, FileNames.decodeUploadName(null))
        assertEquals(null, FileNames.decodeUploadName("   "))
    }

    @Test
    fun decodeUploadName_fallsBackWhenNotBase64() {
        // 含非法字符，解码失败后按原文返回，交给 sanitize 收敛
        assertEquals("../../etc/passwd", FileNames.decodeUploadName("../../etc/passwd"))
        assertEquals("a b.txt", FileNames.decodeUploadName("a b.txt"))
    }

    @Test
    fun sweep_removesOnlyStaleFiles() {
        val dir = Files.createTempDirectory("wifi-inbox-sweep").toFile()
        try {
            val old = File(dir, "old.epub").apply { writeText("x") }
            val fresh = File(dir, "fresh.epub").apply { writeText("y") }
            val now = System.currentTimeMillis()
            old.setLastModified(now - WifiInbox.MAX_AGE_MS - 60_000)
            fresh.setLastModified(now - 60_000)

            val deleted = WifiInbox.sweep(dir, now)

            assertEquals(1, deleted)
            assertFalse("过期文件应被清掉", old.exists())
            assertTrue("新文件必须留着", fresh.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun discard_removesOnlyGivenFiles() {
        val dir = Files.createTempDirectory("wifi-inbox-discard").toFile()
        try {
            val a = File(dir, "a.txt").apply { writeText("a") }
            val b = File(dir, "b.txt").apply { writeText("b") }
            val removed = WifiInbox.discard(listOf(a, File(dir, "missing.txt")))
            assertEquals(1, removed)
            assertFalse(a.exists())
            assertTrue(b.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

}
