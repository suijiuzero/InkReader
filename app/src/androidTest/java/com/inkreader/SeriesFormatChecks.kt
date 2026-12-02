package com.inkreader

import android.content.Context
import android.net.Uri
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Private inputs stay in disposable device storage; reports contain only counts and digests. */
object SeriesFormatChecks {
    suspend fun run(context: Context, source: File): JSONObject {
        val expected = JSONArray(File(source, "expected.json").readText())
        val repo = BookRepository(context)
        val rows = JSONArray()
        fun hash(raw: String) = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        try {
            for (i in 0 until expected.length()) {
                val item = expected.getJSONObject(i)
                val file = File(source, "format-${item.getInt("id")}.txt")
                val options = SplitOptions(cleanWatermark = false, stripLeadingTitle = false)
                val preview = repo.previewImport(listOf(Uri.fromFile(file)), ImportMode.SEPARATE, options, ImportOrder.SELECTION)
                val imported = repo.importResumable(listOf(Uri.fromFile(file)), ImportMode.SEPARATE, null, options, ImportOrder.SELECTION) { _, _ -> }
                check(imported.failed.isEmpty() && imported.bookIds.size == 1)
                val id = imported.bookIds.single()
                suspend fun verify() {
                    val chapters = repo.chapters(id)
                    check(chapters.size == item.getInt("chapters")) { "Series chapter count differs: id=$i" }
                    check(hash(chapters.joinToString("\n") { it.title }) == item.getString("titleSHA256")) { "Series titles differ: id=$i" }
                    val bodies = item.getJSONArray("bodySHA256")
                    for ((j, chapter) in chapters.withIndex()) {
                        val body = repo.chapterText(chapter).filterNot { it.isWhitespace() }
                        check(hash(body) == bodies.getString(j)) { "Series body changed: id=$i chapter=$j" }
                    }
                }
                check(preview.estimatedChapters == item.getInt("chapters")) {
                    "Series preview differs: id=$i expected=${item.getInt("chapters")} actual=${preview.estimatedChapters} failed=${preview.failedFiles}"
                }; verify()
                val resplit = repo.resplitBook(id, options)
                check(resplit == item.getInt("chapters")) { "Series resplit differs: id=$i actual=$resplit" }; verify()
                check(repo.undoBookChange(id) == 1); verify()
                rows.put(JSONObject().put("id", item.getInt("id")).put("chapters", item.getInt("chapters"))
                    .put("previewImportResplitUndoMatch", true))
            }
            return JSONObject().put("passed", true).put("books", rows)
        } finally { repo.db.close() }
    }
}
