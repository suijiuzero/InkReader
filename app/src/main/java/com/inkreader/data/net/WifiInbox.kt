package com.inkreader.data.net

import java.io.File

/**
 * WiFi 收件目录（`cacheDir/wifi-inbox`）的清理规则。
 *
 * 传上来但用户没选「开始导入」的文件会一直躺在缓存里，所以按时间兜底：
 * - 打开抽屉时清掉超过 [MAX_AGE_MS] 的旧文件（给「导入中途被打断、稍后恢复」留足时间）
 * - 用户在导入弹窗里点取消时，直接删掉这批文件（确定不会再有流程去读它们）
 *
 * 这里刻意不依赖 Android 运行时，方便单元测试直接覆盖。
 */
internal object WifiInbox {

    /** 旧文件的保留时长：48 小时。 */
    const val MAX_AGE_MS = 48L * 60 * 60 * 1000

    /** Only completed uploads appear here; staging directories are never importable. */
    fun pendingFiles(dir: File): List<File> = dir.listFiles().orEmpty()
        .filter { it.isFile }.sortedBy { it.lastModified() }

    /** 清掉 [dir] 里最后修改时间早于 `now - MAX_AGE_MS` 的文件/目录，返回删除数量。 */
    fun sweep(dir: File, now: Long = System.currentTimeMillis()): Int {
        val files = dir.listFiles() ?: return 0
        var deleted = 0
        files.forEach { file ->
            if (file.name == ".incoming" && file.isDirectory) {
                deleted += sweep(file, now)
                return@forEach
            }
            if (now - file.lastModified() > MAX_AGE_MS) {
                val removed = runCatching { file.deleteRecursively() }.getOrDefault(false)
                if (removed) deleted++
            }
        }
        return deleted
    }

    /** 删除指定的一批文件（导入被取消时调用）。 */
    fun discard(files: List<File>): Int {
        var deleted = 0
        files.forEach { file ->
            val removed = runCatching { if (file.exists()) file.deleteRecursively() else false }
                .getOrDefault(false)
            if (removed) deleted++
        }
        return deleted
    }
}
