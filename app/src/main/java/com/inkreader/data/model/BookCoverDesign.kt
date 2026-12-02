package com.inkreader.data.model

/** Persist new selections explicitly; old automatic covers keep their original six-style identity. */
object BookCoverDesign {
    const val STYLE_COUNT = 12
    const val LEGACY_AUTO_COUNT = 6
    fun initialStyle(seed: String): Int = Math.floorMod(seed.hashCode(), STYLE_COUNT)
    fun style(seed: String, selected: Int): Int = selected.takeIf { it in 0 until STYLE_COUNT }
        ?: Math.floorMod(seed.hashCode(), LEGACY_AUTO_COUNT)
}
