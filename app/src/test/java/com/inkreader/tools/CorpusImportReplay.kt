package com.inkreader.tools

import com.inkreader.parse.*
import com.inkreader.data.model.SplitOptions
import java.io.File
import java.security.MessageDigest

/** Reads only local inputs; outputs IDs, sizes and digests, never book text. */
object CorpusImportReplay {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 3)
        val input = File(args[0]); val output = File(args[1]); val temp = File(args[2]).apply { mkdirs() }
        val store = IndexedTxtStore(temp, ChapterPlanCache())
        output.bufferedWriter().use { writer ->
            writer.appendLine("id\tchapters\tcharacters\tencoding\tnormalizedSHA256\toutputSHA256\tmillis\tnormalizedMatches")
            for (line in input.readLines(Charsets.UTF_8)) {
                val fields = line.split('\t'); if (fields.size < 4) continue
                val id = fields[0]; val source = File(fields[1]); val expectedNormalized = fields[3]
                val started = System.nanoTime()
                store.withDocument("corpus-$id.txt", SplitOptions(), { source.inputStream() }) { document ->
                    check(document.fingerprint == fields[2]) { "Source changed: id=$id" }
                    val normalized = ChapterPlanCache.fingerprint(document.text.file)
                    val hash = MessageDigest.getInstance("SHA-256"); var chars = 0L
                    for (section in document.sections) {
                        val body = document.body(section); chars += body.length
                        for (value in listOf(section.title, section.volume, body)) {
                            val bytes = value.toByteArray(); hash.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array()); hash.update(bytes)
                        }
                    }
                    val digest = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                    writer.appendLine(listOf(id, document.sections.size, chars, document.encoding.charset.name(), normalized, digest, (System.nanoTime() - started) / 1000000, normalized == expectedNormalized).joinToString("\t")); writer.flush()
                } ?: error("TXT not detected: id=$id")
            }
        }
        println("Corpus replay completed: ${output.readLines().size - 1} inputs")
    }
}
