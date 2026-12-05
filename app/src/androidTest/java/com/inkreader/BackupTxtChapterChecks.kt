package com.inkreader

import android.content.Context
import android.net.Uri
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Optional private inputs and independently reviewed boundaries are never shipped as assets. */
object BackupTxtChapterChecks {
    suspend fun run(context: Context, source: File): JSONObject {
        val specs = JSONArray(File(source, "manifest.json").readText())
        require(specs.length() > 0)
        val repo = BookRepository(context)
        val rows = JSONArray()
        fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        suspend fun snapshot(id: Long) = repo.chapters(id).map { Triple(it.title, it.volume, hash(repo.chapterText(it))) }
        try {
            for (i in 0 until specs.length()) {
                val spec = specs.getJSONObject(i)
                val caseId = spec.getInt("id")
                val extension = spec.optString("extension", "txt")
                require(extension in setOf("txt", "docx"))
                val filename = spec.optString("filename", "corpus-$caseId.$extension")
                require(File(filename).name == filename && '\\' !in filename && filename.endsWith(".$extension"))
                val file = File(source, filename)
                val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                check(digest == spec.getString("sha256")) { "Private source changed: $caseId" }
                val options = SplitOptions(cleanWatermark = spec.optBoolean("cleanWatermark", true))
                val imported = repo.importResumable(listOf(Uri.fromFile(file)), ImportMode.SEPARATE, null,
                    options, ImportOrder.AUTO) { _, _ -> }
                check(imported.failed.isEmpty())
                val id = imported.bookIds.single()
                if (spec.has("bookTitle")) check(repo.book(id)!!.title == spec.getString("bookTitle")) {
                    "Wrong book title: $caseId"
                }
                val chapters = repo.chapters(id)
                check(chapters.size == spec.getInt("chapters")) { "Wrong chapter count: $caseId / ${chapters.size}" }
                spec.optJSONArray("titles")?.let { expected ->
                    check(chapters.map { it.title } == (0 until expected.length()).map(expected::getString)) {
                        "Wrong ordered titles: $caseId"
                    }
                }
                val bodies = chapters.map { repo.chapterText(it) }
                check(bodies.none { body -> body.all { it.isWhitespace() || it == '\uFFFC' } }) {
                    "Empty or object-only pseudo chapter: $caseId"
                }
                if (spec.optBoolean("actsAreChapters")) check(chapters.all { it.volume.isEmpty() })
                spec.optJSONArray("requiredBodyLines")?.let { expected ->
                    for (line in 0 until expected.length()) check(bodies.any { expected.getString(line) in it }) {
                        "Original marker was lost: $caseId"
                    }
                }
                val preview = repo.previewImport(listOf(Uri.fromFile(file)), ImportMode.SEPARATE, options, ImportOrder.AUTO)
                check(preview.estimatedChapters == chapters.size)
                val anchor = chapters.size / 2
                val offset = minOf(8, bodies[anchor].length)
                repo.addMark(Mark(bookId = id, chapterIndex = anchor, startOffset = offset, endOffset = offset))
                repo.updateProgress(id, anchor, offset, .5f)
                val marks = repo.marks(id)
                val before = snapshot(id)
                suspend fun unchanged(stage: String) {
                    check(snapshot(id) == before) { "Chapter structure/body changed: $caseId / $stage" }
                    check(repo.marks(id) == marks) { "Annotation changed: $caseId / $stage" }
                    check(repo.book(id)!!.let { it.lastChapterIndex == anchor && it.lastCharOffset == offset }) {
                        "Reading position changed: $caseId / $stage"
                    }
                }
                repo.resplitBook(id, options); unchanged("resplit")
                check(repo.undoBookChange(id) == 1); unchanged("undo")
                repo.prepareResplitSource(id, options).use { reconstructed ->
                    check(repo.previewImport(listOf(reconstructed.uri), ImportMode.SEPARATE,
                        reconstructed.options).estimatedChapters == chapters.size)
                    repo.resplitBook(id, reconstructed.options)
                }
                unchanged("streaming resplit")
                check(repo.undoBookChange(id) == 1); unchanged("streaming undo")
                repo.deleteBook(id)
                rows.put(JSONObject().put("id", caseId).put("chapters", chapters.size)
                    .put("previewResplitUndoAndAnchors", true))
            }
            return JSONObject().put("passed", specs.length()).put("failed", 0).put("cases", rows)
        } finally { repo.db.close() }
    }
}
