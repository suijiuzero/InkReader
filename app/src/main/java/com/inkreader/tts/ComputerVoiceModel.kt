package com.inkreader.tts

enum class ComputerVoiceModel(val wireName: String, val title: String) {
    AUTO("auto", "自动"),
    XIAOXIAO("xiaoxiao", "晓晓"),
    XIAOXIAO_CLOUD("xiaoxiao_cloud", "晓晓 (云端)"),
    NANAMI("nanami", "七海"),
    PHONE("phone", "手机系统 TTS");

    val usesComputer: Boolean get() = this != PHONE

    companion object {
        fun fromStored(value: String?) = entries.firstOrNull { it.wireName == value } ?: AUTO
    }
}
