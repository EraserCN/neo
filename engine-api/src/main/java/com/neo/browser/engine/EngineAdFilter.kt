package com.neo.browser.engine

import android.net.Uri

/**
 * 请求级广告域名黑名单（引擎层共享）：
 * app 主包（System WebView 拦截）与 Gecko 插件（NavigationDelegate 拦截）共用同一份名单。
 */
object EngineAdFilter {

    val blockedHosts: Set<String> = setOf(
        "doubleclick.net",
        "googleadservices.com",
        "googlesyndication.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "cpro.baidustatic.com",
        "pos.baidu.com",
        "eclick.baidu.com",
        "hm.baidu.com",
        "dup.baidustatic.com",
        "tanx.com",
        "alimama.com",
        "mmstat.com",
        "cnzz.com",
        "umeng.com",
        "ads.yahoo.com",
        "adnxs.com",
        "taboola.com",
        "outbrain.com",
        "scorecardresearch.com",
        "quantserve.com",
        "pubmatic.com",
        "rubiconproject.com",
        "criteo.com",
        "criteo.net",
        "adsafeprotected.com",
        "moatads.com",
        "applovin.com",
        "pangolin-sdk-toutiao.com",
        "pglstatp-toutiao.com",
        "gdt.qq.com",
        "e.qq.com",
        "exoclick.com",
        "exosrv.com",
        "clickadu.com",
        "popcash.net",
        "juicyads.com",
        "hilltopads.net",
        "traffichaus.com",
        "adserverpub.com",
        "bidgear.com",
        "servebom.com",
        "wmrmail.com",
        "popmyads.com",
        "adf.ly"
    )

    /** URL 主机命中黑名单（含子域后缀匹配）。 */
    fun isAdUrl(url: String): Boolean {
        val host = try {
            Uri.parse(url).host?.lowercase() ?: return false
        } catch (_: Exception) {
            return false
        }
        if (host in blockedHosts) return true
        var idx = host.indexOf('.')
        while (idx != -1) {
            val parent = host.substring(idx + 1)
            if (parent in blockedHosts) return true
            idx = host.indexOf('.', idx + 1)
        }
        return false
    }
}
