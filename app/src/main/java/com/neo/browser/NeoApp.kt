package com.neo.browser

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import com.neo.browser.data.BrowserRepository
import com.neo.browser.data.FaviconManager
import com.neo.browser.download.DownloadEngine
import com.neo.browser.download.DownloadRepository
import com.neo.browser.engine.EngineType
import com.neo.browser.engine.GeckoEngineRuntime
import com.neo.browser.engine.GeckoPluginLoader
import com.neo.browser.extensions.ExtensionManager
import com.neo.browser.ui.AboutActivity

class NeoApp : Application() {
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
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        downloadRepository = DownloadRepository(this)
        downloadEngine = DownloadEngine(this, downloadRepository, browserRepository)
        extensionManager = ExtensionManager(this)
        faviconManager = FaviconManager(this)
        com.neo.browser.browser.BrowserTab.clearAllStaleCache(this)

        if (!browserRepository.settings.value.matrixThemeEnabled) {
            AboutActivity.setMatrixThemeUnlocked(this, false)
        }
        com.neo.browser.data.LocaleHelper.applyAppLanguage(browserRepository.settings.value.appLanguage)
        com.neo.browser.browser.DarkReaderEngine.applyAppNightMode(browserRepository.settings.value)

        if (GeckoPluginLoader.isGeckoInjected) {
            val runtime = GeckoPluginLoader.loadGeckoRuntime()
            if (runtime != null) {
                try {
                    runtime.initialize(this)
                    geckoRuntime = runtime
                } catch (t: Throwable) {
                    GeckoPluginLoader.setPreferredEngine(this, EngineType.WEBVIEW)
                    geckoRuntime = null
                }
            } else {
                GeckoPluginLoader.setPreferredEngine(this, EngineType.WEBVIEW)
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
