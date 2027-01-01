package com.inkreader.tts

enum class ThreeEngine(val wire: String, val title: String) {
    QWEN("qwen", "Qwen"),
    COSY("cosy", "CosyVoice");
    companion object { fun fromWire(value: String?) = entries.firstOrNull { it.wire == value } }
}

enum class ThreeRole(val wire: String, val title: String) {
    NARRATOR("narrator", "旁白"),
    MALE("male", "男性"),
    FEMALE("female", "女性");
    companion object { fun fromWire(value: String?) = entries.firstOrNull { it.wire == value } }
}

data class VoiceTimbre(
    val id: String,
    val label: String,
    val gender: String,
    val description: String,
    val previewAvailable: Boolean,
    val synthesisReady: Boolean = true,
    val previewKind: String = "synthesized"
)

data class VoiceProfile(val voices: List<VoiceTimbre>, val defaults: Map<ThreeRole, String>) {
    fun forRole(role: ThreeRole): List<VoiceTimbre> =
        if (role == ThreeRole.NARRATOR) voices else voices.filter { it.gender == role.wire }
    fun accepts(role: ThreeRole, voiceId: String): Boolean =
        forRole(role).any { it.id == voiceId && it.synthesisReady }
}

internal fun validVoiceId(id: String): Boolean = id.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}"))

data class ThreeVoiceChoice(
    val engines: Set<ThreeEngine> = emptySet(),
    internal val preferredNarrator: ThreeEngine? = null,
    val voiceSelections: Map<ThreeEngine, Map<ThreeRole, String>> = emptyMap()
) {
    val narrator: ThreeEngine? get() = preferredNarrator?.takeIf { it in engines }
        ?: ThreeEngine.COSY.takeIf { it in engines } ?: engines.firstOrNull()
    // The same gender roles keep the same engine irrespective of changes to the narrator.
    val cast: ThreeEngine? get() = ThreeEngine.QWEN.takeIf { it in engines } ?: engines.firstOrNull()
    val needsPreparation get() = engines.isNotEmpty()

    /** Only roles actually active in the selected profile are sent to the bridge.
     * Configured voices of dormant roles/engines are retained locally.
     */
    internal fun activeOverrides(): Map<ThreeEngine, Map<ThreeRole, String>> = buildMap {
        engines.forEach { engine ->
            val overrides = voiceSelections[engine].orEmpty().filterKeys { role ->
                if (role == ThreeRole.NARRATOR) narrator == engine else cast == engine
            }
            if (overrides.isNotEmpty()) put(engine, overrides)
        }
    }

    fun supportedBy(voice: ComputerVoice): Boolean = needsPreparation && voice.supportsThreeVoice &&
        engines.all { it.wire in voice.threeVoiceNarrators && it.wire in voice.threeVoiceCasts } &&
        activeOverrides().all { (engine, selections) ->
            val profile = voice.voiceProfiles[engine] ?: return@all false
            selections.all { (role, id) -> profile.accepts(role, id) }
        } &&
        // A malformed/unverified service default must not make the whole catalog
        // disappear; keep valid choices visible but use base single voice until
        // every active role has a verified default or explicit verified choice.
        engines.all { engine ->
            val profile = voice.voiceProfiles[engine] ?: return@all true
            val roles = ThreeRole.entries.filter { role ->
                if (role == ThreeRole.NARRATOR) narrator == engine else cast == engine
            }
            roles.all { role ->
                val id = voiceSelections[engine]?.get(role) ?: profile.defaults[role]
                id != null && profile.accepts(role, id)
            }
        }

    fun selectedVoice(engine: ThreeEngine, role: ThreeRole, profile: VoiceProfile?): String? {
        val stored = voiceSelections[engine]?.get(role)
        if (profile == null) return stored
        // Never paint an unverified or missing selection as usable. Playback already
        // falls back safely via supportedBy() until the user chooses a ready voice.
        return (stored ?: profile.defaults[role])?.takeIf { profile.accepts(role, it) }
    }

    fun chooseVoice(engine: ThreeEngine, role: ThreeRole, voiceId: String): ThreeVoiceChoice {
        if (!validVoiceId(voiceId) || voiceSelections[engine]?.get(role) == voiceId) return this
        // The editor may configure a disabled engine without enabling it.
        return copy(voiceSelections = voiceSelections + (engine to (voiceSelections[engine].orEmpty() + (role to voiceId))))
    }

    fun toggle(engine: ThreeEngine, checked: Boolean): ThreeVoiceChoice {
        val updated = if (checked) engines + engine else engines - engine
        if (updated == engines) return this
        // An inactive preference stays dormant until that engine returns.
        return copy(engines = updated)
    }

    fun chooseNarrator(engine: ThreeEngine): ThreeVoiceChoice =
        if (engine in engines) copy(preferredNarrator = engine) else this

    companion object {
        fun restore(enabled: Boolean, storedEngines: Set<String>?, oldNarrator: String?, oldCast: String?,
                    storedVoices: Map<ThreeEngine, Map<ThreeRole, String>> = emptyMap()): ThreeVoiceChoice {
            if (!enabled) return ThreeVoiceChoice(preferredNarrator = ThreeEngine.fromWire(oldNarrator), voiceSelections = storedVoices)
            val engines = if (storedEngines != null) storedEngines.mapNotNull(ThreeEngine::fromWire).toSet()
                else {
                    val old = setOfNotNull(ThreeEngine.fromWire(oldNarrator), ThreeEngine.fromWire(oldCast))
                    if (oldCast == "mixed") old + ThreeEngine.entries else old
                }
            return ThreeVoiceChoice(engines, ThreeEngine.fromWire(oldNarrator), storedVoices)
        }
    }
}
