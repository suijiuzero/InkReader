package com.inkreader.ui.reader

import com.inkreader.tts.ComputerVoice
import com.inkreader.tts.ThreeEngine
import com.inkreader.tts.ThreeRole
import com.inkreader.tts.VoiceProfile
import com.inkreader.tts.VoiceTimbre
import org.junit.Assert.*
import org.junit.Test

class VoiceDirectoryPollingTest {
    private val initializing = ComputerVoice("127.0.0.1", "id", "key", voiceProfileVersion = 1,
        voiceProfilesReady = false, threeVoiceNarrators = setOf("system"), threeVoiceCasts = setOf("system"))
    private val profile = VoiceProfile(listOf(VoiceTimbre("voice", "测试", "female", "", false)),
        mapOf(ThreeRole.NARRATOR to "voice"))

    @Test fun initializingEvenBeforeCapabilityList() {
        assertTrue(shouldPollVoiceDirectory(ThreeEngine.COSY, initializing))
        assertTrue(shouldPollVoiceDirectory(ThreeEngine.QWEN, initializing))
        assertFalse(shouldPollVoiceDirectory(null, initializing))
        assertFalse(shouldPollVoiceDirectory(ThreeEngine.COSY, null))
    }

    @Test fun readyOrValidDirectoryStopsPolling() {
        assertFalse(shouldPollVoiceDirectory(ThreeEngine.COSY, initializing.copy(voiceProfilesReady = true)))
        assertFalse(shouldPollVoiceDirectory(ThreeEngine.COSY, initializing.copy(voiceProfiles = mapOf(ThreeEngine.COSY to profile))))
        val legacy = initializing.copy(voiceProfilesReady = null)
        assertTrue(shouldPollVoiceDirectory(ThreeEngine.COSY, legacy))
        assertFalse(shouldPollVoiceDirectory(ThreeEngine.COSY, legacy.copy(voiceProfiles = mapOf(ThreeEngine.QWEN to profile))))
        assertFalse(shouldPollVoiceDirectory(ThreeEngine.COSY, legacy.copy(voiceProfileVersion = 0)))
    }
}
