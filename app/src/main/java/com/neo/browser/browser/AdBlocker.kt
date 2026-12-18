package com.neo.browser.browser

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import com.neo.browser.engine.EngineAdFilter
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * System WebView 请求级拦截入口：
 * 结合 [EngineAdFilter] 与嵌入式 AdGuard 完整中英文规则集（195k+ 域名），
 * 开关与 Gecko 版 AdGuard 保持一致（adBlockEnabled）。
 */
object AdBlocker {

    private val initialized = AtomicBoolean(false)

    @Volatile
    private var fullDomains: Set<String> = emptySet()

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        Thread {
            runCatching {
                val set = HashSet<String>(210_000)
                appCtx.assets.open("adguard_domains.txt").bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (line.isNotEmpty()) set.add(line)
                    }
                }
                fullDomains = set
            }
        }.start()
    }

    private val ADGUARD_CORE_DOMAINS = hashSetOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "pagead2.googlesyndication.com",
        "pos.baidu.com", "cpro.baidu.com", "hm.baidu.com", "eclick.baidu.com",
        "tanx.com", "alimama.com", "mmstat.com", "cnzz.com", "umeng.com",
        "gdt.qq.com", "e.qq.com", "adx.qq.com", "pgdt.gtimg.cn",
        "pangolin-sdk-toutiao.com", "pglstatp-toutiao.com", "ad.toutiao.com",
        "criteo.com", "taboola.com", "outbrain.com", "pubmatic.com",
        "rubiconproject.com", "openx.net", "adnxs.com", "adsrvr.org",
        "scorecardresearch.com", "quantserve.com", "moatads.com",
        "amazon-adsystem.com", "adcolony.com", "applovin.com", "unityads.unity3d.com",
        "vungle.com", "chartboost.com", "ironsrc.com", "inmobi.com",
        "ads.yahoo.com", "advertising.com", "bingads.microsoft.com",
        "analytics.tiktok.com", "ads.tiktok.com", "pixel.facebook.com",
        "an.facebook.com", "ads.twitter.com", "ads-api.twitter.com"
    )

    private val ADGUARD_URL_KEYWORDS = arrayOf(
        "/pagead/", "/adservice/", "/adserver/", "/adsystem/",
        "doubleclick.net/gampad", "googlesyndication.com/pagead",
        "/beacon.js", "/ad_status.js", "/popunder", "/vast.xml"
    )

    fun isAdUrl(url: String): Boolean {
        if (EngineAdFilter.isAdUrl(url)) return true
        val lower = url.lowercase()
        if (ADGUARD_URL_KEYWORDS.any { lower.contains(it) }) return true
        val host = runCatching { Uri.parse(lower).host }.getOrNull() ?: return false
        val extra = fullDomains
        var cur = host
        while (cur.isNotEmpty()) {
            if (ADGUARD_CORE_DOMAINS.contains(cur) || extra.contains(cur)) return true
            val dot = cur.indexOf('.')
            if (dot < 0) break
            cur = cur.substring(dot + 1)
        }
        return false
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
}
