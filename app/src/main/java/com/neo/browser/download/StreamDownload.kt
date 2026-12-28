package com.neo.browser.download

import java.io.File
import java.io.InputStream

/** Drain a one-shot engine stream off the UI thread. Only publish a complete file. */
internal fun stageStreamDownload(cacheDir: File, body: InputStream, length: Long): File {
    var staged: File? = null
    try {
        body.use { input ->
            val file = File.createTempFile("neo-stream-", ".part", cacheDir)
            staged = file
            val received = file.outputStream().use { input.copyTo(it, 64 * 1024) }
            check(length < 0L || received == length) { "网页文件长度不符" }
            return file
        }
    } catch (error: Throwable) {
        staged?.delete()
        throw error
    }
}
