package com.inkreader.data.model

import org.json.JSONObject

/** Independent appearance only: never part of text measurement or page-count signatures. */
data class ReaderBackground(
    val id: String = "none",
    val opacity: Float = .25f,
    val blur: Int = 0,
    val focusX: Float = .5f,
    val focusY: Float = .5f,
    val zoom: Float = 1f
) {
    val custom: Boolean get() = id.startsWith("custom:")
    val assetKey: String? get() = id.removePrefix("custom:").takeIf { custom && validKey(it) }
    fun validated(): ReaderBackground = apply {
        require(id in builtins || assetKey != null)
        require(opacity.isFinite() && opacity in 0f..1f && blur in 0..24)
        require(focusX.isFinite() && focusX in 0f..1f && focusY.isFinite() && focusY in 0f..1f)
        require(zoom.isFinite() && zoom in 1f..3f)
    }
    fun encode(): String = validated().let { JSONObject().put("id", id).put("opacity", opacity.toDouble())
        .put("blur", blur).put("x", focusX.toDouble()).put("y", focusY.toDouble()).put("zoom", zoom.toDouble()).toString() }
    companion object {
        val builtins = listOf("none", "paper", "aged", "bamboo", "mountains", "mist", "sunlight", "night", "stars")
        fun validKey(key: String) = key.length == 64 && key.all { it in '0'..'9' || it in 'a'..'f' }
        fun decode(raw: String): ReaderBackground {
            require(raw.length <= 2048)
            val j = JSONObject(raw)
            return ReaderBackground(j.getString("id"), j.getDouble("opacity").toFloat(), j.getInt("blur"),
                j.getDouble("x").toFloat(), j.getDouble("y").toFloat(), j.getDouble("zoom").toFloat()).validated()
        }
    }
}
