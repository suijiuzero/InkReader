package com.inkreader.data.repo

import android.content.Context
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import com.inkreader.data.db.InkDb
import com.inkreader.data.file.FileStore
import com.inkreader.data.model.ReaderBackground
import com.inkreader.parse.DocumentImageOrientation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Backgrounds have their own preference and immutable assets; existing theme keys are untouched.
 * Writers take the database transaction before the media lock, matching logical backup restore.
 */
class ReaderBackgroundRepository(private val context: Context, private val db: InkDb, private val files: FileStore) {
    companion object { const val MAX_BYTES = 12 * 1024 * 1024 }
    private val root get() = File(context.filesDir, "reader-backgrounds").apply { check(isDirectory || mkdirs()) }
    data class State(val background: ReaderBackground, val inherited: Boolean, val favorites: List<String>)
    fun assetFile(key: String): File { require(ReaderBackground.validKey(key)); return File(root, "$key.img") }
    fun global(): ReaderBackground = db.readableDatabase.rawQuery("SELECT config FROM reader_background_default WHERE id=1", null).use {
        if (it.moveToFirst()) runCatching { ReaderBackground.decode(it.getString(0)) }.getOrDefault(ReaderBackground()) else ReaderBackground()
    }
    fun setGlobal(value: ReaderBackground) {
        db.writableDatabase.insertWithOnConflict("reader_background_default", null, ContentValues().apply {
            put("id", 1); put("config", value.encode())
        }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
    }
    fun favoriteKeys(): List<String> = db.readableDatabase.rawQuery("SELECT id FROM reader_backgrounds ORDER BY created DESC,id", null).use {
        buildList { while (it.moveToNext()) add(it.getString(0)) }
    }
    suspend fun load(bookId: Long): State = withContext(Dispatchers.IO) {
        db.inTransaction {
            val raw = db.readableDatabase.rawQuery("SELECT reader_background FROM books WHERE id=?", arrayOf(bookId.toString())).use {
                if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
            }
            State(raw?.let { runCatching { ReaderBackground.decode(it) }.getOrNull() } ?: global(), raw == null, favoriteKeys())
        }
    }
    suspend fun save(bookId: Long, override: ReaderBackground?, globalUpdate: ReaderBackground? = null) = withContext(Dispatchers.IO) {
        override?.validated(); globalUpdate?.validated()
        db.inTransaction { files.withMediaWrite {
            listOfNotNull(override?.assetKey, globalUpdate?.assetKey).forEach {
                check(it in favoriteKeys()); AtomicFile(assetFile(it)).openRead().close()
            }
            val values = ContentValues().apply { if (override == null) putNull("reader_background") else put("reader_background", override.encode()) }
            check(db.writableDatabase.update("books", values, "id=?", arrayOf(bookId.toString())) == 1)
            if (globalUpdate != null) setGlobal(globalUpdate)
        } }
    }
    /** Decode only bounded local selections, normalize orientation, and detach from provider URI. */
    suspend fun import(uri: Uri): String = withContext(Dispatchers.IO) {
        val bytes = (context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")).use { input ->
            val output = ByteArrayOutputStream(); val buffer = ByteArray(32768)
            while (true) { val n = input.read(buffer); if (n < 0) break
                require(output.size() + n <= 24 * 1024 * 1024); output.write(buffer, 0, n) }
            output.toByteArray()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outMimeType in setOf("image/jpeg", "image/png", "image/webp"))
        require(bounds.outWidth in 1..50000 && bounds.outHeight in 1..50000 && bounds.outWidth.toLong() * bounds.outHeight <= 250_000_000L)
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while ((bounds.outWidth + inSampleSize - 1) / inSampleSize > 2048 ||
                (bounds.outHeight + inSampleSize - 1) / inSampleSize > 2048) inSampleSize *= 2
        }
        val source = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        val orientation = DocumentImageOrientation.read(bytes.inputStream())
        val oriented = if (orientation in 2..8) Bitmap.createBitmap(source, 0, 0, source.width, source.height,
            DocumentImageOrientation.matrix(orientation), true) else source
        val normalized = try {
            ByteArrayOutputStream().also { check(oriented.compress(if (oriented.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 90, it)) }.toByteArray()
        } finally { if (oriented !== source) oriented.recycle(); source.recycle() }
        require(normalized.size <= MAX_BYTES)
        val key = hash(normalized)
        db.inTransaction { files.withMediaWrite {
            val favorites = favoriteKeys()
            require(key in favorites || favorites.size < 32)
            val target = assetFile(key); val existed = target.isFile || File(target.path + ".bak").isFile
            try {
                writeAsset(key, normalized)
                db.writableDatabase.insertWithOnConflict("reader_backgrounds", null, ContentValues().apply {
                    put("id", key); put("created", System.currentTimeMillis())
                }, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
            } catch (error: Throwable) { if (!existed) AtomicFile(target).delete(); throw error }
        } }
        key
    }
    fun writeAsset(key: String, bytes: ByteArray) {
        require(bytes.size <= MAX_BYTES && hash(bytes) == key)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048 && bounds.outMimeType in setOf("image/jpeg", "image/png", "image/webp"))
        val file = assetFile(key)
        if (runCatching { readAsset(key) }.isSuccess) return
        val atomic = AtomicFile(file); val output = atomic.startWrite()
        try { output.write(bytes); atomic.finishWrite(output) } catch (error: Throwable) { atomic.failWrite(output); throw error }
    }
    fun readAsset(key: String): ByteArray {
        val bytes = AtomicFile(assetFile(key)).openRead().use { input ->
            val output = ByteArrayOutputStream(); val buffer = ByteArray(32768)
            while (true) { val n = input.read(buffer); if (n < 0) break
                require(output.size() + n <= MAX_BYTES); output.write(buffer, 0, n) }
            output.toByteArray()
        }
        require(hash(bytes) == key) { "Background checksum mismatch" }
        return bytes
    }
    suspend fun delete(key: String) = withContext(Dispatchers.IO) {
        require(ReaderBackground.validKey(key))
        db.inTransaction { files.withMediaWrite {
            val ids = db.readableDatabase.rawQuery("SELECT id,reader_background FROM books WHERE reader_background IS NOT NULL", null).use { c ->
                // 单条脏数据只应算"不匹配"，不能让它把整次删除连资源一起卡住。
                buildList { while (c.moveToNext()) if (runCatching { ReaderBackground.decode(c.getString(1)) }.getOrNull()?.assetKey == key) add(c.getLong(0)) }
            }
            ids.forEach { id -> db.writableDatabase.execSQL("UPDATE books SET reader_background=? WHERE id=?", arrayOf(ReaderBackground().encode(), id)) }
            if (global().assetKey == key) setGlobal(ReaderBackground())
            db.writableDatabase.delete("reader_backgrounds", "id=?", arrayOf(key))
        } }
        // Recheck under the same lock order: an import may have re-added this key after commit.
        db.inTransaction { files.withMediaWrite {
            if (key !in favoriteKeys() && global().assetKey != key) AtomicFile(assetFile(key)).delete()
        } }
    }
    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}
