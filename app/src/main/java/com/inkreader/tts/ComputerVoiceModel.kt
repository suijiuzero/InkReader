package com.inkreader.tts

/**
 * Stable computer wire IDs, not a closed enum. The authenticated desktop
 * catalog owns metadata for additional models. Only phone TTS is intrinsically
 * local; legacy descriptors preserve old bridge and saved-preference behavior.
 */
class ComputerVoiceModel(
    val wireName: String,
    val title: String,
    val subtitle: String,
    val description: String = subtitle,
    val supportsThreeVoice: Boolean = false,
    val timeoutMs: Int = 12000,
    val available: Boolean = true,
    val previewAvailable: Boolean = available
) {
    val usesComputer: Boolean get() = wireName != "phone"
    val isLegacy: Boolean get() = legacyEntries.any { it.wireName == wireName }
    fun availability(value: Boolean) = ComputerVoiceModel(wireName, title, subtitle, description,
        supportsThreeVoice, timeoutMs, value, previewAvailable && value)
    override fun equals(other: Any?): Boolean = other is ComputerVoiceModel && other.wireName == wireName
    override fun hashCode(): Int = wireName.hashCode()

    companion object {
        val AUTO = ComputerVoiceModel("auto", "自动", "随正文语言切换", "自动识别章节语言。中文、英文使用晓晓，日语优先七海。", true)
        val XIAOXIAO = ComputerVoiceModel("xiaoxiao", "晓晓", "中文／英语 · 电脑本地", "固定使用晓晓，适合中文和英文。", true)
        val XIAOXIAO_CLOUD = ComputerVoiceModel("xiaoxiao_cloud", "晓晓 (云端)", "中文／英语 · 需电脑配置 Azure", "使用电脑端配置的官方 Azure Speech API，需联网。", true)
        val NANAMI = ComputerVoiceModel("nanami", "七海", "日语 · 电脑本地", "固定使用七海，适合日语。", false)
        val PHONE = ComputerVoiceModel("phone", "手机系统 TTS", "手机本机朗读 · 无需连接电脑", "强制使用手机系统 TTS。电脑配对及多人声设置会保留。")
        val legacyEntries = listOf(AUTO, XIAOXIAO, XIAOXIAO_CLOUD, NANAMI)
        val entries = legacyEntries + PHONE
        fun validDesktopId(id: String): Boolean = id != "phone" && id.matches(Regex("[a-z0-9][a-z0-9_-]{0,47}"))
        fun fromStored(value: String?, catalog: List<ComputerVoiceModel> = emptyList()): ComputerVoiceModel {
            if (value == PHONE.wireName) return PHONE
            if (value == null || !validDesktopId(value)) return AUTO
            return catalog.firstOrNull { it.wireName == value }
                ?: legacyEntries.firstOrNull { it.wireName == value }
                ?: ComputerVoiceModel(value, "电脑模型 · $value", "等待同步电脑目录", available = false)
        }
    }
}
