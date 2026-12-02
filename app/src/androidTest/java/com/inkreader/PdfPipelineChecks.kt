package com.inkreader

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import com.inkreader.parse.*
import com.tom_roush.pdfbox.pdmodel.*
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.json.JSONObject
import java.io.File

/** Offline generated PDF; reports no user document text. */
object PdfPipelineChecks {
    suspend fun run(context: Context, verifyImages: Boolean = true): JSONObject {
        DocumentParsers.init(context)
        val file = File(context.cacheDir, "pipeline.pdf")
        PDDocument().use { document ->
            repeat(240) { pageIndex ->
                val page = PDPage(); document.addPage(page)
                PDPageContentStream(document, page).use { stream ->
                    stream.beginText(); stream.setFont(PDType1Font.HELVETICA, 18f); stream.newLineAtOffset(45f, 730f)
                    stream.showText("Chapter ${pageIndex + 1} Journey"); stream.endText()
                    stream.beginText(); stream.setFont(PDType1Font.HELVETICA, 11f); stream.newLineAtOffset(45f, 690f)
                    repeat(28) { line ->
                        stream.showText("PAGE_${pageIndex}_LINE_${line} The travelers continued toward the distant town.")
                        stream.newLineAtOffset(0f, -19f)
                    }
                    stream.endText()
                }
            }
            document.save(file)
        }
        val times = JSONObject(); val repo = BookRepository(context)
        suspend fun <T> measure(label: String, block: suspend () -> T): T {
            val time = SystemClock.elapsedRealtime(); val cpu = android.os.Process.getElapsedCpuTime()
            return try { block() } finally { times.put(label, JSONObject().put("elapsedMs", SystemClock.elapsedRealtime() - time)
                .put("cpuMs", android.os.Process.getElapsedCpuTime() - cpu)) }
        }
        try {
            val uri = Uri.fromFile(file); val options = SplitOptions(cleanWatermark = false)
            val preview = measure("previewCold") { repo.previewImport(listOf(uri), ImportMode.SEPARATE, options) }
            val warm = measure("previewWarm") { repo.previewImport(listOf(uri), ImportMode.SEPARATE, options) }
            check(warm == preview && preview.estimatedChapters == 240)
            val result = measure("importWarm") { repo.importResumable(listOf(uri), ImportMode.SEPARATE, null, options, ImportOrder.SELECTION) { _, _ -> } }
            check(result.failed.isEmpty() && result.bookIds.size == 1)
            val chapters = repo.chapters(result.bookIds.single()); check(chapters.size == 240)
            chapters.forEachIndexed { i, ch ->
                val body = repo.chapterText(ch)
                check(ch.title == "Chapter ${i + 1} Journey")
                repeat(28) { line -> check(body.contains("PAGE_${i}_LINE_${line} ")) }
            }
            val inline = File(context.cacheDir, "inline.pdf")
            PDDocument().use { document ->
                document.addPage(PDPage()) // A blank page must not shift image/text page association.
                val page = PDPage(); document.addPage(page)
                PDPageContentStream(document, page).use { stream ->
                    stream.beginText(); stream.setFont(PDType1Font.HELVETICA, 12f); stream.newLineAtOffset(45f, 730f)
                    stream.showText("INLINE_PICTURE_SENTINEL remains before the embedded picture."); stream.endText()
                    val pixels = byteArrayOf(-1, 0, 0, 0, -1, 0, 0, 0, -1, -1, -1, 0)
                    @Suppress("DEPRECATION")
                    stream.appendRawCommands("q 30 0 0 30 45 600 cm BI /W 2 /H 2 /CS /RGB /BPC 8 ID\n".toByteArray() + pixels + "\nEI Q\n".toByteArray())
                }
                document.save(inline)
            }
            val parsed = PdfParser().parse(inline.readBytes(), "inline.pdf")
            val source = parsed.parts.joinToString("\n\n") { it.content }
            val inlineCorrect = parsed.images.size == 1 && source.contains("INLINE_PICTURE_SENTINEL") && source.contains("[[ink-image:")
            if (verifyImages) check(inlineCorrect)
            return JSONObject().put("passed", true).put("pagesAndChapters", 240).put("linesVerified", 6720)
                .put("blankPageAndInlineImage", inlineCorrect).put("times", times)
        } finally { repo.db.close() }
    }
}
