package com.inkreader

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.system.Os
import com.inkreader.data.model.*
import com.inkreader.data.repo.BookRepository
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

object CacheLifecycleChecks {
    suspend fun run(context: Context, verify: Boolean): JSONObject = coroutineScope {
        val repo = BookRepository(context)
        try {
            val source = File(context.cacheDir, "cache-check.txt").apply {
                writeText((1..3).joinToString("\n\n") { "第${it}章 旅途\n\n" + "完整正文保持不变。".repeat(40) })
            }
            val choices = hashSetOf<Int>(); val options = SplitOptions(cleanWatermark = false, ignoredHeadingLines = choices)
            check(repo.previewImport(listOf(Uri.fromFile(source)), ImportMode.SEPARATE, options).estimatedChapters == 3)
            choices += 5
            val changed = repo.previewImport(listOf(Uri.fromFile(source)), ImportMode.SEPARATE, options).estimatedChapters
            choices.clear()
            repo.previewImport(listOf(Uri.fromFile(source)), ImportMode.SEPARATE, options)
            val cacheRoot = File(context.cacheDir, "indexed-txt")
            val normalized = cacheRoot.walkTopDown().first { it.isFile && it.name.startsWith("text-") }
            normalized.writeBytes(byteArrayOf(0, 0))
            val recovered = repo.previewImport(listOf(Uri.fromFile(source)), ImportMode.SEPARATE, options)

            fun openIndexes(): Set<String> = File("/proc/self/fd").listFiles().orEmpty().mapNotNull { fd ->
                runCatching {
                    val path = File(Os.readlink(fd.path).removeSuffix(" (deleted)")).canonicalPath
                    val flags = File("/proc/self/fdinfo/${fd.name}").readLines().first { it.startsWith("flags:") }
                        .substringAfter(':').trim().toLong(8)
                    path.takeIf { it.startsWith(cacheRoot.canonicalPath + "/") && "/text-" in it && flags and 3L == 0L }
                }.getOrNull()
            }.toSet()
            val large = File(context.cacheDir, "cancel-plan.txt")
            large.bufferedWriter().use { writer -> repeat(24000) { writer.append("第${it + 1}章 旅途\n\n完整正文继续向前。\n\n") } }
            val before = openIndexes()
            val job = launch(Dispatchers.Default) { repo.previewImport(listOf(Uri.fromFile(large)), ImportMode.SEPARATE, SplitOptions()) }
            var observed: String? = null; val deadline = SystemClock.elapsedRealtime() + 20000
            while (observed == null && !job.isCompleted && SystemClock.elapsedRealtime() < deadline) {
                observed = (openIndexes() - before).firstOrNull()
                if (observed == null) delay(1)
            }
            job.cancelAndJoin()
            val leaked = observed?.let { if (it in openIndexes()) 1 else 0 } ?: -1
            if (verify) {
                check(changed == 2) { "Mutable choices reused stale chapter sections" }
                check(recovered.estimatedChapters == 3 && recovered.failedFiles == 0) { "Truncated cache did not recover" }
                check(observed != null && leaked == 0) { "Cancelled planning left an index open: observed=${observed != null}, leaked=$leaked" }
            }
            JSONObject().put("passed", true).put("mutatedChoiceChapters", changed)
                .put("recoveredChapters", recovered.estimatedChapters).put("recoveryFailures", recovered.failedFiles)
                .put("planningCancellationObserved", observed != null).put("leakedIndexDescriptors", leaked)
        } finally { repo.db.close() }
    }
}
