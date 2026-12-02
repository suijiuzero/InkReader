package com.inkreader.data.net

import java.io.File

/**
 * 一次性口令校验：只认 `/t/<token>`，允许末尾多一个斜杠。
 *
 * 单独抽出来是为了能被单元测试直接覆盖（不依赖 NanoHTTPD 的会话对象）。
 */
internal object TokenGate {

    fun matches(uri: String?, token: String): Boolean {
        if (uri.isNullOrEmpty() || token.isEmpty()) return false
        return uri.trimEnd('/') == "/t/$token"
    }
}

/**
 * 上传文件名的处理规则。
 *
 * 网页端提交的原始文件名**不可信**（可能是 `../../x`、带控制字符、超长、空串），
 * 这里只保留最后一段并做收敛，配合「同目录内改名不覆盖」一起使用。
 */
internal object FileNames {

    private const val MAX_NAME = 96

    fun sanitize(raw: String?, fallback: String): String {
        val base = raw.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .trim()
        val cleaned = base
            .filter { it.code >= 0x20 && it.code != 0x7F }
            .replace(Regex("[\\u0000:*?\"<>|]"), "_")
            .trim()
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return fallback
        if (cleaned.length <= MAX_NAME && cleaned.toByteArray(Charsets.UTF_8).size <= 220) return cleaned
        val ext = cleaned.substringAfterLast('.', "").take(16)
        val stem = cleaned.substringBeforeLast('.', cleaned)
        val room = (MAX_NAME - if (ext.isEmpty()) 0 else ext.length + 1).coerceAtLeast(8)
        var trimmedStem = stem.take(room).ifEmpty { "file" }
        while ((trimmedStem + if (ext.isEmpty()) "" else ".$ext").toByteArray(Charsets.UTF_8).size > 220) {
            trimmedStem = trimmedStem.dropLast(1)
        }
        return if (ext.isEmpty()) trimmedStem else "$trimmedStem.$ext"
    }

    /**
     * 网页端把文件名用 URL-safe Base64（UTF-8）传过来。
     *
     * 原因：NanoHTTPD 2.3.1 解析 multipart 头时用的是默认字符集，中文文件名会被
     * 解成 "??????"；改成纯 ASCII 的 Base64 后与客户端/服务端字符集都无关。
     * 直接给明文文件名的客户端（例如 curl）也能用：Base64 解不出来就按原文处理。
     */
    fun decodeUploadName(raw: String?): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        base64UrlDecode(text)?.takeIf { it.isNotBlank() }?.let { return it }
        return text
    }

    private fun base64UrlDecode(text: String): String? {
        val normalized = text.replace('-', '+').replace('_', '/')
        if (!Regex("^[A-Za-z0-9+/]+={0,2}$").matches(normalized)) return null
        val payload = normalized.trimEnd('=')
        if (payload.length % 4 == 1 || (normalized.endsWith('=') && normalized.length % 4 != 0)) return null
        val bytes = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (ch in payload) {
            val value = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+' -> 62
                else -> 63
            }
            buffer = (buffer shl 6) or value
            bits += 6
            if (bits >= 8) {
                bits -= 8
                bytes.write((buffer shr bits) and 0xFF)
            }
        }
        if (bytes.size() == 0 || (bits > 0 && buffer and ((1 shl bits) - 1) != 0)) return null
        return runCatching {
            Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString()
        }.getOrNull()
    }

    private const val BASE64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/="
    /** 同名文件加序号，避免把还没导入完的上一份覆盖掉。 */
    fun uniqueDest(dir: File, name: String): File {
        val direct = File(dir, name)
        if (!direct.exists()) return direct
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var index = 1
        while (true) {
            val candidate = if (ext.isEmpty()) {
                File(dir, "$stem-$index")
            } else {
                File(dir, "$stem-$index.$ext")
            }
            if (!candidate.exists()) return candidate
            index++
        }
    }
}
