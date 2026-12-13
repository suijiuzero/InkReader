package com.inkreader.parse

/** Only book metadata is cleaned. File order, source labels and chapter titles keep the original name. */
data class BookIdentity(val title: String, val author: String) {
    companion object {
        private val site = Regex("""(?i)\s*[-_ ]*[(（【\[]?(?:www\.)?(?:z-library|z-lib|1lib|b-ok|zlibrary|zxcs|知轩藏书|笔趣阁|海量电子书)[^()（）【】\[\]]{0,110}[)）】\]]?\s*$""")
        private val noise = Regex("""(?i)\s*(?:[(（【\[](?:校对版|精校版|全本|完结|完整版|精校全本|txt|epub|电子书|副本|copy)[)）】\]]|[-_ ]+(?:副本|copy|精校版|校对版|全本|完结))\s*$""")
        private val signature = Regex("""(?i)(?:^|[\s_—-]|(?<=》))(?:作者|作家|著者|author)\s*[:：]\s*([^\r\n]{1,48})$""")
        private val byline = Regex("""(?im)^[\t 　]*(?:作者|著者|author)[\t 　]*[:：][\t 　]*([^\r\n]{1,48})$""")
        private val brackets = Regex("""^(.+?)[(（]([^()（）]{1,30})[)）]$""")
        private val edition = Regex("""(?i).*(?:版|篇|卷|册|部|集|修订|完结|全本|番外|校对|[0-9]|上|中|下)$""")
        private fun clean(s: String): String {
            var value = s.trim()
            repeat(4) { value = value.replace(site, "").replace(noise, "").trim() }
            return value
        }
        private fun valid(s: String) = s.any(Char::isLetterOrDigit) && !s.equals("unknown", true) && s !in listOf("未知", "佚名", "无名氏")
        private fun parse(raw: String, file: Boolean): BookIdentity {
            var title = clean(raw)
            var author = ""
            val label = signature.find(title)
            if (label != null) {
                author = label.groupValues[1].trim()
                title = clean(title.take(label.range.first))
            } else if (file && site.containsMatchIn(raw)) {
                val suffix = brackets.matchEntire(title)
                if (suffix != null && !edition.matches(suffix.groupValues[2])) {
                    title = suffix.groupValues[1].trim()
                    author = suffix.groupValues[2].trim()
                }
            }
            return BookIdentity(title.removeSurrounding("《", "》").trim(), author.takeIf(::valid).orEmpty())
        }
        fun resolve(name: String, metadata: String? = null, author: String = "", head: String = ""): BookIdentity {
            val base = ChapterSplitter.titleFromFileName(name)
            val labeled = Regex("""^书名[：:]\s*""")
            val file = parse(base, true)
            val meta = parse(metadata.orEmpty().trim().replace(labeled, ""), true)
            val chosen = meta.title.takeIf { valid(it) && !it.startsWith("作者：") && !it.startsWith("作者:") &&
                !it.startsWith("http", true) && !it.startsWith("www.", true) && it != "正文" }
                ?: file.title.takeIf(::valid) ?: base
            val writer = listOf(author.trim(), meta.author, byline.find(head)?.groupValues?.get(1)?.trim().orEmpty(), file.author)
                .firstOrNull(::valid).orEmpty()
            return BookIdentity(chosen, writer)
        }
        fun key(title: String) = parse(title, true).title.filterNot(Char::isWhitespace).lowercase()
    }
}
