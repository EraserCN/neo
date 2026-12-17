package com.neo.browser.browser

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import com.neo.browser.data.BrowserSettings
import com.neo.browser.data.UserAgentPreset
import com.neo.browser.engine.EngineHistoryItem
import com.neo.browser.engine.EngineSettings
import com.neo.browser.engine.EngineTabCallbacks
import com.neo.browser.engine.EngineTabSurface
import com.neo.browser.engine.EngineType
import com.neo.browser.engine.GeckoEngineRuntime
import com.neo.browser.extensions.ExtensionManager
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

interface TabCallbacks {
    fun onTabTitleChanged(tabId: Int, title: String)
    fun onTabUrlChanged(tabId: Int, url: String)
    fun onTabProgressChanged(tabId: Int, progress: Int)
    fun onTabFaviconChanged(tabId: Int, icon: Bitmap?)
    fun onTabPageStarted(tabId: Int, url: String)
    fun onTabPageCommitVisible(tabId: Int, url: String) {}
    fun onTabPageFinished(tabId: Int, url: String)
    fun onRequestNewTab(url: String, incognito: Boolean)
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
    fun onLongPressLinkOrImage(tabId: Int, url: String?, imageUrl: String?)
    fun onThemeColorChanged(tabId: Int, color: Int)

    /** 网页媒体播放状态变化（同步系统媒体会话）。默认空实现。 */
    fun onTabMediaStateChanged(tabId: Int, playing: Boolean, title: String?, artist: String?, durationMs: Long) {}
}

class BrowserTab(
    context: Context,
    val id: Int = nextTabId.getAndIncrement(),
    val isIncognito: Boolean = false,
    private val extensionManager: ExtensionManager,
    geckoRuntime: GeckoEngineRuntime?,
    private val callbacks: TabCallbacks
) {
    companion object {
        private val nextTabId = AtomicInteger(1)
        const val HOME_URL = "neo://home"
    }

    val bridgeToken: String = UUID.randomUUID().toString()
    var currentUrl: String = HOME_URL
        private set
    var title: String = if (isIncognito) "无痕新标签页" else "新标签页"
        private set
    var progress: Int = 100
        private set
    var favicon: Bitmap? = null
        private set
    var isHome: Boolean = true
        private set
    var isSurfaceReadyForDisplay: Boolean = false
        private set
    var lastThumbnail: Bitmap? = null
        private set
    var canGoBack: Boolean = false
        private set
    var canGoForward: Boolean = false
        private set
    var isDesktopUaOverride: Boolean? = null
    var themeColor: Int = 0
        private set

    /**
     * 是否为当前前台标签页。后台标签页加载完成时不得将自身 surfaceView
     * 设为可见，否则会短暂遮盖前台标签页内容（跨标签页切换闪烁问题）。
     */
    var isActiveTab: Boolean = false
        set(value) {
            field = value
            if (!value && !isHome && isSurfaceReadyForDisplay) {
                surfaceView.visibility = View.GONE
            } else if (value && !isHome && isSurfaceReadyForDisplay) {
                surfaceView.visibility = View.VISIBLE
            }
        }

    private val engineCallbacks = object : EngineTabCallbacks {
        override fun onTitleChanged(title: String) {
            if (title.isNotBlank() && !isHome) {
                this@BrowserTab.title = title
                callbacks.onTabTitleChanged(id, title)
            }
        }

        override fun onUrlChanged(url: String) {
            if (url == HOME_URL) {
                goHome()
                return
            }
            isHome = false
            currentUrl = url
            callbacks.onTabUrlChanged(id, url)
        }

        override fun onProgressChanged(progress: Int) {
            this@BrowserTab.progress = progress
            callbacks.onTabProgressChanged(id, progress)
        }

        override fun onFaviconChanged(icon: Bitmap?) {
            favicon = icon
            callbacks.onTabFaviconChanged(id, icon)
        }

        override fun onPageStarted(url: String) {
            isHome = false
            currentUrl = url
            themeColor = 0
            callbacks.onThemeColorChanged(id, 0)
            callbacks.onTabPageStarted(id, url)
        }

        override fun onPageCommitVisible(url: String) {
            if (!isHome) {
                surfaceView.postDelayed({
                    if (!isHome) {
                        isSurfaceReadyForDisplay = true
                        if (isActiveTab) surfaceView.visibility = View.VISIBLE
                        callbacks.onTabPageCommitVisible(id, url)
                    }
                }, 120L)
            }
        }

        override fun onPageFinished(url: String) {
            isHome = false
            isSurfaceReadyForDisplay = true
            if (isActiveTab) surfaceView.visibility = View.VISIBLE
            currentUrl = url
            surfaceView.postDelayed({ refreshThumbnail() }, 200L)
            callbacks.onTabPageFinished(id, url)
        }

        override fun onRequestNewTab(url: String, incognito: Boolean) {
            callbacks.onRequestNewTab(url, incognito)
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
            callbacks.onDownloadRequested(url, userAgent, contentDisposition, mimeType, contentLength, referer)
        }

        override fun onXpiUrlIntercepted(url: String) {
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

        override fun onLongPressLinkOrImage(url: String?, imageUrl: String?) {
            callbacks.onLongPressLinkOrImage(id, url, imageUrl)
        }

        override fun onThemeColorChanged(color: Int) {
            this@BrowserTab.themeColor = color
            callbacks.onThemeColorChanged(id, color)
        }

        override fun onHistoryStateChanged(canGoBack: Boolean, canGoForward: Boolean) {
            this@BrowserTab.canGoBack = canGoBack
            this@BrowserTab.canGoForward = canGoForward
        }

        override fun onMediaSessionEvent(playing: Boolean, title: String?, artist: String?, durationMs: Long) {
            callbacks.onTabMediaStateChanged(id, playing, title, artist, durationMs)
        }
    }

    val surface: EngineTabSurface = if (geckoRuntime != null) {
        geckoRuntime.createTabSurface(context, isIncognito, engineCallbacks)
    } else {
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
                forceDarkWeb = settings.forceDarkWeb,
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

    fun loadUrl(url: String) {
        if (url == HOME_URL) {
            goHome()
            return
        }
        val wasHomeOrDifferent = isHome || currentUrl != url
        isHome = false
        currentUrl = url
        if (wasHomeOrDifferent) {
            isSurfaceReadyForDisplay = false
            surfaceView.visibility = View.INVISIBLE
        } else {
            isSurfaceReadyForDisplay = true
            surfaceView.visibility = View.VISIBLE
        }
        surface.loadUrl(url)
    }

    fun goHome() {
        isHome = true
        isSurfaceReadyForDisplay = false
        surfaceView.visibility = View.GONE
        surface.stopLoading()
        surface.evaluateJavascript(
            "try{if(document.documentElement)document.documentElement.innerHTML='';}catch(e){}",
            null
        )
        currentUrl = HOME_URL
        title = if (isIncognito) "无痕首页" else "主页"
        progress = 100
        val rawUrl = surface.getUrl()
        canGoBack = surface.canGoBack() && rawUrl != null && rawUrl != "about:blank"
        canGoForward = surface.canGoForward()
        callbacks.onTabUrlChanged(id, HOME_URL)
        callbacks.onTabTitleChanged(id, title)
    }

    fun goBack(): Boolean {
        if (!isHome && surface.canGoBack()) {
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
        val rawUrl = surface.getUrl()
        if (isHome && rawUrl != null && rawUrl != "about:blank") {
            isHome = false
            currentUrl = rawUrl
            title = surface.getTitle()?.takeIf { it.isNotBlank() } ?: currentUrl
            callbacks.onTabUrlChanged(id, currentUrl)
            callbacks.onTabTitleChanged(id, title)
            return true
        }
        if (surface.canGoForward()) {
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
        surface.stopLoading()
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
        }
    }

    fun sendExtensionMessageToContent(extId: String, payloadJson: String) {
        val extKeyLit = JSONObject.quote("$extId:content")
        val eventLit = JSONObject.quote("runtime.onMessage")
        val dataLit = JSONObject.quote(payloadJson)
        val js = "window.__neoExtEmit && window.__neoExtEmit($extKeyLit, $eventLit, $dataLit);"
        surface.evaluateJavascript(js, null)
    }

    fun destroy() {
        surface.destroy()
    }
}
