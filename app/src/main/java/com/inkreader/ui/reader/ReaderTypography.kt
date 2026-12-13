package com.inkreader.ui.reader

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkreader.R
import com.inkreader.data.model.*
import com.inkreader.ui.component.*
import com.inkreader.ui.theme.LocalInkPalette
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.*
import org.json.JSONObject

private val fontCache = android.util.LruCache<String, Typeface>(4)
private fun family(context: Context, id: String): FontFamily? {
    if (!id.matches(Regex("[a-f0-9]{64}"))) return null
    val file = File(context.filesDir, "typefaces/$id")
    return runCatching {
        val face = fontCache.get(file.path) ?: Typeface.createFromFile(file).also { fontCache.put(file.path, it) }
        FontFamily(face)
    }.getOrNull()
}

@Composable
internal fun readerFamily(prefs: ReaderPrefs): FontFamily {
    val context = LocalContext.current
    return remember(prefs.font, prefs.customFont) {
        family(context, prefs.customFont) ?: if (prefs.font == FontChoice.SANS) FontFamily.SansSerif else FontFamily.Serif
    }
}

internal fun installFont(context: Context, uri: Uri): Pair<String, String> {
    val resolver = context.contentResolver
    val name = if (uri.scheme == "file") uri.lastPathSegment.orEmpty() else resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment.orEmpty()
    require(name.substringAfterLast('.').lowercase() in setOf("ttf", "otf"))
    val dir = File(context.filesDir, "typefaces").apply { mkdirs() }
    val temp = File.createTempFile("font", ".tmp", dir)
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        checkNotNull(resolver.openInputStream(uri)).use { input ->
            temp.outputStream().use { output ->
                val bytes = ByteArray(65536)
                var total = 0L
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    total += count
                    require(total <= 32L * 1024 * 1024)
                    digest.update(bytes, 0, count)
                    output.write(bytes, 0, count)
                }
            }
        }
        java.io.DataInputStream(temp.inputStream()).use {
            require(it.readInt() in setOf(0x00010000, 0x4f54544f, 0x74727565))
            val tables = it.readUnsignedShort()
            require(tables in 1..4096 && temp.length() >= 12 + tables * 16)
        }
        val face = if (android.os.Build.VERSION.SDK_INT >= 26) checkNotNull(Typeface.Builder(temp).build())
            else Typeface.createFromFile(temp)
        val id = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        val file = File(dir, id)
        check(file.isFile || temp.renameTo(file))
        fontCache.put(file.path, face)
        return id to name.substringBeforeLast('.').take(80)
    } finally { temp.delete() }
}

internal fun ReaderPrefs.layoutJson() = JSONObject().put("size", fontSize.toDouble()).put("line", lineHeight.toDouble())
    .put("para", paraSpacing.toDouble()).put("space", letterSpacing.toDouble()).put("margin", margin.toDouble())
    .put("indent", firstLineIndent).put("font", font.name).put("custom", customFont)

internal fun ReaderPrefs.withLayout(row: JSONObject) = copy(
    fontSize = row.getDouble("size").toFloat(), lineHeight = row.getDouble("line").toFloat(),
    paraSpacing = row.getDouble("para").toFloat(), letterSpacing = row.getDouble("space").toFloat(),
    margin = row.getDouble("margin").toFloat(), firstLineIndent = row.getBoolean("indent"),
    font = FontChoice.valueOf(row.getString("font")), customFont = row.optString("custom")
)

@Composable
internal fun TypographyTools(prefs: ReaderPrefs, update: ((ReaderPrefs) -> ReaderPrefs) -> Unit) {
    val context = LocalContext.current
    val store = remember { context.getSharedPreferences("reader_typography", Context.MODE_PRIVATE) }
    val p = LocalInkPalette.current
    val scope = rememberCoroutineScope()
    var show by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var fonts by remember { mutableStateOf(JSONObject(store.getString("fonts", "{}")!!)) }
    var presets by remember { mutableStateOf(JSONObject(store.getString("presets", "{}")!!)) }
    var preview by remember(prefs.customFont) { mutableStateOf(prefs.customFont) }
    var loading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            try {
                val (key, label) = withContext(Dispatchers.IO) { installFont(context, uri) }
                fonts = JSONObject(fonts.toString()).put(key, label)
                store.edit().putString("fonts", fonts.toString()).apply()
                preview = key
                show = true
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { Toast.makeText(context, R.string.font_invalid, Toast.LENGTH_LONG).show() }
            finally { loading = false }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(fonts.optString(prefs.customFont).ifBlank { stringResource(R.string.sheets_section_font) },
            Modifier.weight(1f), color = p.textSecondary, maxLines = 1)
        TextButton(onClick = { preview = prefs.customFont; show = true }) {
            Text(stringResource(R.string.layout_presets), color = p.accent)
        }
    }
    if (!show) return
    InkDialogShell({ show = false }, stringResource(R.string.layout_presets), buttons = {
        InkTextButton(stringResource(R.string.layout_close)) { show = false }
    }) {
        Text(stringResource(R.string.sheets_preview_text), fontFamily = readerFamily(prefs.copy(customFont = preview)),
            color = p.textPrimary, fontSize = prefs.fontSize.sp, lineHeight = (prefs.fontSize * prefs.lineHeight).sp)
        TextButton(enabled = !loading, onClick = { picker.launch(arrayOf("*/*")) }) {
            Text(stringResource(R.string.add_font), color = p.accent)
        }
        fonts.keys().asSequence().toList().forEach { id ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(modifier = Modifier.weight(1f), onClick = { preview = id }) {
                    Text((if (preview == id) "✓ " else "") + fonts.getString(id), color = p.textPrimary)
                }
                InkTextButton(stringResource(R.string.layout_apply)) {
                    update { it.copy(customFont = id) }; show = false
                }
            }
        }
        HorizontalDivider(color = p.divider)
        Spacer(Modifier.height(8.dp))
        InkTextField(name, { name = it.take(32) }, stringResource(R.string.preset_name))
        TextButton(enabled = name.isNotBlank(), onClick = {
            presets = JSONObject(presets.toString()).put(name.trim(), prefs.layoutJson())
            store.edit().putString("presets", presets.toString()).apply()
            name = ""
        }) { Text(stringResource(R.string.store_preset), color = p.accent) }
        presets.keys().asSequence().toList().forEach { key ->
            val row = presets.getJSONObject(key)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(key, Modifier.weight(1f), color = p.textPrimary)
                InkTextButton(stringResource(R.string.layout_apply)) {
                    update { it.withLayout(row) }; show = false
                }
                InkTextButton(stringResource(R.string.layout_remove), color = p.textSecondary) {
                    presets = JSONObject(presets.toString()).apply { remove(key) }
                    store.edit().putString("presets", presets.toString()).apply()
                }
            }
        }
    }
}
