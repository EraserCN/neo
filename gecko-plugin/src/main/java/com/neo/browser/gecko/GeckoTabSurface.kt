package com.neo.browser.gecko

import android.content.Context
import android.graphics.Bitmap
import android.view.View
import com.neo.browser.engine.EngineHistoryItem
import com.neo.browser.engine.EngineSettings
import com.neo.browser.engine.EngineTabCallbacks
import com.neo.browser.engine.EngineTabSurface
import com.neo.browser.engine.EngineType
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebResponse

class GeckoTabSurface(
    context: Context,
    private val runtime: GeckoRuntime,
    isIncognito: Boolean,
    private val callbacks: EngineTabCallbacks
) : EngineTabSurface {

    override val engineType: EngineType = EngineType.GECKO

    private val geckoView: GeckoView = GeckoView(context)
    private val session: GeckoSession = GeckoSession(
        GeckoSessionSettings.Builder()
            .usePrivateMode(isIncognito)
            .useTrackingProtection(true)
            .allowJavascript(true)
            .build()
    )

    override val view: View
        get() = geckoView

    private var currentUrl: String? = null
    private var currentTitle: String? = null
    private var canBack: Boolean = false
    private var canForward: Boolean = false
    private var historyList: List<EngineHistoryItem> = emptyList()
    private var historyIndex: Int = -1
    private var findListener: ((Int, Int) -> Unit)? = null
    private var scrollListener: ((Int, Int) -> Unit)? = null
    private var lastScrollY: Int = 0
    private var currentSettings: EngineSettings? = null

    init {
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrBlank() && url != "about:blank") {
                    currentUrl = url
                    callbacks.onUrlChanged(url)
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                canBack = canGoBack
                callbacks.onHistoryStateChanged(canBack, canForward)
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                canForward = canGoForward
                callbacks.onHistoryStateChanged(canBack, canForward)
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                val uri = request.uri
                if (isXpiUrl(uri)) {
                    callbacks.onXpiUrlIntercepted(uri)
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                if (request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) {
                    callbacks.onRequestNewTab(uri, session.settings.usePrivateMode)
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onNewSession(
                session: GeckoSession,
                uri: String
            ): GeckoResult<GeckoSession> {
                callbacks.onRequestNewTab(uri, session.settings.usePrivateMode)
                return GeckoResult.fromValue(null)
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (url != "about:blank") {
                    currentUrl = url
                    callbacks.onPageStarted(url)
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                val url = currentUrl
                if (success && !url.isNullOrBlank() && url != "about:blank") {
                    if (currentSettings?.forceDarkWeb == true) {
                        applyForceDarkCss()
                    }
                    callbacks.onPageFinished(url)
                }
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                callbacks.onProgressChanged(progress)
                val url = currentUrl
                if (progress >= 25 && !url.isNullOrBlank() && url != "about:blank") {
                    callbacks.onPageCommitVisible(url)
                }
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (!title.isNullOrBlank()) {
                    currentTitle = title
                    callbacks.onTitleChanged(title)
                }
            }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                if (fullScreen) {
                    callbacks.onShowCustomView(geckoView) { session.exitFullScreen() }
                } else {
                    callbacks.onHideCustomView()
                }
            }

            override fun onContextMenu(
                session: GeckoSession,
                screenX: Int,
                screenY: Int,
                element: GeckoSession.ContentDelegate.ContextElement
            ) {
                val link = element.linkUri
                val src = element.srcUri
                if (!link.isNullOrBlank() || !src.isNullOrBlank()) {
                    callbacks.onLongPressLinkOrImage(link, src)
                }
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                val url = response.uri
                val disp = response.headers["Content-Disposition"] ?: ""
                val mime = response.headers["Content-Type"] ?: "application/octet-stream"
                val len = response.headers["Content-Length"]?.toLongOrNull() ?: -1L
                if (isXpiUrl(url) || mime.contains("xpinstall", ignoreCase = true)) {
                    callbacks.onXpiUrlIntercepted(url)
                } else {
                    callbacks.onDownloadRequested(
                        url = url,
                        userAgent = currentSettings?.userAgent.orEmpty(),
                        contentDisposition = disp,
                        mimeType = mime,
                        contentLength = len,
                        referer = currentUrl
                    )
                }
            }

            override fun onCloseRequest(session: GeckoSession) {
                callbacks.onRequestCloseTab()
            }
        }

        session.historyDelegate = object : GeckoSession.HistoryDelegate {
            override fun onHistoryStateChange(
                session: GeckoSession,
                historyList: GeckoSession.HistoryDelegate.HistoryList
            ) {
                this@GeckoTabSurface.historyIndex = historyList.currentIndex
                this@GeckoTabSurface.historyList = historyList.mapIndexed { idx, item ->
                    EngineHistoryItem(
                        title = item.title.takeIf { !it.isNullOrBlank() } ?: item.uri,
                        url = item.uri,
                        index = idx
                    )
                }
            }
        }

        session.scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                val old = lastScrollY
                lastScrollY = scrollY
                scrollListener?.invoke(scrollY, old)
            }
        }

        session.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onAlertPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AlertPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                callbacks.onJsAlert(prompt.message.orEmpty()) {
                    result.complete(prompt.dismiss())
                }
                return result
            }

            override fun onButtonPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ButtonPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                callbacks.onJsConfirm(prompt.message.orEmpty()) { ok ->
                    val type = if (ok) {
                        GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE
                    } else {
                        GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE
                    }
                    result.complete(prompt.confirm(type))
                }
                return result
            }

            override fun onTextPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.TextPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                callbacks.onJsPrompt(prompt.message.orEmpty(), prompt.defaultValue.orEmpty()) { text ->
                    if (text != null) {
                        result.complete(prompt.confirm(text))
                    } else {
                        result.complete(prompt.dismiss())
                    }
                }
                return result
            }

            override fun onFilePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.FilePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val result = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                callbacks.onShowFileChooser(
                    acceptTypes = prompt.mimeTypes ?: emptyArray(),
                    allowMultiple = prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE
                ) { uris ->
                    if (uris != null && uris.isNotEmpty()) {
                        result.complete(prompt.confirm(geckoView.context, uris))
                    } else {
                        result.complete(prompt.dismiss())
                    }
                }
                return result
            }
        }

        session.open(runtime)
        geckoView.setSession(session)
    }

    override fun loadUrl(url: String) {
        currentUrl = url
        session.loadUri(url)
    }

    override fun reload() {
        session.reload()
    }

    override fun stopLoading() {
        session.stop()
    }

    override fun canGoBack(): Boolean = canBack

    override fun canGoForward(): Boolean = canForward

    override fun goBack() {
        session.goBack()
    }

    override fun goForward() {
        session.goForward()
    }

    override fun goBackOrForward(steps: Int) {
        val targetIdx = (historyIndex + steps).coerceIn(0, (historyList.size - 1).coerceAtLeast(0))
        if (historyList.isNotEmpty()) {
            session.gotoHistoryIndex(targetIdx)
        }
    }

    override fun getBackForwardHistory(): Pair<Int, List<EngineHistoryItem>> {
        return historyIndex to historyList
    }

    override fun getUrl(): String? = currentUrl

    override fun getTitle(): String? = currentTitle

    override fun applySettings(settings: EngineSettings) {
        currentSettings = settings
        session.settings.apply {
            allowJavascript = settings.javaScriptEnabled
            userAgentOverride = settings.userAgent
            useTrackingProtection = settings.adBlockEnabled
        }
        runtime.settings.fontSizeFactor = (settings.textZoomPercent / 100f).coerceIn(0.5f, 2.5f)
    }

    override fun evaluateJavascript(js: String, callback: ((String?) -> Unit)?) {
        // GeckoView does not expose arbitrary JS evaluation directly on GeckoSession;
        // use javascript: URI for fire-and-forget when needed.
        if (js.isNotBlank()) {
            session.loadUri("javascript:(function(){$js})()")
        }
        callback?.invoke(null)
    }

    override fun injectCss(css: String) {
        val escaped = css.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ")
        evaluateJavascript(
            "var s=document.createElement('style');s.textContent='$escaped';document.head&&document.head.appendChild(s);"
        )
    }

    override fun findAllAsync(query: String) {
        session.finder.find(query, GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL).accept({ res ->
            geckoView.post {
                if (res != null) {
                    val cur = if (res.total > 0) (res.current - 1).coerceAtLeast(0) else 0
                    findListener?.invoke(cur, res.total)
                }
            }
        }, { })
    }

    override fun findNext(forward: Boolean) {
        val flags = GeckoSession.FINDER_DISPLAY_HIGHLIGHT_ALL or
            if (forward) 0 else GeckoSession.FINDER_FIND_BACKWARDS
        session.finder.find(null, flags).accept({ res ->
            geckoView.post {
                if (res != null) {
                    val cur = if (res.total > 0) (res.current - 1).coerceAtLeast(0) else 0
                    findListener?.invoke(cur, res.total)
                }
            }
        }, { })
    }

    override fun clearMatches() {
        session.finder.clear()
    }

    override fun setFindListener(listener: (activeOrdinal: Int, numberOfMatches: Int) -> Unit) {
        findListener = listener
    }

    override fun setOnScrollChangeListener(listener: (scrollY: Int, oldScrollY: Int) -> Unit) {
        scrollListener = listener
    }

    override fun captureThumbnail(maxWidth: Int): Bitmap? = null

    override fun destroy() {
        try {
            geckoView.releaseSession()
            session.close()
        } catch (_: Exception) {
        }
    }

    private fun applyForceDarkCss() {
        val css = """
            html { filter: invert(0.9) hue-rotate(180deg) !important; background: #111 !important; }
            img, video, picture, canvas, svg, iframe { filter: invert(1) hue-rotate(180deg) !important; }
        """.trimIndent()
        injectCss(css)
    }

    private fun isXpiUrl(url: String): Boolean {
        val cleanUrl = url.substringBefore('?').lowercase()
        return cleanUrl.endsWith(".xpi")
    }
}
