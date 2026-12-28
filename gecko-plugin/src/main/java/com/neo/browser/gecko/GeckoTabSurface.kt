package com.neo.browser.gecko

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import com.neo.browser.engine.EngineArticleReader
import com.neo.browser.engine.EngineHistoryItem
import com.neo.browser.engine.EngineSettings
import com.neo.browser.engine.EngineStreamDownloads
import com.neo.browser.engine.EngineTabCallbacks
import com.neo.browser.engine.EngineTabSurface
import com.neo.browser.engine.EngineType
import com.neo.browser.engine.GeckoExtensionTab
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse

internal class GeckoTabSurface(
    context: Context,
    private val runtime: GeckoRuntime,
    isIncognito: Boolean,
    private val callbacks: EngineTabCallbacks,
    private val extensions: GeckoExtensionHost,
    private val extensionStartup: GeckoExtensionStartup,
    readerExtension: GeckoResult<WebExtension>
) : EngineTabSurface, GeckoExtensionTab, EngineArticleReader {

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

    init {
        geckoView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
        // 内容拦截计数：Gecko 内核被拦截的请求上报给 UI 层统计
        session.setContentBlockingDelegate(object : ContentBlocking.Delegate {
            override fun onContentBlocked(session: GeckoSession, event: ContentBlocking.BlockEvent) {
                callbacks.onBlockedAdIncrement()
            }
        })
        // 对接 Android 系统 AutofillManager，支持 Google / Bitwarden / 1Password 等自动填充
        session.autofillDelegate = object : Autofill.Delegate {
            private fun computeBounds(node: Autofill.Node): android.graphics.Rect {
                val rect = android.graphics.Rect()
                val loc = IntArray(2)
                geckoView.getLocationOnScreen(loc)
                val sr = node.screenRect
                rect.set(
                    sr.left - loc[0],
                    sr.top - loc[1],
                    sr.right - loc[0],
                    sr.bottom - loc[1]
                )
                return rect
            }

            override fun onNodeFocus(
                session: GeckoSession,
                focused: Autofill.Node,
                data: Autofill.NodeData
            ) {
                val afm = geckoView.context.getSystemService(
                    android.view.autofill.AutofillManager::class.java
                ) ?: return
                afm.notifyViewEntered(geckoView, data.id, computeBounds(focused))
            }

            override fun onNodeBlur(
                session: GeckoSession,
                prev: Autofill.Node,
                data: Autofill.NodeData
            ) {
                val afm = geckoView.context.getSystemService(
                    android.view.autofill.AutofillManager::class.java
                ) ?: return
                afm.notifyViewExited(geckoView, data.id)
            }

            override fun onNodeUpdate(
                session: GeckoSession,
                node: Autofill.Node,
                data: Autofill.NodeData
            ) {
                val afm = geckoView.context.getSystemService(
                    android.view.autofill.AutofillManager::class.java
                ) ?: return
                val v = data.value
                if (v != null) {
                    afm.notifyValueChanged(
                        geckoView,
                        data.id,
                        android.view.autofill.AutofillValue.forText(v)
                    )
                }
            }

            override fun onSessionCommit(
                session: GeckoSession,
                node: Autofill.Node,
                data: Autofill.NodeData
            ) {
                geckoView.context.getSystemService(
                    android.view.autofill.AutofillManager::class.java
                )?.commit()
            }

            override fun onSessionCancel(session: GeckoSession) {
                geckoView.context.getSystemService(
                    android.view.autofill.AutofillManager::class.java
                )?.cancel()
            }
        }
    }

    private var currentUrl: String? = null
    private val articleReader = GeckoArticleReader(session, readerExtension) { currentUrl }
    private var currentTitle: String? = null
    private var canBack: Boolean = false
    private var canForward: Boolean = false
    private var historyList: List<EngineHistoryItem> = emptyList()
    private var historyIndex: Int = -1
    private var findListener: ((Int, Int) -> Unit)? = null
    private var scrollListener: ((Int, Int) -> Unit)? = null
    private var lastScrollY: Int = 0
    private var currentSettings: EngineSettings? = null
    private var gvMediaSession: MediaSession? = null
    private var gvMediaPlaying: Boolean = false
    private var gvMediaTitle: String? = null
    private var gvMediaArtist: String? = null
    private var gvMediaDurationMs: Long = 0
    private var lastProgressSent: Int = -1
    private var pendingStart = false
    private var committedLoad = false
    private var commitSent = false

    companion object {
        /** 进程级：每个站点只从 WebView 迁移一次 Cookie 到 Gecko。 */
        private val cookieMigratedOrigins = mutableSetOf<String>()
    }

    init {
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrBlank() && url != "about:blank") {
                    if (pendingStart || currentUrl != url) articleReader.cancelPending()
                    currentUrl = url
                    if (pendingStart) {
                        pendingStart = false
                        committedLoad = true
                        callbacks.onPageStarted(url)
                    }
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

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
            ): GeckoResult<String>? {
                // PageStop(false) also occurs for downloads and navigation cancellations.
                // Only the navigation delegate reports an actual load error.
                if (!uri.isNullOrBlank() && uri != "about:blank") {
                    callbacks.onPageLoadError(uri, "Gecko 页面加载失败 (${error.code})")
                }
                return null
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
                // A request can turn into an attachment. Only LocationChange confirms a new document.
                pendingStart = url != "about:blank"
                committedLoad = false
                commitSent = false
                lastProgressSent = -1
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                val finished = success && committedLoad
                pendingStart = false
                committedLoad = false
                if (lastProgressSent in 0..99) {
                    lastProgressSent = 100
                    callbacks.onProgressChanged(100)
                }
                if (finished) currentUrl?.let { url ->
                    migrateCookiesFromWebView(url)
                    callbacks.onPageFinished(url)
                }
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                // 节流：进度变化超过 2% 或到达终点才转发到主线程，减少主线程噪声
                if (progress - lastProgressSent >= 2 || progress >= 100 || progress == 0) {
                    lastProgressSent = progress
                    callbacks.onProgressChanged(progress)
                }
                val url = currentUrl
                if (committedLoad && !commitSent && progress >= 25 && !url.isNullOrBlank()) {
                    commitSent = true
                    callbacks.onPageCommitVisible(url)
                }
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                val text = title.orEmpty().ifBlank { "" }
                currentTitle = text
                callbacks.onTitleChanged(text)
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
                fun header(name: String) = response.headers.entries.firstOrNull { it.key.equals(name, true) }?.value
                val disp = header("Content-Disposition").orEmpty()
                val mime = header("Content-Type") ?: "application/octet-stream"
                val len = header("Content-Length")?.toLongOrNull() ?: -1L
                // A blob URL only exists in this document. Its response is the file itself.
                if (url.startsWith("blob:", ignoreCase = true) && callbacks is EngineStreamDownloads) {
                    callbacks.onStreamDownload(url, disp, mime.substringBefore(';').trim(), len, response.body)
                    return
                }
                runCatching { response.body?.close() }
                if (isXpiUrl(url) || mime.contains("xpinstall", ignoreCase = true) ||
                    Regex("""(?i)filename\*?\s*=\s*"?[^";]*\.xpi"?(?:;|$)""").containsMatchIn(disp)
                ) {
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
                // SessionState.currentIndex throws before the session has a history bundle.
                this@GeckoTabSurface.historyIndex = if (historyList.size == 0) -1 else historyList.currentIndex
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

        // 注：GeckoView 140 公开 API 无 themeDelegate/ThemeElement（meta theme-color 提取），
        // Gecko 标签页状态栏使用默认表面色；WebView 标签页在 WebViewTabSurface 中提取 theme-color。

        // 媒体播放器同步：网页媒体播放状态推送到应用层，进而同步系统媒体会话
        session.setMediaSessionDelegate(object : MediaSession.Delegate {
            override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
                gvMediaSession = mediaSession
            }

            override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
                gvMediaSession = null
                if (gvMediaPlaying) {
                    gvMediaPlaying = false
                    callbacks.onMediaSessionEvent(false, gvMediaTitle, gvMediaArtist, gvMediaDurationMs)
                }
            }

            override fun onMetadata(
                session: GeckoSession,
                mediaSession: MediaSession,
                metadata: MediaSession.Metadata
            ) {
                gvMediaTitle = metadata.title
                gvMediaArtist = metadata.artist
                pushMediaState()
            }

            override fun onPlay(session: GeckoSession, mediaSession: MediaSession) {
                gvMediaPlaying = true
                pushMediaState()
            }

            override fun onPause(session: GeckoSession, mediaSession: MediaSession) {
                gvMediaPlaying = false
                pushMediaState()
            }

            override fun onStop(session: GeckoSession, mediaSession: MediaSession) {
                gvMediaPlaying = false
                gvMediaSession = null
                pushMediaState()
            }

            override fun onPositionState(
                session: GeckoSession,
                mediaSession: MediaSession,
                positionState: MediaSession.PositionState
            ) {
                // 仅缓存时长供系统媒体元数据使用；播放位置由系统自行插值，不逐秒回调
                if (positionState.duration > 0) {
                    gvMediaDurationMs = (positionState.duration * 1000).toLong()
                }
            }
        })

        session.open(runtime)
        geckoView.setSession(session)
        extensions.attach(session, context as? Activity)
    }

    private fun pushMediaState() {
        callbacks.onMediaSessionEvent(gvMediaPlaying, gvMediaTitle, gvMediaArtist, gvMediaDurationMs)
    }

    /**
     * 双引擎 Cookie 同步（尽力而为）：页面加载完成后，将 WebView CookieManager
     * 中该站点的 Cookie 注入到 Gecko 会话。仅能迁移非 HttpOnly Cookie
     * （JS 无法设置 HttpOnly），且每个站点每进程仅迁移一次。
     */
    private fun migrateCookiesFromWebView(url: String) {
        try {
            val uri = Uri.parse(url)
            val scheme = uri.scheme ?: return
            if (scheme != "http" && scheme != "https") return
            val authority = uri.authority ?: return
            if (!cookieMigratedOrigins.add(authority)) return
            val cookieStr = android.webkit.CookieManager.getInstance().getCookie(url)
            if (cookieStr.isNullOrBlank()) return
            val js = StringBuilder()
            var count = 0
            for (pair in cookieStr.split(";")) {
                if (count >= 40) break
                val name = pair.substringBefore("=").trim()
                val value = pair.substringAfter("=", "").trim()
                if (name.isEmpty()) continue
                count++
                js.append("try{document.cookie=")
                    .append(JSONObject.quote("$name=$value; path=/; max-age=2592000"))
                    .append(";}catch(e){}")
            }
            if (count > 0) {
                // The IIFE wrapper is essential: a bare javascript: URL renders the
                // script's completion value as the page body, and the completion
                // value of try{document.cookie="x"} is the assigned cookie string —
                // which replaced the whole page with raw cookie text on first visit.
                // The IIFE completes with undefined, leaving the page untouched.
                session.loadUri("javascript:(function(){$js})()")
            }
        } catch (_: Exception) {
        }
    }

    override fun setExtensionTabActive(active: Boolean) {
        extensions.select(session, active)
    }

    override fun loadUrl(url: String) {
        if (isXpiUrl(url)) callbacks.onXpiUrlIntercepted(url) else extensionStartup.load(session, url)
    }

    override fun reload() {
        session.reload()
    }

    override fun stopLoading() {
        extensionStartup.cancel(session)
        pendingStart = false
        committedLoad = false
        session.stop()
    }

    override fun canGoBack(): Boolean = canBack

    override fun canGoForward(): Boolean = canForward

    override fun goBack() {
        extensionStartup.cancel(session)
        session.goBack()
    }

    override fun goForward() {
        extensionStartup.cancel(session)
        session.goForward()
    }

    override fun goBackOrForward(steps: Int) {
        // Ignore a stale selection instead of silently jumping to the first or last page.
        val targetIdx = historyIndex + steps
        if (steps == 0 || historyIndex !in historyList.indices || targetIdx !in historyList.indices) return
        extensionStartup.cancel(session)
        session.gotoHistoryIndex(targetIdx)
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

    override fun readArticle(extract: Boolean, callback: (String?) -> Unit) {
        articleReader.read(extract, callback)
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

    override fun playMedia() {
        gvMediaSession?.play()
    }

    override fun pauseMedia() {
        gvMediaSession?.pause()
    }

    override fun seekMedia(positionMs: Long) {
        gvMediaSession?.seekTo(positionMs / 1000.0, false)
    }

    override fun destroy() {
        extensionStartup.cancel(session)
        articleReader.close()
        extensions.detach(session)
        try {
            geckoView.releaseSession()
            session.close()
        } catch (_: Exception) {
        }
    }

    private fun isXpiUrl(url: String): Boolean {
        val uri = Uri.parse(url)
        return (uri.scheme == "https" || uri.scheme == "http") && uri.path?.endsWith(".xpi", true) == true
    }
}
