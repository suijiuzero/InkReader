package com.inkreader.data.repo

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import com.inkreader.data.model.FontChoice
import java.io.DataInputStream
import java.io.File
import org.json.JSONObject

internal fun checkedTypeface(file: File): Typeface {
    require(file.length() in 12L..(32L * 1024 * 1024))
    DataInputStream(file.inputStream()).use {
        require(it.readInt() in setOf(0x00010000, 0x4f54544f, 0x74727565))
        val tables = it.readUnsignedShort()
        require(tables in 1..4096 && file.length() >= 12 + tables * 16)
    }
    return if (Build.VERSION.SDK_INT >= 26) checkNotNull(Typeface.Builder(file).build())
        else Typeface.createFromFile(file)
}

/** Global-only v5 additions. A single-book undo never installs fonts or changes preferences. */
internal class ArchiveExtras(private val context: Context) {
    companion object {
        private val fontId = Regex("[a-f0-9]{64}")
        fun snapshot(context: Context, add: (String, File) -> Unit): JSONObject {
            val typography = context.getSharedPreferences("reader_typography", 0)
            val names = JSONObject(typography.getString("fonts", "{}")!!)
            val presets = JSONObject(typography.getString("presets", "{}")!!)
            val current = context.getSharedPreferences("ink_prefs", 0).getString("custom_font", "").orEmpty()
            val available = JSONObject()
            val ids = names.keys().asSequence().toMutableSet()
            ids.add(current)
            presets.keys().forEach { ids.add(presets.getJSONObject(it).optString("custom")) }
            for (id in ids.filter(fontId::matches)) {
                val font = File(context.filesDir, "typefaces/$id")
                if (!font.isFile) continue
                add("fonts/$id.ttf", font)
                available.put(id, names.optString(id, id.take(8)))
            }
            return JSONObject().put("fonts", available).put("presets", presets).put("custom", current)
                .put("paper", context.getSharedPreferences("listening", 0).getString("paper", "AUTO"))
        }
    }

    private val installed = mutableListOf<File>()
    private val undo = mutableListOf<() -> Unit>()

    private fun put(store: String, key: String, value: String) {
        val prefs = context.getSharedPreferences(store, 0)
        val previous = prefs.getString(key, null)
        undo.add { prefs.edit().putString(key, previous).commit() }
        check(prefs.edit().putString(key, value).commit())
    }

    fun restore(extra: JSONObject, hashes: Map<String, Pair<Long, String>>, source: (String) -> File) {
        val typography = context.getSharedPreferences("reader_typography", 0)
        val fonts = JSONObject(typography.getString("fonts", "{}")!!)
        val presets = JSONObject(typography.getString("presets", "{}")!!)
        val incoming = extra.getJSONObject("fonts")
        incoming.keys().forEach { id ->
            require(fontId.matches(id))
            val path = "fonts/$id.ttf"
            require(hashes.getValue(path).second == id)
            val file = source(path)
            checkedTypeface(file)
            val dest = File(context.filesDir, "typefaces/$id")
            if (!dest.isFile) {
                dest.parentFile!!.mkdirs()
                check(file.renameTo(dest))
                installed += dest
            }
            fonts.put(id, incoming.getString(id).take(80))
        }
        fun font(key: String) = key.takeIf { incoming.has(it) } ?: ""
        val layouts = extra.getJSONObject("presets")
        layouts.keys().forEach { name ->
            require(name.isNotBlank() && name.length <= 32)
            val row = layouts.getJSONObject(name)
            require(row.getDouble("size") in 1.0..300.0 && row.getDouble("line") in .1..20.0 &&
                row.getDouble("para") in 0.0..100.0 && row.getDouble("space") in -1.0..10.0 &&
                row.getDouble("margin") in 0.0..1000.0)
            row.getBoolean("indent")
            FontChoice.valueOf(row.getString("font"))
            presets.put(name, row.put("custom", font(row.optString("custom"))))
        }
        put("reader_typography", "fonts", fonts.toString())
        put("reader_typography", "presets", presets.toString())
        put("ink_prefs", "custom_font", font(extra.optString("custom")))
        put("listening", "paper", extra.optString("paper", "AUTO").take(32))
    }

    fun rollback() {
        undo.asReversed().forEach { it() }
        installed.forEach { it.delete() }
    }
}
