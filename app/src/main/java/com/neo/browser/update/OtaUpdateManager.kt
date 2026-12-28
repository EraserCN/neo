package com.neo.browser.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.neo.browser.BuildConfig
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.download.DownloadStatus
import com.neo.browser.download.DownloadTask
import com.neo.browser.engine.GeckoPluginLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

object OtaUpdateManager {
    const val KIND_APP = "ota_app"
    const val KIND_GECKO = "ota_gecko"
    private const val APK_MIME = "application/vnd.android.package-archive"

    private const val MANIFEST_URL =
        "https://github.com/EraserCN/neo/releases/latest/download/update-manifest.json"
    private const val GITHUB_LATEST_API_URL =
        "https://api.github.com/repos/EraserCN/neo/releases/latest"

    private const val PREFS_NAME = "neo_ota_prefs"
    private const val KEY_IGNORED_VERSION_CODE = "ignored_version_code"
    private const val KEY_SKIPPED_VERSION_CODE = "skipped_version_code"
    private const val KEY_SKIPPED_VERSION_NAME = "skipped_version_name"
    private const val KEY_DISMISSED_BANNER_VERSION = "dismissed_banner_version"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    data class DeltaPatchInfo(
        val fromVersionCode: Long,
        val fromVersionName: String,
        val baseSha256: String,
        val patchUrl: String,
        val patchSize: Long,
        val patchSha256: String,
        val targetSha256: String
    )

    /** Gecko 内核插件的 OTA 更新计划；字段含义与主应用一致，base 为已安装插件 APK。 */
    data class PluginUpdatePlan(
        val versionCode: Long,
        val versionName: String,
        val fullApkUrl: String,
        val fullApkSize: Long,
        val fullApkSha256: String,
        val matchingPatch: DeltaPatchInfo?,
        val localPluginApk: File?
    )

    data class UpdatePlan(
        val versionCode: Long,
        val versionName: String,
        val changelog: String,
        val fullApkUrl: String,
        val fullApkSize: Long,
        val fullApkSha256: String,
        val matchingPatch: DeltaPatchInfo?,
        val localBaseApk: File?,
        val pluginPlan: PluginUpdatePlan? = null
    )

    sealed class CheckResult {
        data class Available(val plan: UpdatePlan) : CheckResult()
        data class UpToDate(val currentVersionName: String) : CheckResult()
        data class Error(val message: String) : CheckResult()

        /** Debug 构建不参与 OTA（签名与 release 不同，无法原地升级） */
        data object DebugBuild : CheckResult()
    }

    fun getLocalVersionCode(context: Context): Long {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            PackageInfoCompat.getLongVersionCode(info)
        } catch (_: Exception) {
            BuildConfig.VERSION_CODE.toLong()
        }
    }

    fun getLocalVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: BuildConfig.VERSION_NAME
        } catch (_: Exception) {
            BuildConfig.VERSION_NAME
        }
    }

    private fun getSkippedVersionCode(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val skipped = prefs.getLong(KEY_SKIPPED_VERSION_CODE, -1L)
        if (skipped > 0L) return skipped
        return prefs.getLong(KEY_IGNORED_VERSION_CODE, -1L)
    }

    private fun getSkippedVersionName(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SKIPPED_VERSION_NAME, "").orEmpty()
    }

    private fun setSkippedVersionCode(context: Context, versionCode: Long, versionName: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_SKIPPED_VERSION_CODE, versionCode)
            .putLong(KEY_IGNORED_VERSION_CODE, versionCode)
            .putString(KEY_SKIPPED_VERSION_NAME, versionName)
            .apply()
    }

    fun scheduleSilentStartupCheck(
        activity: AppCompatActivity,
        onPlanAvailable: ((UpdatePlan) -> Unit)? = null
    ) {
        activity.lifecycleScope.launch {
            delay(1600L)
            if (activity.isFinishing || activity.isDestroyed) return@launch
            val result = withContext(Dispatchers.IO) { checkForUpdate(activity) }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (result is CheckResult.Available) {
                onPlanAvailable?.invoke(result.plan)
                val skippedCode = getSkippedVersionCode(activity)
                val skippedName = getSkippedVersionName(activity)
                val shouldPrompt = result.plan.versionCode > skippedCode &&
                        (skippedName.isBlank() || result.plan.versionName != skippedName)
                if (shouldPrompt) {
                    showUpdateDialog(activity, result.plan, isAutoPrompt = true)
                }
            }
        }
    }

    /** 主页顶部更新横幅：点击后弹出更新对话框 */
    fun presentUpdatePlan(activity: AppCompatActivity, plan: UpdatePlan) {
        showUpdateDialog(activity, plan, isAutoPrompt = false)
    }

    fun getDismissedBannerVersion(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_DISMISSED_BANNER_VERSION, "").orEmpty()
    }

    fun setDismissedBannerVersion(context: Context, versionName: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DISMISSED_BANNER_VERSION, versionName)
            .apply()
    }

    fun isVersionSkipped(context: Context, versionName: String): Boolean {
        if (versionName.isBlank()) return false
        return getSkippedVersionName(context) == versionName
    }

    fun checkManually(
        activity: AppCompatActivity,
        onStatus: ((checking: Boolean, summary: String) -> Unit)? = null
    ) {
        onStatus?.invoke(true, "正在检查更新...")
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { checkForUpdate(activity) }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            when (result) {
                is CheckResult.Available -> {
                    onStatus?.invoke(false, "发现新版本 v${result.plan.versionName}")
                    showUpdateDialog(activity, result.plan, isAutoPrompt = false)
                }

                is CheckResult.UpToDate -> {
                    onStatus?.invoke(false, "已是最新版本")
                    Toast.makeText(
                        activity,
                        "当前已是最新版本",
                        Toast.LENGTH_SHORT
                    ).show()
                }

                is CheckResult.DebugBuild -> {
                    onStatus?.invoke(false, activity.getString(R.string.ota_debug_unsupported))
                    Toast.makeText(
                        activity,
                        R.string.ota_debug_unsupported,
                        Toast.LENGTH_SHORT
                    ).show()
                }

                is CheckResult.Error -> {
                    onStatus?.invoke(false, "已是最新版本")
                    Toast.makeText(
                        activity,
                        "检查更新失败：${result.message}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    suspend fun checkForUpdate(context: Context): CheckResult {
        // Debug 构建直接返回，不发起网络请求（debug 与 release 签名不同，OTA 原地升级必然失败）
        if (BuildConfig.DEBUG) return CheckResult.DebugBuild
        val localCode = getLocalVersionCode(context)
        val localName = getLocalVersionName(context)
        val baseApk = try {
            File(context.applicationInfo.sourceDir).takeIf { it.exists() && it.canRead() }
        } catch (_: Exception) {
            null
        }
        val localSha = try {
            baseApk?.let { NeoPatchApplier.sha256Hex(it) }.orEmpty()
        } catch (_: Exception) {
            ""
        }
        // Gecko 插件本地 versionCode（未安装为 0），用于匹配 manifest 的插件增量补丁
        val localPluginCode = try {
            GeckoPluginLoader.getPluginVersionCode(context).toLong()
        } catch (_: Exception) {
            0L
        }

        // 1. Prefer direct update-manifest.json on latest release (no GitHub API rate limit)
        try {
            val manifestReq = Request.Builder()
                .url(MANIFEST_URL)
                .header("User-Agent", "NeoBrowser/$localName")
                .build()
            httpClient.newCall(manifestReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    if (body.isNotBlank()) {
                        val plan = parseManifest(body, localCode, localSha, baseApk, localPluginCode)
                        if (plan != null) {
                            return if (isRemoteNewer(plan.versionCode, plan.versionName, localCode, localName)) {
                                CheckResult.Available(plan)
                            } else {
                                CheckResult.UpToDate(localName)
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall through to GitHub Releases API fallback
        }

        // 2. Fallback: GitHub Releases latest API
        return try {
            val apiReq = Request.Builder()
                .url(GITHUB_LATEST_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "NeoBrowser/$localName")
                .build()
            httpClient.newCall(apiReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return CheckResult.Error("HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                val plan = parseGitHubReleaseApi(body, localCode, baseApk)
                    ?: return CheckResult.Error("未找到有效发行包")
                if (isRemoteNewer(plan.versionCode, plan.versionName, localCode, localName)) {
                    CheckResult.Available(plan)
                } else {
                    CheckResult.UpToDate(localName)
                }
            }
        } catch (e: Exception) {
            CheckResult.Error(e.message ?: "网络异常")
        }
    }

    private fun parseManifest(
        jsonStr: String,
        localCode: Long,
        localSha: String,
        baseApk: File?,
        localPluginCode: Long
    ): UpdatePlan? {
        val obj = JsonParser.parseString(jsonStr).asJsonObject
        val verCode = obj.get("versionCode")?.asLong ?: return null
        val verName = obj.get("versionName")?.asString?.trim().orEmpty().ifBlank { return null }
        val changelog = obj.get("changelog")?.asString?.trim().orEmpty()
        val fullUrl = obj.get("fullApkUrl")?.asString?.trim().orEmpty().ifBlank { return null }
        val fullSize = obj.get("fullApkSize")?.asLong ?: 0L
        val fullSha = obj.get("fullApkSha256")?.asString?.trim().orEmpty()

        var matchedPatch: DeltaPatchInfo? = null
        val patchesEl = obj.getAsJsonArray("patches")
        if (patchesEl != null && baseApk != null) {
            for (el in patchesEl) {
                val pObj = el.asJsonObject
                val fromCode = pObj.get("fromVersionCode")?.asLong ?: continue
                val baseSha = pObj.get("baseSha256")?.asString?.trim().orEmpty()
                if (fromCode == localCode &&
                    (baseSha.isEmpty() || baseSha.equals(localSha, ignoreCase = true))
                ) {
                    val patchUrl = pObj.get("patchUrl")?.asString?.trim().orEmpty()
                    if (patchUrl.isNotBlank()) {
                        matchedPatch = DeltaPatchInfo(
                            fromVersionCode = fromCode,
                            fromVersionName = pObj.get("fromVersionName")?.asString.orEmpty(),
                            baseSha256 = baseSha,
                            patchUrl = patchUrl,
                            patchSize = pObj.get("patchSize")?.asLong ?: 0L,
                            patchSha256 = pObj.get("patchSha256")?.asString.orEmpty(),
                            targetSha256 = pObj.get("targetSha256")?.asString.orEmpty()
                        )
                        break
                    }
                }
            }
        }

        return UpdatePlan(
            versionCode = verCode,
            versionName = verName,
            changelog = changelog,
            fullApkUrl = fullUrl,
            fullApkSize = fullSize,
            fullApkSha256 = fullSha,
            matchingPatch = matchedPatch,
            localBaseApk = baseApk,
            pluginPlan = parsePluginBlock(obj, localPluginCode)
        )
    }

    /**
     * 解析 manifest 的 plugin 块。仅当本地已安装插件且其 versionCode 低于 manifest 时才产生计划；
     * 补丁匹配只比较 fromVersionCode（base SHA 由 NeoPatchApplier 在下载时内部校验，
     * 避免每次检查都对 80MB 的插件 APK 做哈希）。
     */
    private fun parsePluginBlock(obj: JsonObject, localPluginCode: Long): PluginUpdatePlan? {
        if (localPluginCode <= 0L) return null
        val p = obj.getAsJsonObject("plugin") ?: return null
        val verCode = p.get("versionCode")?.asLong ?: return null
        if (verCode <= localPluginCode) return null
        val verName = p.get("versionName")?.asString?.trim().orEmpty()
        val fullUrl = p.get("fullApkUrl")?.asString?.trim().orEmpty().ifBlank { return null }
        val fullSize = p.get("fullApkSize")?.asLong ?: 0L
        val fullSha = p.get("fullApkSha256")?.asString?.trim().orEmpty()

        var matchedPatch: DeltaPatchInfo? = null
        val patchesEl = p.getAsJsonArray("patches")
        if (patchesEl != null) {
            for (el in patchesEl) {
                val pObj = el.asJsonObject
                val fromCode = pObj.get("fromVersionCode")?.asLong ?: continue
                if (fromCode != localPluginCode) continue
                val patchUrl = pObj.get("patchUrl")?.asString?.trim().orEmpty()
                if (patchUrl.isNotBlank()) {
                    matchedPatch = DeltaPatchInfo(
                        fromVersionCode = fromCode,
                        fromVersionName = pObj.get("fromVersionName")?.asString.orEmpty(),
                        baseSha256 = pObj.get("baseSha256")?.asString?.trim().orEmpty(),
                        patchUrl = patchUrl,
                        patchSize = pObj.get("patchSize")?.asLong ?: 0L,
                        patchSha256 = pObj.get("patchSha256")?.asString.orEmpty(),
                        targetSha256 = pObj.get("targetSha256")?.asString.orEmpty()
                    )
                    break
                }
            }
        }
        return PluginUpdatePlan(
            versionCode = verCode,
            versionName = verName,
            fullApkUrl = fullUrl,
            fullApkSize = fullSize,
            fullApkSha256 = fullSha,
            matchingPatch = matchedPatch,
            localPluginApk = null
        )
    }

    private fun parseGitHubReleaseApi(
        jsonStr: String,
        localCode: Long,
        baseApk: File?
    ): UpdatePlan? {
        val obj = JsonParser.parseString(jsonStr).asJsonObject
        val tag = obj.get("tag_name")?.asString?.trim().orEmpty()
        val verName = tag.removePrefix("v").ifBlank { return null }
        val bodyText = obj.get("body")?.asString?.trim().orEmpty()
        val assets = obj.getAsJsonArray("assets") ?: return null

        var fullUrl = ""
        var fullSize = 0L
        var patchUrl = ""
        var patchSize = 0L

        for (assetEl in assets) {
            val a = assetEl.asJsonObject
            val name = a.get("name")?.asString.orEmpty()
            val url = a.get("browser_download_url")?.asString.orEmpty()
            val size = a.get("size")?.asLong ?: 0L
            if (name.startsWith("neo-v") && name.endsWith(".apk")) {
                fullUrl = url
                fullSize = size
            } else if (name.startsWith("neo-delta-${localCode}-to-") && name.endsWith(".npatch")) {
                patchUrl = url
                patchSize = size
            }
        }
        if (fullUrl.isBlank()) return null

        val inferredCode = semverToCode(verName)
        val delta = if (patchUrl.isNotBlank() && baseApk != null) {
            DeltaPatchInfo(
                fromVersionCode = localCode,
                fromVersionName = "",
                baseSha256 = "",
                patchUrl = patchUrl,
                patchSize = patchSize,
                patchSha256 = "",
                targetSha256 = ""
            )
        } else null

        return UpdatePlan(
            versionCode = inferredCode,
            versionName = verName,
            changelog = bodyText,
            fullApkUrl = fullUrl,
            fullApkSize = fullSize,
            fullApkSha256 = "",
            matchingPatch = delta,
            localBaseApk = baseApk
        )
    }

    private fun isRemoteNewer(
        remoteCode: Long,
        remoteName: String,
        localCode: Long,
        localName: String
    ): Boolean {
        val cmp = compareSemver(remoteName, localName)
        if (cmp != 0) return cmp > 0
        // 版本号名称相同时不再提示更新：GitHub API 回退路径会用 semver 推算
        // versionCode（如 1.0.9 -> 10009），与真实 versionCode（10）不一致，
        // 旧逻辑会在同版本时误报“有新版本”并弹出全量下载。
        return false
    }

    private fun compareSemver(a: String, b: String): Int {
        val pa = a.removePrefix("v").split('.').mapNotNull { it.toIntOrNull() }
        val pb = b.removePrefix("v").split('.').mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    private fun semverToCode(ver: String): Long {
        val parts = ver.removePrefix("v").split('.').mapNotNull { it.toLongOrNull() }
        if (parts.isEmpty()) return 0L
        val major = parts.getOrElse(0) { 0L }
        val minor = parts.getOrElse(1) { 0L }
        val patch = parts.getOrElse(2) { 0L }
        return major * 10000L + minor * 100L + patch
    }

    private fun showUpdateDialog(
        activity: AppCompatActivity,
        plan: UpdatePlan,
        isAutoPrompt: Boolean
    ) {
        val patch = plan.matchingPatch
        val sizeSummary = if (patch != null && patch.patchSize > 0L) {
            val savedPct = if (plan.fullApkSize > patch.patchSize && plan.fullApkSize > 0L) {
                (((plan.fullApkSize - patch.patchSize) * 100L) / plan.fullApkSize).toInt().coerceIn(1, 99)
            } else 0
            val savedText = if (savedPct > 0) "，节省 ${savedPct}% 流量" else ""
            "更新方式：OTA 增量更新（${formatSize(patch.patchSize)}$savedText）"
        } else if (plan.fullApkSize > 0L) {
            "更新方式：完整安装包（${formatSize(plan.fullApkSize)}）"
        } else {
            "更新方式：完整安装包"
        }

        val notes = plan.changelog.ifBlank { "包含体验优化与问题修复。" }
        val pluginNote = if (plan.pluginPlan != null) {
            "\n\nGecko 内核插件也有更新，主应用更新完成后将提示你更新。"
        } else ""
        val msg = "$sizeSummary\n\n$notes$pluginNote"

        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle("发现新版本 v${plan.versionName}")
            .setMessage(msg)
            .setPositiveButton(if (patch != null) "增量更新" else "立即下载") { _, _ ->
                enqueueUpdate(activity, plan, useDelta = (patch != null))
            }
            .setNegativeButton("稍后再说", null)
            .setNeutralButton("跳过此版本") { _, _ ->
                setSkippedVersionCode(activity, plan.versionCode, plan.versionName)
                Toast.makeText(
                    activity,
                    "已跳过 v${plan.versionName}，将在下一个版本发布时再提示",
                    Toast.LENGTH_SHORT
                ).show()
            }

        if (!isAutoPrompt && patch != null) {
            builder.setNegativeButton("下载完整包") { _, _ ->
                enqueueUpdate(activity, plan, useDelta = false)
            }
        }

        builder.show()
    }

    private fun enqueueUpdate(activity: AppCompatActivity, plan: UpdatePlan, useDelta: Boolean) {
        if (BuildConfig.DEBUG) return
        val patch = plan.matchingPatch.takeIf { useDelta && plan.localBaseApk?.canRead() == true }
        enqueue(activity, KIND_APP, OtaDownload(
            plan.versionName, plan.fullApkUrl, plan.fullApkSize, plan.fullApkSha256, patch
        ))
    }

    /**
     * 按需拉取 Gecko 插件更新计划（用户确认更新插件时调用）：读取 manifest、按本地插件
     * versionCode 匹配增量补丁，并定位已安装插件 APK 文件。manifest 不可用或无 plugin 块
     * 时返回 null（调用方回退到手动下载流程）。
     */
    suspend fun fetchPluginUpdatePlan(context: Context): PluginUpdatePlan? =
        withContext(Dispatchers.IO) {
            if (BuildConfig.DEBUG) return@withContext null
            val localPluginCode = try {
                GeckoPluginLoader.getPluginVersionCode(context).toLong()
            } catch (_: Exception) {
                0L
            }
            if (localPluginCode <= 0L) return@withContext null
            try {
                val req = Request.Builder()
                    .url(MANIFEST_URL)
                    .header("User-Agent", "NeoBrowser/${getLocalVersionName(context)}")
                    .build()
                val body = httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
                }
                if (body.isBlank()) return@withContext null
                val obj = JsonParser.parseString(body).asJsonObject
                val plan = parsePluginBlock(obj, localPluginCode) ?: return@withContext null
                plan.copy(localPluginApk = installedPluginApk(context))
            } catch (_: Exception) {
                null
            }
        }

    private fun installedPluginApk(context: Context): File? = try {
        val info = context.packageManager.getApplicationInfo(GeckoPluginLoader.PLUGIN_PACKAGE, 0)
        File(info.sourceDir).takeIf { it.isFile && it.canRead() }
    } catch (_: Exception) {
        null
    }

    fun startPluginUpdate(activity: AppCompatActivity, plan: PluginUpdatePlan) {
        if (BuildConfig.DEBUG) return
        val base = plan.localPluginApk ?: installedPluginApk(activity)
        enqueue(activity, KIND_GECKO, OtaDownload(
            plan.versionName, plan.fullApkUrl, plan.fullApkSize, plan.fullApkSha256,
            plan.matchingPatch.takeIf { base?.canRead() == true }
        ))
    }

    /** Explicit first install from Settings is also available on debug builds. */
    fun downloadPlugin(activity: AppCompatActivity, url: String) {
        enqueue(activity, KIND_GECKO, OtaDownload("", url, -1L, "", null))
    }

    private fun enqueue(activity: AppCompatActivity, kind: String, plan: OtaDownload) {
        val engine = (activity.application as NeoApp).downloadEngine
        val existing = engine.tasks.value.firstOrNull {
            it.managed?.kind == kind && (it.url == plan.url || it.url == plan.fullApkUrl) &&
                it.status != DownloadStatus.COMPLETED && it.status != DownloadStatus.FAILED
        }
        if (existing != null) {
            Toast.makeText(activity, "下载任务已存在，请在下载管理中查看", Toast.LENGTH_SHORT).show()
            return
        }
        engine.enqueueDownload(
            url = plan.url,
            fileName = plan.apkName(kind),
            mimeType = APK_MIME,
            totalBytes = plan.totalBytes,
            supportsRange = true,
            threadCount = 1,
            cookies = null,
            userAgent = "NeoBrowser/${BuildConfig.VERSION_NAME}",
            referer = null,
            managed = plan.managed(kind)
        )
        Toast.makeText(activity, "已加入下载，可在下载管理中暂停或继续", Toast.LENGTH_SHORT).show()
    }

    /** Called on the download worker for either a full transfer or a completed patch. */
    suspend fun finishDownload(context: Context, task: DownloadTask, file: File): File {
        val plan = OtaDownload.from(task)
        val base = if (plan.patch == null) null else when (task.managed?.kind) {
            KIND_APP -> File(context.applicationInfo.sourceDir)
            KIND_GECKO -> installedPluginApk(context)
            else -> error("未知更新类型")
        }
        return plan.prepareApk(context.cacheDir, task, file, base)
    }

    /** Network and patch processing failures both take this single, persisted transition. */
    fun fullFallback(task: DownloadTask): DownloadTask? = OtaDownload.fullFallback(task)

    fun installDownloaded(activity: Activity, file: File): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (!file.isFile) {
            Toast.makeText(activity, "安装包已不存在，请重新下载", Toast.LENGTH_SHORT).show()
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            MaterialAlertDialogBuilder(activity)
                .setTitle("需要允许安装应用")
                .setMessage("请在系统设置中允许 Neo 安装更新包，授权后可在下载管理中再次点击安装。")
                .setPositiveButton("去设置") { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                    launchSystemActivity(activity, intent)
                }
                .setNegativeButton("取消", null)
                .show()
            return false
        }

        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!launchSystemActivity(activity, intent)) return false
        if (file.name == "neo-gecko-engine.apk") {
            Toast.makeText(activity, "安装完成后请重启应用以生效新内核", Toast.LENGTH_LONG).show()
        }
        return true
    }

    private fun launchSystemActivity(activity: Activity, intent: Intent): Boolean {
        try {
            activity.startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "找不到系统安装程序或设置", Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            Toast.makeText(activity, "系统不允许启动安装，请检查安装权限", Toast.LENGTH_SHORT).show()
        }
        return false
    }

    private fun formatSize(bytes: Long): String {
        return when {
            bytes < 1024L -> "${bytes} B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024f)
            else -> String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f))
        }
    }
}
