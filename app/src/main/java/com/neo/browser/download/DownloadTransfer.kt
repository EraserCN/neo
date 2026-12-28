package com.neo.browser.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** A Range request that returned the entire representation must never write at a segment offset. */
private class RestartSingleStream : IOException()

private val rangeHeader = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)

internal fun checkedRangeTotal(header: String?, start: Long, end: Long?, expectedTotal: Long): Long {
    val fields = rangeHeader.matchEntire(header.orEmpty().trim())?.groupValues
        ?: throw IOException("缺少有效的 Content-Range")
    val total = fields[3].toLongOrNull() ?: throw IOException("下载长度无效")
    val last = end ?: (total - 1)
    if (start < 0 || start > last || last >= total ||
        fields[1].toLongOrNull() != start || fields[2].toLongOrNull() != last ||
        (expectedTotal > 0 && expectedTotal != total)
    ) throw IOException("服务器返回的分段与请求不符")
    return total
}

internal fun downloadRequest(url: String, cookies: String?, userAgent: String?, referer: String?): Request.Builder {
    require(url.startsWith("http://", true) || url.startsWith("https://", true)) { "仅支持 HTTP(S) 下载链接" }
    val builder = Request.Builder().url(url).header("Accept-Encoding", "identity")
    if (!userAgent.isNullOrBlank()) builder.header("User-Agent", userAgent)
    if (!cookies.isNullOrBlank()) builder.header("Cookie", cookies)
    if (!referer.isNullOrBlank()) builder.header("Referer", referer)
    return builder
}

private fun DownloadTask.request() = downloadRequest(url, cookies, userAgent, referer)

private fun Response.validator() = header("ETag")?.takeUnless { it.startsWith("W/", true) }
    ?: header("Last-Modified")

private fun Response.checkValidator(previous: String?) {
    val current = validator()
    if (previous != null && current != null && current != previous) throw RestartSingleStream()
}

/** Runs on IO. The synchronous call owns its file until it returns, including during cancellation. */
internal class DownloadTransfer(private val client: OkHttpClient) {
    private suspend fun fetch(request: Request, read: (Response) -> Unit) {
        suspendCancellableCoroutine<Unit> { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            continuation.resumeWith(runCatching {
                call.execute().use { response ->
                    if (continuation.isActive) read(response)
                }
            })
        }
    }

    suspend fun download(
        task: DownloadTask,
        file: File,
        report: (DownloadTask, Boolean) -> Unit
    ): DownloadTask {
        if (task.isLocalFile) {
            currentCoroutineContext().ensureActive()
            check(task.managed == null && file.isFile && file.length() == task.totalBytes) {
                "待保存的本地文件缺失或不完整，请重新保存网页"
            }
            return task.copy(downloadedBytes = task.totalBytes)
        }
        val multi = task.managed == null && task.supportsRange && task.totalBytes > 0 && task.threadCount > 1
        return try {
            if (multi) segmented(task, file, report) else single(task, file, report)
        } catch (_: RestartSingleStream) {
            // coroutineScope in segmented has already cancelled and joined every writer.
            currentCoroutineContext().ensureActive()
            if (file.exists() && !file.delete()) throw IOException("无法重置临时文件")
            val reset = task.copy(
                downloadedBytes = 0L, threadCount = 1, segments = emptyList(),
                totalBytes = if (multi && task.downloadedBytes == 0L) task.totalBytes else -1L,
                rangeValidator = null, speedBytesPerSec = 0L
            )
            report(reset, true)
            single(reset, file, report)
        }
    }

    private suspend fun segmented(
        task: DownloadTask,
        file: File,
        report: (DownloadTask, Boolean) -> Unit
    ): DownloadTask {
        val count = minOf(task.threadCount.toLong(), task.totalBytes, 8L).toInt()
        val size = task.totalBytes / count
        val layout = List(count) { i ->
            DownloadSegment(i, i * size, if (i == count - 1) task.totalBytes - 1 else (i + 1) * size - 1)
        }
        val reusing = file.exists() && file.length() == task.totalBytes &&
            task.segments.size == count && task.segments.all { it.downloadedBytes in 0..it.totalLength } &&
            task.segments.map { it.copy(downloadedBytes = 0) } == layout
        val segments = if (reusing) task.segments else {
            RandomAccessFile(file, "rw").use { it.setLength(task.totalBytes) }
            layout
        }
        val counts = segments.map { AtomicLong(it.downloadedBytes) }
        val validator = AtomicReference(task.rangeValidator.takeIf { reusing })
        fun snapshot(): DownloadTask {
            val parts = segments.mapIndexed { i, segment -> segment.copy(downloadedBytes = counts[i].get()) }
            return task.copy(
                segments = parts, downloadedBytes = parts.sumOf { it.downloadedBytes },
                rangeValidator = validator.get()
            )
        }
        return track(::snapshot, report) {
            coroutineScope {
                segments.mapIndexed { index, segment ->
                    async(Dispatchers.IO) {
                        if (segment.isFinished) return@async
                        val offset = segment.startByte + segment.downloadedBytes
                        val end = segment.endByte
                        val request = task.request().header("Range", "bytes=$offset-$end")
                        validator.get()?.let { request.header("If-Range", it) }
                        fetch(request.build()) { response ->
                            if (response.code == 200 || response.code == 416) throw RestartSingleStream()
                            if (response.code != 206) throw IOException("HTTP ${response.code}")
                            checkedRangeTotal(response.header("Content-Range"), offset, end, task.totalBytes)
                            validator.compareAndSet(null, response.validator())
                            response.checkValidator(validator.get())
                            val body = response.body ?: throw IOException("空响应体")
                            RandomAccessFile(file, "rw").use { output ->
                                output.seek(offset)
                                copyChecked(body.byteStream(), end - offset + 1) { buffer, length ->
                                    output.write(buffer, 0, length)
                                    counts[index].addAndGet(length.toLong())
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
        }
    }

    private suspend fun single(
        task: DownloadTask,
        file: File,
        report: (DownloadTask, Boolean) -> Unit
    ): DownloadTask {
        // A segmented file is preallocated. Its length is not a contiguous resume offset.
        val existing = file.length().takeIf {
            task.segments.isEmpty() && (task.supportsRange || task.managed != null) &&
                (task.totalBytes <= 0 || it < task.totalBytes)
        } ?: 0L
        val request = task.request()
        if (existing > 0L) {
            request.header("Range", "bytes=$existing-")
            task.rangeValidator?.let { request.header("If-Range", it) }
        }
        val count = AtomicLong(existing)
        val state = AtomicReference(task.copy(segments = emptyList(), threadCount = 1))
        fun snapshot() = state.get().copy(downloadedBytes = count.get())
        return track(::snapshot, report) {
            fetch(request.build()) { response ->
                val body = response.body ?: throw IOException("空响应体")
                val append = response.code == 206 && existing > 0
                val total = when {
                    append -> {
                        response.checkValidator(task.rangeValidator)
                        checkedRangeTotal(response.header("Content-Range"), existing, null, task.totalBytes)
                    }
                    response.code == 200 -> {
                        val length = body.contentLength()
                        // The URL can now resolve to a newer file. A full response replaces
                        // both the old prefix and its previously observed Content-Length.
                        val replacing = existing > 0 || task.downloadedBytes > 0
                        if (!replacing && length >= 0 && task.totalBytes > 0 && length != task.totalBytes) {
                            throw IOException("下载长度与预期不符")
                        }
                        if (length >= 0 || replacing) length else task.totalBytes.takeIf { it > 0L } ?: -1L
                    }
                    response.code == 416 && existing > 0L -> throw RestartSingleStream()
                    else -> throw IOException("HTTP ${response.code}")
                }
                FileOutputStream(file, append).use { output ->
                    if (!append) count.set(0)
                    state.set(state.get().copy(
                        totalBytes = total,
                        supportsRange = task.supportsRange || task.managed != null ||
                            response.header("Accept-Ranges").equals("bytes", true),
                        rangeValidator = response.validator() ?: task.rangeValidator.takeIf { append }
                    ))
                    report(snapshot(), true)
                    val remaining = if (total >= 0L) total - count.get() else -1L
                    copyChecked(body.byteStream(), remaining) { buffer, length ->
                        output.write(buffer, 0, length)
                        count.addAndGet(length.toLong())
                    }
                    if (total < 0L) state.set(state.get().copy(totalBytes = count.get()))
                }
            }
        }
    }

    private suspend fun track(
        snapshot: () -> DownloadTask,
        report: (DownloadTask, Boolean) -> Unit,
        transfer: suspend () -> Unit
    ): DownloadTask = coroutineScope {
        val monitor = launch {
            var last = snapshot().downloadedBytes
            var time = System.nanoTime()
            var ticks = 0
            while (isActive) {
                delay(400)
                val now = System.nanoTime()
                val current = snapshot()
                val elapsedMs = ((now - time) / 1_000_000).coerceAtLeast(1L)
                val speed = ((current.downloadedBytes - last) * 1000L / elapsedMs).coerceAtLeast(0L)
                val remaining = current.totalBytes - current.downloadedBytes
                val eta = if (speed > 0 && remaining > 0) remaining / speed else -1L
                report(current.copy(speedBytesPerSec = speed, etaSeconds = eta), ++ticks % 5 == 0)
                last = current.downloadedBytes
                time = now
            }
        }
        try {
            transfer()
        } finally {
            withContext(NonCancellable) { monitor.cancelAndJoin() }
            report(snapshot().copy(speedBytesPerSec = 0L, etaSeconds = -1L), true)
        }
        snapshot()
    }
}

private inline fun copyChecked(input: InputStream, expected: Long, write: (ByteArray, Int) -> Unit) {
    var written = 0L
    val buffer = ByteArray(32 * 1024)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        if (expected >= 0 && n > expected - written) throw IOException("下载内容超出请求范围")
        // Do not persist a finished segment until the response actually ends at its boundary.
        if (expected >= 0 && n.toLong() == expected - written) {
            if (input.read() >= 0) throw IOException("下载内容超出请求范围")
            write(buffer, n)
            return
        }
        write(buffer, n)
        written += n
    }
    if (expected >= 0 && written != expected) throw EOFException("下载提前结束：$written / $expected")
}
