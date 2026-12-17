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
    fun onLongPressLinkOrImage(url: String?, imageUrl: String?)
    fun onHistoryStateChanged(canGoBack: Boolean, canGoForward: Boolean)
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
