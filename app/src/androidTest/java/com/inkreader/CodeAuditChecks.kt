package com.inkreader

import android.app.Instrumentation
import android.content.Context
import android.graphics.Bitmap
import com.inkreader.data.model.ShelfSort
import com.inkreader.data.prefs.PrefsStore
import com.inkreader.data.repo.BookRepository
import com.inkreader.data.repo.LibraryArchive
import com.inkreader.ui.component.CoverCache
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** Failure injection in isolated storage; never opens user books or external network services. */
object CodeAuditChecks {
    fun run(runner: Instrumentation, context: Context): JSONObject = runBlocking {
        val repo = BookRepository(context)
        val cases = JSONArray()
        suspend fun test(name: String, body: suspend () -> Unit) {
            try { body(); cases.put(JSONObject().put("name", name).put("passed", true)) }
            catch (e: Exception) { cases.put(JSONObject().put("name", name).put("passed", false).put("error", e.javaClass.simpleName)) }
        }
        val image = Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        image.recycle()
        suspend fun covered(): Long {
            val id = repo.createManualBook("AUDIT_COVER", "")
            repo.saveCover(id, bytes)
            return id
        }
        suspend fun restored(): Long {
            val id = covered()
            val archive = LibraryArchive(context, repo.db, repo.files)
            val buffer = ByteArrayOutputStream(); archive.write(buffer, id)
            archive.restore(buffer.toByteArray().inputStream())
            return repo.books(ShelfSort.ADDED).maxBy { it.id }.id
        }
        try {
            test("custom cover decodes") {
                val id = covered(); CoverCache.invalidate()
                check(CoverCache.load(context, repo.book(id)!!.coverPath) != null)
            }
            test("atomic cover backup recovers after interrupted write") {
                val id = covered(); val file = repo.files.coverFile(repo.book(id)!!.coverPath)
                check(file.renameTo(File(file.path + ".bak"))); CoverCache.invalidate()
                check(CoverCache.load(context, repo.book(id)!!.coverPath) != null)
                check(file.isFile && !File(file.path + ".bak").exists())
            }
            test("single book restore leaves reading and shelf preferences alone") {
                val prefs = PrefsStore(context)
                val expected = prefs.load().copy(fontSize = 27f)
                prefs.save(expected); prefs.shelfSort = ShelfSort.CUSTOM
                restored()
                check(prefs.load() == expected && prefs.shelfSort == ShelfSort.CUSTOM)
            }
            test("full restore restores auto-turn and live shelf order and layout") {
                val prefs = PrefsStore(context)
                val options = com.inkreader.data.model.AutoTurnOptions(37, 45)
                val list = com.inkreader.data.model.ShelfView.LIST
                prefs.saveAutoTurn(options); prefs.shelfView = list; prefs.shelfSort = ShelfSort.CUSTOM
                val archive = LibraryArchive(context, repo.db, repo.files)
                val output = ByteArrayOutputStream().also { archive.write(it) }.toByteArray()
                prefs.saveAutoTurn(com.inkreader.data.model.AutoTurnOptions()); prefs.shelfSort = ShelfSort.TITLE
                prefs.shelfView = com.inkreader.data.model.ShelfView.GRID
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                try {
                    lateinit var store: LibraryStore
                    runner.runOnMainSync { store = LibraryStore(repo, prefs, scope, context) }
                    archive.restore(output.inputStream())
                    runner.runOnMainSync {
                        store.refreshAfterRestore()
                        check(store.sort == ShelfSort.CUSTOM && store.view == list)
                    }
                    check(prefs.loadAutoTurn() == options)
                } finally { scope.cancel() }
            }
            test("clear restored cover removes actual payload") {
                val id = restored(); val old = repo.files.coverFile(repo.book(id)!!.coverPath)
                repo.clearCover(id)
                check(!old.exists() && repo.book(id)!!.coverPath.isEmpty())
            }
            test("replacing restored cover removes previous payload") {
                val id = restored(); val old = repo.files.coverFile(repo.book(id)!!.coverPath)
                repo.saveCover(id, bytes)
                check(!old.exists())
            }
            test("failed cover update preserves original data") {
                val id = covered(); val name = repo.book(id)!!.coverPath; val old = repo.files.coverFile(name)
                repo.db.writableDatabase.execSQL("CREATE TRIGGER reject_cover BEFORE UPDATE OF cover_path ON books BEGIN SELECT RAISE(ABORT, 'audit'); END")
                try {
                    check(runCatching { repo.clearCover(id) }.isFailure)
                    check(old.isFile && old.readBytes().contentEquals(bytes))
                    check(runCatching { repo.saveCover(id, byteArrayOf(1,2,3)) }.isFailure)
                    check(old.isFile && old.readBytes().contentEquals(bytes))
                    check(repo.book(id)!!.coverPath == name)
                } finally { repo.db.writableDatabase.execSQL("DROP TRIGGER reject_cover") }
            }
            test("stale destination group cannot hide books") {
                val id = repo.createManualBook("AUDIT_GROUP", "")
                val group = repo.createGroup("AUDIT_DESTINATION"); repo.deleteGroup(group)
                check(runCatching { repo.moveBooksToGroup(listOf(id), group) }.isFailure)
                check(repo.book(id)!!.groupId == 0L)
            }
            test("failed initial chapter insert rolls back book and file") {
                val before = repo.books(ShelfSort.ADDED).map { it.id }
                val dir = File(context.filesDir, "chapters")
                val names = dir.list().orEmpty().toSet()
                repo.db.writableDatabase.execSQL("CREATE TRIGGER reject_first_chapter BEFORE INSERT ON chapters BEGIN SELECT RAISE(ABORT, 'audit'); END")
                try {
                    check(runCatching { repo.createManualBook("AUDIT_ROLLBACK", "") }.isFailure)
                    check(repo.books(ShelfSort.ADDED).map { it.id } == before)
                    check(dir.list().orEmpty().toSet() == names)
                } finally { repo.db.writableDatabase.execSQL("DROP TRIGGER reject_first_chapter") }
            }
            test("export does not report success when MediaStore refuses publication") {
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    var deleted = false
                    val uri = android.net.Uri.parse("content://audit.export/output")
                    val provider = object : android.content.ContentProvider() {
                        override fun onCreate() = true
                        override fun getType(uri: android.net.Uri) = "text/plain"
                        override fun query(uri: android.net.Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): android.database.Cursor? = null
                        override fun insert(uri: android.net.Uri, values: android.content.ContentValues?) = uri
                        override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?, args: Array<out String>?) = 0
                        override fun delete(uri: android.net.Uri, selection: String?, args: Array<out String>?): Int { deleted = true; return 1 }
                        override fun openFile(uri: android.net.Uri, mode: String) = android.os.ParcelFileDescriptor.open(
                            File(context.cacheDir, "audit-export-output"), android.os.ParcelFileDescriptor.MODE_CREATE or
                                android.os.ParcelFileDescriptor.MODE_READ_WRITE or android.os.ParcelFileDescriptor.MODE_TRUNCATE)
                    }
                    provider.attachInfo(context, android.content.pm.ProviderInfo().apply { authority = "audit.export" })
                    val resolver = android.content.ContentResolver.wrap(provider)
                    val wrapped = object : android.content.ContextWrapper(context) { override fun getContentResolver() = resolver }
                    val source = File(context.cacheDir, "audit-export-source").apply { writeText("fixture") }
                    val method = com.inkreader.data.export.BookExporter::class.java.getDeclaredMethod("writeViaMediaStore",
                        Context::class.java, File::class.java, String::class.java, String::class.java, kotlin.jvm.functions.Function0::class.java)
                    method.isAccessible = true
                    val result = method.invoke(com.inkreader.data.export.BookExporter, wrapped, source, "fixture.txt", "text/plain", {}) as Boolean
                    check(!result && deleted)
                }
            }
            test("damaged EPUB central directory stays rejected") {
                val bytes = ByteArrayOutputStream()
                java.util.zip.ZipOutputStream(bytes).use { zip ->
                    val entries = mapOf("META-INF/container.xml" to "<container><rootfiles><rootfile full-path='content.opf'/></rootfiles></container>",
                        "content.opf" to "<package><manifest><item id='a' href='body.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='a'/></spine></package>",
                        "body.xhtml" to "<h1>Fixture</h1><p>${"body ".repeat(100)}</p>")
                    for ((name, value) in entries) { zip.putNextEntry(java.util.zip.ZipEntry(name)); zip.write(value.toByteArray()); zip.closeEntry() }
                }
                val truncated = File(context.cacheDir, "audit-truncated.epub").apply { writeBytes(bytes.toByteArray().dropLast(22).toByteArray()) }
                val result = repo.importDocuments(listOf(android.net.Uri.fromFile(truncated)), com.inkreader.data.model.ImportMode.SEPARATE, null) { _, _ -> }
                check(result.failed.size == 1 && result.bookIds.isEmpty())
            }
            test("library write failures are handled without success callback or uncaught exception") {
                var uncaught = false; var callback = false
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, _ -> uncaught = true })
                lateinit var store: LibraryStore
                runner.runOnMainSync { store = LibraryStore(repo, PrefsStore(context), scope, context) }
                repo.db.writableDatabase.execSQL("CREATE TRIGGER reject_book BEFORE INSERT ON books BEGIN SELECT RAISE(ABORT, 'audit'); END")
                try {
                    runner.runOnMainSync { store.createBook("AUDIT_FAILURE", "") { callback = true } }
                    withTimeout(5000) { while (!uncaught && !callback && store.toast == null) delay(20) }
                    check(!uncaught && !callback && store.toast != null)
                } finally { repo.db.writableDatabase.execSQL("DROP TRIGGER reject_book"); scope.cancel() }
            }
        } finally { repo.db.close() }
        JSONObject().put("cases", cases).put("failed", (0 until cases.length()).count { !cases.getJSONObject(it).getBoolean("passed") })
    }
}
