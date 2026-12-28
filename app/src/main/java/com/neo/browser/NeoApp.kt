package com.neo.browser

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import com.neo.browser.data.BrowserRepository
import com.neo.browser.data.FaviconManager
import com.neo.browser.download.DownloadEngine
import com.neo.browser.download.DownloadRepository
import com.neo.browser.download.DownloadStatus
import com.neo.browser.download.ManagedDownloads
import com.neo.browser.download.stageStreamDownload
import com.neo.browser.engine.EngineType
import com.neo.browser.engine.GeckoEngineRuntime
import com.neo.browser.engine.GeckoPluginLoader
import com.neo.browser.extensions.ExtensionManager
import com.neo.browser.ui.AboutActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class NeoApp : Application() {
    private var foregroundActivity: Activity? = null
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var browserRepository: BrowserRepository
        private set
    lateinit var downloadRepository: DownloadRepository
        private set
    lateinit var downloadEngine: DownloadEngine
        private set
    lateinit var extensionManager: ExtensionManager
        private set
    lateinit var faviconManager: FaviconManager
        private set

    var geckoRuntime: GeckoEngineRuntime? = null
        private set

    val activeEngineType: EngineType
        get() = if (geckoRuntime != null) EngineType.GECKO else EngineType.WEBVIEW

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        GeckoPluginLoader.injectPluginIfNeeded(base)
    }

    override fun getPackageResourcePath(): String {
        val pluginPath = GeckoPluginLoader.pluginApkPath
        return if (GeckoPluginLoader.isGeckoInjected && !pluginPath.isNullOrBlank()) {
            pluginPath
        } else {
            super.getPackageResourcePath()
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!isMainProcess()) {
            return
        }
        browserRepository = BrowserRepository(this)
        registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) { foregroundActivity = activity }
            override fun onActivityPaused(activity: Activity) {
                if (foregroundActivity === activity) foregroundActivity = null
            }
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        downloadRepository = DownloadRepository(this)
        downloadEngine = DownloadEngine(this, downloadRepository, browserRepository)
        faviconManager = FaviconManager(this)
        com.neo.browser.browser.BrowserTab.clearAllStaleCache(this)

        if (!browserRepository.settings.value.matrixThemeEnabled) {
            AboutActivity.setMatrixThemeUnlocked(this, false)
        }
        com.neo.browser.data.LocaleHelper.applyAppLanguage(browserRepository.settings.value.appLanguage)
        com.neo.browser.browser.DarkReaderEngine.applyAppNightMode(browserRepository.settings.value)

        android.util.Log.i(
            "NeoDiag",
            "NeoApp.onCreate preferred=${GeckoPluginLoader.getPreferredEngine(this)} injected=${GeckoPluginLoader.isGeckoInjected} injectError=${GeckoPluginLoader.injectionError}"
        )
        if (GeckoPluginLoader.isGeckoInjected) {
            // 广告拦截代理：GeckoView 引擎层不支持扩展 webRequest 阻塞，
            // 改为把 Gecko 流量引到本进程内的 127.0.0.1 代理做拦截。
            com.neo.browser.browser.AdBlocker.init(this)
            val proxyPort = com.neo.browser.browser.GeckoAdProxy.start()
            writeGeckoDebugConfig(proxyPort)
            val runtime = GeckoPluginLoader.loadGeckoRuntime()
            if (runtime != null) {
                try {
                    runtime.initialize(this)
                    geckoRuntime = runtime
                    android.util.Log.i("NeoDiag", "NeoApp geckoRuntime initialized")
                } catch (t: Throwable) {
                    android.util.Log.e("NeoDiag", "NeoApp runtime.initialize FAILED", t)
                    GeckoPluginLoader.setPreferredEngine(this, EngineType.WEBVIEW)
                    geckoRuntime = null
                }
            } else {
                android.util.Log.w("NeoDiag", "NeoApp loadGeckoRuntime returned null")
                GeckoPluginLoader.setPreferredEngine(this, EngineType.WEBVIEW)
            }
        }
        // Only one engine owns extension backgrounds. Decide after Gecko initialization/fallback.
        extensionManager = ExtensionManager(this, webViewEnabled = geckoRuntime == null)
        observeManagedDownloads()
    }

    /** User-confirmed saves outlive the Activity that displayed the prompt. */
    internal fun savePageFile(body: java.io.InputStream, size: Long, name: String, mime: String) {
        appScope.launch(Dispatchers.IO) {
            try {
                val file = stageStreamDownload(cacheDir, body, size)
                try {
                    downloadEngine.enqueueLocalFile(file, name, mime)
                } catch (error: Exception) {
                    file.delete()
                    throw error
                }
            } catch (error: Exception) {
                android.util.Log.w("NeoDownload", "Cannot save page file", error)
                launch(Dispatchers.Main) {
                    android.widget.Toast.makeText(this@NeoApp, "网页文件保存失败，请重新生成", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun observeManagedDownloads() {
        appScope.launch {
            // Never replay an installer on process restart or activity recreation.
            var previous = downloadEngine.tasks.value.associate { it.id to it.status }
            downloadEngine.tasks.collect { tasks ->
                val activity = foregroundActivity?.takeUnless { it.isFinishing || it.isDestroyed }
                if (activity != null) {
                    for (task in tasks) {
                        if (task.managed == null || previous[task.id] == task.status) continue
                        if (task.status == DownloadStatus.COMPLETED || task.status == DownloadStatus.FAILED) {
                            ManagedDownloads.onFinished(activity, task)
                        }
                    }
                }
                previous = tasks.associate { it.id to it.status }
            }
        }
    }

    /**
     * 总是重写 gecko_debug_config.yml（app 侧接管完整配置：基础 pref + 拦截代理）。
     * 注意：GeckoView DebugConfig 要求扁平 "key: value" 格式——桌面 Firefox 的
     * "value:" 嵌套格式会被解析成嵌套 Map，经 GeckoLoader.setupInitialPrefs
     * 序列化成 "{value=...}" 垃圾串，pref 不会生效（反编译实锤）。
     * 代理端口为 -1（绑定失败）时跳过代理 pref，Gecko 直连兜底。
     */
    private fun writeGeckoDebugConfig(proxyPort: Int) {
        val sb = StringBuilder()
        sb.append("prefs:\n")
        sb.append("  xpinstall.signatures.required: false\n")
        sb.append("  extensions.webextensions.remote: false\n")
        // QUIC/HTTP3 走 UDP 不经过 HTTP 代理，禁用以保证拦截覆盖所有请求
        sb.append("  network.http.http3.enable: false\n")
        if (proxyPort > 0) {
            sb.append("  network.proxy.type: 1\n")
            sb.append("  network.proxy.http: \"127.0.0.1\"\n")
            sb.append("  network.proxy.http_port: ").append(proxyPort).append("\n")
            sb.append("  network.proxy.ssl: \"127.0.0.1\"\n")
            sb.append("  network.proxy.ssl_port: ").append(proxyPort).append("\n")
            // 必须空串：默认排除 localhost 会让本地测试流量绕过代理
            sb.append("  network.proxy.no_proxies_on: \"\"\n")
        }
        runCatching {
            java.io.File(filesDir, "gecko_debug_config.yml").writeText(sb.toString())
            android.util.Log.i("NeoDiag", "gecko_debug_config written proxyPort=$proxyPort")
        }.onFailure {
            android.util.Log.w("NeoDiag", "write gecko_debug_config failed", it)
        }
    }

    private fun isMainProcess(): Boolean {
        val processName = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            packageName
        }
        return processName == packageName
    }
}
