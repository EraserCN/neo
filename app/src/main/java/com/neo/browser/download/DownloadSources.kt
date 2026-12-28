package com.neo.browser.download

import java.io.File

/** Local browser output is already complete. Never persist its originating blob URL or arbitrary path. */
internal class DownloadSources(private val dir: File, private val cache: File) {
    private fun part(task: DownloadTask) = File(dir, "${task.id}.part")
    private fun cached(task: DownloadTask) = File(cache, "neo-local-${task.id}.part")

    fun adopt(source: File, name: String, mimeType: String): DownloadTask {
        require(source.isFile && source.canonicalFile.toPath().startsWith(cache.canonicalFile.toPath())) {
            "找不到待保存的缓存文件"
        }
        val task = DownloadTask(
            url = "", fileName = name, mimeType = mimeType,
            totalBytes = source.length(), threadCount = 1, isLocalFile = true
        )
        // Prefer durable storage. Some devices do not allow renaming across quota domains.
        // Keep a task-owned cache name there instead of copying a large file on the UI thread.
        check(source.renameTo(part(task)) || source.renameTo(cached(task))) { "无法接管本地文件" }
        return task
    }

    fun fileFor(task: DownloadTask): File {
        val file = part(task)
        return if (task.isLocalFile && !file.exists()) cached(task) else file
    }
}
