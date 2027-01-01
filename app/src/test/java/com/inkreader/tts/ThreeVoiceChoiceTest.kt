package com.inkreader.tts

import org.junit.Assert.*
import org.junit.Test

class ThreeVoiceChoiceTest {
    private val both = setOf(ThreeEngine.QWEN, ThreeEngine.COSY)
    private val capable = ComputerVoice("127.0.0.1", "id", "key", supportsThreeVoice = true,
        threeVoiceNarrators = setOf("system", "qwen", "cosy"), threeVoiceCasts = setOf("system", "qwen", "cosy"))

    @Test fun fourModelSets() {
        val empty = ThreeVoiceChoice()
        assertFalse(empty.needsPreparation)
        assertFalse(empty.supportedBy(capable))
        assertNull(empty.narrator)
        assertNull(empty.cast)
        for (engine in both) {
            val single = ThreeVoiceChoice(setOf(engine))
            assertTrue(single.supportedBy(capable))
            assertEquals(engine, single.narrator)
            assertEquals(engine, single.cast)
        }
        val dual = ThreeVoiceChoice(both)
        assertTrue(dual.supportedBy(capable))
        assertEquals(ThreeEngine.COSY, dual.narrator)
        assertEquals(ThreeEngine.QWEN, dual.cast)
    }

    @Test fun toggleNormalizesChoicesAndKeepsAutomaticCastStable() {
        val single = ThreeVoiceChoice().toggle(ThreeEngine.QWEN, true)
        val dual = single.toggle(ThreeEngine.COSY, true)
        assertEquals(ThreeEngine.COSY, dual.narrator)
        val changed = dual.chooseNarrator(ThreeEngine.QWEN)
        assertEquals(ThreeEngine.QWEN, changed.narrator)
        assertEquals(ThreeEngine.QWEN, changed.cast)
        val cosy = changed.toggle(ThreeEngine.QWEN, false)
        assertEquals(ThreeEngine.COSY, cosy.narrator)
        assertEquals(ThreeEngine.QWEN, cosy.toggle(ThreeEngine.QWEN, true).narrator)
        assertEquals(ThreeEngine.COSY, cosy.cast)
        assertEquals(cosy, cosy.chooseNarrator(ThreeEngine.QWEN))
        assertFalse(cosy.toggle(ThreeEngine.COSY, false).needsPreparation)
    }

    @Test fun oldBridgesNeverAccidentallyUseLegacyThreeVoice() {
        val old = ComputerVoice("127.0.0.1", "id", "key")
        val systemOnly = old.copy(supportsThreeVoice = true, threeVoiceNarrators = setOf("system"),
            threeVoiceCasts = setOf("system"))
        val qwen = ThreeVoiceChoice(setOf(ThreeEngine.QWEN))
        assertFalse(qwen.supportedBy(old))
        assertFalse(qwen.supportedBy(systemOnly))
        assertFalse(ThreeVoiceChoice().supportedBy(systemOnly))
        val partlySupported = capable.copy(threeVoiceCasts = setOf("qwen"))
        assertTrue(qwen.supportedBy(partlySupported))
        assertFalse(ThreeVoiceChoice(both).supportedBy(partlySupported))
    }

    @Test fun inactiveEngineSettingsAreRetainedWithoutEnablingIt() {
        val choice = ThreeVoiceChoice().chooseVoice(ThreeEngine.QWEN, ThreeRole.MALE, "Dylan")
        assertFalse(choice.needsPreparation)
        assertEquals("Dylan", choice.selectedVoice(ThreeEngine.QWEN, ThreeRole.MALE, null))
        assertTrue(choice.activeOverrides().isEmpty())
        val enabled = choice.toggle(ThreeEngine.QWEN, true)
        assertEquals(mapOf(ThreeRole.MALE to "Dylan"), enabled.activeOverrides()[ThreeEngine.QWEN])
        val disabled = enabled.toggle(ThreeEngine.QWEN, false)
        assertEquals(choice.voiceSelections, disabled.voiceSelections)
        assertEquals(choice.voiceSelections, ThreeVoiceChoice.restore(false, emptySet(), null, null, disabled.voiceSelections).voiceSelections)
    }

    @Test fun activeRolesUseOnlyVerifiedMatchingEngineVoices() {
        val q = VoiceProfile(listOf(
            VoiceTimbre("Vivian", "Vivian", "female", "清亮", true),
            VoiceTimbre("Dylan", "Dylan", "male", "清晰", true)
        ), mapOf(ThreeRole.NARRATOR to "Vivian", ThreeRole.MALE to "Dylan", ThreeRole.FEMALE to "Vivian"))
        val c = VoiceProfile(listOf(
            VoiceTimbre("a-neutral", "自然", "female", "偏高声线", true),
            VoiceTimbre("b-neutral", "自然", "male", "偏低声线", true)
        ), mapOf(ThreeRole.NARRATOR to "a-neutral", ThreeRole.MALE to "b-neutral", ThreeRole.FEMALE to "a-neutral"))
        val withCatalog = capable.copy(voiceProfileVersion = 1, voiceProfiles = mapOf(ThreeEngine.QWEN to q, ThreeEngine.COSY to c))
        val mixed = ThreeVoiceChoice(both)
            .chooseVoice(ThreeEngine.QWEN, ThreeRole.MALE, "Dylan")
            .chooseVoice(ThreeEngine.COSY, ThreeRole.NARRATOR, "b-neutral")
            .chooseVoice(ThreeEngine.COSY, ThreeRole.MALE, "b-neutral")
            .chooseVoice(ThreeEngine.QWEN, ThreeRole.NARRATOR, "Vivian")
        assertEquals(mapOf(ThreeEngine.QWEN to mapOf(ThreeRole.MALE to "Dylan"),
            ThreeEngine.COSY to mapOf(ThreeRole.NARRATOR to "b-neutral")), mixed.activeOverrides())
        assertTrue(mixed.supportedBy(withCatalog))
        assertFalse(mixed.supportedBy(capable)) // never silently discard an explicitly chosen voice on an old service
        assertFalse(mixed.chooseVoice(ThreeEngine.QWEN, ThreeRole.MALE, "Vivian").supportedBy(withCatalog))
        assertEquals("Vivian", mixed.selectedVoice(ThreeEngine.QWEN, ThreeRole.FEMALE, q))
        assertEquals(listOf("Dylan"), q.forRole(ThreeRole.MALE).map { it.id })
        assertEquals(listOf("Vivian", "Dylan"), q.forRole(ThreeRole.NARRATOR).map { it.id })
    }

    @Test fun candidateIsVisibleAndPreviewableButNeverAnActiveSynthesisVoice() {
        val old = VoiceTimbre("old-f", "旧女声", "female", "", true)
        val male = VoiceTimbre("old-m", "旧男声", "male", "", true)
        val candidate = VoiceTimbre("candidate-f", "参考女声", "female", "", true,
            synthesisReady = false, previewKind = "reference")
        assertTrue(old.synthesisReady)
        assertEquals("synthesized", old.previewKind)
        val profile = VoiceProfile(listOf(old, male, candidate), mapOf(
            ThreeRole.NARRATOR to old.id, ThreeRole.FEMALE to old.id, ThreeRole.MALE to male.id))
        assertTrue(profile.forRole(ThreeRole.FEMALE).contains(candidate))
        assertTrue(profile.forRole(ThreeRole.NARRATOR).contains(candidate))
        assertTrue(candidate.previewAvailable)
        assertFalse(profile.accepts(ThreeRole.NARRATOR, candidate.id))
        assertFalse(profile.accepts(ThreeRole.FEMALE, candidate.id))
        assertTrue(profile.accepts(ThreeRole.FEMALE, old.id))
        val bridge = capable.copy(voiceProfileVersion = 1, voiceProfiles = mapOf(ThreeEngine.COSY to profile))
        val ready = ThreeVoiceChoice(setOf(ThreeEngine.COSY))
        assertTrue(ready.supportedBy(bridge))
        val removedOrDowngraded = ready.chooseVoice(ThreeEngine.COSY, ThreeRole.FEMALE, candidate.id)
        assertFalse(removedOrDowngraded.supportedBy(bridge))
        assertNull(removedOrDowngraded.selectedVoice(ThreeEngine.COSY, ThreeRole.FEMALE, profile))
        assertTrue(removedOrDowngraded.chooseVoice(ThreeEngine.COSY, ThreeRole.FEMALE, old.id).supportedBy(bridge))
        val verified = profile.copy(voices = listOf(old, male, candidate.copy(synthesisReady = true)))
        assertTrue(verified.accepts(ThreeRole.FEMALE, candidate.id))
    }

    @Test fun incompleteDefaultsDoNotSuppressReadyChoicesButPreventUnsafeRouting() {
        val female = VoiceTimbre("ready-f", "已验收", "female", "", true)
        val male = VoiceTimbre("ready-m", "已验收", "male", "", true)
        val candidate = VoiceTimbre("not-ready", "待验收", "male", "", true, false, "reference")
        val profile = VoiceProfile(listOf(female, male, candidate), mapOf(
            ThreeRole.NARRATOR to female.id, ThreeRole.FEMALE to female.id, ThreeRole.MALE to candidate.id))
        val bridge = capable.copy(voiceProfileVersion = 1, voiceProfiles = mapOf(ThreeEngine.COSY to profile))
        val choice = ThreeVoiceChoice(setOf(ThreeEngine.COSY))
        assertFalse(choice.supportedBy(bridge))
        assertTrue(profile.accepts(ThreeRole.MALE, male.id))
        assertTrue(choice.chooseVoice(ThreeEngine.COSY, ThreeRole.MALE, male.id).supportedBy(bridge))
    }

    @Test fun previewSourceHeaderPreventsStaleCatalogMislabeling() {
        assertTrue(previewSourceMatches("synthesized", null))
        assertTrue(previewSourceMatches("reference", "local-research-reference"))
        assertTrue(previewSourceMatches("synthesized", "local-verified-generated"))
        assertTrue(previewSourceMatches("synthesized", "local-verified-original"))
        assertFalse(previewSourceMatches("synthesized", "local-research-reference"))
        assertFalse(previewSourceMatches("reference", "local-verified-generated"))
        assertFalse(previewSourceMatches("reference", "local-verified-original"))
        assertFalse(previewSourceMatches("reference", "unexpected-source"))
    }

    @Test fun malformedVoiceIdDoesNotChangeStoredChoice() {
        val choice = ThreeVoiceChoice(both)
        assertEquals(choice, choice.chooseVoice(ThreeEngine.COSY, ThreeRole.MALE, "../not-a-voice"))
        assertEquals(choice, choice.chooseVoice(ThreeEngine.QWEN, ThreeRole.FEMALE, ""))
    }

    @Test fun migrateLegacyAndPersistExplicitEmptyOrUnknown() {
        assertEquals(both, ThreeVoiceChoice.restore(true, null, "system", "mixed").engines)
        val qwen = ThreeVoiceChoice.restore(true, null, "system", "qwen")
        assertEquals(ThreeEngine.QWEN, qwen.narrator)
        assertEquals(ThreeEngine.QWEN, qwen.cast)
        assertEquals(ThreeEngine.QWEN, ThreeVoiceChoice.restore(true, setOf("qwen", "cosy"), "qwen", "qwen").narrator)
        assertFalse(ThreeVoiceChoice.restore(false, null, "cosy", "mixed").needsPreparation)
        assertFalse(ThreeVoiceChoice.restore(true, emptySet(), "cosy", "mixed").needsPreparation)
        assertFalse(ThreeVoiceChoice.restore(true, null, "system", "system").needsPreparation)
        assertFalse(ThreeVoiceChoice.restore(true, setOf("unknown"), "unknown", "unknown").needsPreparation)
    }
}
