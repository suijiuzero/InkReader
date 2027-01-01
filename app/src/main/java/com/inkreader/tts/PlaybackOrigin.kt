package com.inkreader.tts

/** Whitelisted public engine class. The bridge never sends private voice names/IDs in playback metadata. */
internal val COMPUTER_AUDIO_SOURCES = setOf(
    "pc_xiaoxiao", "pc_xiaoxiao_cloud", "pc_nanami", "pc_system_ja", "pc_system_male",
    "pc_system_female", "pc_system", "pc_system_multivoice", "pc_neural", "pc_breeze", "pc_basic"
)
internal data class PlaybackOrigin(val label: String, val detail: String)
internal fun actualComputerOrigin(audio: ComputerAudio, model: ComputerVoiceModel): PlaybackOrigin {
    if (audio.mode == "neural" || audio.source == "pc_neural")
        return PlaybackOrigin("电脑多人声", "当前播放电脑生成的多人声音频")
    val label = when (audio.source) {
        "pc_xiaoxiao" -> "电脑 · 晓晓"
        "pc_xiaoxiao_cloud" -> "电脑 · 晓晓（云端）"
        "pc_breeze" -> "电脑 · 鲸鲸"
        "pc_basic" -> audio.basicModelTitle?.let { "电脑 · $it" } ?: "电脑基础单声"
        "pc_nanami" -> "电脑 · 七海"
        "pc_system_ja" -> "电脑 · 日语系统语音"
        "pc_system_male", "pc_system_female", "pc_system", "pc_system_multivoice" -> "电脑 · 系统语音"
        else -> "电脑单声"
    }
    val details = when {
        audio.mode == "fallback" -> when (audio.status) {
            "deferred" -> "多人声等待资源 · 当前为电脑基础朗读"
            "queued", "running" -> "多人声正在准备 · 当前为电脑基础朗读"
            "ineligible" -> "此段不使用多人声 · 当前为电脑基础朗读"
            else -> "多人声尚不可用 · 当前为电脑基础朗读"
        }
        audio.source == null -> "电脑已返回音频 · 所选基础模型：${model.title}（旧服务未报告具体音色）"
        else -> "当前播放电脑实际返回的基础音频"
    }
    return PlaybackOrigin(label, details)
}
/** A valid HTTP reply about one utterance or a local player error is not a lost LAN route. */
internal val PC_UTTERANCE_CODES = setOf("sapi_busy", "sapi_select_failed", "sapi_speak_failed",
    "sapi_output_failed", "sapi_read_failed", "sapi_worker_timeout", "sapi_worker_protocol", "sapi_unavailable",
    "cloud_unavailable", "invalid_audio", "bridge_unavailable", "request_invalid",
    "breeze_busy", "breeze_unavailable", "breeze_timeout", "basic_busy", "basic_unavailable", "basic_timeout")
internal fun keepRouteAfterFailure(reason: String) = reason in PC_UTTERANCE_CODES ||
    reason in setOf("sentence_rejected", "pc_unavailable", "media_error", "pc_request_failed")

internal fun phonePlaybackOrigin(model: ComputerVoiceModel, failure: String?): PlaybackOrigin {
    if (!model.usesComputer) return PlaybackOrigin("手机系统 TTS", "已明确选择手机系统 TTS，不调用电脑合成")
    val detail = when (failure) {
        "basic_busy" -> "电脑基础模型资源繁忙 · 本段暂用手机系统 TTS"
        "basic_unavailable" -> "所选电脑基础模型未就绪 · 本段暂用手机系统 TTS"
        "basic_timeout" -> "电脑基础模型超时 · 本段暂用手机系统 TTS"
        "breeze_busy" -> "鲸鲸资源繁忙 · 本段暂用手机系统 TTS"
        "breeze_unavailable" -> "鲸鲸本地模型未就绪 · 本段暂用手机系统 TTS"
        "breeze_timeout" -> "鲸鲸合成超时 · 本段暂用手机系统 TTS"
        "sapi_busy" -> "电脑语音繁忙 · 暂用手机系统 TTS"
        "timeout", "sapi_worker_timeout" -> "电脑语音超时 · 暂用手机系统 TTS"
        "pairing_rejected" -> "电脑身份验证失败 · 暂用手机系统 TTS"
        "sentence_rejected" -> "电脑未接受此段 · 暂用手机系统 TTS"
        "invalid_audio", "media_error" -> "电脑音频无法播放 · 暂用手机系统 TTS"
        "sapi_select_failed" -> "电脑音色选择失败 · 本段暂用手机系统 TTS"
        "sapi_read_failed", "sapi_output_failed" -> "电脑未能生成有效音频 · 本段暂用手机系统 TTS"
        "pc_unavailable", "sapi_unavailable", "sapi_speak_failed", "cloud_unavailable", "sapi_worker_protocol",
        "bridge_unavailable", "request_invalid", "pc_request_failed" ->
            "电脑合成暂不可用 · 暂用手机系统 TTS"
        else -> "电脑未连接或连接中断 · 暂用手机系统 TTS"
    }
    return PlaybackOrigin("手机系统 TTS", detail)
}
