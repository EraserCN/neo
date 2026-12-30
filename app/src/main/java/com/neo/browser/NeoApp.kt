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
import com.neo.browser.engine.migrateLegacyGeckoConfig
import com.neo.browser.engine.setLightPagePreference
import com.neo.browser.extensions.ExtensionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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

        com.neo.browser.data.LocaleHelper.applyAppLanguage(browserRepository.settings.value.appLanguage)
        com.neo.browser.browser.DarkReaderEngine.applyAppNightMode(browserRepository.settings.value)

        android.util.Log.i(
            "NeoDiag",
            "NeoApp.onCreate preferred=${GeckoPluginLoader.getPreferredEngine(this)} injected=${GeckoPluginLoader.isGeckoInjected} injectError=${GeckoPluginLoader.injectionError}"
        )
        if (GeckoPluginLoader.isGeckoInjected) {
            val runtime = GeckoPluginLoader.loadGeckoRuntime()
            if (runtime != null) {
                try {
                    // CONNECT cannot distinguish a page from a subresource. Gecko's
                    // tracking protection and WebExtensions have that context.
                    migrateLegacyGeckoConfig(filesDir)
                    runtime.initialize(this)
                    geckoRuntime = runtime
                    appScope.launch {
                        // Per-site exceptions are applied by Dark Reader, never globally in Gecko.
                        browserRepository.settings
                            .map { !it.adaptiveDarkModeEnabled && !it.forcePageDark }
                            .distinctUntilChanged()
                            .collect { runtime.setLightPagePreference(it) }
                    }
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

    private fun isMainProcess(): Boolean {
        val processName = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            packageName
        }
        return processName == packageName
    }
}
