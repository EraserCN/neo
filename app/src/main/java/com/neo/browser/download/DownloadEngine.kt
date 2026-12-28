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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import okhttp3.OkHttpClient
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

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
    private val sources = DownloadSources(tempDir, context.cacheDir)
    private val workers = DownloadWorkers(scope)

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val transfer = DownloadTransfer(client)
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
            val headReq = downloadRequest(url, cookies, userAgent, referer).head().build()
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
                val rangeReq = downloadRequest(url, cookies, userAgent, referer)
                    .header("Range", "bytes=0-0")
                    .get()
                    .build()
                client.newCall(rangeReq).execute().use { resp ->
                    if (resp.code == 206) {
                        resolvedLength = checkedRangeTotal(resp.header("Content-Range"), 0, 0, -1)
                        supportsRange = true
                    } else if (resp.isSuccessful) {
                        supportsRange = false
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
        referer: String?,
        managed: ManagedDownload? = null
    ): DownloadTask {
        val safeName = ensureUniqueName(sanitizeFileName(fileName))
        val threads = if (managed == null && supportsRange && totalBytes > 256 * 1024L) threadCount.coerceIn(1, 8) else 1
        val task = DownloadTask(
            url = url,
            fileName = safeName,
            mimeType = mimeType,
            totalBytes = totalBytes,
            status = DownloadStatus.QUEUED,
            threadCount = threads,
            supportsRange = supportsRange || managed != null,
            managed = managed,
            cookies = cookies,
            userAgent = userAgent,
            referer = referer
        )
        repository.addOrUpdate(task)
        startTask(task.id)
        return task
    }

    /** Takes ownership of a complete private file. Only the rename and enqueue happen on the caller. */
    @Synchronized
    fun enqueueLocalFile(file: File, fileName: String, mimeType: String): DownloadTask {
        val task = sources.adopt(file, ensureUniqueName(sanitizeFileName(fileName)), mimeType)
        repository.addOrUpdate(task)
        startTask(task.id)
        return task
    }

    @Synchronized
    fun startTask(taskId: String) {
        val task = repository.getTask(taskId) ?: return
        if (task.status == DownloadStatus.COMPLETED || task.status == DownloadStatus.RUNNING) return
        startTasks(listOf(task))
    }

    @Synchronized
    fun resumeAll() {
        startTasks(tasks.value.filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED })
    }

    private fun startTasks(selected: List<DownloadTask>) {
        if (selected.isEmpty()) return
        val needsWifi = browserRepository.settings.value.wifiOnlyDownload &&
            selected.any { !it.isLocalFile } && !isWifiConnected()
        val (blocked, ready) = selected.partition { needsWifi && !it.isLocalFile }
        if (blocked.isNotEmpty()) {
            repository.updateTasks(blocked.mapTo(mutableSetOf()) { it.id }) {
                it.copy(status = DownloadStatus.PAUSED, errorMessage = "已开启仅 Wi-Fi 下载，当前非 Wi-Fi 网络")
            }.forEach { DownloadService.showResult(context, it) }
        }
        if (ready.isEmpty()) return
        val ids = ready.mapTo(mutableSetOf()) { it.id }
        ready.filter { it.status != DownloadStatus.QUEUED }.forEach { workers.cancel(it.id) }
        repository.updateTasks(ids) {
            it.copy(status = DownloadStatus.QUEUED, errorMessage = null,
                downloadedBytes = if (it.isLocalFile) 0L else it.downloadedBytes)
        }
        try {
            context.startForegroundService(Intent(context, DownloadService::class.java))
        } catch (e: RuntimeException) {
            repository.updateTasks(ids) {
                it.copy(status = DownloadStatus.FAILED, errorMessage = "无法启动下载服务，请在前台重试")
            }.forEach { DownloadService.showResult(context, it) }
            return
        }
        for (id in ids) {
            DownloadService.dismissTask(context, id)
            workers.start(id) { runDownloadJob(id) }
        }
    }

    fun pauseTask(taskId: String) = pauseTasks(taskId)

    fun pauseAll() = pauseTasks(null)

    @Synchronized
    private fun pauseTasks(taskId: String?) {
        val ids = tasks.value.filter { it.canPause && (taskId == null || it.id == taskId) }
            .mapTo(mutableSetOf()) { it.id }
        ids.forEach { workers.cancel(it) }
        repository.updateTasks(ids) {
            it.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L, etaSeconds = -1L)
        }.forEach { DownloadService.showResult(context, it) }
    }

    @Synchronized
    fun deleteTask(taskId: String, deleteLocalFile: Boolean) {
        val task = repository.getTask(taskId) ?: return
        if (task.installingExtension) return
        workers.cancel(taskId)
        repository.removeTask(taskId)
        DownloadService.dismissTask(context, taskId)
        sources.fileFor(task).delete()
        if (deleteLocalFile) deleteCompletedOutput(task)
    }

    @Synchronized
    fun cancelUnfinished(taskId: String) {
        // A delayed notification action must never delete a completed file.
        if (repository.getTask(taskId)?.status != DownloadStatus.COMPLETED) {
            deleteTask(taskId, deleteLocalFile = false)
        }
    }

    private suspend fun runDownloadJob(taskId: String) {
        val jobContext = currentCoroutineContext()
        var task = synchronized(this) {
            jobContext.ensureActive()
            // The QUEUED state is already durable and has the same restart semantics.
            repository.updateTask(taskId, persist = false) { it.copy(status = DownloadStatus.RUNNING) }
        } ?: return
        val part = sources.fileFor(task)
        var triedFallback = false
        try {
            while (true) {
                jobContext.ensureActive()
                var finishing = false
                try {
                    val downloaded = transfer.download(task, part) { progress, persist ->
                        repository.updateTask(taskId, persist) { current ->
                            val running = current.status == DownloadStatus.RUNNING
                            progress.copy(
                                status = current.status,
                                errorMessage = current.errorMessage,
                                speedBytesPerSec = if (running) progress.speedBytesPerSec else 0L,
                                etaSeconds = if (running) progress.etaSeconds else -1L
                            )
                        }
                    }
                    jobContext.ensureActive()
                    check(part.isFile && part.length() == downloaded.totalBytes &&
                        downloaded.downloadedBytes == downloaded.totalBytes) { "下载不完整" }
                    finishing = true
                    val saved = if (downloaded.managed != null) {
                        if (downloaded.managed.kind == ManagedDownloads.XPI) {
                            // The actual extension install cannot be rolled back. Use the same lock
                            // as pause/delete to make this transition indivisible with user actions.
                            synchronized(this) {
                                jobContext.ensureActive()
                                checkNotNull(repository.updateTask(taskId, persist = false) {
                                    it.copy(installingExtension = true)
                                })
                            }
                        }
                        val result = ManagedDownloads.finish(context, downloaded, part)
                        Triple(null, downloaded.downloadedBytes, result?.absolutePath)
                    } else {
                        publishToDownloads(part, downloaded)
                    }
                    val completed = downloaded.copy(
                        status = DownloadStatus.COMPLETED, speedBytesPerSec = 0L, etaSeconds = 0L,
                        cookies = null, segments = emptyList(), rangeValidator = null,
                        contentUriString = saved.first?.toString(), localPath = saved.third,
                        completedAt = System.currentTimeMillis()
                    )
                    synchronized(this) {
                        if (!jobContext.isActive || repository.getTask(taskId) == null) {
                            if (saved.third != part.absolutePath) deleteCompletedOutput(completed)
                            return
                        }
                        repository.updateTask(taskId) { completed }
                        if (part.absolutePath != saved.third) part.delete()
                        DownloadService.showResult(context, completed)
                    }
                    return
                } catch (e: Exception) {
                    jobContext.ensureActive()
                    if (e is CancellationException) throw e
                    val fallback = if (task.managed != null && !triedFallback) {
                        ManagedDownloads.fullFallback(task)
                    } else null
                    synchronized(this) {
                        jobContext.ensureActive()
                        if (fallback != null) {
                            require(fallback.id == taskId && fallback.managed != null)
                            check(!part.exists() || part.delete()) { "无法重置增量补丁" }
                            task = fallback.copy(
                                threadCount = 1, supportsRange = true, status = DownloadStatus.RUNNING,
                                segments = emptyList(), rangeValidator = null, downloadedBytes = 0
                            )
                            repository.updateTask(taskId) { task }
                            triedFallback = true
                        } else {
                            if (finishing && task.managed != null) {
                                part.delete()
                                repository.updateTask(taskId) { it.copy(downloadedBytes = 0, rangeValidator = null) }
                            }
                            throw e
                        }
                    }
                }
            }
        } catch (e: Exception) {
            synchronized(this) {
                if (!jobContext.isActive) return
                val failed = repository.updateTask(taskId) {
                    it.copy(
                        status = DownloadStatus.FAILED, installingExtension = false, speedBytesPerSec = 0L,
                        etaSeconds = -1L, errorMessage = e.message ?: "下载失败"
                    )
                }
                if (failed != null) DownloadService.showResult(context, failed)
            }
        } finally {
            synchronized(this) {
                // The cancelled writer reports its final byte count while closing the
                // response. Update the paused notification only if it is still paused.
                val latest = repository.getTask(taskId)
                if (latest == null) part.delete()
                else if (latest.status == DownloadStatus.PAUSED) DownloadService.showResult(context, latest)
            }
        }
    }

    private suspend fun publishToDownloads(
        partFile: File,
        task: DownloadTask
    ): Triple<Uri?, Long, String?> {
        val size = partFile.length()
        val fileName = task.fileName
        val mimeType = task.mimeType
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
            try {
                val out = checkNotNull(resolver.openOutputStream(uri)) { "无法写入下载文件" }
                out.use { copyToOutput(partFile, it, task) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) > 0) { "无法发布下载文件" }
                return Triple(uri, size, "Download/NeoBrowser/$fileName")
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "NeoBrowser")
            dir.mkdirs()
            val dest = File(dir, fileName)
            check(dest.createNewFile()) { "已有同名文件，请重命名" }
            try {
                dest.outputStream().use { copyToOutput(partFile, it, task) }
                return Triple(Uri.fromFile(dest), size, dest.absolutePath)
            } catch (e: Exception) {
                dest.delete()
                throw e
            }
        }
    }

    private suspend fun copyToOutput(file: File, out: java.io.OutputStream, task: DownloadTask) {
        val context = currentCoroutineContext()
        var copied = 0L
        var lastUpdate = System.nanoTime()
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                context.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                copied += n
                if (task.isLocalFile && System.nanoTime() - lastUpdate >= 400_000_000L) {
                    repository.updateTask(task.id, persist = false) { it.copy(downloadedBytes = copied) }
                    lastUpdate = System.nanoTime()
                }
            }
        }
        context.ensureActive()
        check(copied == task.totalBytes) { "文件写入不完整" }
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
