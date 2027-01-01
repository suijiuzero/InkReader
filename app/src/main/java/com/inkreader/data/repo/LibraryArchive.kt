package com.inkreader.data.repo

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.util.AtomicFile
import com.inkreader.data.db.InkDb
import com.inkreader.data.file.FileStore
import com.inkreader.data.model.ReaderBackground
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** 逻辑备份不复制活动数据库；正文按流读写，所有内容校验完才修改书库。 */
class LibraryArchive(private val context: Context, private val db: InkDb, private val files: FileStore) {
    companion object {
        private val gate = Any()
        private const val MAX_BYTES = 4L * 1024 * 1024 * 1024
        private val pathPattern = Regex("(?:library\\.json|fonts/[a-f0-9]{64}\\.ttf|(?:chapters|rich)/[0-9]+/[0-9]+\\.(?:txt|rich)|covers/[0-9]+\\.bin|notes/[0-9]+\\.json|(?:images|backgrounds)/[a-f0-9]{64}\\.img)")
        private val preferenceKeys = setOf("font_size", "line_height", "para_spacing", "font", "theme", "page_mode", "page_animation",
            "margin", "volume_key_turn", "tag_sound", "chapter_flash", "indent", "brightness", "letter_spacing", "shelf_sort", "shelf_view", "tts_rate", "tts_pitch", "tts_timer")
        private fun checkpoint() { if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException() }

        private fun MessageDigest.finishHex(): String = buildString(64) {
            val digits = "0123456789abcdef"
            for (byte in digest()) {
                val value = byte.toInt() and 255
                append(digits[value ushr 4])
                append(digits[value and 15])
            }
        }
    }
    private val notes = File(context.filesDir, "recognition-notes")
    private val backgrounds = ReaderBackgroundRepository(context, db, files)
    private fun rows(table: String, where: String = "", args: Array<String>? = null): JSONArray = JSONArray().also { out ->
        db.readableDatabase.rawQuery("SELECT * FROM $table $where", args).use { cursor ->
            while (cursor.moveToNext()) out.put(JSONObject().also { row -> cursor.columnNames.forEachIndexed { i, name ->
                row.put(name, when (cursor.getType(i)) { Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                    Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i); Cursor.FIELD_TYPE_NULL -> JSONObject.NULL; else -> cursor.getString(i) })
            } })
        }
    }
    private fun values(row: JSONObject, table: String): ContentValues {
        val columns = db.readableDatabase.rawQuery("PRAGMA table_info($table)", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }
        return ContentValues().apply { row.keys().forEach { key ->
            require(key in columns) { "Unexpected $table field" }
            if (key != "id") when (val value = row.get(key)) {
                JSONObject.NULL -> putNull(key); is String -> { require(value.length <= 1000000); put(key, value) }
                is Double -> { require(value.isFinite()); put(key, value) }; is Number -> put(key, value.toLong())
                else -> error("Invalid field")
            }
        } }
    }
    fun write(output: OutputStream, bookId: Long? = null, fastCompression: Boolean = false) = synchronized(gate) {
        db.inTransaction {
            val books = rows("books", if (bookId == null) "ORDER BY id" else "WHERE id=?", bookId?.let { arrayOf(it.toString()) })
            require(bookId == null || books.length() == 1)
            val entries = JSONObject()
            val backgroundKeys = if (bookId == null) backgrounds.favoriteKeys().toMutableSet() else mutableSetOf()
            val globalBackground = if (bookId == null) backgrounds.global() else null
            globalBackground?.assetKey?.let { backgroundKeys += it }
            ZipOutputStream(output.buffered()).use { zip ->
                if (fastCompression) zip.setLevel(java.util.zip.Deflater.BEST_SPEED)
                val buffer = ByteArray(32768)
                val hash = MessageDigest.getInstance("SHA-256")
                fun add(name: String, file: File) {
                    checkpoint(); require(pathPattern.matches(name))
                    zip.putNextEntry(ZipEntry(name)); var size = 0L
                    AtomicFile(file).openRead().use { input ->
                        while (true) { checkpoint(); val n = input.read(buffer); if (n < 0) break
                            hash.update(buffer, 0, n); zip.write(buffer, 0, n); size += n }
                    }
                    zip.closeEntry()
                    entries.put(name, JSONObject().put("bytes", size).put("sha256", hash.finishHex()))
                }
                for (i in 0 until books.length()) {
                    val book = books.getJSONObject(i); val id = book.getLong("id")
                    if (!book.isNull("reader_background")) ReaderBackground.decode(book.getString("reader_background")).assetKey?.let { backgroundKeys += it }
                    val chapters = rows("chapters", "WHERE book_id=? ORDER BY idx,id", arrayOf(id.toString()))
                    for (j in 0 until chapters.length()) {
                        val chapter = chapters.getJSONObject(j); val name = chapter.getString("file")
                        val textPath = "chapters/$id/$j.txt"; add(textPath, files.file(name)); chapter.put("archive_text", textPath)
                        val rich = files.file(files.richNameOf(name))
                        if (rich.isFile || File(rich.path + ".bak").isFile) {
                            val richPath = "rich/$id/$j.rich"; add(richPath, rich); chapter.put("archive_rich", richPath)
                            val metadata = com.inkreader.parse.RichChapter.decode(files.readRich(name))
                            for (key in com.inkreader.parse.DocumentImages.references(metadata)) {
                                val path = "images/$key.img"
                                if (!entries.has(path)) add(path, files.imageFile(key))
                            }
                        }
                    }
                    book.put("chapters", chapters).put("marks", rows("marks", "WHERE book_id=? ORDER BY id", arrayOf(id.toString())))
                    if (book.optString("cover_path").isNotEmpty()) { val path = "covers/$id.bin"; add(path, files.coverFile(book.getString("cover_path"))); book.put("archive_cover", path) }
                    val note = File(notes, "book_$id.json")
                    if (note.isFile || File(note.path + ".bak").isFile) { val path = "notes/$id.json"; add(path, note); book.put("archive_notes", path) }
                }
                backgroundKeys.forEach { key ->
                    backgrounds.readAsset(key) // Recover interrupted writes and reject corrupt backups at creation.
                    add("backgrounds/$key.img", backgrounds.assetFile(key))
                }
                val preferences = JSONObject()
                if (bookId == null) context.getSharedPreferences("ink_prefs", Context.MODE_PRIVATE).all.forEach { (key, value) ->
                    if (key in preferenceKeys && value != null) preferences.put(key, JSONObject().put("type", value.javaClass.simpleName).put("value", value))
                }
                val autoTurn = if (bookId == null) com.inkreader.data.prefs.PrefsStore(context).loadAutoTurn() else null
                val extras = if (bookId == null) ArchiveExtras.snapshot(context, ::add) else null
                val manifest = JSONObject().put("reader_extras", extras).put("scope", if (bookId == null) "library" else "book")
                    .put("auto_turn", autoTurn?.let { JSONObject().put("seconds", it.seconds).put("minutes", it.minutes) } ?: JSONObject.NULL)
                    .put("format", "ink-reader-library").put("version", 5).put("books", books)
                    .put("reader_background_global", globalBackground?.encode() ?: JSONObject.NULL)
                    .put("groups", if (bookId == null) rows("groups", "ORDER BY sort_order,id") else
                        rows("groups", "WHERE id=?", arrayOf(books.getJSONObject(0).optLong("group_id").toString())))
                    .put("preferences", preferences).put("files", entries).toString().toByteArray()
                require(manifest.size <= 16 * 1024 * 1024) { "Backup metadata too large" }
                zip.putNextEntry(ZipEntry("library.json")); zip.write(manifest); zip.closeEntry()
            }
        }
    }

    /** 普通恢复添加新书，避免覆盖已有内容；撤销只允许替换调用方指定的同一本书。 */
    fun restore(input: InputStream, replaceBook: Long? = null): Int = synchronized(gate) {
        val staging = File(context.cacheDir, "restore-${UUID.randomUUID()}").apply { check(mkdirs()) }
        val stagedChapters = ArrayList<String>(); val stagedCovers = ArrayList<String>(); val newNotes = ArrayList<Long>()
        val stagedBackgrounds = ArrayList<String>()
        val previousNotes = replaceBook?.let { id ->
            val note = File(notes, "book_$id.json")
            if (!note.isFile && !File(note.path + ".bak").isFile) null else AtomicFile(note).openRead().use { input ->
                require(note.length() <= 8L * 1024 * 1024); input.readBytes()
            }
        }
        val prefs = context.getSharedPreferences("ink_prefs", Context.MODE_PRIVATE)
        val rollbackKeys = preferenceKeys + setOf("auto_turn_seconds", "auto_turn_minutes")
        val originalPrefs = prefs.all.filterKeys { it in rollbackKeys }
        val extras = ArchiveExtras(context)
        var prefsChanged = false
        val obsolete = ArrayList<String>(); var obsoleteCover = ""
        try {
            val hashes = HashMap<String, Pair<Long, String>>(); var total = 0L
            ZipInputStream(input.buffered()).use { zip ->
                val buffer = ByteArray(32768)
                val hash = MessageDigest.getInstance("SHA-256")
                while (true) {
                    checkpoint(); val entry = zip.nextEntry ?: break
                    require(pathPattern.matches(entry.name) && !entry.isDirectory && entry.name !in hashes && hashes.size < 100000) { "Invalid archive entry" }
                    val target = File(staging, entry.name); check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
                    var size = 0L
                    target.outputStream().use { output -> while (true) {
                        checkpoint(); val n = zip.read(buffer); if (n < 0) break; size += n; total += n
                        require(total <= MAX_BYTES && size <= 256L * 1024 * 1024 && (entry.name != "library.json" || size <= 16 * 1024 * 1024)) { "Archive exceeds budget" }
                        output.write(buffer, 0, n); hash.update(buffer, 0, n)
                    } }
                    hashes[entry.name] = size to hash.finishHex()
                    zip.closeEntry()
                }
            }
            val manifest = JSONObject(File(staging, "library.json").readText())
            require(manifest.getString("format") == "ink-reader-library" && manifest.getInt("version") in 1..5)
            val expectedFiles = manifest.getJSONObject("files")
            require(expectedFiles.keys().asSequence().toSet() == hashes.keys - "library.json")
            expectedFiles.keys().forEach { name -> val expected = expectedFiles.getJSONObject(name)
                require(hashes[name] == (expected.getLong("bytes") to expected.getString("sha256"))) { "Archive checksum mismatch" } }
            fun source(path: String) = File(staging, path).also { require(path in hashes && path != "library.json") }
            val scope = manifest.optString("scope")
            val savedPrefs = manifest.getJSONObject("preferences")
            val restoreGlobals = archiveRestoresGlobals(scope, replaceBook != null,
                !manifest.isNull("reader_background_global"), savedPrefs.length() > 0)
            val books = manifest.getJSONArray("books"); require(books.length() <= 50000)
            val globalBackground = if (manifest.has("reader_background_global") && !manifest.isNull("reader_background_global"))
                ReaderBackground.decode(manifest.getString("reader_background_global")) else null
            fun checkBackground(config: ReaderBackground) { config.assetKey?.let { require("backgrounds/$it.img" in hashes) { "Missing background asset" } } }
            globalBackground?.let { checkBackground(it) }
            for (i in 0 until books.length()) if (!books.getJSONObject(i).isNull("reader_background"))
                checkBackground(ReaderBackground.decode(books.getJSONObject(i).getString("reader_background")))
            if (replaceBook != null) require(books.length() == 1 && books.getJSONObject(0).getLong("id") == replaceBook && db.getBook(replaceBook) != null)
            val groups = manifest.getJSONArray("groups"); val groupMap = HashMap<Long, Long>()
            val oldIds = HashSet<Long>()
            db.inTransaction {
              files.withMediaWrite {
                for (path in hashes.keys.filter { it.startsWith("backgrounds/") }) {
                    val key = path.removePrefix("backgrounds/").removeSuffix(".img")
                    require(hashes.getValue(path).first <= ReaderBackgroundRepository.MAX_BYTES && hashes.getValue(path).second == key)
                    val target = backgrounds.assetFile(key)
                    if (!target.isFile && !File(target.path + ".bak").isFile) stagedBackgrounds += key
                    backgrounds.writeAsset(key, source(path).readBytes())
                    db.writableDatabase.execSQL("INSERT OR IGNORE INTO reader_backgrounds(id,created) VALUES(?,?)", arrayOf(key, System.currentTimeMillis()))
                }
                for (path in hashes.keys.filter { it.startsWith("images/") }) {
                    val key = path.removePrefix("images/").removeSuffix(".img")
                    require(hashes.getValue(path).first <= 16L * 1024 * 1024 && hashes.getValue(path).second == key) { "Invalid image payload" }
                    val image = com.inkreader.parse.DocumentImages.fromBytes(source(path).readBytes()) ?: error("Unsupported image payload")
                    require(image.key == key); files.writeImage(image)
                }
                for (i in 0 until groups.length()) {
                    val group = groups.getJSONObject(i); val old = group.getLong("id")
                    val existing = if (replaceBook != null) db.groups().firstOrNull { it.id == old }?.id else null
                    val id = existing ?: db.writableDatabase.insertOrThrow("groups", null, values(group, "groups"))
                    require(groupMap.put(old, id) == null)
                }
                for (i in 0 until books.length()) {
                    checkpoint(); val book = books.getJSONObject(i); val old = book.getLong("id"); require(oldIds.add(old))
                    val metadata = JSONObject(book.toString())
                    listOf("chapters", "marks", "archive_cover", "archive_notes").forEach { metadata.remove(it) }
                    val content = values(metadata, "books").apply { put("group_id", groupMap[book.optLong("group_id")] ?: 0L); put("cover_path", "") }
                    // Older archives have no seed; derive it from their original identity once,
                    // before restore assigns a new database id. Future archives persist it.
                    if (book.optString("cover_seed").isBlank()) content.put("cover_seed",
                        "legacy:$old:${book.optLong("created")}:${book.optInt("hue")}")
                    val id = if (replaceBook != null) {
                        obsolete += db.chaptersOf(replaceBook).map { it.fileName }; obsoleteCover = db.getBook(replaceBook)!!.coverPath
                        db.writableDatabase.delete("chapters", "book_id=?", arrayOf(replaceBook.toString()))
                        db.writableDatabase.delete("marks", "book_id=?", arrayOf(replaceBook.toString()))
                        check(db.writableDatabase.update("books", content, "id=?", arrayOf(replaceBook.toString())) == 1); replaceBook
                    } else db.writableDatabase.insertOrThrow("books", null, content)
                    val chapters = book.getJSONArray("chapters"); require(chapters.length() in 1..500000)
                    var chars = 0L; val sizes = ArrayList<Int>()
                    for (j in 0 until chapters.length()) {
                        checkpoint(); val chapter = JSONObject(chapters.getJSONObject(j).toString())
                        if (chapter.has("read_progress")) require(chapter.getDouble("read_progress").let { it.isFinite() && it in 0.0..1.0 }) {
                            "Invalid chapter read progress"
                        }
                        val name = files.newFileName(); stagedChapters += name
                        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                        val count = java.io.InputStreamReader(source(chapter.getString("archive_text")).inputStream(), decoder).use { files.write(name, it) }
                        require(count == chapter.getInt("chars")) { "Chapter length mismatch" }; chars += count; sizes += count
                        chapter.optString("archive_rich").takeIf { it.isNotEmpty() }?.let { path ->
                            val rich = source(path); require(rich.length() <= 16L * 1024 * 1024) { "Rich metadata exceeds budget" }
                            val raw = rich.readText()
                            com.inkreader.parse.DocumentImages.references(com.inkreader.parse.RichChapter.decode(raw)).forEach { key ->
                                require("images/$key.img" in hashes) { "Missing image payload" }
                            }
                            files.writeRich(name, raw)
                        }
                        chapter.remove("archive_text"); chapter.remove("archive_rich")
                        val cv = values(chapter, "chapters").apply { put("book_id", id); put("idx", j); put("file", name) }
                        if (replaceBook != null) cv.put("id", chapter.getLong("id"))
                        db.writableDatabase.insertOrThrow("chapters", null, cv)
                    }
                    require(chars <= Int.MAX_VALUE && chars == book.getLong("total_chars") && chapters.length() == book.getInt("total_chapters"))
                    val marks = book.getJSONArray("marks")
                    for (j in 0 until marks.length()) {
                        val mark = marks.getJSONObject(j); val chapter = mark.getInt("chapter")
                        require(chapter in sizes.indices && mark.getInt("start_off") in 0..sizes[chapter] && mark.getInt("end_off") in mark.getInt("start_off")..sizes[chapter])
                        val cv = values(mark, "marks").apply { put("book_id", id) }
                        if (replaceBook != null) cv.put("id", mark.getLong("id"))
                        db.writableDatabase.insertOrThrow("marks", null, cv)
                    }
                    book.optString("archive_cover").takeIf { it.isNotEmpty() }?.let { path ->
                        val name = "restored_${UUID.randomUUID()}.jpg"; stagedCovers += name; source(path).copyTo(files.coverFile(name)); db.updateBookCover(id, name)
                    }
                    book.optString("archive_notes").takeIf { it.isNotEmpty() }?.let { path ->
                        val noteFile = source(path); require(noteFile.length() <= 8L * 1024 * 1024)
                        val note = JSONObject(noteFile.readText()); require(note.getInt("version") == 1 && note.getLong("book") == old)
                        note.put("book", id); check(notes.isDirectory || notes.mkdirs())
                        val atomic = AtomicFile(File(notes, "book_$id.json")); val output = atomic.startWrite(); newNotes += id
                        try { output.write(note.toString().toByteArray()); atomic.finishWrite(output) } catch (t: Throwable) { atomic.failWrite(output); throw t }
                    }
                    if (replaceBook != null && !book.has("archive_notes")) { newNotes += id; AtomicFile(File(notes, "book_$id.json")).delete() }
                }
                if (restoreGlobals) {
                    globalBackground?.let { backgrounds.setGlobal(it) }
                    val saved = savedPrefs; val editor = prefs.edit()
                    if (!manifest.isNull("auto_turn")) {
                        val options = manifest.getJSONObject("auto_turn")
                        val seconds = options.getInt("seconds"); val minutes = options.getInt("minutes")
                        require(seconds in com.inkreader.data.model.AutoTurnOptions.intervals &&
                            minutes in com.inkreader.data.model.AutoTurnOptions.durations)
                        editor.putInt("auto_turn_seconds", seconds).putInt("auto_turn_minutes", minutes)
                    }
                    preferenceKeys.forEach { editor.remove(it) }
                    saved.keys().forEach { key -> require(key in preferenceKeys); val row = saved.getJSONObject(key)
                        val expectedType = when (key) {
                            "indent", "volume_key_turn", "tag_sound", "chapter_flash" -> "Boolean"
                            "tts_timer" -> "Integer"
                            "font", "theme", "page_mode", "page_animation", "shelf_sort", "shelf_view" -> "String"
                            else -> "Float"
                        }
                        require(row.getString("type") == expectedType) { "Preference type mismatch" }
                        if (expectedType == "Float") {
                            val value = row.getDouble("value")
                            val range = when (key) {
                                "font_size" -> 1.0..300.0; "line_height" -> .1..20.0
                                "para_spacing" -> 0.0..100.0; "margin" -> 0.0..1000.0
                                "brightness" -> -1.0..1.0; "letter_spacing" -> -1.0..10.0
                                else -> .1..10.0
                            }
                            require(value.isFinite() && value in range) { "Invalid preference value" }
                        }
                        if (expectedType == "Integer") require(row.getInt("value") in -1..1440)
                        if (expectedType == "String") require(row.getString("value").length <= 200)
                        when (row.getString("type")) {
                            "Float" -> editor.putFloat(key, row.getDouble("value").toFloat())
                            "Integer" -> editor.putInt(key, row.getInt("value")); "Long" -> editor.putLong(key, row.getLong("value"))
                            "Boolean" -> editor.putBoolean(key, row.getBoolean("value")); "String" -> editor.putString(key, row.getString("value"))
                            else -> error("Unsupported preference")
                        }
                    }
                    if (manifest.getInt("version") >= 5) {
                        extras.restore(manifest.getJSONObject("reader_extras"), hashes, ::source)
                    }
                    prefsChanged = true; check(editor.commit())
                }
                checkpoint()
            }
            }
            obsolete.forEach { files.deleteChapter(it) }; if (obsoleteCover.isNotEmpty()) files.deleteCover(obsoleteCover)
            books.length()
        } catch (t: Throwable) {
            db.inTransaction { files.withMediaWrite { stagedBackgrounds.filter { it !in backgrounds.favoriteKeys() }.forEach { AtomicFile(backgrounds.assetFile(it)).delete() } } }
            runCatching { extras.rollback() }.onFailure(t::addSuppressed)
            stagedChapters.forEach { files.deleteChapter(it) }; stagedCovers.forEach { files.deleteCover(it) }
            newNotes.forEach { AtomicFile(File(notes, "book_$it.json")).delete() }
            if (replaceBook != null && previousNotes != null) {
                val atomic = AtomicFile(File(notes, "book_$replaceBook.json")); val output = atomic.startWrite()
                try { output.write(previousNotes); atomic.finishWrite(output) } catch (failure: Throwable) { atomic.failWrite(output); t.addSuppressed(failure) }
            }
            if (prefsChanged) {
                val editor = prefs.edit(); rollbackKeys.forEach { editor.remove(it) }
                originalPrefs.forEach { (key, value) -> when (value) {
                    is Float -> editor.putFloat(key, value); is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
                    is Boolean -> editor.putBoolean(key, value); is String -> editor.putString(key, value)
                } }; editor.commit()
            }
            throw t
        } finally { staging.deleteRecursively(); runCatching { files.pruneImagesIfDirty() } }
    }
}

/** A legacy book snapshot is not permission to overwrite the destination's global preferences. */
internal fun archiveRestoresGlobals(scope: String, replacingBook: Boolean, hasBackground: Boolean, hasPrefs: Boolean): Boolean {
    require(scope == "" || scope == "book" || scope == "library") { "Unknown archive scope" }
    return !replacingBook && (scope == "library" || (scope.isEmpty() && (hasBackground || hasPrefs)))
}
