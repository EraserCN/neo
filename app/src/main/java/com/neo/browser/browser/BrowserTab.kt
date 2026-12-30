package com.neo.browser.browser

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import com.neo.browser.R
import com.neo.browser.data.BrowserSettings
import com.neo.browser.data.UserAgentPreset
import com.neo.browser.engine.EngineHistoryItem
import com.neo.browser.engine.EngineSettings
import com.neo.browser.engine.EngineStreamDownloads
import com.neo.browser.engine.EngineTabCallbacks
import com.neo.browser.engine.EngineTabSurface
import com.neo.browser.engine.EngineType
import com.neo.browser.engine.GeckoEngineRuntime
import com.neo.browser.engine.GeckoExtensionTab
import com.neo.browser.extensions.ExtensionManager
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

interface TabCallbacks : EngineStreamDownloads {
    fun onTabTitleChanged(tabId: Int, title: String)
    fun onTabUrlChanged(tabId: Int, url: String)
    fun onTabProgressChanged(tabId: Int, progress: Int)
    fun onTabFaviconChanged(tabId: Int, icon: Bitmap?)
    fun onTabPageStarted(tabId: Int, url: String)
    fun onTabPageCommitVisible(tabId: Int, url: String) {}
    fun onTabPageFinished(tabId: Int, url: String, restored: Boolean)
    fun onRequestNewTab(openerId: Int, url: String, incognito: Boolean)
    fun onTabNavigationChanged(tabId: Int)
    fun onRequestCloseTab(tabId: Int)
    fun onDownloadRequested(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String,
        contentLength: Long,
        referer: String?
    )

    fun onXpiUrlIntercepted(url: String)
    fun onShowFileChooser(
        acceptTypes: Array<String>,
        allowMultiple: Boolean,
        onResult: (Array<Uri>?) -> Unit
    )

    fun onShowCustomView(view: View, onExit: () -> Unit)
    fun onHideCustomView()
    fun onJsAlert(message: String, onDone: () -> Unit)
    fun onJsConfirm(message: String, onResult: (Boolean) -> Unit)
    fun onJsPrompt(message: String, defaultValue: String, onResult: (String?) -> Unit)
    fun onBlockedAdIncrement()

    /** 主框架页面加载失败通知（默认空实现）。 */
    fun onTabLoadError(tabId: Int, url: String, description: String) {}
    fun onLongPressLinkOrImage(tabId: Int, url: String?, imageUrl: String?)
    fun onThemeColorChanged(tabId: Int, color: Int)

    /** 网页媒体播放状态变化（同步系统媒体会话）。默认空实现。 */
    fun onTabMediaStateChanged(tabId: Int, playing: Boolean, title: String?, artist: String?, durationMs: Long) {}
}

class BrowserTab(
    private val context: Context,
    val id: Int = nextTabId.getAndIncrement(),
    val isIncognito: Boolean = false,
    private val extensionManager: ExtensionManager,
    private val geckoRuntime: GeckoEngineRuntime?,
    private val callbacks: TabCallbacks
) {
    companion object {
        private val nextTabId = AtomicInteger(1)
        const val HOME_URL = "neo://home"
        const val TAB_CACHE_DIR_NAME = "tab_state_cache"
        private val thumbnailIoExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "neo-tab-thumb-io").apply { isDaemon = true }
        }

        /** 冷启动时清理上一个进程遗留的离线标签页状态与缩略图缓存，避免 ID 复用碰撞与无痕泄漏。 */
        fun clearAllStaleCache(context: Context) {
            runCatching {
                java.io.File(context.cacheDir, TAB_CACHE_DIR_NAME).deleteRecursively()
                java.io.File(context.filesDir, TAB_CACHE_DIR_NAME).deleteRecursively()
            }
        }
    }

    val bridgeToken: String = UUID.randomUUID().toString()
    private val location = TabLocation()
    val sessionUrl: String get() = location.sessionUrl
    val currentUrl: String get() = location.currentUrl
    val isHome: Boolean get() = location.isHome
    var title: String =
        if (isIncognito) context.getString(R.string.incognito_new_tab_title) else context.getString(R.string.new_tab_title)
        private set
    var progress: Int = 100
        private set
    var favicon: Bitmap? = null
        private set
    var isSurfaceReadyForDisplay: Boolean = false
        private set
    var lastThumbnail: Bitmap? = null
        private set
    // The engine may still have history behind the native home screen.
    val canGoBack: Boolean get() = !isHome && !location.awaitingFirstDocument && surface.canGoBack()
    private var engineForward = false
    private var homePageUrl: String? = null
    val canGoForward: Boolean get() = if (isHome) homePageUrl != null else !location.awaitingFirstDocument && engineForward
    private var restoringDocument = false
    var isDesktopUaOverride: Boolean? = null
    var themeColor: Int = 0
        private set
    var lastActiveAtMs: Long = System.currentTimeMillis()
    var hasActiveMedia: Boolean = false
    var isHibernated: Boolean = false
        private set
    private var pendingRestoreUrl: String? = null

    /**
     * 是否为当前前台标签页。后台标签页加载完成时不得将自身 surfaceView
     * 设为可见，否则会短暂遮盖前台标签页内容（跨标签页切换闪烁问题）。
     */
    var isActiveTab: Boolean = false
        set(value) {
            val changed = field != value
            field = value
            if (isHibernated) return
            if (changed) (surface as? GeckoExtensionTab)?.setExtensionTabActive(value)
            if (!value && !isHome && isSurfaceReadyForDisplay) {
                surfaceView.visibility = View.GONE
            } else if (value && !isHome && isSurfaceReadyForDisplay) {
                surfaceView.visibility = View.VISIBLE
            }
        }

    private val engineCallbacks = object : EngineTabCallbacks, EngineStreamDownloads {
        override fun onTitleChanged(title: String) {
            if (!isHome) {
                this@BrowserTab.title = title
                callbacks.onTabTitleChanged(id, title)
            }
        }

        override fun onUrlChanged(url: String) {
            if (isHome || isDestroyed || isHibernated) return
            if (url == HOME_URL) {
                goHome()
                return
            }
            if (surface is GeckoExtensionTab) location.commit(url) else location.started(url)
            callbacks.onTabUrlChanged(id, url)
        }

        override fun onProgressChanged(progress: Int) {
            val value = if (location.awaitingFirstDocument) progress.coerceIn(1, 99) else progress
            this@BrowserTab.progress = value
            callbacks.onTabProgressChanged(id, value)
        }

        override fun onFaviconChanged(icon: Bitmap?) {
            favicon = icon
            callbacks.onTabFaviconChanged(id, icon)
        }

        override fun onPageStarted(url: String) {
            // A cancelled first request can still deliver queued engine callbacks.
            if (isHome || isDestroyed || isHibernated) return
            // A new document may never report a title. Drop the previous document's label.
            if (sessionUrl != url) title = ""
            location.started(url)
            themeColor = 0
            callbacks.onThemeColorChanged(id, 0)
            callbacks.onTabPageStarted(id, url)
        }

        override fun onPageCommitVisible(url: String) {
            if (!isHome && url == currentUrl) {
                location.commit(url)
                surfaceView.postDelayed({
                    if (!isHome && !location.awaitingFirstDocument && !isDestroyed && !isHibernated) {
                        isSurfaceReadyForDisplay = true
                        if (isActiveTab) surfaceView.visibility = View.VISIBLE
                        reassertActiveState()
                        callbacks.onTabPageCommitVisible(id, url)
                    }
                }, 120L)
            }
        }

        override fun onPageFinished(url: String) {
            if (isHome || isDestroyed || isHibernated) return
            location.commit(url)
            progress = 100
            isSurfaceReadyForDisplay = true
            if (isActiveTab) surfaceView.visibility = View.VISIBLE
            reassertActiveState()
            surfaceView.postDelayed({ refreshThumbnail() }, 200L)
            val restored = restoringDocument
            restoringDocument = false
            callbacks.onTabPageFinished(id, url, restored)
        }

        override fun onRequestNewTab(url: String, incognito: Boolean) {
            callbacks.onRequestNewTab(id, url, incognito)
        }

        override fun onRequestCloseTab() {
            callbacks.onRequestCloseTab(id)
        }

        override fun onDownloadRequested(
            url: String,
            userAgent: String,
            contentDisposition: String,
            mimeType: String,
            contentLength: Long,
            referer: String?
        ) {
            restoreAfterAttachment(url)
            callbacks.onDownloadRequested(url, userAgent, contentDisposition, mimeType, contentLength, referer)
        }

        override fun onStreamDownload(
            url: String,
            contentDisposition: String,
            mimeType: String,
            contentLength: Long,
            body: java.io.InputStream?
        ) {
            restoreAfterAttachment(url)
            callbacks.onStreamDownload(url, contentDisposition, mimeType, contentLength, body)
        }

        override fun onXpiUrlIntercepted(url: String) {
            restoreAfterAttachment(url)
            callbacks.onXpiUrlIntercepted(url)
        }

        override fun onShowFileChooser(
            acceptTypes: Array<String>,
            allowMultiple: Boolean,
            onResult: (Array<Uri>?) -> Unit
        ) {
            callbacks.onShowFileChooser(acceptTypes, allowMultiple, onResult)
        }

        override fun onShowCustomView(view: View, onExit: () -> Unit) {
            callbacks.onShowCustomView(view, onExit)
        }

        override fun onHideCustomView() {
            callbacks.onHideCustomView()
        }

        override fun onJsAlert(message: String, onDone: () -> Unit) {
            callbacks.onJsAlert(message, onDone)
        }

        override fun onJsConfirm(message: String, onResult: (Boolean) -> Unit) {
            callbacks.onJsConfirm(message, onResult)
        }

        override fun onJsPrompt(message: String, defaultValue: String, onResult: (String?) -> Unit) {
            callbacks.onJsPrompt(message, defaultValue, onResult)
        }

        override fun onBlockedAdIncrement() {
            callbacks.onBlockedAdIncrement()
        }

        override fun onPageLoadError(url: String, description: String) {
            // Gecko has no error document to reveal when the first load fails.
            if (surface is GeckoExtensionTab && location.awaitingFirstDocument) {
                showHome(keepSavedPage = restoringDocument)
            }
            restoringDocument = false
            callbacks.onTabLoadError(id, url, description)
        }

        override fun onLongPressLinkOrImage(url: String?, imageUrl: String?) {
            callbacks.onLongPressLinkOrImage(id, url, imageUrl)
        }

        override fun onThemeColorChanged(color: Int) {
            this@BrowserTab.themeColor = color
            callbacks.onThemeColorChanged(id, color)
        }

        override fun onHistoryStateChanged(canGoBack: Boolean, canGoForward: Boolean) {
            engineForward = canGoForward
            callbacks.onTabNavigationChanged(id)
        }

        override fun onMediaSessionEvent(playing: Boolean, title: String?, artist: String?, durationMs: Long) {
            hasActiveMedia = playing
            callbacks.onTabMediaStateChanged(id, playing, title, artist, durationMs)
        }
    }

    var surface: EngineTabSurface = createSurface()
        private set

    private fun createSurface(): EngineTabSurface = if (geckoRuntime != null) {
        android.util.Log.i("NeoDiag", "tab=$id createSurface GECKO")
        geckoRuntime.createTabSurface(context, isIncognito, engineCallbacks)
    } else {
        android.util.Log.w("NeoDiag", "tab=$id createSurface WEBVIEW (geckoRuntime=null)")
        WebViewTabSurface(
            context = context,
            tabId = id,
            bridgeToken = bridgeToken,
            isIncognito = isIncognito,
            extensionManager = extensionManager,
            callbacks = engineCallbacks
        )
    }

    val surfaceView: View
        get() = surface.view

    val engineType: EngineType
        get() = surface.engineType

    fun applySettings(settings: BrowserSettings) {
        val effectivePreset = when (isDesktopUaOverride) {
            true -> UserAgentPreset.DESKTOP
            false -> UserAgentPreset.ANDROID
            null -> UserAgentPreset.fromId(settings.userAgentPresetId)
        }
        surface.applySettings(
            EngineSettings(
                userAgent = effectivePreset.userAgent,
                javaScriptEnabled = settings.javaScriptEnabled,
                blockImages = settings.blockImages,
                textZoomPercent = settings.textZoomPercent,
                forceDarkWeb = settings.forcePageDark && !DarkReaderEngine.isWhitelisted(currentUrl, settings.darkModeWhitelist),
                adBlockEnabled = settings.adBlockEnabled,
                isIncognito = isIncognito
            )
        )
    }

    fun effectiveUserAgent(settings: BrowserSettings): String {
        val effectivePreset = when (isDesktopUaOverride) {
            true -> UserAgentPreset.DESKTOP
            false -> UserAgentPreset.ANDROID
            null -> UserAgentPreset.fromId(settings.userAgentPresetId)
        }
        return effectivePreset.userAgent ?: android.webkit.WebSettings.getDefaultUserAgent(surfaceView.context)
    }

    private fun restoreAfterAttachment(url: String) {
        // Redirects can hand off a different URL before the first document exists.
        if (location.awaitingFirstDocument) {
            goHome()
            return
        }
        if (currentUrl != url || sessionUrl == url) return
        if (sessionUrl == HOME_URL) {
            goHome()
        } else {
            location.commit(sessionUrl)
            isSurfaceReadyForDisplay = true
            if (isActiveTab) surfaceView.visibility = View.VISIBLE
            callbacks.onTabUrlChanged(id, currentUrl)
        }
    }

    fun loadUrl(url: String, restoring: Boolean = false) {
        if (url == HOME_URL || url.isBlank() || url == "about:blank") {
            goHome()
            return
        }
        if (NavigationTargets.remoteXpi(url)) {
            callbacks.onXpiUrlIntercepted(url)
            return
        }
        if (homePageUrl != null && isActiveTab) setBackgrounded(false)
        homePageUrl = null
        restoringDocument = restoring
        // A Gecko load may hand off an attachment instead of committing a document.
        // Keep an existing page visible, but leave the native home screen immediately.
        val gecko = surface is GeckoExtensionTab
        val different = currentUrl != url
        location.request(url, restoring, keepVisibleDocument = gecko)
        if (location.awaitingFirstDocument || (!gecko && different)) {
            title = ""
            progress = 1
            isSurfaceReadyForDisplay = false
            surfaceView.visibility = View.INVISIBLE
        }
        surface.loadUrl(url)
    }

    fun goHome() = showHome(keepSavedPage = false)

    private fun showHome(keepSavedPage: Boolean) {
        // Home covers a live page. Keep its DOM and scroll position intact for Forward.
        if (!isHome && !location.awaitingFirstDocument) {
            homePageUrl = surface.getUrl()?.takeUnless { it.isBlank() || it == "about:blank" || it == HOME_URL }
        }
        location.home(keepSavedPage)
        restoringDocument = false
        isSurfaceReadyForDisplay = false
        surfaceView.visibility = View.GONE
        surface.stopLoading()
        if (homePageUrl != null) setBackgrounded(true)
        title =
            if (isIncognito) context.getString(R.string.incognito_home_title) else context.getString(R.string.tab_fallback_home)
        progress = 100
        engineForward = surface.canGoForward()
        callbacks.onTabUrlChanged(id, HOME_URL)
        callbacks.onTabTitleChanged(id, title)
    }

    fun goBack(): Boolean {
        if (canGoBack) {
            surface.goBack()
            return true
        }
        if (!isHome) {
            goHome()
            return true
        }
        return false
    }

    fun goForward(): Boolean {
        if (isHome) {
            val rawUrl = homePageUrl ?: return false
            homePageUrl = null
            location.commit(rawUrl)
            isSurfaceReadyForDisplay = true
            if (isActiveTab) setBackgrounded(false)
            engineForward = surface.canGoForward()
            title = surface.getTitle()?.takeIf { it.isNotBlank() } ?: currentUrl
            callbacks.onTabUrlChanged(id, currentUrl)
            callbacks.onTabTitleChanged(id, title)
            return true
        }
        if (!location.awaitingFirstDocument && surface.canGoForward()) {
            surface.goForward()
            return true
        }
        return false
    }

    fun reload() {
        if (!isHome) {
            surface.reload()
        }
    }

    fun stopLoading() {
        if (location.awaitingFirstDocument) {
            goHome()
            return
        }
        surface.stopLoading()
        progress = 100
        callbacks.onTabProgressChanged(id, progress)
    }

    fun evaluateScript(js: String, cb: ((String?) -> Unit)? = null) {
        surface.evaluateJavascript(js, cb)
    }

    fun injectCss(css: String) {
        surface.injectCss(css)
    }

    fun findAllAsync(query: String) = surface.findAllAsync(query)
    fun findNext(forward: Boolean) = surface.findNext(forward)
    fun clearMatches() = surface.clearMatches()
    fun setFindListener(listener: (activeOrdinal: Int, numberOfMatches: Int) -> Unit) =
        surface.setFindListener(listener)

    fun getBackForwardHistory(): Pair<Int, List<EngineHistoryItem>> =
        surface.getBackForwardHistory()

    fun goBackOrForward(steps: Int) = surface.goBackOrForward(steps)

    fun captureThumbnail(maxWidth: Int = 720): Bitmap? = surface.captureThumbnail(maxWidth)

    fun refreshThumbnail(maxWidth: Int = 540) {
        if (isHome) return
        val bmp = surface.captureThumbnail(maxWidth)
        if (bmp != null) {
            lastThumbnail = bmp
            return
        }
        captureGeckoPixelsAsync(surfaceView, maxWidth) { gBmp ->
            if (gBmp != null) {
                lastThumbnail = gBmp
            }
        }
    }

    private fun captureGeckoPixelsAsync(view: View, maxWidth: Int, callback: (Bitmap?) -> Unit) {
        try {
            val captureMethod = view.javaClass.getMethod("capturePixels")
            val geckoResult = captureMethod.invoke(view) ?: return
            val consumerClass = Class.forName("org.mozilla.geckoview.GeckoResult\$Consumer")
            val acceptMethod = geckoResult.javaClass.getMethod("accept", consumerClass)
            val consumer = java.lang.reflect.Proxy.newProxyInstance(
                view.javaClass.classLoader,
                arrayOf(consumerClass)
            ) { _, method, args ->
                if (method.name == "accept") {
                    val raw = args?.firstOrNull() as? Bitmap
                    if (raw != null && raw.width > 0 && raw.height > 0) {
                        val scaled = if (raw.width <= maxWidth) {
                            raw
                        } else {
                            val h = (raw.height.toFloat() * maxWidth / raw.width).toInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(raw, maxWidth, h, true).also {
                                if (it !== raw) raw.recycle()
                            }
                        }
                        callback(scaled)
                    } else {
                        callback(null)
                    }
                }
                null
            }
            acceptMethod.invoke(geckoResult, consumer)
        } catch (_: Throwable) {
            // 非 GeckoView 或未就绪时忽略
        }
    }

    fun sendExtensionMessageToContent(extId: String, payloadJson: String) {
        val extKeyLit = JSONObject.quote("$extId:content")
        val eventLit = JSONObject.quote("runtime.onMessage")
        val dataLit = JSONObject.quote(payloadJson)
        val js = "window.__neoExtEmit && window.__neoExtEmit($extKeyLit, $eventLit, $dataLit);"
        surface.evaluateJavascript(js, null)
    }

    fun setBackgrounded(backgrounded: Boolean) {
        if (isHibernated) return
        val v = surfaceView
        if (v is android.webkit.WebView) {
            if (backgrounded) v.onPause() else v.onResume()
        } else {
            // GeckoView: 反射调用 session.setActive(!backgrounded) 节流后台 JS 定时器与合成器
            runCatching {
                val session = v.javaClass.getMethod("getSession").invoke(v) ?: return
                session.javaClass.getMethod("setActive", Boolean::class.javaPrimitiveType)
                    .invoke(session, !backgrounded)
                // 同步焦点态：浏览上下文未 focused 时 Gecko 拒绝 requestFullscreen
                // （"not in the currently focused tab"），切前台时必须置 focused
                session.javaClass.getMethod("setFocused", Boolean::class.javaPrimitiveType)
                    .invoke(session, !backgrounded)
            }
        }
    }

    /**
     * 页面就绪后重发激活/焦点态：切标签时若页面尚未 load，GeckoView 的
     * SetActive/SetFocused 消息会因内容进程未就绪被丢弃，导致 Gecko 的
     * focused-tab 门控拒绝 requestFullscreen（"not in the currently focused tab"）。
     * 加载完成后补发一次，保证活动标签的浏览上下文始终处于 focused。
     */
    fun reassertActiveState() {
        if (isHibernated || !isActiveTab) return
        val v = surfaceView
        if (v is android.webkit.WebView) {
            v.onResume()
        } else {
            runCatching {
                val session = v.javaClass.getMethod("getSession").invoke(v) ?: return
                session.javaClass.getMethod("setActive", Boolean::class.javaPrimitiveType)
                    .invoke(session, true)
                session.javaClass.getMethod("setFocused", Boolean::class.javaPrimitiveType)
                    .invoke(session, true)
            }
        }
        if (v.visibility != View.GONE) v.requestFocus()
    }

    @Volatile
    private var isDestroyed: Boolean = false

    private fun tabCacheDir(): java.io.File =
        java.io.File(context.cacheDir, TAB_CACHE_DIR_NAME)

    private fun tabThumbFile(): java.io.File =
        java.io.File(tabCacheDir(), "thumb_${id}.jpg")

    /**
     * 在内存吃紧或标签页休眠时释放内存中的缩略图 Bitmap（非无痕且存储可用时异步原子落盘）。
     */
    fun trimThumbnailMemory() {
        val bmp = lastThumbnail ?: return
        lastThumbnail = null
        if (!isIncognito && !isDestroyed && context.cacheDir.usableSpace > 16L * 1024 * 1024) {
            val target = tabThumbFile()
            val tmp = java.io.File(target.parentFile, "${target.name}.tmp")
            thumbnailIoExecutor.execute {
                if (isDestroyed) return@execute
                runCatching {
                    target.parentFile?.mkdirs()
                    tmp.outputStream().use { out ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, 75, out)
                    }
                    if (!isDestroyed) {
                        if (target.exists()) target.delete()
                        tmp.renameTo(target)
                    } else {
                        tmp.delete()
                    }
                }.onFailure {
                    runCatching { tmp.delete() }
                }
            }
        }
    }

    fun getOrRestoreThumbnail(): Bitmap? {
        lastThumbnail?.let { return it }
        if (isIncognito) return null
        val thumbFile = tabThumbFile()
        if (thumbFile.exists()) {
            val decoded = runCatching {
                android.graphics.BitmapFactory.decodeFile(thumbFile.absolutePath)
            }.getOrNull()
            if (decoded != null) {
                lastThumbnail = decoded
                return decoded
            }
        }
        return null
    }

    private fun tabCacheFile(): java.io.File =
        java.io.File(tabCacheDir(), "tab_${id}.bin")

    /**
     * 商业浏览器后台标签页休眠（Tab Discard）：
     * 释放底层渲染器（WebView / GeckoSession）以回收 50-150MB+ 内存，
     * 在存储空间可用（>32MB）时将页面状态持久化到 cacheDir，并同步释放内存缩略图。
     */
    fun hibernate(): Boolean {
        if (isHibernated || isHome || location.awaitingFirstDocument || currentUrl.isBlank()) return false
        pendingRestoreUrl = currentUrl
        val cacheFile = tabCacheFile()
        if (!isIncognito && context.cacheDir.usableSpace > 32L * 1024 * 1024) {
            val wv = surfaceView as? android.webkit.WebView
            if (wv != null) {
                val tmp = java.io.File(cacheFile.parentFile, "${cacheFile.name}.tmp")
                runCatching {
                    val bundle = android.os.Bundle()
                    if (wv.saveState(bundle) != null) {
                        val parcel = android.os.Parcel.obtain()
                        try {
                            bundle.writeToParcel(parcel, 0)
                            val bytes = parcel.marshall()
                            cacheFile.parentFile?.mkdirs()
                            tmp.writeBytes(bytes)
                            if (cacheFile.exists()) cacheFile.delete()
                            tmp.renameTo(cacheFile)
                        } finally {
                            parcel.recycle()
                        }
                    } else {
                        cacheFile.delete()
                    }
                }.onFailure {
                    runCatching { tmp.delete() }
                    runCatching { cacheFile.delete() }
                }
            }
        } else {
            runCatching { cacheFile.delete() }
        }
        isHibernated = true
        isSurfaceReadyForDisplay = false
        trimThumbnailMemory()
        (surfaceView.parent as? android.view.ViewGroup)?.removeView(surfaceView)
        runCatching { surface.destroy() }
        return true
    }

    fun wakeIfNeeded(
        attachView: (View) -> Unit,
        settings: BrowserSettings
    ): Boolean {
        if (!isHibernated) return false
        isHibernated = false
        val newSurface = createSurface()
        android.util.Log.i(
            "NeoDiag",
            "tab=$id wakeIfNeeded surface=${newSurface.javaClass.simpleName} engine=${newSurface.engineType}"
        )
        surface = newSurface
        (newSurface as? GeckoExtensionTab)?.setExtensionTabActive(isActiveTab)
        attachView(newSurface.view)
        applySettings(settings)
        val url = pendingRestoreUrl
        pendingRestoreUrl = null

        var restoredFromDisk = false
        val cacheFile = tabCacheFile()
        if (cacheFile.exists()) {
            if (!isIncognito) {
                val wv = newSurface.view as? android.webkit.WebView
                if (wv != null) {
                    runCatching {
                        val bytes = cacheFile.readBytes()
                        if (bytes.isNotEmpty()) {
                            val parcel = android.os.Parcel.obtain()
                            try {
                                parcel.unmarshall(bytes, 0, bytes.size)
                                parcel.setDataPosition(0)
                                val bundle = android.os.Bundle.CREATOR.createFromParcel(parcel)
                                if (wv.restoreState(bundle) != null) {
                                    restoredFromDisk = true
                                    isSurfaceReadyForDisplay = true
                                }
                            } finally {
                                parcel.recycle()
                            }
                        }
                    }
                }
            }
            runCatching { cacheFile.delete() }
        }

        if (!restoredFromDisk && !url.isNullOrBlank()) {
            loadUrl(url, restoring = true)
        }
        return true
    }

    fun destroy() {
        isDestroyed = true
        lastThumbnail = null
        favicon = null
        val cacheFile = tabCacheFile()
        val thumbFile = tabThumbFile()
        runCatching { cacheFile.delete() }
        runCatching { java.io.File(cacheFile.parentFile, "${cacheFile.name}.tmp").delete() }
        runCatching { thumbFile.delete() }
        runCatching { java.io.File(thumbFile.parentFile, "${thumbFile.name}.tmp").delete() }
        runCatching { surface.destroy() }
    }
}
