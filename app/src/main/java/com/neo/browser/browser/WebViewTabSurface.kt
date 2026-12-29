package com.neo.browser.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.neo.browser.engine.EngineHistoryItem
import com.neo.browser.engine.EngineSettings
import com.neo.browser.engine.EngineTabCallbacks
import com.neo.browser.engine.EngineTabSurface
import com.neo.browser.engine.EngineType
import com.neo.browser.extensions.ExtensionManager
import com.neo.browser.extensions.WebExtensionBridge

class WebViewTabSurface(
    context: Context,
    private val tabId: Int,
    private val bridgeToken: String,
    private val isIncognito: Boolean,
    private val extensionManager: ExtensionManager,
    private val callbacks: EngineTabCallbacks
) : EngineTabSurface {

    override val engineType: EngineType = EngineType.WEBVIEW

    @Volatile private var currentSettings = EngineSettings(
        userAgent = null,
        javaScriptEnabled = true,
        blockImages = false,
        textZoomPercent = 100,
        forceDarkWeb = false,
        adBlockEnabled = true,
        isIncognito = isIncognito
    )

    @Volatile private var currentPageHost: String = ""
    @Volatile private var currentPageUrl: String = BrowserTab.HOME_URL
        set(value) {
            if (field == value) return
            currentPageHost = Uri.parse(value).host.orEmpty()
            field = value
        }
    private var isHomeState: Boolean = true

    val webView: WebView = createWebView(context)
    override val view: View get() = webView

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun createWebView(context: Context): WebView {
        val wv = WebView(context)
        wv.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = !isIncognito
            databaseEnabled = !isIncognito
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = resolveCacheMode(isIncognito, isNetworkAvailable(context))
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
                    referer = currentPageUrl.takeIf { it.startsWith("http") }
                )
            }
        })

        wv.setOnLongClickListener {
            val hit = wv.hitTestResult
            val extra = hit.extra
            if (!extra.isNullOrBlank()) {
                when (hit.type) {
                    WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                        callbacks.onLongPressLinkOrImage(extra, null)
                        return@setOnLongClickListener true
                    }

                    WebView.HitTestResult.IMAGE_TYPE -> {
                        callbacks.onLongPressLinkOrImage(null, extra)
                        return@setOnLongClickListener true
                    }

                    WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                        callbacks.onLongPressLinkOrImage(extra, extra)
                        return@setOnLongClickListener true
                    }
                }
            }
            false
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                callbacks.onProgressChanged(newProgress)
            }

            override fun onReceivedTitle(view: WebView?, titleText: String?) {
                if (!isHomeState) {
                    callbacks.onTitleChanged(titleText.orEmpty())
                    extensionManager.notifyTabUpdated(tabId, currentPageUrl, titleText.orEmpty(), "loading")
                }
            }

            override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                callbacks.onFaviconChanged(icon)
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
                callbacks.onShowFileChooser(
                    acceptTypes = fileChooserParams.acceptTypes ?: emptyArray(),
                    allowMultiple = fileChooserParams.mode == FileChooserParams.MODE_OPEN_MULTIPLE,
                    onResult = { uris -> filePathCallback.onReceiveValue(uris) }
                )
                return true
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view != null && callback != null) {
                    callbacks.onShowCustomView(view) { callback.onCustomViewHidden() }
                }
            }

            override fun onHideCustomView() {
                callbacks.onHideCustomView()
            }

            override fun onCloseWindow(window: WebView?) {
                callbacks.onRequestCloseTab()
            }

            override fun onConsoleMessage(cm: android.webkit.ConsoleMessage): Boolean {
                if (currentPageUrl.contains(".neo-ext.local")) {
                    val host = try {
                        Uri.parse(currentPageUrl).host.orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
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
                    callbacks.onJsAlert(message.orEmpty()) { result.confirm() }
                    return true
                }
                return false
            }

            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                if (result != null) {
                    callbacks.onJsConfirm(message.orEmpty()) { ok ->
                        if (ok) result.confirm() else result.cancel()
                    }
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
                    callbacks.onJsPrompt(message.orEmpty(), defaultValue.orEmpty()) { value ->
                        if (value != null) result.confirm(value) else result.cancel()
                    }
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

                extensionManager.interceptExtensionResource(url, "options", tabId, bridgeToken)?.let {
                    return it
                }

                if (currentPageUrl.contains(".neo-ext.local") && !request.isForMainFrame &&
                    (url.startsWith("http://") || url.startsWith("https://"))
                ) {
                    val host = request.url.host.orEmpty()
                    if (!host.endsWith(".neo-ext.local")) {
                        extensionManager.proxyExternalRequestWithCors(request)?.let { return it }
                    }
                }

                val dnrRule = extensionManager.evaluateNetworkRequest(url)
                if (dnrRule != null && dnrRule.actionType == "block") {
                    callbacks.onBlockedAdIncrement()
                    return AdBlocker.emptyResponse()
                }

                // 扩展 webRequest 阻塞拦截（AdGuard 等）：有活跃监听器时同步询问扩展
                if (extensionManager.hasActiveWebRequestListeners()) {
                    val referer = request.requestHeaders?.get("Referer")
                    if (extensionManager.queryWebRequestBlock(
                            url,
                            request.isForMainFrame,
                            tabId,
                            request.method.uppercase(),
                            referer
                        )
                    ) {
                        callbacks.onBlockedAdIncrement()
                        return AdBlocker.emptyResponse()
                    }
                }

                if (currentSettings.adBlockEnabled && AdBlocker.shouldBlock(
                        host = request.url.host.orEmpty(),
                        path = request.url.encodedPath.orEmpty(),
                        pageHost = currentPageHost,
                        isMainFrame = request.isForMainFrame
                    )
                ) {
                    callbacks.onBlockedAdIncrement()
                    return AdBlocker.emptyResponse()
                }

                return super.shouldInterceptRequest(view, request)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true && error != null) {
                    callbacks.onPageLoadError(
                        request.url.toString(),
                        error.description?.toString() ?: "加载失败"
                    )
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url == BrowserTab.HOME_URL) {
                    callbacks.onUrlChanged(BrowserTab.HOME_URL)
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
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, faviconBmp: Bitmap?) {
                super.onPageStarted(view, url, faviconBmp)
                if (url != null && url != "about:blank") {
                    isHomeState = false
                    currentPageUrl = url
                    callbacks.onHistoryStateChanged(wv.canGoBack(), wv.canGoForward())
                    callbacks.onPageStarted(url)
                    callbacks.onUrlChanged(url)
                    extensionManager.notifyTabUpdated(tabId, url, wv.title ?: url, "loading")
                    extensionManager.injectContentScripts(wv, tabId, url, "document_start", bridgeToken)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                // Same-document history changes can skip onPageStarted/onPageFinished.
                if (url.isNullOrBlank() || url == "about:blank" || url != wv.url) return
                callbacks.onHistoryStateChanged(wv.canGoBack(), wv.canGoForward())
                if (currentPageUrl != url) {
                    currentPageUrl = url
                    callbacks.onUrlChanged(url)
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (url != null && url != "about:blank") {
                    callbacks.onPageCommitVisible(url)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && url != "about:blank") {
                    isHomeState = false
                    currentPageUrl = url
                    callbacks.onHistoryStateChanged(wv.canGoBack(), wv.canGoForward())
                    val pageTitle = view?.title?.takeIf { it.isNotBlank() } ?: url
                    callbacks.onTitleChanged(pageTitle)
                    extensionManager.injectContentScripts(wv, tabId, url, "document_end", bridgeToken)
                    extensionManager.notifyTabUpdated(tabId, url, pageTitle, "complete")
                    callbacks.onPageFinished(url)

                    // Extract theme color
                    view?.evaluateJavascript(
                        "(function() { " +
                                "var meta = document.querySelector('meta[name=\"theme-color\"]'); " +
                                "return meta ? meta.getAttribute('content') : null; " +
                                "})()"
                    ) { result ->
                        val colorStr = result?.trim('\"')?.takeIf { it != "null" }
                        if (colorStr != null) {
                            try {
                                val color = android.graphics.Color.parseColor(
                                    if (colorStr.startsWith("#")) colorStr else {
                                        if (colorStr.length == 3 || colorStr.length == 6) "#$colorStr" else colorStr
                                    }
                                )
                                callbacks.onThemeColorChanged(color)
                            } catch (_: Exception) {
                                callbacks.onThemeColorChanged(0)
                            }
                        } else {
                            callbacks.onThemeColorChanged(0)
                        }
                    }
                }
            }
        }

        return wv
    }

    override fun loadUrl(url: String) {
        isHomeState = false
        currentPageUrl = url
        webView.settings.cacheMode = resolveCacheMode(isIncognito, isNetworkAvailable(webView.context))
        webView.loadUrl(url)
    }

    override fun reload() {
        webView.reload()
    }

    override fun stopLoading() {
        webView.stopLoading()
    }

    override fun canGoBack(): Boolean = webView.canGoBack()

    override fun canGoForward(): Boolean = webView.canGoForward()

    override fun goBack() {
        webView.goBack()
    }

    override fun goForward() {
        webView.goForward()
    }

    override fun goBackOrForward(steps: Int) {
        webView.goBackOrForward(steps)
    }

    override fun getBackForwardHistory(): Pair<Int, List<EngineHistoryItem>> {
        val list = webView.copyBackForwardList()
        val items = (0 until list.size).map { idx ->
            val item = list.getItemAtIndex(idx)
            EngineHistoryItem(
                title = item.title?.takeIf { it.isNotBlank() } ?: item.url,
                url = item.url,
                index = idx
            )
        }
        return list.currentIndex to items
    }

    override fun getUrl(): String? = webView.url

    override fun getTitle(): String? = webView.title

    override fun applySettings(settings: EngineSettings) {
        currentSettings = settings
        val s = webView.settings
        s.javaScriptEnabled = settings.javaScriptEnabled
        s.loadsImagesAutomatically = !settings.blockImages
        s.blockNetworkImage = settings.blockImages
        s.textZoom = settings.textZoomPercent
        s.userAgentString = settings.userAgent
        val allowPinchZoom = isDesktopUserAgent(settings.userAgent)
        s.setSupportZoom(allowPinchZoom)
        s.builtInZoomControls = allowPinchZoom
        s.displayZoomControls = false
        s.cacheMode = resolveCacheMode(settings.isIncognito, isNetworkAvailable(webView.context))
        if (isIncognito) {
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
        }
    }

    override fun evaluateJavascript(js: String, callback: ((String?) -> Unit)?) {
        webView.post {
            webView.evaluateJavascript(js) { res -> callback?.invoke(res) }
        }
    }

    override fun injectCss(css: String) {
        extensionManager.injectCssIntoWebView(webView, css)
    }

    override fun findAllAsync(query: String) {
        webView.findAllAsync(query)
    }

    override fun findNext(forward: Boolean) {
        webView.findNext(forward)
    }

    override fun clearMatches() {
        webView.clearMatches()
    }

    override fun setFindListener(listener: (activeOrdinal: Int, numberOfMatches: Int) -> Unit) {
        webView.setFindListener { activeOrdinal, numberOfMatches, _ ->
            listener(activeOrdinal, numberOfMatches)
        }
    }

    override fun setOnScrollChangeListener(listener: (scrollY: Int, oldScrollY: Int) -> Unit) {
        webView.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            listener(scrollY, oldScrollY)
        }
    }

    override fun captureThumbnail(maxWidth: Int): Bitmap? {
        if (webView.width <= 0 || webView.height <= 0) return null
        val w = webView.width.coerceAtMost(maxWidth)
        val h = ((webView.height.toFloat() / webView.width) * w).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val canvas = Canvas(bmp)
        val scale = w.toFloat() / webView.width
        canvas.scale(scale, scale)
        webView.draw(canvas)
        return bmp
    }

    override fun playMedia() {
        evaluateJavascript(
            "(function(){try{var m=null;var els=document.querySelectorAll('video,audio');" +
                    "for(var i=0;i<els.length;i++){var e=els[i];if(!e.paused){m=e;break}}" +
                    "if(!m&&els.length>0)m=els[0];" +
                    "if(m){var p=m.play();if(p&&p.catch)p.catch(function(){});}}catch(e){}})()",
            null
        )
    }

    override fun pauseMedia() {
        evaluateJavascript(
            "(function(){try{var m=null;var els=document.querySelectorAll('video,audio');" +
                    "for(var i=0;i<els.length;i++){var e=els[i];if(!e.paused){m=e;break}}" +
                    "if(!m&&els.length>0)m=els[0];" +
                    "if(m)m.pause();}catch(e){}})()",
            null
        )
    }

    override fun seekMedia(positionMs: Long) {
        evaluateJavascript(
            "(function(){try{var m=null;var els=document.querySelectorAll('video,audio');" +
                    "for(var i=0;i<els.length;i++){var e=els[i];if(!e.paused){m=e;break}}" +
                    "if(!m&&els.length>0)m=els[0];" +
                    "if(m)m.currentTime=${positionMs / 1000.0};}catch(e){}})()",
            null
        )
    }

    companion object {
        /** 判断 UA 是否为桌面端；移动端 UA（含默认 null）下关闭 System WebView 原生双指缩放。 */
        internal fun isDesktopUserAgent(userAgent: String?): Boolean {
            if (userAgent.isNullOrBlank()) return false
            val ua = userAgent.lowercase()
            if (ua.contains("mobile") || ua.contains("android") || ua.contains("iphone") || ua.contains("ipod")) {
                return false
            }
            return ua.contains("windows nt") ||
                    ua.contains("macintosh") ||
                    ua.contains("x11") ||
                    ua.contains("cros") ||
                    ua.contains("linux")
        }

        /** 根据无痕与网络状态解析 WebView cacheMode（离线回退缓存，无痕不读写持久缓存）。 */
        internal fun resolveCacheMode(isIncognito: Boolean, isOnline: Boolean): Int = when {
            isIncognito -> WebSettings.LOAD_NO_CACHE
            isOnline -> WebSettings.LOAD_DEFAULT
            else -> WebSettings.LOAD_CACHE_ELSE_NETWORK
        }

        internal fun isNetworkAvailable(context: Context): Boolean {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return true
                val net = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(net) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } catch (_: Exception) {
                true
            }
        }

        /** 查询页面内活动媒体元素状态，返回 JSON 或 null（供系统媒体会话轮询）。 */
        const val MEDIA_STATE_JS =
            "(function(){try{var m=null;var els=document.querySelectorAll('video,audio');" +
                    "for(var i=0;i<els.length;i++){var e=els[i];if(!e.paused&&e.duration>0){m=e;break}}" +
                    "if(!m){for(var j=0;j<els.length;j++){var e2=els[j];if(e2.src||e2.currentSrc){m=e2;break}}}" +
                    "if(!m)return null;" +
                    "return JSON.stringify({p:!m.paused,d:m.duration||0,c:m.currentTime||0," +
                    "t:m.tagName||'',vw:m.videoWidth||0,vh:m.videoHeight||0});" +
                    "}catch(e){return null}})()"

        /** 画中画：把正在播放的视频元素固定定位铺满整个 WebView（进入 PiP 前调用）。 */
        const val PIP_APPLY_STYLE_JS =
            "(function(){try{var els=document.querySelectorAll('video');var m=null;" +
                    "for(var i=0;i<els.length;i++){var e=els[i];if(!e.paused&&e.videoWidth>0){m=e;break}}" +
                    "if(!m){for(var j=0;j<els.length;j++){if(els[j].videoWidth>0){m=els[j];break}}}" +
                    "if(!m)return 'none';" +
                    "var s=m.style;if(!m.__neoPipOrig){m.__neoPipOrig={p:s.position,l:s.left,t:s.top,r:s.right,b:s.bottom," +
                    "w:s.width,h:s.height,z:s.zIndex,mt:s.marginTop,ml:s.marginLeft,mr:s.marginRight,mb:s.marginBottom};}" +
                    "s.position='fixed';s.left='0px';s.top='0px';s.right='0px';s.bottom='0px';" +
                    "s.width='100%';s.height='100%';s.zIndex='2147483647';" +
                    "s.marginTop='0px';s.marginLeft='0px';s.marginRight='0px';s.marginBottom='0px';" +
                    "return 'ok'}catch(e){return 'err'}})()"

        /** 画中画：恢复被 PIP_APPLY_STYLE_JS 修改过的视频元素样式（退出 PiP 后调用）。 */
        const val PIP_RESTORE_STYLE_JS =
            "(function(){try{var els=document.querySelectorAll('video');" +
                    "for(var i=0;i<els.length;i++){var m=els[i];var o=m.__neoPipOrig;if(!o)continue;" +
                    "var s=m.style;s.position=o.p;s.left=o.l;s.top=o.t;s.right=o.r;s.bottom=o.b;" +
                    "s.width=o.w;s.height=o.h;s.zIndex=o.z;" +
                    "s.marginTop=o.mt;s.marginLeft=o.ml;s.marginRight=o.mr;s.marginBottom=o.mb;" +
                    "m.__neoPipOrig=null;}return 'ok'}catch(e){return 'err'}})()"
    }

    override fun destroy() {
        try {
            webView.stopLoading()
            webView.webChromeClient = null
            webView.webViewClient = WebViewClient()
            webView.setDownloadListener(null)
            webView.setOnLongClickListener(null)
            webView.setFindListener(null)
            webView.setOnScrollChangeListener(null)
            webView.removeJavascriptInterface("__NeoExtNative__")
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.removeAllViews()
            webView.destroy()
        } catch (_: Exception) {
        }
    }

    private fun isXpiUrl(url: String, mimeType: String?, contentDisposition: String?): Boolean {
        if (NavigationTargets.remoteXpi(url, mimeType)) return true
        if (contentDisposition?.contains(".xpi", ignoreCase = true) == true) return true
        return false
    }
}
