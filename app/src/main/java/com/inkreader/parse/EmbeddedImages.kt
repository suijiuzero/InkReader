package com.inkreader.parse

/** Per-document, bounded embedded-media collection. External URLs are left as placeholders. */
internal class EmbeddedImages {
    val images = LinkedHashMap<String, DocumentImage>()
    private var retained = 0L
    fun add(bytes: ByteArray): String? = add(bytes, null)

    private fun add(bytes: ByteArray, reload: (() -> ByteArray)?): String? {
        ParseCancellation.checkpoint()
        val image = DocumentImages.fromBytes(bytes, reload) ?: return null
        if (image.key !in images) {
            val memoryBytes = if (reload == null) bytes.size else 0
            if (images.size >= 2048 || retained + memoryBytes > 96L * 1024 * 1024) throw ParseException(ParseErrorCode.TOO_LARGE)
            images[image.key] = image
            retained += memoryBytes
        }
        return DocumentImages.token(image)
    }
    fun dataUri(reference: String): String? {
        if (!reference.startsWith("data:image/", true)) return null
        val comma = reference.indexOf(',')
        if (comma !in 1..200 || !reference.substring(0, comma).endsWith(";base64", true) || reference.length > 24 * 1024 * 1024) return null
        val data = runCatching { android.util.Base64.decode(reference.substring(comma + 1), android.util.Base64.DEFAULT) }.getOrNull() ?: return null
        return add(data)
    }
    private val archiveTokens = HashMap<String, String>()

    fun fromArchive(reference: String, baseDir: String, load: (String) -> ByteArray?, deferred: Boolean = false): String? {
        dataUri(reference)?.let { return it }
        if (reference.contains(':') || reference.startsWith("//")) return null
        val path = EpubArchive.resolve(baseDir, reference)
        archiveTokens[path]?.let { return it }
        val bytes = load(path) ?: return null
        val reload = if (deferred) ({ checkNotNull(load(path)) }) else null
        return add(bytes, reload)?.also { archiveTokens[path] = it }
    }
}
