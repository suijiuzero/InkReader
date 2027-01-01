package com.inkreader.tts

import org.junit.Assert.*
import org.junit.Test

class BasicVoiceCatalogTest {
    private fun row(id: String = "future_voice", available: Boolean = true, three: Boolean = false): Map<String, Any> =
        mapOf("id" to id, "title" to "新音色", "subtitle" to "本地语音", "description" to "按需运行",
            "available" to available, "previewAvailable" to true, "supportsThreeVoice" to three, "timeoutMs" to 150000)

    @Test fun arbitraryFutureModelAppearsAndPersistsByWireId() {
        val models = BasicVoiceCatalog.parseRows(listOf(row()), setOf("future_voice"))
        val voice = ComputerVoice("127.0.0.1","id","key", models=setOf("future_voice"),
            basicCatalogVersion=1,basicModels=models)
        val picked = BasicVoiceCatalog.rows(voice, emptyList(), ComputerVoiceModel.AUTO).first()
        assertEquals("future_voice", picked.wireName)
        assertEquals("新音色", picked.title)
        assertTrue(picked.available)
        assertFalse(picked.supportsThreeVoice)
        assertEquals(150000,picked.timeoutMs)
        val cached=BasicVoiceCatalog.parseRows(models.map(BasicVoiceCatalog::metadata))
        assertEquals("新音色",ComputerVoiceModel.fromStored(picked.wireName,cached).title)
        assertEquals(picked,ComputerVoiceModel.fromStored(picked.wireName,cached))
        val origin=actualComputerOrigin(ComputerAudio(byteArrayOf(),"system","ready","pc_basic","新音色"),picked)
        assertEquals("电脑 · 新音色", origin.label)
    }

    @Test fun liveRemovedModelRetainsChoiceWithoutFakingAvailabilityAndPhoneRemains() {
        val saved=BasicVoiceCatalog.parseRows(listOf(row()))
        val selected=ComputerVoiceModel.fromStored("future_voice",saved)
        val voice=ComputerVoice("127.0.0.1","id","key",models=setOf("auto"),basicCatalogVersion=1)
        val rows=BasicVoiceCatalog.rows(voice,saved,selected)
        assertFalse(rows.first { it == selected }.available)
        assertEquals("future_voice", rows.first { it == selected }.wireName)
        assertTrue(rows.any { it == ComputerVoiceModel.PHONE && it.available && !it.usesComputer })
        assertEquals(ComputerVoiceModel.PHONE,ComputerVoiceModel.fromStored("phone",saved))
        assertFalse(BasicVoiceCatalog.resolve(voice,selected).supportsThreeVoice)
        assertTrue(keepRouteAfterFailure("basic_unavailable"))
    }

    @Test fun malformedAndUnadvertisedMetadataFailsSafe() {
        val models=BasicVoiceCatalog.parseRows(listOf(row("phone"),row("../bad"),row("new"),row("new")),emptySet())
        assertEquals(listOf("new"),models.map { it.wireName })
        assertFalse(models.single().available)
        assertFalse(models.single().previewAvailable)
        assertTrue(BasicVoiceCatalog.parseRows(listOf(row().plus("title" to "\u0001"))).isEmpty())
        assertFalse(BasicVoiceCatalog.parseRows(listOf(row().plus("available" to "true"))).single().available)
        assertEquals(ComputerVoiceModel.AUTO,ComputerVoiceModel.fromStored("../bad"))
        assertEquals("new",ComputerVoiceModel.fromStored("new").wireName)
        assertFalse(ComputerVoiceModel.fromStored("new").available)
    }

    @Test fun oldBridgeOffersLegacyModelsAndUnchangedExplicitSystemTts() {
        val voice=ComputerVoice("127.0.0.1","id","key",models=setOf("auto","xiaoxiao"))
        val rows=BasicVoiceCatalog.rows(voice,emptyList(),ComputerVoiceModel.PHONE)
        assertTrue(rows.first { it == ComputerVoiceModel.XIAOXIAO }.available)
        assertFalse(rows.first { it == ComputerVoiceModel.NANAMI }.available)
        assertTrue(rows.first { it == ComputerVoiceModel.PHONE }.available)
    }
}
