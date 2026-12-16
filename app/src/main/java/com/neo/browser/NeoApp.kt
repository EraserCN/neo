package com.neo.browser

import android.app.Application
import com.neo.browser.data.BrowserRepository
import com.neo.browser.data.FaviconManager
import com.neo.browser.download.DownloadEngine
import com.neo.browser.download.DownloadRepository
import com.neo.browser.extensions.ExtensionManager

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

    override fun onCreate() {
        super.onCreate()
        browserRepository = BrowserRepository(this)
        downloadRepository = DownloadRepository(this)
        downloadEngine = DownloadEngine(this, downloadRepository, browserRepository)
        extensionManager = ExtensionManager(this)
        faviconManager = FaviconManager(this)
    }
}
