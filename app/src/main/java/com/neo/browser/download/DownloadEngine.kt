package com.neo.browser.download

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.neo.browser.data.BrowserRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class ProbeResult(
    val fileName: String,
    val mimeType: String,
    val contentLength: Long,
    val supportsRange: Boolean
)

class DownloadEngine(
    private val context: Context,
    private val repository: DownloadRepository,
    private val browserRepository: BrowserRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tempDir = File(context.filesDir, "downloading").apply { mkdirs() }
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val tasks = repository.tasks

    fun probeUrl(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        cookies: String?,
        userAgent: String?,
        referer: String?
    ): ProbeResult {
        var resolvedLength = -1L
        var supportsRange = false
        var serverCd = contentDisposition
        var serverMime = mimeType

        try {
            val headReq = buildRequest(url, cookies, userAgent, referer).head().build()
            client.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val cl = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    if (cl > 0) resolvedLength = cl
                    val ar = resp.header("Accept-Ranges")
                    if (ar.equals("bytes", ignoreCase = true)) supportsRange = true
                    resp.header("Content-Disposition")?.let { serverCd = it }
                    resp.header("Content-Type")?.substringBefore(';')?.trim()?.let { serverMime = it }
                }
            }
        } catch (_: Exception) {
        }

        if (resolvedLength <= 0L || !supportsRange) {
            try {
                val rangeReq = buildRequest(url, cookies, userAgent, referer)
                    .header("Range", "bytes=0-0")
                    .get()
                    .build()
                client.newCall(rangeReq).execute().use { resp ->
                    if (resp.code == 206) {
                        supportsRange = true
                        val cr = resp.header("Content-Range") // bytes 0-0/12345
                        val total = cr?.substringAfterLast('/')?.toLongOrNull()
                        if (total != null && total > 0) resolvedLength = total
                    } else if (resp.isSuccessful) {
                        val cl = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                        if (cl > 0) resolvedLength = cl
                    }
                    if (serverCd.isNullOrBlank()) {
                        resp.header("Content-Disposition")?.let { serverCd = it }
                    }
                    if (serverMime.isNullOrBlank() || serverMime == "application/octet-stream") {
                        resp.header("Content-Type")?.substringBefore(';')?.trim()?.let { serverMime = it }
                    }
                }
            } catch (_: Exception) {
            }
        }

        val finalName = guessFileName(url, serverCd, serverMime)
        val finalMime = resolveMimeType(finalName, serverMime)
        return ProbeResult(finalName, finalMime, resolvedLength, supportsRange)
    }

    fun enqueueDownload(
        url: String,
        fileName: String,
        mimeType: String,
        totalBytes: Long,
        supportsRange: Boolean,
        threadCount: Int,
        cookies: String?,
        userAgent: String?,
        referer: String?
    ): DownloadTask {
        val safeName = ensureUniqueName(sanitizeFileName(fileName))
        val threads = if (supportsRange && totalBytes > 256 * 1024L) threadCount.coerceIn(1, 8) else 1
        val task = DownloadTask(
            url = url,
            fileName = safeName,
            mimeType = mimeType,
            totalBytes = totalBytes,
            status = DownloadStatus.QUEUED,
            threadCount = threads,
            supportsRange = supportsRange,
            cookies = cookies,
            userAgent = userAgent,
            referer = referer
        )
        repository.addOrUpdate(task)
        startTask(task.id)
        return task
    }

    fun startTask(taskId: String) {
        if (activeJobs[taskId]?.isActive == true) return
        val task = repository.getTask(taskId) ?: return
        if (task.status == DownloadStatus.COMPLETED) return

        if (browserRepository.settings.value.wifiOnlyDownload && !isWifiConnected()) {
            repository.updateTask(taskId) {
                it.copy(
                    status = DownloadStatus.PAUSED,
                    errorMessage = "已开启仅 Wi-Fi 下载，当前非 Wi-Fi 网络"
                )
            }
            return
        }

        startForegroundService()

        val job = scope.launch {
            runDownloadJob(taskId)
        }
        activeJobs[taskId] = job
    }

    fun pauseTask(taskId: String) {
        activeJobs.remove(taskId)?.cancel()
        repository.updateTask(taskId) {
            if (it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED) {
                it.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L, etaSeconds = -1L)
            } else it
        }
    }

    fun pauseAll() {
        activeJobs.keys.toList().forEach { pauseTask(it) }
    }

    fun resumeAll() {
        repository.tasks.value
            .filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED }
            .forEach { startTask(it.id) }
    }

    fun deleteTask(taskId: String, deleteLocalFile: Boolean) {
        activeJobs.remove(taskId)?.cancel()
        val task = repository.getTask(taskId)
        File(tempDir, "$taskId.part").delete()
        if (deleteLocalFile && task != null) {
            deleteCompletedOutput(task)
        }
        repository.removeTask(taskId)
    }

    private suspend fun runDownloadJob(taskId: String) {
        var current = repository.updateTask(taskId) {
            it.copy(status = DownloadStatus.RUNNING, errorMessage = null)
        } ?: return

        val partFile = File(tempDir, "${current.id}.part")
        try {
            // Re-probe if totalBytes unknown
            if (current.totalBytes <= 0L) {
                val probe = probeUrl(
                    current.url,
                    null,
                    current.mimeType,
                    current.cookies,
                    current.userAgent,
                    current.referer
                )
                current = repository.updateTask(taskId) {
                    it.copy(
                        totalBytes = probe.contentLength,
                        supportsRange = probe.supportsRange,
                        threadCount = if (probe.supportsRange && probe.contentLength > 256 * 1024L) {
                            it.threadCount.coerceIn(1, 8)
                        } else 1
                    )
                } ?: return
            }

            if (current.supportsRange && current.totalBytes > 0L && current.threadCount > 1) {
                downloadSegmented(current, partFile)
            } else {
                downloadSingleStream(current, partFile)
            }

            val finalTask = repository.getTask(taskId) ?: return
            if (finalTask.status == DownloadStatus.PAUSED) return

            val saved = publishToDownloads(partFile, finalTask.fileName, finalTask.mimeType)
            partFile.delete()

            repository.updateTask(taskId) {
                it.copy(
                    status = DownloadStatus.COMPLETED,
                    downloadedBytes = if (it.totalBytes > 0) it.totalBytes else saved.second,
                    totalBytes = if (it.totalBytes > 0) it.totalBytes else saved.second,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    contentUriString = saved.first?.toString(),
                    localPath = saved.third,
                    completedAt = System.currentTimeMillis()
                )
            }
        } catch (_: CancellationException) {
            // Paused or cancelled cleanly
            repository.persistNow()
        } catch (e: Exception) {
            repository.updateTask(taskId) {
                it.copy(
                    status = DownloadStatus.FAILED,
                    speedBytesPerSec = 0L,
                    etaSeconds = -1L,
                    errorMessage = e.message ?: "下载失败"
                )
            }
        } finally {
            activeJobs.remove(taskId)
        }
    }

    private suspend fun downloadSegmented(initialTask: DownloadTask, partFile: File) = coroutineScope {
        val total = initialTask.totalBytes
        val segments = if (initialTask.segments.isNotEmpty() && partFile.exists() && partFile.length() == total) {
            initialTask.segments
        } else {
            RandomAccessFile(partFile, "rw").use { raf -> raf.setLength(total) }
            buildSegments(total, initialTask.threadCount)
        }

        val segmentDownloaded = Array(segments.size) { idx -> AtomicLong(segments[idx].downloadedBytes) }
        val totalDownloaded = AtomicLong(segments.sumOf { it.downloadedBytes })

        val monitorJob = launch {
            var lastBytes = totalDownloaded.get()
            var lastTime = System.currentTimeMillis()
            var emaSpeed = 0.0
            while (isActive) {
                delay(400)
                val now = System.currentTimeMillis()
                val curBytes = totalDownloaded.get()
                val dt = ((now - lastTime).coerceAtLeast(1L)) / 1000.0
                val instSpeed = (curBytes - lastBytes) / dt
                emaSpeed = if (emaSpeed == 0.0) instSpeed else (0.4 * instSpeed + 0.6 * emaSpeed)
                val speed = emaSpeed.toLong().coerceAtLeast(0L)
                val eta = if (speed > 0 && total > curBytes) (total - curBytes) / speed else -1L
                val updatedSegs = segments.mapIndexed { i, seg ->
                    seg.copy(downloadedBytes = segmentDownloaded[i].get())
                }
                repository.updateTask(initialTask.id, persist = false) {
                    it.copy(
                        downloadedBytes = curBytes,
                        speedBytesPerSec = speed,
                        etaSeconds = eta,
                        segments = updatedSegs
                    )
                }
                lastBytes = curBytes
                lastTime = now
            }
        }

        try {
            val jobs = segments.mapIndexed { idx, seg ->
                async(Dispatchers.IO) {
                    if (seg.isFinished) return@async
                    val startOffset = seg.startByte + segmentDownloaded[idx].get()
                    val endOffset = seg.endByte
                    if (startOffset > endOffset) return@async

                    val req = buildRequest(
                        initialTask.url,
                        initialTask.cookies,
                        initialTask.userAgent,
                        initialTask.referer
                    ).header("Range", "bytes=$startOffset-$endOffset").get().build()

                    client.newCall(req).execute().use { resp ->
                        if (resp.code != 206 && resp.code != 200) {
                            throw IllegalStateException("HTTP ${resp.code}")
                        }
                        val body = resp.body ?: throw IllegalStateException("空响应体")
                        val buf = ByteArray(16 * 1024)
                        RandomAccessFile(partFile, "rw").use { raf ->
                            raf.seek(startOffset)
                            val stream = body.byteStream()
                            while (isActive) {
                                val read = stream.read(buf)
                                if (read == -1) break
                                raf.write(buf, 0, read)
                                segmentDownloaded[idx].addAndGet(read.toLong())
                                totalDownloaded.addAndGet(read.toLong())
                            }
                        }
                    }
                }
            }
            jobs.awaitAll()
        } finally {
            monitorJob.cancel()
            val finalSegs = segments.mapIndexed { i, seg ->
                seg.copy(downloadedBytes = segmentDownloaded[i].get())
            }
            repository.updateTask(initialTask.id, persist = true) {
                it.copy(
                    downloadedBytes = totalDownloaded.get(),
                    segments = finalSegs
                )
            }
        }
    }

    private suspend fun downloadSingleStream(task: DownloadTask, partFile: File) = coroutineScope {
        val existingBytes = if (task.supportsRange && partFile.exists()) partFile.length() else 0L
        val reqBuilder = buildRequest(task.url, task.cookies, task.userAgent, task.referer).get()
        if (existingBytes > 0L && task.supportsRange) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        val downloaded = AtomicLong(existingBytes)
        val monitorJob = launch {
            var lastBytes = downloaded.get()
            var lastTime = System.currentTimeMillis()
            while (isActive) {
                delay(400)
                val now = System.currentTimeMillis()
                val cur = downloaded.get()
                val speed = (((cur - lastBytes) * 1000L) / (now - lastTime).coerceAtLeast(1L)).coerceAtLeast(0L)
                val eta = if (speed > 0 && task.totalBytes > cur) (task.totalBytes - cur) / speed else -1L
                repository.updateTask(task.id, persist = false) {
                    it.copy(downloadedBytes = cur, speedBytesPerSec = speed, etaSeconds = eta)
                }
                lastBytes = cur
                lastTime = now
            }
        }

        try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) {
                    throw IllegalStateException("HTTP ${resp.code}")
                }
                val append = (resp.code == 206 && existingBytes > 0L)
                if (!append) {
                    downloaded.set(0L)
                }
                val totalLen = if (task.totalBytes > 0L) task.totalBytes else {
                    val cl = resp.body?.contentLength() ?: -1L
                    if (cl > 0) cl + downloaded.get() else -1L
                }
                if (totalLen > 0L) {
                    repository.updateTask(task.id, persist = false) { it.copy(totalBytes = totalLen) }
                }

                val body = resp.body ?: throw IllegalStateException("空响应体")
                val buf = ByteArray(16 * 1024)
                java.io.FileOutputStream(partFile, append).use { out ->
                    val stream = body.byteStream()
                    while (isActive) {
                        val read = stream.read(buf)
                        if (read == -1) break
                        out.write(buf, 0, read)
                        downloaded.addAndGet(read.toLong())
                    }
                }
            }
        } finally {
            monitorJob.cancel()
            repository.updateTask(task.id, persist = true) {
                it.copy(downloadedBytes = downloaded.get())
            }
        }
    }

    private fun buildSegments(totalBytes: Long, threadCount: Int): List<DownloadSegment> {
        val segSize = totalBytes / threadCount
        return (0 until threadCount).map { i ->
            val start = i * segSize
            val end = if (i == threadCount - 1) totalBytes - 1 else (start + segSize - 1)
            DownloadSegment(index = i, startByte = start, endByte = end, downloadedBytes = 0L)
        }
    }

    private fun publishToDownloads(
        partFile: File,
        fileName: String,
        mimeType: String
    ): Triple<Uri?, Long, String?> {
        val size = partFile.length()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/NeoBrowser")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法写入系统下载目录")
            resolver.openOutputStream(uri)?.use { out ->
                partFile.inputStream().use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return Triple(uri, size, "Download/NeoBrowser/$fileName")
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NeoBrowser")
            dir.mkdirs()
            val dest = File(dir, fileName)
            partFile.copyTo(dest, overwrite = true)
            return Triple(Uri.fromFile(dest), size, dest.absolutePath)
        }
    }

    private fun deleteCompletedOutput(task: DownloadTask) {
        try {
            val uriStr = task.contentUriString
            if (!uriStr.isNullOrBlank()) {
                val uri = Uri.parse(uriStr)
                if (uri.scheme == "content") {
                    context.contentResolver.delete(uri, null, null)
                } else if (uri.scheme == "file") {
                    uri.path?.let { File(it).delete() }
                }
            }
            task.localPath?.let { p ->
                val f = File(p)
                if (f.exists()) f.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun startForegroundService() {
        try {
            val intent = Intent(context, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (_: Exception) {
        }
    }

    private fun buildRequest(
        url: String,
        cookies: String?,
        userAgent: String?,
        referer: String?
    ): Request.Builder {
        val builder = Request.Builder().url(url)
        if (!userAgent.isNullOrBlank()) builder.header("User-Agent", userAgent)
        if (!cookies.isNullOrBlank()) builder.header("Cookie", cookies)
        if (!referer.isNullOrBlank()) builder.header("Referer", referer)
        return builder
    }

    private fun isWifiConnected(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun guessFileName(url: String, contentDisposition: String?, mimeType: String?): String {
        if (!contentDisposition.isNullOrBlank()) {
            val starMatch = Regex("filename\\*=([^']*)''([^;]+)", RegexOption.IGNORE_CASE)
                .find(contentDisposition)
            if (starMatch != null) {
                val charset = starMatch.groupValues[1].ifBlank { "UTF-8" }
                val encoded = starMatch.groupValues[2].trim().trim('"')
                try {
                    val decoded = URLDecoder.decode(encoded, charset)
                    if (decoded.isNotBlank()) return decoded
                } catch (_: Exception) {
                }
            }
            val plainMatch = Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
                .find(contentDisposition)
            if (plainMatch != null) {
                val name = plainMatch.groupValues[1].trim()
                if (name.isNotBlank()) {
                    return try {
                        URLDecoder.decode(name, "UTF-8")
                    } catch (_: Exception) {
                        name
                    }
                }
            }
        }

        val uri = try { Uri.parse(url) } catch (_: Exception) { null }
        val lastSeg = uri?.lastPathSegment?.substringBefore('?')?.trim()
        if (!lastSeg.isNullOrBlank() && lastSeg.contains('.')) {
            return lastSeg
        }
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)?.let { ".$it" } ?: ""
        val base = lastSeg?.takeIf { it.isNotBlank() } ?: "download_${System.currentTimeMillis()}"
        return "$base$ext"
    }

    private fun resolveMimeType(fileName: String, serverMime: String?): String {
        if (fileName.endsWith(".xpi", ignoreCase = true)) return "application/x-xpinstall"
        if (fileName.endsWith(".apk", ignoreCase = true)) return "application/vnd.android.package-archive"
        if (!serverMime.isNullOrBlank() && serverMime != "application/octet-stream") return serverMime
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun sanitizeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "download_${System.currentTimeMillis()}" }

    private fun ensureUniqueName(name: String): String {
        val existing = repository.tasks.value.map { it.fileName }.toSet()
        if (name !in existing) return name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while ("$stem ($i)$ext" in existing) i++
        return "$stem ($i)$ext"
    }
}
