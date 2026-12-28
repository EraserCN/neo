package com.neo.browser.download

import java.util.UUID

enum class DownloadStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED
}

enum class DownloadCategory(val label: String, val englishLabel: String) {
    ALL("全部", "All"),
    APK("安装包", "APK"),
    EXTENSION("插件", "Add-ons"),
    IMAGE("图片", "Images"),
    MEDIA("音视频", "Media"),
    DOCUMENT("文档", "Docs"),
    ARCHIVE("压缩包", "Archives"),
    OTHER("其他", "Other");

    fun displayLabel(isEnglish: Boolean): String = if (isEnglish) englishLabel else label

    companion object {
        fun classify(fileName: String, mimeType: String): DownloadCategory {
            val lower = fileName.lowercase()
            val mime = mimeType.lowercase()
            return when {
                lower.endsWith(".xpi") || mime.contains("xpinstall") -> EXTENSION
                lower.endsWith(".apk") || mime.contains("android.package-archive") -> APK
                mime.startsWith("image/") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                    lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".gif") -> IMAGE
                mime.startsWith("video/") || mime.startsWith("audio/") ||
                    lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".mp3") ||
                    lower.endsWith(".m4a") || lower.endsWith(".flac") -> MEDIA
                lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z") ||
                    lower.endsWith(".tar") || lower.endsWith(".gz") -> ARCHIVE
                lower.endsWith(".pdf") || lower.endsWith(".doc") || lower.endsWith(".docx") ||
                    lower.endsWith(".xls") || lower.endsWith(".xlsx") || lower.endsWith(".ppt") ||
                    lower.endsWith(".txt") || lower.endsWith(".md") || mime.startsWith("text/") -> DOCUMENT
                else -> OTHER
            }
        }
    }
}

data class DownloadSegment(
    val index: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long = 0L
) {
    val totalLength: Long get() = (endByte - startByte + 1).coerceAtLeast(0L)
    val isFinished: Boolean get() = downloadedBytes >= totalLength
}

data class ManagedDownload(val kind: String, val payload: String)

data class DownloadTask(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val fileName: String,
    val mimeType: String = "application/octet-stream",
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val errorMessage: String? = null,
    val threadCount: Int = 4,
    val supportsRange: Boolean = false,
    val cookies: String? = null,
    val userAgent: String? = null,
    val referer: String? = null,
    val localPath: String? = null,
    val contentUriString: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    val segments: List<DownloadSegment> = emptyList(),
    val rangeValidator: String? = null,
    val isLocalFile: Boolean = false,
    @Transient val installingExtension: Boolean = false,
    val managed: ManagedDownload? = null
) {
    val canPause: Boolean
        get() = !installingExtension && (status == DownloadStatus.QUEUED || status == DownloadStatus.RUNNING)

    val category: DownloadCategory
        get() = DownloadCategory.classify(fileName, mimeType)

    val progressPercent: Int
        get() = if (totalBytes > 0) (downloadedBytes * 100.0 / totalBytes).toInt().coerceIn(0, 100) else 0
}

internal fun DownloadTask.onProcessRestart(): DownloadTask = when (status) {
    DownloadStatus.RUNNING, DownloadStatus.QUEUED ->
        copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L, etaSeconds = -1L)
    DownloadStatus.COMPLETED -> copy(cookies = null)
    else -> this
}
