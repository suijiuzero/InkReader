package com.inkreader

import android.content.Context
import android.net.Uri
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.parse.*
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Reports only counts/digests; optional local input never becomes a test fixture. */
object NumberedEpubChecks {
    suspend fun run(context: Context, input: File?, expected: File?): JSONObject {
        val fixture = File(context.cacheDir, "nested-headings.epub")
        val titles = listOf("第000章 开端", "第001章 后续", "第002章 终点")
        ZipOutputStream(fixture.outputStream()).use { zip ->
            fun add(name: String, value: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry()
            }
            add("META-INF/container.xml", "<container><rootfiles><rootfile full-path='book.opf'/></rootfiles></container>")
            add("book.opf", "<package><metadata><title>Nested headings</title></metadata><manifest>" +
                titles.indices.joinToString("") { "<item id='c$it' href='${3-it}.xhtml' media-type='application/xhtml+xml'/>" } +
                "</manifest><spine>" + titles.indices.joinToString("") { "<itemref idref='c$it'/>" } + "</spine></package>")
            titles.forEachIndexed { i, title ->
                val heading = title.replace(" ", "<br/>")
                add("${3-i}.xhtml", "<html><head><title>Generic</title></head><body><h2><img src='missing.png'/><div>$heading</div></h2><p>BODY_$i</p></body></html>")
            }
        }
        val parsed = EpubParser().parse(fixture.readBytes(), "nested.epub")
        check(parsed.parts.map { it.title } == titles)
        check(parsed.parts.withIndex().all { (i, p) -> p.content.contains("BODY_$i") && !p.content.contains(titles[i]) })
        val repo = BookRepository(context)
        try {
            suspend fun import(file: File, count: Int, digests: List<String>?, mode: SplitMode,
                clean: Boolean = false, bodySamples: List<Pair<String, String>>? = null): Int {
                val uri = Uri.fromFile(file)
                val options = SplitOptions(mode = mode, cleanWatermark = clean)
                val preview = repo.previewImport(listOf(uri), ImportMode.SEPARATE, options, ImportOrder.AUTO)
                val result = repo.importResumable(listOf(uri), ImportMode.SEPARATE, null, options, ImportOrder.AUTO) { _, _ -> }
                check(result.failed.isEmpty() && result.bookIds.size == 1) {
                    "Numbered EPUB import failed: synthetic=${file == fixture}, mode=$mode" +
                        if (file == fixture) ", reasons=${result.failed.map { it.reason }}" else ""
                }
                val chapters = repo.chapters(result.bookIds.single())
                check(preview.estimatedChapters == chapters.size) { "Preview/import mismatch" }
                val numbered = chapters.filter { Regex("^第[0-9]+章").containsMatchIn(it.title) }
                check(numbered.size == count) { "Numbered chapter count mismatch: ${numbered.size}" }
                numbered.forEachIndexed { i, chapter ->
                    check(ChapterSplitter.chapterOrderFromTitle(chapter.title) == i) { "Chapter number mismatch at $i" }
                    if (digests != null) check(DocumentImages.hash(chapter.title.toByteArray()) == digests[i]) { "Title mismatch at $i" }
                    val text = repo.chapterText(chapter)
                    check(text.isNotBlank())
                    bodySamples?.get(i)?.let { (start, end) ->
                        check(text.contains(start) && text.contains(end)) { "Body/title mismatch at $i" }
                    }
                    if (mode == SplitMode.SMART) check(text.lineSequence().none { it.trim() == chapter.title }) { "Duplicate heading at $i" }
                }
                check(repo.sortChaptersByTitle(result.bookIds.single()) == BookRepository.ChapterSortResult.ALREADY_SORTED)
                repo.deleteBook(result.bookIds.single())
                return chapters.size
            }
            import(fixture, 3, titles.map { DocumentImages.hash(it.toByteArray()) }, SplitMode.SMART)
            import(fixture, 3, null, SplitMode.STRICT_CHAP)
            var count = 0
            if (input != null && expected != null) {
                val manifest = JSONObject(expected.readText())
                val hashes = manifest.getJSONArray("titles").let { array -> (0 until array.length()).map { array.getString(it) } }
                val samples = manifest.getJSONArray("bodies").let { array -> (0 until array.length()).map {
                    array.getJSONArray(it).let { pair -> pair.getString(0) to pair.getString(1) }
                } }
                count = import(input, hashes.size, hashes, SplitMode.SMART, bodySamples = samples)
                import(input, hashes.size, hashes, SplitMode.SMART, clean = true, bodySamples = samples)
                import(input, hashes.size, hashes, SplitMode.STRICT_CHAP)
            }
            return JSONObject().put("passed", true).put("syntheticModes", 2)
                .put("localBookChapters", count).put("localBookModes", if (input == null) 0 else 3)
        } finally { repo.db.close() }
    }
}
