package com.neo.browser.browser

import android.webkit.WebResourceResponse
import com.neo.browser.engine.EngineAdFilter
import java.io.ByteArrayInputStream

/**
 * System WebView 请求级拦截入口；域名名单与 Gecko 插件共用 [EngineAdFilter]。
 */
object AdBlocker {

    fun isAdUrl(url: String): Boolean = EngineAdFilter.isAdUrl(url)

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
}
