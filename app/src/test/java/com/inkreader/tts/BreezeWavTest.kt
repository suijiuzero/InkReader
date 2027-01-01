package com.inkreader.tts

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BreezeWavTest {
    private fun wav(pcm: ByteArray = byteArrayOf(0, 0, 0, 0)): ByteArray =
        ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(36 + pcm.size)
            put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
            putShort(1); putShort(1); putInt(24_000); putInt(48_000)
            putShort(2); putShort(16)
            put("data".toByteArray(Charsets.US_ASCII)); putInt(pcm.size); put(pcm)
        }.array()

    private fun ByteArray.u16(offset: Int, value: Int): ByteArray = apply {
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putShort(offset, value.toShort())
    }
    private fun ByteArray.u32(offset: Int, value: Int): ByteArray = apply {
        ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN).putInt(offset, value)
    }

    @Test fun signedMonoPcmAndSilenceAccepted() {
        assertTrue(validBreezeWav(wav()))
        assertTrue(validBreezeWav(wav(byteArrayOf(0, -128, -1, 127))))
        assertTrue(validBreezeWav(wav(byteArrayOf(0, 0))))
    }
    @Test fun wrongPcmEncodingAndFormatRejected() {
        for (bad in listOf(wav().u16(20, 3), wav().u16(20, 65534), wav().u16(22, 2),
            wav().u32(24, 48_000), wav().u32(28, 96_000), wav().u16(32, 4), wav().u16(34, 8),
            wav().u32(16, 18))) assertFalse(validBreezeWav(bad))
    }
    @Test fun zeroOddAndShortPcmRejected() {
        assertFalse(validBreezeWav(wav(byteArrayOf())))
        assertFalse(validBreezeWav(wav(byteArrayOf(1))))
        assertFalse(validBreezeWav(wav(byteArrayOf(1, 2, 3))))
        assertFalse(validBreezeWav(byteArrayOf()))
        assertFalse(validBreezeWav(wav().copyOf(43)))
    }
    @Test fun lengthMismatchAndGarbageRejected() {
        val good = wav()
        assertFalse(validBreezeWav(good.copyOf(good.size - 2)))
        assertFalse(validBreezeWav(good + byteArrayOf(0, 0)))
        assertFalse(validBreezeWav(wav().u32(4, -1)))
        assertFalse(validBreezeWav(wav().u32(40, Int.MAX_VALUE)))
        assertFalse(validBreezeWav(wav().u32(40, 2)))
        assertFalse(validBreezeWav(wav().u32(40, -1)))
    }
    @Test fun falseOrBigEndianSignaturesRejected() {
        for (offset in listOf(0, 8, 12, 36)) {
            val broken = wav()
            broken[offset] = 'X'.code.toByte()
            assertFalse(validBreezeWav(broken))
        }
    }
    @Test fun byteLimitEnforced() {
        assertFalse(validBreezeWav(wav(ByteArray(MAX_BREEZE_WAV_BYTES - 42))))
    }
}
