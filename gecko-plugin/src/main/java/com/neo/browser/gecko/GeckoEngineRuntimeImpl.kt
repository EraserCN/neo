package com.neo.browser.gecko

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.neo.browser.engine.EngineTabCallbacks
import com.neo.browser.engine.EngineTabSurface
import com.neo.browser.engine.GeckoEngineRuntime
import com.neo.browser.engine.GeckoExtensionActions
import com.neo.browser.engine.GeckoExtensionInfo
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.io.File
import java.security.MessageDigest

class GeckoEngineRuntimeImpl : GeckoEngineRuntime, GeckoExtensionActions {

    companion object {
        private const val TAG = "GeckoExt"
        private const val ADGUARD_ID = "adguardadblocker@adguard.com"
        private const val BUNDLED_PREFS = "gecko_bundled_extensions"
        private const val INSTALLED_XPIS = "gecko_installed_xpis"
    }

    private var runtime: GeckoRuntime? = null
    private var appCtx: Context? = null
    private lateinit var extensions: GeckoExtensionHost
    private lateinit var extensionStartup: GeckoExtensionStartup
    private lateinit var readerExtension: GeckoResult<WebExtension>

    /**
     * GeckoResult 依赖创建线程的 Looper 派发回调，在无线程 Looper 的后台线程
     * （如 Dispatchers.IO）调用会抛 IllegalThreadStateException("Must have a Handler")。
     * 所有 WebExtensionController 调用统一经此切到主线程执行。
     */
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun initialize(appContext: Context) {
        if (runtime != null) return
        appCtx = appContext.applicationContext
        val settings = GeckoRuntimeSettings.Builder()
            .javaScriptEnabled(true)
            .consoleOutput(true)
            .configFilePath(ensureDebugConfig(appContext).absolutePath)
            .build()
        val rt = GeckoRuntime.create(appContext, settings)
        runtime = rt
        extensionStartup = GeckoExtensionStartup(rt.webExtensionController, mainHandler)
        extensions = GeckoExtensionHost(rt, appContext.applicationContext as Application)
        // GeckoView WebAuthn / passkey: GMS hands back a PendingIntent that must
        // be launched for result; without an ActivityDelegate GeckoRuntime throws
        // "No delegate attached" and the credential UI never shows. The transparent
        // helper activity (app module) captures the credential result and resolves
        // the promise through WebAuthnActivityResult.
        rt.setActivityDelegate(object : GeckoRuntime.ActivityDelegate {
            private val codes = java.util.concurrent.atomic.AtomicInteger(1000)

            override fun onStartActivityForResult(pendingIntent: PendingIntent): GeckoResult<Intent> {
                val result = GeckoResult<Intent>()
                val code = codes.getAndIncrement()
                com.neo.browser.engine.WebAuthnActivityResult.register(code) { intent ->
                    // Never complete with null: GeckoView's WebAuthnTokenManager
                    // dereferences the intent without a null check (uncaught NPE
                    // crash). An intent without credential extras is handled
                    // gracefully as "no credential data" (promise rejected).
                    result.complete(intent ?: Intent())
                }
                val launch = Intent()
                    .setClassName(appCtx!!.packageName, "com.neo.browser.ui.GeckoWebAuthnActivity")
                    .putExtra("neo_webauthn_request_code", code)
                    .putExtra("neo_webauthn_pending_intent", pendingIntent)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    appCtx?.startActivity(launch)
                }
                return result
            }
        })
        writeSigBypassPrefToProfile(appContext)

        // 自动批准扩展安装/更新提示：GeckoView 要求宿主应答 InstallPrompt，
        // 否则安装流程会永久挂起（用户已通过 UI 明确发起安装，视为已同意）
        rt.webExtensionController.setPromptDelegate(object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(
                extension: WebExtension,
                newPermissions: Array<String>,
                oldPermissions: Array<String>
            ): GeckoResult<WebExtension.PermissionPromptResponse> {
                Log.i(TAG, "install prompt auto-approve: ${extension.id} perms=${newPermissions?.joinToString()}")
                return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(true, true))
            }

            override fun onUpdatePrompt(
                oldExtension: WebExtension,
                newExtension: WebExtension,
                newPermissions: Array<String>,
                oldPermissions: Array<String>
            ): GeckoResult<AllowOrDeny> {
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onOptionalPrompt(
                extension: WebExtension,
                newPermissions: Array<String>,
                oldPermissions: Array<String>
            ): GeckoResult<AllowOrDeny> {
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }
        })

        // Register the content script before releasing the first page on cold start.
        // GeckoExtensionStartup's existing timeout still bounds the navigation wait.
        readerExtension = rt.webExtensionController.ensureBuiltIn(
            "resource://android/assets/reader/", GeckoArticleReader.ID
        )
        fun startNavigation(installed: List<WebExtension>) {
            readerExtension.accept({
                extensionStartup.onListed(installed)
            }, { error ->
                Log.w(TAG, "Reader extension unavailable", error)
                extensionStartup.onListed(installed)
            })
        }

        // Refresh installed WebExtensions list and auto-install embedded AdGuard
        rt.webExtensionController.list().accept({ exts ->
            val installed = exts.orEmpty().filterNot { it.isBuiltIn }
            startNavigation(installed)
            extensions.reconcile(installed)
            val removed = appContext.getSharedPreferences(BUNDLED_PREFS, Context.MODE_PRIVATE)
                .getBoolean(ADGUARD_ID, false)
            if (!removed && extensions[ADGUARD_ID] == null) {
                Thread {
                    try {
                        val cacheXpi = File(appContext.cacheDir, "adguard-adblocker.xpi")
                        if (!cacheXpi.exists() || cacheXpi.length() == 0L) {
                            extractBundledAdGuardXpi(appContext, cacheXpi)
                        }
                        if (cacheXpi.exists() && cacheXpi.length() > 0) {
                            installXpiFile(cacheXpi) { ok, name ->
                                Log.i(TAG, "embedded adguard install ok=$ok name=$name")
                            }
                        } else {
                            Log.w(TAG, "embedded adguard xpi unavailable (extraction failed)")
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "embedded adguard install failed", t)
                    }
                }.start()
            }
        }, { error ->
            Log.w(TAG, "Unable to list extensions at startup", error)
            startNavigation(emptyList())
        })
    }

    /**
     * 提取内置 AdGuard xpi 到缓存目录。
     * 优先从插件 APK 直接以 ZipFile 解包：GeckoPluginLoader.injectAssetPath 依赖
     * AssetManager.addAssetPath 反射，在较新 Android（hidden API 收紧）上会静默失败，
     * 导致 app 的 AssetManager 看不到插件 assets。ZipFile 方式不依赖 AssetManager，全版本可靠。
     * assets 方式保留为兜底（旧版本设备上 asset 合并成功时仍可用）。
     */
    private fun extractBundledAdGuardXpi(appContext: Context, cacheXpi: File): Boolean {
        try {
            val ai = appContext.packageManager.getApplicationInfo("com.neo.browser.gecko", 0)
            java.util.zip.ZipFile(ai.sourceDir).use { zf ->
                // APK 内 asset 条目带 "assets/" 前缀；AssetManager 访问时才会被去前缀。
                // 依次尝试：带前缀 / 不带前缀 / 任意以文件名结尾的条目（防路径变动）。
                var fallback: java.util.zip.ZipEntry? = null
                val it = zf.entries()
                while (it.hasMoreElements()) {
                    val e = it.nextElement()
                    if (e.name.endsWith("adguard-adblocker.xpi")) {
                        fallback = e; break
                    }
                }
                val entry = zf.getEntry("assets/extensions/adguard-adblocker.xpi")
                    ?: zf.getEntry("extensions/adguard-adblocker.xpi")
                    ?: fallback
                if (entry != null) {
                    zf.getInputStream(entry).use { input ->
                        cacheXpi.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (cacheXpi.length() > 0) {
                        Log.i(TAG, "adguard xpi extracted from plugin apk: ${cacheXpi.length()} bytes")
                        return true
                    }
                } else {
                    Log.w(TAG, "adguard xpi entry not found in plugin apk")
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "extract adguard xpi from plugin apk failed", t)
        }
        return try {
            appContext.assets.open("extensions/adguard-adblocker.xpi").use { input ->
                cacheXpi.outputStream().use { output -> input.copyTo(output) }
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "extract adguard xpi from assets failed", t)
            false
        }
    }

    override fun createTabSurface(
        activityContext: Context,
        isIncognito: Boolean,
        callbacks: EngineTabCallbacks
    ): EngineTabSurface {
        val rt = runtime ?: throw IllegalStateException("GeckoRuntime not initialized")
        return GeckoTabSurface(activityContext, rt, isIncognito, callbacks, extensions, extensionStartup, readerExtension)
    }

    override fun clearCache(context: Context) {
        runtime?.storageController?.clearData(StorageController.ClearFlags.ALL_CACHES)
    }

    override fun clearCookies(context: Context) {
        runtime?.storageController?.clearData(StorageController.ClearFlags.SITE_DATA)
    }

    private fun <T> xpiIo(block: () -> T): GeckoResult<T> {
        val result = GeckoResult<T>(mainHandler)
        runCatching {
            Thread {
                runCatching(block).fold(result::complete, result::completeExceptionally)
            }.start()
        }.onFailure(result::completeExceptionally)
        return result
    }

    private fun fingerprint(xpiFile: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        xpiFile.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return Base64.encodeToString(digest.digest(), Base64.NO_WRAP)
    }

    override fun installXpiFile(xpiFile: File, callback: (Boolean, String?) -> Unit) {
        val rt = runtime
        val ctx = appCtx
        if (rt == null || ctx == null) {
            callback(false, "GeckoRuntime 未初始化")
            return
        }
        mainHandler.post {
            // 重装会在已打开的网页再次注入内容脚本。以原始包为准，同版本也可能有不同内容。
            xpiIo {
                val prefs = ctx.getSharedPreferences(INSTALLED_XPIS, Context.MODE_PRIVATE)
                val hash = fingerprint(xpiFile)
                val known = prefs.all.values.any { it is String && it.startsWith("$hash:") }
                Triple(prefs, hash, known)
            }.then { source ->
                val (prefs, hash, known) = checkNotNull(source)
                val controller = rt.webExtensionController
                fun install(): GeckoResult<WebExtension> =
                    xpiIo { XpiPatcher.patchIfNeeded(xpiFile, ctx.cacheDir) }.then { patched ->
                        controller.install(Uri.fromFile(checkNotNull(patched)).toString())
                    }.map { installed ->
                        val ext = checkNotNull(installed) { "扩展安装返回空" }
                        prefs.edit().putString(ext.id, "$hash:${ext.metaData.version.orEmpty()}").apply()
                        extensions.bind(ext, replace = true)
                        ext
                    }

                if (!known) return@then install()
                controller.list().then { installed ->
                    val existing = installed?.firstOrNull { ext ->
                        ext.metaData.enabled &&
                            prefs.getString(ext.id, null) == "$hash:${ext.metaData.version.orEmpty()}"
                    }
                    if (existing == null) install() else {
                        Log.i(TAG, "XPI already installed: ${existing.id}")
                        extensions.bind(existing)
                        GeckoResult.fromValue(existing)
                    }
                }
            }.accept({ ext ->
                if (ext == null) callback(false, "扩展安装返回空")
                else callback(true, ext.metaData.name ?: ext.id)
            }, { err ->
                Log.w(TAG, "installXpiFile FAILED: ${err?.message}", err)
                callback(false, err?.message ?: "安装失败")
            })
        }
    }

    override fun uninstallExtension(extId: String, callback: (Boolean) -> Unit) {
        val rt = runtime ?: run {
            callback(false)
            return
        }
        mainHandler.post {
            val ext = extensions[extId]
            if (ext == null) {
                callback(false)
                return@post
            }
            try {
                rt.webExtensionController.uninstall(ext).map {
                    appCtx?.getSharedPreferences(INSTALLED_XPIS, Context.MODE_PRIVATE)
                        ?.edit()?.remove(extId)?.apply()
                    if (extId == ADGUARD_ID) {
                        appCtx?.getSharedPreferences(BUNDLED_PREFS, Context.MODE_PRIVATE)
                            ?.edit()?.putBoolean(ADGUARD_ID, true)?.apply()
                    }
                    extensions.remove(extId)
                }.accept({
                    callback(true)
                }, { error ->
                    Log.w(TAG, "uninstallExtension failed", error)
                    callback(false)
                })
            } catch (t: Throwable) {
                Log.w(TAG, "uninstallExtension failed", t)
                callback(false)
            }
        }
    }

    override fun setExtensionEnabled(extId: String, enabled: Boolean, callback: (Boolean) -> Unit) {
        val rt = runtime ?: run {
            callback(false)
            return
        }
        mainHandler.post {
            val ext = extensions[extId]
            if (ext == null) {
                callback(false)
                return@post
            }
            try {
                val op = if (enabled) {
                    rt.webExtensionController.enable(
                        ext,
                        org.mozilla.geckoview.WebExtensionController.EnableSource.USER
                    )
                } else {
                    rt.webExtensionController.disable(
                        ext,
                        org.mozilla.geckoview.WebExtensionController.EnableSource.USER
                    )
                }
                op.accept({ updated ->
                    if (updated != null) {
                        extensions.bind(updated)
                    }
                    callback(true)
                }, {
                    callback(false)
                })
            } catch (t: Throwable) {
                Log.w(TAG, "setExtensionEnabled failed", t)
                callback(false)
            }
        }
    }

    override fun listExtensions(callback: (List<GeckoExtensionInfo>) -> Unit) {
        val rt = runtime ?: run {
            callback(emptyList())
            return
        }
        mainHandler.post {
            try {
                rt.webExtensionController.list().accept({ exts ->
                    val installed = exts.orEmpty().filterNot { it.isBuiltIn }
                    extensions.reconcile(installed)
                    val result = installed.map { ext ->
                        GeckoExtensionInfo(
                            id = ext.id,
                            name = ext.metaData.name ?: ext.id,
                            version = ext.metaData.version ?: "",
                            enabled = ext.metaData.enabled,
                            hasAction = extensions.hasAction(ext.id),
                            optionsUrl = ext.metaData.optionsPageUrl
                        )
                    }
                    callback(result)
                }, {
                    callback(emptyList())
                })
            } catch (t: Throwable) {
                Log.w(TAG, "listExtensions failed", t)
                callback(emptyList())
            }
        }
    }

    override fun triggerExtensionAction(extId: String) {
        mainHandler.post { if (runtime != null) extensions.click(null, extId) }
    }

    override fun showExtensionAction(activity: Activity, extId: String): Boolean =
        runtime != null && extensions.click(activity, extId)

    override fun observeExtensionChanges(observer: () -> Unit): () -> Unit =
        extensions.observe(observer)

    /**
     * GeckoView DebugConfig（YAML）：启动时设置 prefs。
     * 重打包的 xpi 破坏了 Mozilla 签名，需要关闭签名校验才能安装。
     * 解析失败时 GeckoView 会忽略该文件（无害），另有 prefs.js 写入兜底。
     */
    private fun ensureDebugConfig(ctx: Context): File {
        val f = File(ctx.filesDir, "gecko_debug_config.yml")
        // 仅在文件不存在时写基础配置作独立兜底；完整配置（含拦截代理）由 app 侧
        // NeoApp.writeGeckoDebugConfig 每次启动覆盖写入。
        if (!f.exists()) {
            // 注意：GeckoView DebugConfig 要求扁平 "key: value" 格式，
            // 嵌套 "value:" 会被序列化成垃圾串导致 pref 不生效。
            f.writeText(
                "prefs:\n" +
                        "  xpinstall.signatures.required: false\n" +
                        // 扩展在主进程运行（GeckoView 未声明独立扩展进程服务，
                        // remote=true 会导致扩展进程无法拉起/降级），webRequest 才可靠。
                        "  extensions.webextensions.remote: false\n"
            )
        }
        return f
    }

    /** 把签名绕过 pref 写入 Gecko profile 的 prefs.js（下次启动生效，兜底 DebugConfig）。 */
    private fun writeSigBypassPrefToProfile(ctx: Context) {
        try {
            val mozillaDir = File(ctx.filesDir, "mozilla")
            val profiles = mozillaDir.listFiles { f -> f.isDirectory && f.name.endsWith(".default") } ?: return
            val line = "user_pref(\"xpinstall.signatures.required\", false);\n"
            for (p in profiles) {
                val prefsJs = File(p, "prefs.js")
                val existing = if (prefsJs.exists()) prefsJs.readText() else ""
                if (!existing.contains("xpinstall.signatures.required")) {
                    prefsJs.appendText(line)
                    Log.i(TAG, "sig bypass pref written to ${p.name}")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "failed to write sig bypass pref", e)
        }
    }

    override fun getEngineVersion(): String {
        return org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION
    }

    override fun shutdown() {
        if (::extensionStartup.isInitialized) extensionStartup.close()
        if (runtime != null) extensions.shutdown()
        runtime?.shutdown()
        runtime = null
    }
}
