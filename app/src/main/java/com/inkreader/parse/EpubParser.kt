package com.inkreader.parse

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream

/**
 * EPUB 解析。
 *
 * EPUB 本质也是 ZIP + XML，和 docx 一样不引第三方库，直接用系统自带 XmlPullParser：
 *  `META-INF/container.xml` → 找到 .opf → 读 metadata（书名/作者）、manifest（文件清单）、
 *  spine（**阅读顺序**，这才是章节顺序的权威来源，不能按压缩包里的文件名排）。
 *
 * 优先使用 XHTML 正文标题，同一文件内可按明确标记的层级编号再分章。
 * 缺少正文标题时使用 `<title>` 或序号。
 */
class EpubParser : DocumentParser {

    override val format: DocumentFormat = DocumentFormat.EPUB

    private class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String
    )

    private class Opf(
        val title: String?,
        val author: String?,
        val items: List<ManifestItem>,
        val spine: List<String>
    )

    override fun parse(bytes: ByteArray, displayName: String): ParsedDoc {
        val entries = readEntries(bytes)
        if (entries.isEmpty()) throw ParseException(ParseErrorCode.CORRUPTED, format, "压缩包为空")
        return parseArchive(displayName, entries::get, deferredImages = false)
    }

    internal fun parse(archive: EpubArchive.Reader, displayName: String): ParsedDoc =
        parseArchive(displayName, archive::read, deferredImages = true)

    private fun parseArchive(displayName: String, load: (String) -> ByteArray?, deferredImages: Boolean): ParsedDoc {
        val container = load("META-INF/container.xml")
            ?: throw ParseException(ParseErrorCode.CORRUPTED, format, "缺少 container.xml")
        val opfPath = parseContainer(container)
            ?: throw ParseException(ParseErrorCode.CORRUPTED, format, "container.xml 里没有 rootfile")
        val opfBytes = load(opfPath)
            ?: throw ParseException(ParseErrorCode.CORRUPTED, format, "缺少 $opfPath")
        val opf = parseOpf(opfBytes)
            ?: throw ParseException(ParseErrorCode.CORRUPTED, format, "无法解析 $opfPath")

        val baseDir = opfPath.substringBeforeLast('/', "")
        val byId = opf.items.associateBy { it.id }
        val navIds = opf.items
            .filter { item -> item.properties.split(Regex("\\s+")).any { it.equals("nav", ignoreCase = true) } }
            .map { it.id }
            .toSet()

        val parts = ArrayList<ChapterSplitter.Part>()
        val sourceBodies = ArrayList<String>()
        val media = EmbeddedImages()

        fun addFrom(item: ManifestItem) {
            val href = resolve(baseDir, item.href)
            val raw = load(href) ?: throw ParseException(ParseErrorCode.CORRUPTED, format, "缺少正文 $href")
            val html = HtmlTextExtractor.decodeHtml(raw)
            val base = href.substringBeforeLast('/', "")
            val ex = HtmlTextExtractor.extract(html) { reference -> media.fromArchive(reference, base, load, deferredImages) }
            if (ex.paragraphs.isEmpty()) return
            val content = ex.paragraphs.joinToString("\n\n") { it.text }.trim()
            if (content.isEmpty()) return
            sourceBodies += content
            val headingIndex = ex.paragraphs.indexOfFirst { it.level >= 0 }
            val heading = ex.paragraphs.getOrNull(headingIndex)?.text?.trim()
            val title = heading?.takeIf { it.isNotEmpty() }?.take(240)
                ?: ex.title?.takeIf { it.isNotBlank() }?.take(240)
                ?: "第 ${parts.size + 1} 章"
            val numbered = ex.paragraphs.mapIndexedNotNull { index, para ->
                if (para.level >= 0) ChapterSplitter.hierarchicalNumber(para.text)?.let { index to it } else null
            }
            if (numbered.size >= 2 && numbered.any { it.second.size > 1 }) {
                val start = numbered.first().first
                if (start > 0) parts += ChapterSplitter.Part(title, ex.paragraphs.take(start).joinToString("\n\n") { it.text })
                numbered.forEachIndexed { index, (line, _) ->
                    val end = numbered.getOrNull(index + 1)?.first ?: ex.paragraphs.size
                    val name = ex.paragraphs[line].text
                    val body = ex.paragraphs.subList(line + 1, end).joinToString("\n\n") { it.text }
                    parts += ChapterSplitter.Part(name.take(240), body.ifEmpty { name })
                }
                return
            }
            val body = if (ex.paragraphs.size > 1 && headingIndex >= 0)
                ex.paragraphs.filterIndexed { index, _ -> index != headingIndex }
                    .joinToString("\n\n") { it.text }.trim() else content
            parts += ChapterSplitter.Part(title, body.ifEmpty { content })
        }

        for (idref in opf.spine) {
            if (idref in navIds) continue
            val item = byId[idref] ?: throw ParseException(ParseErrorCode.CORRUPTED, format, "缺少 spine 条目 $idref")
            addFrom(item)
        }

        // spine 不可用（少见）时退回 manifest 里的正文文件顺序
        if (parts.isEmpty()) {
            opf.items
                .filter { it.id !in navIds && isContentType(it.mediaType, it.href) }
                .forEach { addFrom(it) }
        }

        if (parts.isEmpty()) throw ParseException(ParseErrorCode.NO_CONTENT, format)

        val title = opf.title?.takeIf { it.isNotBlank() }
            ?: ChapterSplitter.titleFromFileName(displayName)
        return ParsedDoc(title, opf.author.orEmpty(), parts, format, sourceParts = sourceBodies, images = media.images)
    }

    private fun isContentType(mediaType: String, href: String): Boolean {
        if (mediaType.isNotEmpty()) {
            return mediaType.contains("xhtml", true) || mediaType.contains("html", true)
        }
        val ext = href.substringAfterLast('.', "").lowercase()
        return ext == "xhtml" || ext == "html" || ext == "htm"
    }

    // ---------------------------------------------------------------- ZIP

    private fun normalize(path: String): String {
        var p = path.trim()
        while (p.startsWith("./")) p = p.substring(2)
        return p.trimStart('/')
    }

    /**
     * 读出所有「可能是正文」的条目。
     *
     * 图片/字体/音频体积大且用不到，按扩展名跳过（顺带控制内存）；
     * 任何正文条目超限或 ZIP 读取错误都会中止，不导入缺页版本。
     */
    private fun readEntries(bytes: ByteArray): Map<String, ByteArray> = EpubArchive.read(bytes)

    // ---------------------------------------------------------------- XML

    private fun parseContainer(xml: ByteArray): String? = runCatching {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(ByteArrayInputStream(xml), null)
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG && local(p.name) == "rootfile") {
                val path = attr(p, "full-path")
                if (!path.isNullOrBlank()) return@runCatching normalize(path)
            }
            ev = p.next()
        }
        null
    }.getOrNull()

    private fun parseOpf(xml: ByteArray): Opf? = runCatching {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(ByteArrayInputStream(xml), null)

        var title: String? = null
        var author: String? = null
        var textTarget: String? = null
        val items = ArrayList<ManifestItem>()
        val spine = ArrayList<String>()
        var inMetadata = false

        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (local(p.name)) {
                    "metadata" -> inMetadata = true
                    "title" -> if (inMetadata) textTarget = "title"
                    "creator" -> if (inMetadata) textTarget = "creator"
                    "item" -> {
                        val id = attr(p, "id").orEmpty()
                        val href = attr(p, "href").orEmpty()
                        if (id.isNotEmpty() && href.isNotEmpty()) {
                            items += ManifestItem(
                                id = id,
                                href = href,
                                mediaType = attr(p, "media-type").orEmpty(),
                                properties = attr(p, "properties").orEmpty()
                            )
                        }
                    }

                    "itemref" -> {
                        val idref = attr(p, "idref")
                        val linear = attr(p, "linear")
                        if (!idref.isNullOrBlank() && !linear.equals("no", true)) spine += idref
                    }
                }

                XmlPullParser.TEXT -> {
                    val t = p.text?.trim().orEmpty()
                    if (t.isNotEmpty() && inMetadata) {
                        when (textTarget) {
                            "title" -> if (title.isNullOrBlank()) title = t
                            "creator" -> if (author.isNullOrBlank()) author = t
                        }
                    }
                }

                XmlPullParser.END_TAG -> when (local(p.name)) {
                    "metadata" -> inMetadata = false
                    "title", "creator" -> textTarget = null
                }
            }
            ev = p.next()
        }
        if (items.isEmpty()) null else Opf(title, author, items, spine)
    }.getOrNull()

    /** 把 manifest 里的相对路径解析成压缩包内的绝对路径（处理 ./ 与 ../） */
    private fun resolve(baseDir: String, href: String): String = EpubArchive.resolve(baseDir, href)

    private fun attr(parser: XmlPullParser, name: String): String? {
        return parser.getAttributeValue(null, name)
            ?: run {
                for (i in 0 until parser.attributeCount) {
                    if (local(parser.getAttributeName(i)) == name) return@run parser.getAttributeValue(i)
                }
                null
            }
    }

    private fun local(name: String?): String {
        if (name == null) return ""
        val i = name.indexOf(':')
        return if (i >= 0) name.substring(i + 1) else name
    }

}
