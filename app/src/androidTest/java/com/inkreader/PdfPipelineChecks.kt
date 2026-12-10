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
    suspend fun run(context: Context, verifyImages: Boolean = true, jpxBytes: ByteArray? = null): JSONObject {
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
            // Mixed text/vector/scan documents must retain complete visual pages in place.
            val mixed = File(context.cacheDir, "mixed-visual-pages.pdf")
            PDDocument().use { document ->
                repeat(4) { index ->
                    val page = PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle(200f, 300f))
                    if (index == 1) page.rotation = 90
                    document.addPage(page)
                    PDPageContentStream(document, page).use { stream ->
                        if (index == 0 || index == 3) {
                            stream.beginText(); stream.setFont(PDType1Font.HELVETICA, 12f)
                            stream.newLineAtOffset(10f, 250f)
                            stream.showText(if (index == 0) "BEFORE_VISUAL_PAGES" else "AFTER_VISUAL_PAGES")
                            stream.endText()
                        } else {
                            stream.setNonStrokingColor(255, 0, 0); stream.addRect(0f, 150f, 100f, 150f); stream.fill()
                            stream.setNonStrokingColor(0, 0, 255); stream.addRect(100f, 0f, 100f, 150f); stream.fill()
                            if (index == 2) {
                                val bitmap = android.graphics.Bitmap.createBitmap(40, 20, android.graphics.Bitmap.Config.ARGB_8888)
                                bitmap.eraseColor(android.graphics.Color.GREEN)
                                try {
                                    val image = com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(document, bitmap)
                                    stream.drawImage(image, 30f, 170f, 140f, 60f)
                                } finally { bitmap.recycle() }
                            }
                        }
                    }
                }
                document.save(mixed)
            }
            val visual = PdfParser().parse(mixed.readBytes(), mixed.name)
            check(visual.images.size == 2)
            val visualSource = checkNotNull(visual.sourceParts).joinToString("\n\n")
            val tokens = Regex("\\[\\[ink-image:([a-f0-9]{64}):[0-9]+:[0-9]+]]").findAll(visualSource).toList()
            check(tokens.size == 2 && visualSource.indexOf("BEFORE_VISUAL_PAGES") < tokens.first().range.first &&
                visualSource.indexOf("AFTER_VISUAL_PAGES") > tokens.last().range.last)
            val output = File(context.getExternalFilesDir(null), "pdf-image-audit-20261210").apply { mkdirs() }
            mixed.copyTo(File(output, mixed.name), overwrite = true)
            tokens.forEachIndexed { index, token ->
                val image = visual.images.getValue(token.groupValues[1])
                val imageBytes = image.readBytes()
                File(output, "page-${index + 2}.jpg").writeBytes(imageBytes)
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size)
                try {
                    check(if (index == 0) bitmap.width > bitmap.height else bitmap.height > bitmap.width)
                    fun closeColor(x: Float, y: Float, red: Boolean) {
                        val pixel = bitmap.getPixel((bitmap.width * x).toInt(), (bitmap.height * y).toInt())
                        check(if (red) android.graphics.Color.red(pixel) > 200 && android.graphics.Color.blue(pixel) < 50
                            else android.graphics.Color.blue(pixel) > 200 && android.graphics.Color.red(pixel) < 50)
                    }
                    if (index == 0) { closeColor(.25f, .75f, false); closeColor(.75f, .25f, true) }
                    else { closeColor(.1f, .1f, true); closeColor(.9f, .9f, false) }
                } finally { bitmap.recycle() }
            }
            val vectorOnly = File(context.cacheDir, "vector-only.pdf")
            PDDocument().use { document ->
                document.addPage(PDPage())
                val page = PDPage(); document.addPage(page)
                PDPageContentStream(document, page).use { stream ->
                    stream.setNonStrokingColor(0, 0, 255); stream.addRect(30f, 40f, 200f, 300f); stream.fill()
                }
                document.save(vectorOnly)
            }
            val vectors = PdfParser().parse(vectorOnly.readBytes(), vectorOnly.name)
            check(vectors.parts.size == 1 && vectors.parts.single().title == "第2页" && vectors.images.size == 1)
            if (jpxBytes != null) {
                val jpxFile = File(context.cacheDir, "jpx-image.pdf")
                PDDocument().use { document ->
                    val page = PDPage(com.tom_roush.pdfbox.pdmodel.common.PDRectangle(200f, 300f)); document.addPage(page)
                    val image = jpxBytes.inputStream().use { input ->
                        com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject(document, input,
                            com.tom_roush.pdfbox.cos.COSName.JPX_DECODE, 32, 32, 8,
                            com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE)
                    }
                    PDPageContentStream(document, page).use { stream ->
                        stream.beginText(); stream.setFont(PDType1Font.HELVETICA, 12f); stream.newLineAtOffset(10f, 250f)
                        stream.showText("JPX_IMAGE_TEXT"); stream.endText()
                        stream.drawImage(image, 20f, 30f, 160f, 100f)
                    }
                    document.save(jpxFile)
                }
                val jpx = PdfParser().parse(jpxFile.readBytes(), jpxFile.name)
                check(jpx.images.isNotEmpty() && jpx.parts.none { "〔图片〕" in it.content })
                val actual = jpx.images.values.single().readBytes()
                val decoded = android.graphics.BitmapFactory.decodeByteArray(actual, 0, actual.size)
                try {
                    val y = if (decoded.width == 32) .5f else .75f
                    val red = decoded.getPixel((decoded.width * .25f).toInt(), (decoded.height * y).toInt())
                    val blue = decoded.getPixel((decoded.width * .75f).toInt(), (decoded.height * y).toInt())
                    check(android.graphics.Color.red(red) > 200 && android.graphics.Color.blue(red) < 50)
                    check(android.graphics.Color.blue(blue) > 200 && android.graphics.Color.red(blue) < 50)
                } finally { decoded.recycle() }
                File(output, "jpx-page.png").writeBytes(actual)
                jpxFile.copyTo(File(output, jpxFile.name), overwrite = true)
                val imported = repo.importResumable(listOf(Uri.fromFile(jpxFile)), ImportMode.SEPARATE,
                    null, options, ImportOrder.SELECTION) { _, _ -> }
                check(imported.failed.isEmpty())
                val id = imported.bookIds.single()
                suspend fun assertStoredPicture() {
                    val refs = repo.chapters(id).flatMap { chapter ->
                        val text = repo.chapterText(chapter)
                        check("〔图片〕" !in text)
                        DocumentImages.references(repo.chapterRich(chapter, text.length))
                    }
                    check(refs.isNotEmpty() && refs.all { repo.files.imageFile(it).isFile })
                }
                assertStoredPicture()
                repo.resplitBook(id, options); assertStoredPicture()
                repo.deleteBook(id)
            }
            return JSONObject().put("passed", true).put("pagesAndChapters", 240).put("linesVerified", 6720)
                .put("jpxImageStoredAndResplit", jpxBytes != null)
                .put("mixedVisualPages", true).put("rotatedVectorAndImagePages", true).put("vectorOnlyPhysicalPageIndex", true)
                .put("blankPageAndInlineImage", inlineCorrect).put("times", times)
        } finally { repo.db.close() }
    }
}
