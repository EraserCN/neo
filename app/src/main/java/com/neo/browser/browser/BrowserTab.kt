package com.neo.browser.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.neo.browser.data.BrowserSettings
import com.neo.browser.data.UserAgentPreset
import com.neo.browser.extensions.ExtensionManager
import com.neo.browser.extensions.WebExtensionBridge
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

interface TabCallbacks {
    fun onTabTitleChanged(tabId: Int, title: String)
    fun onTabUrlChanged(tabId: Int, url: String)
    fun onTabProgressChanged(tabId: Int, progress: Int)
    fun onTabFaviconChanged(tabId: Int, icon: Bitmap?)
    fun onTabPageStarted(tabId: Int, url: String)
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
    fun onShowFileChooser(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams)
    fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback)
    fun onHideCustomView()
    fun onJsAlert(message: String, result: JsResult)
    fun onJsConfirm(message: String, result: JsResult)
    fun onJsPrompt(message: String, defaultValue: String, result: JsPromptResult)
    fun onBlockedAdIncrement()
}

class BrowserTab(
    context: Context,
    val id: Int = nextTabId.getAndIncrement(),
    val isIncognito: Boolean = false,
    private val extensionManager: ExtensionManager,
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
    var canGoBack: Boolean = false
        private set
    var canGoForward: Boolean = false
        private set
    var isDesktopUaOverride: Boolean? = null

    val webView: WebView = createWebView(context)
    private var currentSettings: BrowserSettings = BrowserSettings()

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun createWebView(context: Context): WebView {
        val wv = WebView(context)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = !isIncognito
            databaseEnabled = !isIncognito
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
        }

        val bridge = WebExtensionBridge(extensionManager, bridgeToken) { js ->
            wv.post { wv.evaluateJavascript(js, null) }
        }
        wv.addJavascriptInterface(bridge, "__NeoExtNative__")

        wv.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
            if (isXpiUrl(url, mimeType, contentDisposition)) {
                callbacks.onXpiUrlIntercepted(url)
            } else {
                callbacks.onDownloadRequested(
                    url = url,
                    userAgent = userAgent ?: wv.settings.userAgentString,
                    contentDisposition = contentDisposition ?: "",
                    mimeType = mimeType ?: "application/octet-stream",
                    contentLength = contentLength,
                    referer = currentUrl.takeIf { it.startsWith("http") }
                )
            }
        })

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress = newProgress
                callbacks.onTabProgressChanged(id, newProgress)
            }

            override fun onReceivedTitle(view: WebView?, titleText: String?) {
                if (!titleText.isNullOrBlank() && !isHome) {
                    title = titleText
                    callbacks.onTabTitleChanged(id, titleText)
                    extensionManager.notifyTabUpdated(id, currentUrl, title, "loading")
                }
            }

            override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                favicon = icon
                callbacks.onTabFaviconChanged(id, icon)
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val hit = view?.hitTestResult
                val href = hit?.extra
                if (!href.isNullOrBlank() && (href.startsWith("http://") || href.startsWith("https://"))) {
                    callbacks.onRequestNewTab(href, isIncognito)
                    return false
                }
                // Fallback temporary WebView to capture target URL
                val tempWv = WebView(context)
                tempWv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                        val target = req?.url?.toString()
                        if (!target.isNullOrBlank()) {
                            callbacks.onRequestNewTab(target, isIncognito)
                        }
                        tempWv.destroy()
                        return true
                    }
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                transport.webView = tempWv
                resultMsg.sendToTarget()
                return true
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                callbacks.onShowFileChooser(filePathCallback, fileChooserParams)
                return true
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view != null && callback != null) {
                    callbacks.onShowCustomView(view, callback)
                }
            }

            override fun onHideCustomView() {
                callbacks.onHideCustomView()
            }

            override fun onCloseWindow(window: WebView?) {
                callbacks.onRequestCloseTab(id)
            }

            override fun onConsoleMessage(cm: android.webkit.ConsoleMessage): Boolean {
                if (currentUrl.contains(".neo-ext.local")) {
                    val host = try { Uri.parse(currentUrl).host.orEmpty() } catch (_: Exception) { "" }
                    val uuid = host.removeSuffix(".neo-ext.local")
                    val ext = extensionManager.getExtensionByUuid(uuid)
                    if (ext != null) {
                        val lvl = when (cm.messageLevel()) {
                            android.webkit.ConsoleMessage.MessageLevel.ERROR -> "error"
                            android.webkit.ConsoleMessage.MessageLevel.WARNING -> "warn"
                            else -> "log"
                        }
                        extensionManager.appendLog(ext.id, lvl, "options", cm.message())
                    }
                }
                return super.onConsoleMessage(cm)
            }

            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                if (result != null) {
                    callbacks.onJsAlert(message.orEmpty(), result)
                    return true
                }
                return false
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                if (result != null) {
                    callbacks.onJsConfirm(message.orEmpty(), result)
                    return true
                }
                return false
            }

            override fun onJsPrompt(
                view: WebView?,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult?
            ): Boolean {
                if (result != null) {
                    callbacks.onJsPrompt(message.orEmpty(), defaultValue.orEmpty(), result)
                    return true
                }
                return false
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val url = request.url.toString()

                // 1. Extension virtual origin or moz-extension://
                extensionManager.interceptExtensionResource(url, "options", id, bridgeToken)?.let {
                    return it
                }

                // 1b. Proxy external fetch/XHR from open extension options/onboarding tabs with CORS
                if (currentUrl.contains(".neo-ext.local") && !request.isForMainFrame &&
                    (url.startsWith("http://") || url.startsWith("https://"))
                ) {
                    val host = request.url.host.orEmpty()
                    if (!host.endsWith(".neo-ext.local")) {
                        extensionManager.proxyExternalRequestWithCors(request)?.let { return it }
                    }
                }

                // 2. Extension DNR rules
                val dnrRule = extensionManager.evaluateNetworkRequest(url)
                if (dnrRule != null && dnrRule.actionType == "block") {
                    callbacks.onBlockedAdIncrement()
                    return AdBlocker.emptyResponse()
                }

                // 3. Built-in AdBlocker (subresources, avoid blocking main document directly)
                if (currentSettings.adBlockEnabled && !request.isForMainFrame && AdBlocker.isAdUrl(url)) {
                    callbacks.onBlockedAdIncrement()
                    return AdBlocker.emptyResponse()
                }

                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url == HOME_URL) {
                    goHome()
                    return true
                }
                if (isXpiUrl(url, null, null)) {
                    callbacks.onXpiUrlIntercepted(url)
                    return true
                }
                if (url.startsWith("moz-extension://")) {
                    val uri = Uri.parse(url)
                    val uuid = uri.host.orEmpty()
                    val ext = extensionManager.getExtensionByUuid(uuid)
                    if (ext != null) {
                        val path = (uri.encodedPath?.trimStart('/') ?: "") +
                            (uri.encodedQuery?.let { "?$it" } ?: "")
                        view?.loadUrl(ext.resolveVirtualUrl(path))
                        return true
                    }
                }
                if (url.startsWith("http://") || url.startsWith("https://") ||
                    url.startsWith("about:") || url.startsWith("data:") || url.startsWith("javascript:")
                ) {
                    return false
                }
                // Ignore intent:// / custom app schemes safely unless user wants external app
                if (url.startsWith("intent://") || url.startsWith("baiduboxapp://") || url.startsWith("zhihu://") || url.startsWith("bilibili://")) {
                    return true
                }
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, faviconBmp: Bitmap?) {
                super.onPageStarted(view, url, faviconBmp)
                if (url != null && url != "about:blank") {
                    isHome = false
                    currentUrl = url
                    canGoBack = wv.canGoBack()
                    canGoForward = wv.canGoForward()
                    callbacks.onTabPageStarted(id, url)
                    callbacks.onTabUrlChanged(id, url)
                    extensionManager.notifyTabUpdated(id, url, title, "loading")
                    extensionManager.injectContentScripts(wv, id, url, "document_start", bridgeToken)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && url != "about:blank") {
                    isHome = false
                    currentUrl = url
                    canGoBack = wv.canGoBack()
                    canGoForward = wv.canGoForward()
                    val pageTitle = view?.title?.takeIf { it.isNotBlank() } ?: url
                    title = pageTitle
                    if (currentSettings.forceDarkWeb) {
                        applyForceDarkCss(wv)
                    }
                    extensionManager.injectContentScripts(wv, id, url, "document_end", bridgeToken)
                    extensionManager.notifyTabUpdated(id, url, title, "complete")
                    callbacks.onTabPageFinished(id, url)
                }
            }
        }

        return wv
    }

    fun applySettings(settings: BrowserSettings) {
        currentSettings = settings
        val s = webView.settings
        s.javaScriptEnabled = settings.javaScriptEnabled
        s.loadsImagesAutomatically = !settings.blockImages
        s.blockNetworkImage = settings.blockImages
        s.textZoom = settings.textZoomPercent
        val effectivePreset = when (isDesktopUaOverride) {
            true -> UserAgentPreset.DESKTOP
            false -> UserAgentPreset.ANDROID
            null -> UserAgentPreset.fromId(settings.userAgentPresetId)
        }
        s.userAgentString = effectivePreset.userAgent
        if (isIncognito) {
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
        }
    }

    fun loadUrl(url: String) {
        if (url == HOME_URL) {
            goHome()
            return
        }
        isHome = false
        currentUrl = url
        webView.visibility = View.VISIBLE
        webView.loadUrl(url)
    }

    fun goHome() {
        isHome = true
        currentUrl = HOME_URL
        title = if (isIncognito) "无痕首页" else "主页"
        progress = 100
        canGoBack = webView.canGoBack() && webView.url != null && webView.url != "about:blank"
        canGoForward = webView.canGoForward()
        callbacks.onTabUrlChanged(id, HOME_URL)
        callbacks.onTabTitleChanged(id, title)
    }

    fun goBack(): Boolean {
        if (!isHome && webView.canGoBack()) {
            webView.goBack()
            return true
        }
        if (!isHome) {
            goHome()
            return true
        }
        return false
    }

    fun goForward(): Boolean {
        if (isHome && webView.url != null && webView.url != "about:blank") {
            isHome = false
            currentUrl = webView.url ?: HOME_URL
            title = webView.title ?: currentUrl
            callbacks.onTabUrlChanged(id, currentUrl)
            callbacks.onTabTitleChanged(id, title)
            return true
        }
        if (webView.canGoForward()) {
            webView.goForward()
            return true
        }
        return false
    }

    fun reload() {
        if (!isHome) {
            webView.reload()
        }
    }

    fun stopLoading() {
        webView.stopLoading()
    }

    fun evaluateScript(js: String, cb: (String?) -> Unit) {
        webView.post {
            webView.evaluateJavascript(js) { res -> cb(res) }
        }
    }

    fun sendExtensionMessageToContent(extId: String, payloadJson: String) {
        val extKeyLit = JSONObject.quote("$extId:content")
        val eventLit = JSONObject.quote("runtime.onMessage")
        val dataLit = JSONObject.quote(payloadJson)
        val js = "window.__neoExtEmit && window.__neoExtEmit($extKeyLit, $eventLit, $dataLit);"
        webView.post { webView.evaluateJavascript(js, null) }
    }

    private fun applyForceDarkCss(wv: WebView) {
        val css = """
            html { filter: invert(0.9) hue-rotate(180deg) !important; background: #111 !important; }
            img, video, picture, canvas, svg, iframe { filter: invert(1) hue-rotate(180deg) !important; }
        """.trimIndent()
        extensionManager.injectCssIntoWebView(wv, css)
    }

    private fun isXpiUrl(url: String, mimeType: String?, contentDisposition: String?): Boolean {
        val cleanUrl = url.substringBefore('?').lowercase()
        if (cleanUrl.endsWith(".xpi")) return true
        if (mimeType?.contains("xpinstall", ignoreCase = true) == true) return true
        if (contentDisposition?.contains(".xpi", ignoreCase = true) == true) return true
        return false
    }

    fun destroy() {
        try {
            webView.stopLoading()
            webView.removeAllViews()
            webView.destroy()
        } catch (_: Exception) {
        }
    }
}
