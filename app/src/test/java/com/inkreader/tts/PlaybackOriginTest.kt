package com.inkreader.tts

import org.junit.Assert.*
import org.junit.Test

class PlaybackOriginTest {
    @Test fun explicitPhoneIsSeparateFromPairedPc() {
        val model=ComputerVoiceModel.fromStored("phone")
        assertEquals(ComputerVoiceModel.PHONE,model)
        assertFalse(model.usesComputer)
        assertTrue(ComputerVoiceModel.XIAOXIAO.usesComputer)
        val origin=phonePlaybackOrigin(model,null)
        assertEquals("手机系统 TTS",origin.label)
        assertTrue(origin.detail.contains("不调用电脑"))
    }
    @Test fun computerFallbackIsNotPhoneAudio() {
        val origin=actualComputerOrigin(ComputerAudio(byteArrayOf(),"fallback","deferred","pc_xiaoxiao"),ComputerVoiceModel.XIAOXIAO)
        assertEquals("电脑 · 晓晓",origin.label)
        assertTrue(origin.detail.contains("电脑基础朗读"))
        assertFalse(origin.detail.contains("手机"))
    }
    @Test fun legacyMetadataDoesNotInventExactVoice() {
        val origin=actualComputerOrigin(ComputerAudio(byteArrayOf(),"system"),ComputerVoiceModel.XIAOXIAO)
        assertEquals("电脑单声",origin.label)
        assertTrue(origin.detail.contains("未报告"))
    }
    @Test fun actualPhoneFallbackHasSpecificReason() {
        val origin=phonePlaybackOrigin(ComputerVoiceModel.XIAOXIAO,"sapi_busy")
        assertEquals("手机系统 TTS",origin.label)
        assertTrue(origin.detail.contains("繁忙"))
    }
    @Test fun realNeuralHeaderLabelsComputerMultiVoice() {
        assertEquals("电脑多人声",actualComputerOrigin(ComputerAudio(byteArrayOf(),"neural","ready","pc_neural"),ComputerVoiceModel.XIAOXIAO).label)
    }
}
