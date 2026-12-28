package com.neo.browser.update

import com.google.gson.Gson
import com.neo.browser.download.DownloadTask
import com.neo.browser.download.ManagedDownload
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Persist only the information needed to finish this transfer after a restart.
 * A base APK path can change after an install, so it is resolved at patch time.
 */
internal data class OtaDownload(
    val versionName: String,
    val fullApkUrl: String,
    val fullApkSize: Long,
    val fullApkSha256: String,
    val patch: OtaUpdateManager.DeltaPatchInfo?
) {
    val url: String get() = patch?.patchUrl ?: fullApkUrl
    val totalBytes: Long get() = (patch?.patchSize ?: fullApkSize).takeIf { it > 0 } ?: -1L

    fun apkName(kind: String): String = when (kind) {
        OtaUpdateManager.KIND_APP -> {
            val version = versionName.take(64).replace(Regex("[^a-zA-Z0-9._-]"), "_")
            "neo-v$version.apk"
        }
        OtaUpdateManager.KIND_GECKO -> "neo-gecko-engine.apk"
        else -> error("未知更新类型")
    }

    fun managed(kind: String) = ManagedDownload(kind, gson.toJson(this))

    /** Only expose an APK under its final name once verification succeeds. */
    suspend fun prepareApk(
        cacheDir: File,
        task: DownloadTask,
        source: File,
        base: File?
    ): File {
        coroutineContext.ensureActive()
        require(task.id.matches(Regex("[a-zA-Z0-9_-]+"))) { "无效下载任务" }
        val name = apkName(requireNotNull(task.managed).kind)
        val dir = File(cacheDir, "ota-updates/${task.id}")
        check(dir.isDirectory || dir.mkdirs()) { "无法创建更新目录" }
        val target = File(dir, name)
        val context = coroutineContext
        if (patch == null) {
            verifyApk(source)
            context.ensureActive()
            // The engine's .part file normally lives on the same volume as the APK.
            if (source.renameTo(target)) return target
        }
        val temp = File.createTempFile("update-", ".tmp", dir)
        try {
            if (patch == null) {
                source.copyTo(temp, overwrite = true, bufferSize = 64 * 1024)
            } else {
                requireNotNull(base) { "无法读取已安装的基础包" }
                verifySha256(source, "增量补丁", patch.patchSha256)
                verifySha256(base, "基础安装包", patch.baseSha256)
                context.ensureActive()
                NeoPatchApplier.applyPatch(base, source, temp) { context.ensureActive() }.getOrThrow()
            }
            context.ensureActive()
            verifyApk(temp)
            context.ensureActive()
            check(temp.renameTo(target)) { "无法保存安装包" }
            return target
        } finally {
            temp.delete()
        }
    }

    private fun verifyApk(file: File) {
        require(file.length() > 0 && (fullApkSize <= 0L || file.length() == fullApkSize)) {
            "安装包大小不匹配"
        }
        verifySha256(file, "安装包", fullApkSha256, patch?.targetSha256.orEmpty())
    }

    private fun verifySha256(file: File, label: String, vararg hashes: String) {
        if (hashes.all { it.isBlank() }) return
        val actual = NeoPatchApplier.sha256Hex(file)
        require(hashes.all { it.isBlank() || it.equals(actual, ignoreCase = true) }) {
            "$label SHA-256 校验失败"
        }
    }

    companion object {
        private val gson = Gson()

        fun from(task: DownloadTask): OtaDownload {
            val managed = requireNotNull(task.managed)
            require(managed.kind == OtaUpdateManager.KIND_APP || managed.kind == OtaUpdateManager.KIND_GECKO)
            val plan = requireNotNull(gson.fromJson(managed.payload, OtaDownload::class.java))
            require(plan.fullApkUrl.isNotBlank() && plan.url == task.url) { "无效更新任务" }
            return plan
        }

        fun fullFallback(task: DownloadTask): DownloadTask? {
            val plan = runCatching { from(task) }.getOrNull() ?: return null
            if (plan.patch == null) return null
            val full = plan.copy(patch = null)
            // Reuse the row and output name, never the patch's partial bytes, validator or segments.
            return DownloadTask(
                id = task.id,
                url = full.fullApkUrl,
                fileName = task.fileName,
                mimeType = task.mimeType,
                totalBytes = full.totalBytes,
                threadCount = 1,
                supportsRange = true,
                userAgent = task.userAgent,
                createdAt = task.createdAt,
                managed = full.managed(requireNotNull(task.managed).kind)
            )
        }
    }
}
