package com.inkreader.parse

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** 严格读取 EPUB 文本；任一必需条目超限或 CRC 错误向上报告，不返回半本书。 */
object EpubArchive {
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
    private val RETAINED_EXT = setOf("xhtml", "html", "htm", "xml", "opf", "ncx", "txt", "png", "jpg", "jpeg", "gif", "webp", "bmp")
    private fun normalize(path: String): String {
        var p = path.trim()
        while (p.startsWith("./")) p = p.substring(2)
        return p.trimStart('/')
    }

    fun read(bytes: ByteArray, maxEntry: Long = 8L * 1024 * 1024,
             maxTotal: Long = 96L * 1024 * 1024,
             maxInflated: Long = 256L * 1024 * 1024, maxImageEntry: Long = 16L * 1024 * 1024): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var retained = 0L
        var inflated = 0L
        var count = 0
        val buffer = ByteArray(32 * 1024)
        ZipInputStream(bytes.inputStream().buffered()).use { zip ->
            while (true) {
                ParseCancellation.checkpoint()
                val entry = zip.nextEntry ?: break
                check(++count <= 10000) { "EPUB 条目过多" }
                val name = normalize(entry.name)
                val isImage = name.substringAfterLast('.', "").lowercase() in IMAGE_EXT
                val keep = !entry.isDirectory && name.substringAfterLast('.', "").lowercase() in RETAINED_EXT
                val data = if (keep) ByteArrayOutputStream() else null
                var size = 0L
                while (true) {
                    ParseCancellation.checkpoint()
                    val n = zip.read(buffer)
                    if (n < 0) break
                    size += n
                    inflated += n
                    check(inflated <= maxInflated) { "EPUB 解压数据超限" }
                    if (keep) {
                        retained += n
                        check(size <= (if (isImage) maxImageEntry else maxEntry) && retained <= maxTotal) { "EPUB 正文超限，未导入不完整书籍" }
                        data!!.write(buffer, 0, n)
                    }
                }
                zip.closeEntry()
                if (data != null) {
                    check(!out.containsKey(name)) { "重复的 EPUB 条目 $name" }
                    out[name] = data.toByteArray()
                }
            }
        }
        return out
    }

    /** Index the archive once, then inflate and verify only members needed by the parser. */
    internal class Reader(private val zip: ZipFile, private val checkActive: () -> Unit = {}) {
        private val entries = HashMap<String, ZipEntry>()

        init {
            check(zip.size() <= 10000) { "EPUB 条目过多" }
            var inflated = 0L
            var textBytes = 0L
            for (entry in zip.entries()) {
                checkActive()
                ParseCancellation.checkpoint()
                check(entry.size in 0..(256L * 1024 * 1024 - inflated)) { "EPUB 解压数据超限" }
                inflated += entry.size
                val name = normalize(entry.name)
                val extension = name.substringAfterLast('.', "").lowercase()
                if (!entry.isDirectory && extension in RETAINED_EXT) {
                    if (extension !in IMAGE_EXT) {
                        textBytes += entry.size
                        if (textBytes > 96L * 1024 * 1024) throw ParseException(ParseErrorCode.TOO_LARGE, DocumentFormat.EPUB)
                    }
                    check(entries.put(name, entry) == null) { "重复的 EPUB 条目 $name" }
                }
            }
        }

        fun read(path: String): ByteArray? {
            val name = normalize(path)
            val entry = entries[name] ?: return null
            val limit = if (name.substringAfterLast('.', "").lowercase() in IMAGE_EXT) 16 else 8
            check(entry.size <= limit * 1024 * 1024L) { "EPUB 条目超限" }
            val bytes = ByteArray(entry.size.toInt())
            val checksum = CRC32()
            zip.getInputStream(entry).use { input ->
                var offset = 0
                while (offset < bytes.size) {
                    checkActive()
                    ParseCancellation.checkpoint()
                    val count = input.read(bytes, offset, minOf(32 * 1024, bytes.size - offset))
                    check(count > 0) { "EPUB 条目不完整" }
                    checksum.update(bytes, offset, count)
                    offset += count
                }
                check(input.read() == -1 && checksum.value == entry.crc) { "EPUB 条目校验失败" }
            }
            return bytes
        }
    }

    fun resolve(baseDir: String, href: String): String {
        val clean = href.substringBefore('#').substringBefore('?')
        val decoded = runCatching { java.net.URLDecoder.decode(clean.replace("+", "%2B"), "UTF-8") }.getOrDefault(clean)
        val raw = if (decoded.startsWith("/")) decoded.trimStart('/') else "$baseDir/$decoded"
        val out = ArrayList<String>()
        for (seg in raw.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out += seg
            }
        }
        return out.joinToString("/")
    }

}
