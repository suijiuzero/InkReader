package com.inkreader.ui.reader

import com.inkreader.tts.TtsState
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackVoiceLabelTest {
    @Test fun connectedRouteDoesNotClaimActualComputerAudio() {
        assertEquals("等待朗读", playbackVoiceLabel(TtsState(
            playing = true, computerVoice = true, computerModel = "晓晓")))
        assertEquals("准备朗读", playbackVoiceLabel(TtsState(
            playing = true, computerVoice = true, buffering = true)))
    }

    @Test fun actualSourceWinsOverRequestedRoute() {
        assertEquals("手机系统 TTS", playbackVoiceLabel(TtsState(
            playing = true, computerVoice = true, computerModel = "晓晓",
            actualVoiceLabel = "手机系统 TTS")))
        assertEquals("电脑语音", playbackVoiceLabel(TtsState(
            playing = true, actualVoiceLabel = "电脑语音")))
        assertEquals("尚未朗读", playbackVoiceLabel(TtsState()))
    }
}
