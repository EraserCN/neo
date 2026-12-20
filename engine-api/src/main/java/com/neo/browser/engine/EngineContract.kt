package com.neo.browser.engine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import java.io.File

enum class EngineType(val id: String, val displayName: String) {
    WEBVIEW("webview", "System WebView"),
    GECKO("gecko", "GeckoView");

    companion object {
        fun fromId(id: String?): EngineType =
            entries.firstOrNull { it.id == id } ?: WEBVIEW
    }
}

data class EngineSettings(
    val userAgent: String?,
    val javaScriptEnabled: Boolean,
    val blockImages: Boolean,
    val textZoomPercent: Int,
    val forceDarkWeb: Boolean,
    val adBlockEnabled: Boolean,
    val isIncognito: Boolean
)

data class EngineHistoryItem(
    val title: String,
    val url: String,
    val index: Int
)

data class GeckoExtensionInfo(
    val id: String,
    val name: String,
    val version: String,
    val enabled: Boolean,
    val hasAction: Boolean,
    val optionsUrl: String?
)

interface EngineTabCallbacks {
    fun onTitleChanged(title: String)
    fun onUrlChanged(url: String)
    fun onProgressChanged(progress: Int)
    fun onFaviconChanged(icon: Bitmap?)
    fun onPageStarted(url: String)
    fun onPageCommitVisible(url: String) {}
    fun onPageFinished(url: String)
    fun onRequestNewTab(url: String, incognito: Boolean)
    fun onRequestCloseTab()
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

    /** 主框架页面加载失败通知。默认空实现。 */
    fun onPageLoadError(url: String, description: String) {}
    fun onLongPressLinkOrImage(url: String?, imageUrl: String?)
    fun onThemeColorChanged(color: Int)
    fun onHistoryStateChanged(canGoBack: Boolean, canGoForward: Boolean)

    /** 网页媒体播放状态变化（用于同步系统媒体会话）。默认空实现。 */
    fun onMediaSessionEvent(playing: Boolean, title: String?, artist: String?, durationMs: Long) {}
}

interface EngineTabSurface {
    val view: View
    val engineType: EngineType
    fun loadUrl(url: String)
    fun reload()
    fun stopLoading()
    fun canGoBack(): Boolean
    fun canGoForward(): Boolean
    fun goBack()
    fun goForward()
    fun goBackOrForward(steps: Int)
    fun getBackForwardHistory(): Pair<Int, List<EngineHistoryItem>>
    fun getUrl(): String?
    fun getTitle(): String?
    fun applySettings(settings: EngineSettings)
    fun evaluateJavascript(js: String, callback: ((String?) -> Unit)? = null)
    fun injectCss(css: String)
    fun findAllAsync(query: String)
    fun findNext(forward: Boolean)
    fun clearMatches()
    fun setFindListener(listener: (activeOrdinal: Int, numberOfMatches: Int) -> Unit)
    fun setOnScrollChangeListener(listener: (scrollY: Int, oldScrollY: Int) -> Unit)
    fun captureThumbnail(maxWidth: Int): Bitmap?
    fun destroy()

    /** 媒体控制：播放/暂停/定位（毫秒）。默认空实现，由各引擎覆写。 */
    fun playMedia() {}
    fun pauseMedia() {}
    fun seekMedia(positionMs: Long) {}
}

interface GeckoEngineRuntime {
    fun initialize(appContext: Context)
    fun createTabSurface(
        activityContext: Context,
        isIncognito: Boolean,
        callbacks: EngineTabCallbacks
    ): EngineTabSurface

    fun clearCache(context: Context)
    fun clearCookies(context: Context)
    fun installXpiFile(xpiFile: File, callback: (Boolean, String?) -> Unit)
    fun uninstallExtension(extId: String, callback: (Boolean) -> Unit)
    fun setExtensionEnabled(extId: String, enabled: Boolean, callback: (Boolean) -> Unit)
    fun listExtensions(callback: (List<GeckoExtensionInfo>) -> Unit)
    fun triggerExtensionAction(extId: String)
    fun getEngineVersion(): String
    fun shutdown()
}
