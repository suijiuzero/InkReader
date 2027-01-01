package com.inkreader.tts

internal const val MAX_BREEZE_WAV_BYTES = 12_000_000

/**
 * The desktop Breeze adapter emits canonical Python wave output: one 16-byte
 * PCM fmt chunk followed by one data chunk. Accept only the exact advertised
 * 24 kHz signed 16-bit mono little-endian format, with no truncated, overlong,
 * unexpected, or overlapping chunks. A quiet/zero-valued sample is legal.
 */
internal fun validBreezeWav(bytes: ByteArray): Boolean {
    if (bytes.size !in 46..MAX_BREEZE_WAV_BYTES) return false
    fun tag(offset: Int, value: String): Boolean =
        value.indices.all { bytes[offset + it].toInt() == value[it].code }
    fun u16(offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)
    fun u32(offset: Int): Long =
        (0..3).fold(0L) { value, i -> value or ((bytes[offset + i].toLong() and 0xff) shl (8 * i)) }

    if (!tag(0, "RIFF") || !tag(8, "WAVE") || !tag(12, "fmt ") || !tag(36, "data")) return false
    if (u32(4) != bytes.size.toLong() - 8 || u32(16) != 16L) return false
    if (u16(20) != 1 || u16(22) != 1 || u32(24) != 24_000L ||
        u32(28) != 48_000L || u16(32) != 2 || u16(34) != 16) return false
    val dataSize = u32(40)
    return dataSize > 0 && dataSize % 2 == 0L && dataSize == bytes.size.toLong() - 44L
}
