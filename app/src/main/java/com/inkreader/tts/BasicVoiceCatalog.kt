package com.inkreader.tts

import org.json.JSONArray
import org.json.JSONObject

/** Bounded metadata, read only after the normal paired desktop health proof. */
internal object BasicVoiceCatalog {
    private val fields = listOf("id", "title", "subtitle", "description", "available",
        "supportsThreeVoice", "timeoutMs", "previewAvailable")

    fun parse(array: JSONArray?, advertised: Set<String>? = null): List<ComputerVoiceModel> =
        parseRows((0 until minOf(array?.length() ?: 0, 48)).mapNotNull { index ->
            array?.optJSONObject(index)?.let { row -> fields.associateWith { row.opt(it) } }
        }, advertised)

    /** Pure validation shared by the live and cached catalog decoder. */
    fun parseRows(entries: List<Map<String, Any?>>, advertised: Set<String>? = null): List<ComputerVoiceModel> = buildList {
        val ids = hashSetOf<String>()
        fun clean(value: String, limit: Int): String = value.trim().takeIf {
            it.isNotEmpty() && it.length <= limit && it.none { ch -> ch.isISOControl() || Character.getType(ch) == Character.FORMAT.toInt() }
        }.orEmpty()
        for (entry in entries.take(48)) {
            val id = entry["id"] as? String ?: continue
            if (!ComputerVoiceModel.validDesktopId(id) || id in ids) continue
            val title = clean(entry["title"] as? String ?: "", 48)
            if (title.isEmpty()) continue
            val subtitle = clean(entry["subtitle"] as? String ?: "", 96).ifEmpty { "电脑本地语音" }
            val description = clean(entry["description"] as? String ?: "", 240).ifEmpty { subtitle }
            val ready = entry["available"] == true && (advertised == null || id in advertised)
            add(ComputerVoiceModel(id, title, subtitle, description,
                entry["supportsThreeVoice"] == true,
                ((entry["timeoutMs"] as? Number)?.toLong() ?: 12000).coerceIn(3000, 150000).toInt(),
                ready, ready && entry["previewAvailable"] == true))
            ids += id
        }
    }

    fun metadata(m: ComputerVoiceModel): Map<String, Any> =
        mapOf("id" to m.wireName, "title" to m.title, "subtitle" to m.subtitle,
            "description" to m.description, "available" to m.available,
            "supportsThreeVoice" to m.supportsThreeVoice, "timeoutMs" to m.timeoutMs,
            "previewAvailable" to m.previewAvailable)

    fun json(models: List<ComputerVoiceModel>): JSONArray = JSONArray().apply {
        models.filter { it.usesComputer }.take(48).forEach { put(JSONObject(metadata(it))) }
    }

    /** A modern live catalog (including an empty one) supersedes stale cached rows. */
    fun rows(voice: ComputerVoice?, cached: List<ComputerVoiceModel>, selected: ComputerVoiceModel): List<ComputerVoiceModel> {
        val desktop = when {
            voice != null && voice.basicCatalogVersion >= 1 -> voice.basicModels
            voice != null -> ComputerVoiceModel.legacyEntries.map { it.availability(it.wireName in voice.models) }
            cached.isNotEmpty() -> cached
            else -> ComputerVoiceModel.legacyEntries
        }.filter { it.usesComputer }.distinctBy { it.wireName }.toMutableList()
        if (selected.usesComputer && desktop.none { it.wireName == selected.wireName })
            desktop += selected.availability(false)
        return desktop + ComputerVoiceModel.PHONE
    }

    fun resolve(voice: ComputerVoice, selected: ComputerVoiceModel): ComputerVoiceModel {
        if (!selected.usesComputer) return ComputerVoiceModel.PHONE
        return rows(voice, emptyList(), selected).first { it.wireName == selected.wireName }
    }
}
