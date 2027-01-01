package com.inkreader.tts

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.locks.ReentrantLock

/** Only numeric private IPv4 addresses are accepted; redirects and Internet endpoints are forbidden. */
object VoiceAddress {
    fun valid(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || it.any { c -> c !in '0'..'9' } || (it.length > 1 && it[0] == '0') }) return false
        val bytes = parts.map { it.toIntOrNull() ?: return false }
        if (bytes.any { it !in 0..255 } || bytes.last() == 255) return false
        return bytes[0] == 10 || (bytes[0] == 172 && bytes[1] in 16..31) ||
            (bytes[0] == 192 && bytes[1] == 168) || bytes[0] == 127
    }
}

data class ComputerVoice(val host: String, val id: String, val key: String,
                         val languages: Set<String> = setOf("zh-CN", "en-US"),
                         val models: Set<String> = setOf("auto"),
                         val port: Int = 37262, val supportsThreeVoice: Boolean = false,
                         val threeVoiceNarrators: Set<String> = if (supportsThreeVoice) setOf("system") else emptySet(),
                         val threeVoiceCasts: Set<String> = if (supportsThreeVoice) setOf("system") else emptySet(),
                         val supportsThreeStatus: Boolean = false,
                         val voiceProfileVersion: Int = 0,
                         val voiceProfiles: Map<ThreeEngine, VoiceProfile> = emptyMap(),
                         val voiceProfilesReady: Boolean? = null,
                         val networkDiscoveryVersion: Int = 0,
                         val basicCatalogVersion: Int = 0,
                         val basicModels: List<ComputerVoiceModel> = emptyList())

/** Older companion servers omit the header; explicit modern source values must match the catalog. */
internal fun previewSourceMatches(previewKind: String, sourceHeader: String?): Boolean = when (sourceHeader) {
    null -> true
    "local-research-reference" -> previewKind == "reference"
    "local-verified-generated", "local-verified-original" -> previewKind == "synthesized"
    else -> false
}

data class ComputerAudio(val bytes: ByteArray, val mode: String? = null, val status: String? = null, val source: String? = null,
                         val basicModelTitle: String? = null)

internal class ComputerVoiceFailure(val code: String, val retryable: Boolean, cause: Throwable? = null) :
    java.io.IOException(code, cause)

data class VoicePreviewResult(val audio: ByteArray? = null, val status: String = "unavailable", val retryAfterMs: Long = 0L)
internal data class ThreePreparationResult(val status: String, val retryAfterMs: Long = 0) {
    val ready get() = status == "ready"
    val skipped get() = status == "ineligible"
}

class ComputerVoiceClient(context: Context) {
    private val lan = VoiceLanDiscovery(context)
    private val prefs = context.applicationContext.getSharedPreferences("computer_voice", Context.MODE_PRIVATE)
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) { prefs.edit().putBoolean("enabled", value).apply() }
    var threeVoice: Boolean
        get() = prefs.getBoolean("three_voice", false)
        set(value) { prefs.edit().putBoolean("three_voice", value).apply() }
    var threeChoice: ThreeVoiceChoice
        get() = ThreeVoiceChoice.restore(threeVoice, prefs.getStringSet("three_engines", null),
            prefs.getString("three_narrator", null), prefs.getString("three_cast", null),
            readSelections(prefs.getString("three_voice_selections", null)))
        set(value) { prefs.edit().putBoolean("three_voice", value.needsPreparation)
            .putStringSet("three_engines", value.engines.map { it.wire }.toSet())
            .putString("three_narrator", value.preferredNarrator?.wire)
            .putString("three_cast", value.cast?.wire)
            .putString("three_voice_selections", selectionsJson(value.voiceSelections).toString()).apply() }
    val cachedVoiceProfiles: Map<ThreeEngine, VoiceProfile>
        get() = runCatching { parseProfiles(JSONObject(prefs.getString("three_voice_profiles", "{}") ?: "{}")) }.getOrDefault(emptyMap())
    val cachedBasicModels: List<ComputerVoiceModel>
        get() = runCatching { BasicVoiceCatalog.parse(org.json.JSONArray(prefs.getString("basic_voice_models", "[]"))) }.getOrDefault(emptyList())
    val paired: Boolean get() = prefs.getString("key", "").orEmpty().isNotEmpty()
    var model: ComputerVoiceModel
        get() = ComputerVoiceModel.fromStored(prefs.getString("model", null), cachedBasicModels)
        set(value) { prefs.edit().putString("model", value.wireName).apply() }

    fun forget() = synchronized(CATALOG_LOCK) {
        val savedModel = model
        val savedChoice = threeChoice
        prefs.edit().clear().putString("model", savedModel.wireName)
            .putBoolean("three_voice", savedChoice.needsPreparation)
            .putStringSet("three_engines", savedChoice.engines.map { it.wire }.toSet())
            .putString("three_narrator", savedChoice.preferredNarrator?.wire)
            .putString("three_cast", savedChoice.cast?.wire)
            .putString("three_voice_selections", selectionsJson(savedChoice.voiceSelections).toString()).apply()
    }

    /** Blocking LAN operations: call on Dispatchers.IO. No text or secret in discovery probes. */
    val savedAddress: String get() = prefs.getString("host", "").orEmpty()
    fun networkFingerprint(): String = lan.snapshot().fingerprint

    private fun tryEndpoint(endpoint: VoiceEndpoint, key: String, expectedId: String?, state: VoiceLanState,
                            quick: Boolean = false): ComputerVoice? {
        val candidate = (lan.locate(endpoint, key, expectedId, state, quick) as? LocateResult.Verified)
            ?.endpoint ?: return null
        return runCatching { health(candidate.host, candidate.port, key, candidate.id, state) }.getOrNull()
    }

    fun pair(code: String, manualHost: String = ""): ComputerVoice {
        val key = code.replace(" ", "").trim().uppercase(java.util.Locale.ROOT)
        require(key.matches(Regex("[A-F0-9]{16}"))) { "请输入电脑网页上的 16 位配对码" }
        val state = lan.snapshot()
        val candidates = if (manualHost.isNotBlank()) {
            require(VoiceAddress.valid(manualHost.trim())) { "请输入有效的局域网 IPv4 地址" }
            VOICE_PORTS.map { VoiceEndpoint(manualHost.trim(), it) }
        } else lan.discover(null, state)
        fun finish(result: ComputerVoice): ComputerVoice {
            check(lan.snapshot().fingerprint == state.fingerprint) { "网络已切换，请重试" }
            synchronized(CATALOG_LOCK) {
                val changedPair = prefs.getString("id", null) != result.id || prefs.getString("key", null) != key
                prefs.edit().putString("host", result.host).putInt("port", result.port).putString("id", result.id)
                    .putString("key", key).putBoolean("enabled", true).apply {
                        if (changedPair) { remove("three_voice_profiles"); remove("basic_voice_models"); remove("discovery_version") }
                    }.apply()
                acceptHealth(result, updateAddress = true)
            }
            return result
        }
        for (endpoint in candidates) {
            val result = tryEndpoint(endpoint, key, endpoint.id.takeIf { it.isNotEmpty() }, state, quick = manualHost.isBlank()) ?: continue
            return finish(result)
        }
        if (manualHost.isBlank()) {
            val located = lan.locateFallback(key, null, state, "", VOICE_PORTS.first())
            located?.let { ep -> runCatching { health(ep.host, ep.port, key, ep.id, state) }.getOrNull()?.let { return finish(it) } }
        }
        error("未验证电脑身份。请先更新墨阅电脑语音服务，再确认同一可互通的局域网、热点客户端可访问手机、VPN 允许局域网；也可填写电脑 WLAN IPv4 地址")
    }

    fun connect(): ComputerVoice? {
        if (!enabled) return null
        val id = prefs.getString("id", null) ?: return null
        val key = prefs.getString("key", null) ?: return null
        val network = networkFingerprint()
        val voice = probes.run(listOf(id, key, network, savedAddress)) { connectOnce() } ?: return null
        return voice.takeIf { enabled && networkFingerprint() == network &&
            prefs.getString("id", null) == it.id && prefs.getString("key", null) == it.key && savedAddress == it.host }
    }

    private fun connectOnce(): ComputerVoice? {
        DISCOVERY_LOCK.lockInterruptibly()
        try {
            val key = prefs.getString("key", "").orEmpty()
            val id = prefs.getString("id", "").orEmpty()
            if (!key.matches(Regex("[A-F0-9]{16}")) || !id.matches(Regex("[a-f0-9]{32}"))) return null
            val state = lan.snapshot()
            val savedHost = savedAddress
            val savedPort = prefs.getInt("port", 37262).takeIf { it in 1..65535 } ?: 37262
            fun finish(voice: ComputerVoice): ComputerVoice? {
                // Do not cache a stale route that completed just after a network switch.
                if (lan.snapshot().fingerprint != state.fingerprint) return null
                return acceptHealth(voice, updateAddress = true)
            }
            if (VoiceAddress.valid(savedHost) && state.currentHost(savedHost)) {
                tryEndpoint(VoiceEndpoint(savedHost, savedPort, id), key, id, state)?.let { return finish(it) }
            }
            for (endpoint in lan.discover(id, state)) {
                val result = tryEndpoint(endpoint, key, id, state, quick = true) ?: continue
                return finish(result)
            }
            // Hotspots and some VPN/firewall setups block UDP; a bounded private-subnet
            // unauthenticated challenge discovers modern peer without sending its code.
            val now = android.os.SystemClock.elapsedRealtime()
            val scanKey = "$id/${state.fingerprint}"
            if (lastFallbackKey != scanKey || now - lastFallbackAt >= 90_000L) {
                lastFallbackKey = scanKey
                lastFallbackAt = now
                lan.locateFallback(key, id, state, savedHost, savedPort)?.let { ep ->
                    runCatching { health(ep.host, ep.port, key, id, state) }.getOrNull()?.let { return finish(it) }
                }
            }
            return null
        } finally { DISCOVERY_LOCK.unlock() }
    }

    /** User-entered replacement address, preserving secret, server id, and voice selections. */
    fun reconnectAddress(host: String): ComputerVoice {
        require(VoiceAddress.valid(host.trim())) { "请输入有效的电脑局域网 IPv4 地址" }
        check(enabled && paired) { "请先启用已经配对的电脑语音" }
        check(DISCOVERY_LOCK.tryLock()) { "正在自动连接，请稍后重试" }
        try {
            val key = prefs.getString("key", "").orEmpty()
            val id = prefs.getString("id", "").orEmpty()
            val state = lan.snapshot()
            val ports = (listOf(prefs.getInt("port", 37262)) + VOICE_PORTS).filter { it in 1..65535 }.distinct()
            for (port in ports) {
                val voice = tryEndpoint(VoiceEndpoint(host.trim(), port, id), key, id, state) ?: continue
                check(lan.snapshot().fingerprint == state.fingerprint) { "网络已切换，请重试" }
                return acceptHealth(voice, updateAddress = true) ?: error("配对状态已改变，请重试")
            }
            error("此地址未通过原电脑身份验证，配对和音色设置保持不变")
        } finally { DISCOVERY_LOCK.unlock() }
    }

    private fun health(host: String, port: Int, key: String, expectedId: String, state: VoiceLanState): ComputerVoice {
        val connection = connection(host, port, "/v1/health", key, state)
        try {
            connection.readTimeout = 1500
            check(connection.responseCode == 200)
            val body = JSONObject(connection.inputStream.use { it.readNBytesCompat(98_304).toString(Charsets.UTF_8) })
            check(body.getString("service") == MARKER)
            val id = body.getString("id")
            check(id.matches(Regex("[a-f0-9]{32}")) && (expectedId.isEmpty() || expectedId == id))
            val languages = body.optJSONArray("languages")?.let { array ->
                (0 until array.length()).map { array.optString(it) }.toSet()
            } ?: setOf("zh-CN", "en-US")
            val models = body.optJSONArray("models")?.let { array ->
                (0 until array.length()).map { array.optString(it) }.toSet()
            } ?: setOf("auto")
            val three = body.optBoolean("three_voice", false)
            fun choices(field: String): Set<String> {
                if (!three) return emptySet()
                return body.optJSONArray(field)?.let { array ->
                    (0 until array.length()).map { array.optString(it) }.filter { it.isNotEmpty() }.toSet()
                } ?: setOf("system")
            }
            val profileVersion = body.optInt("voiceProfileVersion", 0)
            val profileObject = body.optJSONObject("threeVoiceProfiles")
            val profilesReady = if (body.has("voiceProfilesReady")) body.optBoolean("voiceProfilesReady") else null
            val profiles = if (profileVersion >= 1 && profileObject != null) parseProfiles(profileObject) else emptyMap()
            return ComputerVoice(host, id, key, languages, models, port, three,
                choices("threeVoiceNarrators"), choices("threeVoiceCasts"), body.optBoolean("threeVoiceStatus", false),
                profileVersion, profiles, profilesReady, body.optInt("networkDiscoveryVersion", 0),
                body.optInt("basicVoiceCatalogVersion", 0), BasicVoiceCatalog.parse(body.optJSONArray("basicVoiceModels"), models))
        } finally { connection.disconnect() }
    }

    /** Publish only a health response belonging to the currently authenticated pair.
     * Old IO completing after unpair/rep pair must not restore a stale voice catalog.
     */
    private fun acceptHealth(voice: ComputerVoice, updateAddress: Boolean = false): ComputerVoice? =
        synchronized(CATALOG_LOCK) {
            if (!enabled || prefs.getString("id", null) != voice.id || prefs.getString("key", null) != voice.key)
                return@synchronized null
            val editor = prefs.edit()
            if (updateAddress) editor.putString("host", voice.host).putInt("port", voice.port)
                .putString("discovery_network", lan.snapshot().fingerprint)
            editor.putInt("discovery_version", maxOf(prefs.getInt("discovery_version", 0), voice.networkDiscoveryVersion))
            if (voice.voiceProfileVersion >= 1 && (voice.voiceProfiles.isNotEmpty() || voice.voiceProfilesReady == true)) {
                // Empty while initializing is not a completed invalidation. Store
                // only sanitized catalog data; no pairing secret enters this JSON.
                val catalog = profilesJson(voice.voiceProfiles)
                editor.putString("three_voice_profiles", catalog.toString())
            }
            if (voice.basicCatalogVersion >= 1) editor.putString("basic_voice_models", BasicVoiceCatalog.json(voice.basicModels).toString())
            else editor.remove("basic_voice_models")
            editor.apply()
            voice
        }

    fun synthesize(voice: ComputerVoice, text: String, rate: Float, pitch: Float,
                   language: String = SpeechLanguage.sentence(text),
                   model: ComputerVoiceModel = this.model,
                   contextPair: Pair<String,String>? = null,
                   choice: ThreeVoiceChoice = this.threeChoice): ByteArray =
        synthesizeAudio(voice, text, rate, pitch, language, model, contextPair, choice).bytes

    internal fun synthesizeAudio(voice: ComputerVoice, text: String, rate: Float, pitch: Float,
                                 language: String, model: ComputerVoiceModel,
                                 contextPair: Pair<String,String>?, choice: ThreeVoiceChoice): ComputerAudio {
        require(model.usesComputer) { "手机系统 TTS 不请求电脑合成" }
        require(text.isNotBlank() && text.length <= 1200)
        require(language in setOf("zh-CN", "en-US", "ja-JP"))
        val selected = BasicVoiceCatalog.resolve(voice, model)
        if (!selected.available || selected.wireName !in voice.models)
            throw ComputerVoiceFailure("basic_unavailable", false)
        check(model != ComputerVoiceModel.AUTO || language != "ja-JP" || "ja-JP" in voice.languages) { "电脑还没有日语音色，请更新电脑服务并安装七海日语音色" }
        val connection = connection(voice.host, voice.port, "/v1/speak", voice.key)
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.readTimeout = selected.timeoutMs
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val body = requestBody(voice, text, rate, pitch, language, selected, contextPair, choice, readyOnly = true)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val response = connection.responseCode
            if (response != 200) {
                val known = runCatching {
                    connection.errorStream?.use { stream ->
                        JSONObject(stream.readNBytesCompat(2048).toString(Charsets.UTF_8)).optString("code")
                    }
                }.getOrNull()
                val code = when (response) {
                    401, 403 -> "pairing_rejected"
                    429 -> "sapi_busy"
                    400 -> "sentence_rejected"
                    else -> known?.takeIf { it in PC_UTTERANCE_CODES } ?:
                        if (response == 503) "pc_unavailable" else "pc_request_failed"
                }
                throw ComputerVoiceFailure(code, response == 503 && code !in setOf("cloud_unavailable", "sapi_worker_timeout", "breeze_busy", "breeze_unavailable", "breeze_timeout", "basic_busy", "basic_unavailable", "basic_timeout"))
            }
            val isBreeze = selected.wireName == "breeze"
            val audio = try {
                connection.inputStream.use { it.readNBytesCompat(if (isBreeze) MAX_BREEZE_WAV_BYTES + 1 else 12_000_000) }
            } catch (e: IllegalStateException) {
                // readNBytesCompat enforces the limit before allocating the extra bytes.
                if (isBreeze) throw ComputerVoiceFailure("invalid_audio", false, e)
                throw e
            }
            if (isBreeze && !validBreezeWav(audio)) throw ComputerVoiceFailure("invalid_audio", false)
            if (!(audio.size > 44 && audio.copyOfRange(0, 4).contentEquals("RIFF".toByteArray()) &&
                audio.copyOfRange(8, 12).contentEquals("WAVE".toByteArray())))
                throw ComputerVoiceFailure("invalid_audio", true)
            val actualSource = connection.getHeaderField("X-InkReader-Voice-Source")
            val actualModel = connection.getHeaderField("X-InkReader-Voice-Model")
            // A dynamic Breeze request must not silently accept a legacy or mismatched
            // sound. Explicit fallback is handled by the reader service and labelled.
            if (!breezeSourceMatches(selected.wireName, actualSource, actualModel))
                throw ComputerVoiceFailure("invalid_audio", false)
            return ComputerAudio(audio,
                connection.getHeaderField("X-InkReader-Voice-Mode")?.takeIf { it in setOf("system","fallback","neural") },
                connection.getHeaderField("X-InkReader-Voice-Status")?.takeIf { it in setOf("ready","queued","running","deferred","unavailable","ineligible") },
                actualSource?.takeIf { source -> source in COMPUTER_AUDIO_SOURCES &&
                    (source !in setOf("pc_basic", "pc_breeze") || actualModel == selected.wireName) },
                selected.title.takeIf { actualSource in setOf("pc_basic", "pc_breeze") && actualModel == selected.wireName })
        } catch (e: ComputerVoiceFailure) { throw e }
        catch (e: java.net.SocketTimeoutException) { throw ComputerVoiceFailure(if (selected.timeoutMs > 12000) "basic_timeout" else "timeout", false, e) }
        catch (e: java.io.IOException) { throw ComputerVoiceFailure("connection_failed", false, e) }
        finally { connection.disconnect() }
    }

    /** Schedule bounded local preparation; this endpoint does not return audio or wait for inference. */
    fun prepareThree(voice: ComputerVoice, text: String, rate: Float, pitch: Float, language: String,
                     model: ComputerVoiceModel, contextPair: Pair<String,String>, choice: ThreeVoiceChoice): Boolean =
        prepareThreeState(voice, text, rate, pitch, language, model, contextPair, choice).status != "unavailable"

    internal fun prepareThreeState(voice: ComputerVoice, text: String, rate: Float, pitch: Float, language: String,
                                   model: ComputerVoiceModel, contextPair: Pair<String,String>, choice: ThreeVoiceChoice): ThreePreparationResult {
        if (!BasicVoiceCatalog.resolve(voice, model).supportsThreeVoice || !choice.needsPreparation || !choice.supportedBy(voice) || language != "zh-CN" ||
            text.isBlank() || text.length > 1200 || model.wireName !in voice.models) return ThreePreparationResult("ineligible")
        val connection = connection(voice.host, voice.port, "/v1/prepare-three", voice.key)
        return try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.readTimeout = 1500
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val body = requestBody(voice, text, rate, pitch, language, model, contextPair, choice)
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode != 202) ThreePreparationResult("unavailable", 15_000L) else {
                val state = JSONObject(connection.inputStream.use { it.readNBytesCompat(4096).toString(Charsets.UTF_8) })
                val status = state.optString("status", if (state.optBoolean("ready")) "ready"
                    else if (state.optBoolean("eligible", true)) "queued" else "ineligible")
                ThreePreparationResult(status, state.optLong("retryAfterMs", 0L).coerceIn(0L, 120_000L))
            }
        } finally { connection.disconnect() }
    }

    private fun requestBody(voice: ComputerVoice, text: String, rate: Float, pitch: Float,
                            language: String, model: ComputerVoiceModel,
                            contextPair: Pair<String,String>?, choice: ThreeVoiceChoice, readyOnly: Boolean = false): ByteArray =
        JSONObject().put("text", text).put("rate", rate.coerceIn(.5f, 2.5f))
            .put("pitch", pitch.coerceIn(.5f, 2f)).put("language", language).put("model", model.wireName).apply {
                if (BasicVoiceCatalog.resolve(voice, model).supportsThreeVoice && contextPair != null && language == "zh-CN" && choice.supportedBy(voice)) {
                    put("threeVoice", true); put("before", contextPair.first); put("after", contextPair.second)
                    put("threeNarrator", choice.narrator?.wire); put("threeCast", choice.cast?.wire)
                    put("threeEngines", org.json.JSONArray(choice.engines.map { it.wire }.sorted()))
                    val overrides = choice.activeOverrides()
                    if (overrides.isNotEmpty()) put("threeVoices", selectionsJson(overrides))
                    if (readyOnly && voice.supportsThreeStatus) put("threeReadyOnly", true)
                }
            }.toString().toByteArray(Charsets.UTF_8)

    /** Authenticated catalog sample only (reference or validated synthesis); no live book text leaves this request. */
    fun previewVoice(voice: ComputerVoice, engine: ThreeEngine, voiceId: String): VoicePreviewResult {
        val profile = voice.voiceProfiles[engine] ?: return VoicePreviewResult(status = "unavailable")
        if (voice.voiceProfileVersion < 1 || !validVoiceId(voiceId)) return VoicePreviewResult(status = "unavailable")
        val timbre = profile.voices.firstOrNull { it.id == voiceId && it.previewAvailable }
            ?: return VoicePreviewResult(status = "unavailable")
        val connection = connection(voice.host, voice.port, "/v1/voice-preview", voice.key)
        return try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.readTimeout = 5000
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val data = JSONObject().put("engine", engine.wire).put("voice", voiceId).toString().toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(data.size)
            connection.outputStream.use { it.write(data) }
            if (connection.responseCode == 200) {
                // Runtime source is authoritative if the model directory has changed
                // since the panel was opened. Never display reference bytes as generated.
                if (!previewSourceMatches(timbre.previewKind, connection.getHeaderField("X-InkReader-Preview-Source")))
                    return VoicePreviewResult(status = "catalog_changed")
                val audio = connection.inputStream.use { it.readNBytesCompat(12_000_000) }
                if (audio.size > 44 && audio.copyOfRange(0, 4).contentEquals("RIFF".toByteArray()) &&
                    audio.copyOfRange(8, 12).contentEquals("WAVE".toByteArray())) VoicePreviewResult(audio, "ready")
                else VoicePreviewResult(status = "unavailable")
            } else {
                val body = runCatching {
                    val stream = connection.errorStream ?: connection.inputStream
                    JSONObject(stream.use { it.readNBytesCompat(4096).toString(Charsets.UTF_8) })
                }.getOrNull()
                VoicePreviewResult(status = body?.optString("status", "unavailable") ?: "unavailable",
                    retryAfterMs = body?.optLong("retryAfterMs", 0L)?.coerceIn(0L, 120_000L) ?: 0L)
            }
        } finally { connection.disconnect() }
    }

    private fun selectionsJson(selections: Map<ThreeEngine, Map<ThreeRole, String>>): JSONObject =
        JSONObject().apply {
            selections.forEach { (engine, roles) ->
                put(engine.wire, JSONObject().apply { roles.forEach { (role, id) -> put(role.wire, id) } })
            }
        }

    private fun readSelections(raw: String?): Map<ThreeEngine, Map<ThreeRole, String>> =
        runCatching {
            val obj = JSONObject(raw ?: "{}")
            buildMap {
                ThreeEngine.entries.forEach { engine ->
                    val roles = obj.optJSONObject(engine.wire) ?: return@forEach
                    val values = ThreeRole.entries.mapNotNull { role ->
                        roles.optString(role.wire).takeIf(::validVoiceId)?.let { role to it }
                    }.toMap()
                    if (values.isNotEmpty()) put(engine, values)
                }
            }
        }.getOrDefault(emptyMap())

    internal fun profilesJson(profiles: Map<ThreeEngine, VoiceProfile>): JSONObject = JSONObject().apply {
        profiles.forEach { (engine, profile) ->
            put(engine.wire, JSONObject().apply {
                put("voices", org.json.JSONArray().apply {
                    profile.voices.forEach { item -> put(JSONObject()
                        .put("id", item.id).put("label", item.label).put("gender", item.gender)
                        .put("description", item.description).put("previewAvailable", item.previewAvailable)
                        .put("synthesisReady", item.synthesisReady).put("previewKind", item.previewKind)) }
                })
                put("defaults", JSONObject().apply {
                    profile.defaults.forEach { (role, id) -> put(role.wire, id) }
                })
            })
        }
    }

    internal fun parseProfiles(obj: JSONObject): Map<ThreeEngine, VoiceProfile> = buildMap {
        ThreeEngine.entries.forEach { engine ->
            val item = obj.optJSONObject(engine.wire) ?: return@forEach
            val array = item.optJSONArray("voices") ?: return@forEach
            val seen = mutableSetOf<String>()
            val voices = (0 until minOf(array.length(), 32)).mapNotNull { i ->
                val row = array.optJSONObject(i) ?: return@mapNotNull null
                val id = row.optString("id")
                val gender = row.optString("gender")
                if (!validVoiceId(id) || gender !in setOf("male", "female") || !seen.add(id)) return@mapNotNull null
                // Absent optional fields preserve trusted legacy catalog behavior.
                // Invalid explicit readiness values fail closed, not as verified voices.
                val synthesisReady = if (row.has("synthesisReady")) row.opt("synthesisReady") == true else true
                val declaredKind = row.optString("previewKind", "synthesized")
                val validKind = declaredKind in setOf("synthesized", "reference")
                val kind = if (validKind) declaredKind else "synthesized"
                VoiceTimbre(id, row.optString("label", id).take(80), gender,
                    row.optString("description").take(240), row.optBoolean("previewAvailable", false) && validKind,
                    synthesisReady, kind)
            }
            val defaultsObject = item.optJSONObject("defaults")
            val profile = VoiceProfile(voices, emptyMap())
            val defaults = ThreeRole.entries.mapNotNull { role ->
                defaultsObject?.optString(role.wire)?.takeIf { profile.accepts(role, it) }?.let { role to it }
            }.toMap()
            if (voices.isNotEmpty()) put(engine, VoiceProfile(voices, defaults))
        }
    }

    private fun connection(host: String, port: Int, path: String, key: String,
                           state: VoiceLanState = lan.snapshot()): HttpURLConnection {
        require(VoiceAddress.valid(host))
        require(port in 1..65535)
        return lan.open(URL("http://$host:$port$path"), state).apply {
            connectTimeout = 1200
            readTimeout = 1500
            setRequestProperty("Authorization", "Bearer $key")
        }
    }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            check(output.size() + count <= limit) { "电脑响应过大" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    companion object {
        private const val MARKER = VOICE_MARKER
        private val probes = SharedProbe<List<String>, ComputerVoice?>()
        private val DISCOVERY_LOCK = ReentrantLock()
        private var lastFallbackKey = ""
        private var lastFallbackAt = 0L
        private val CATALOG_LOCK = Any()
    }
}
