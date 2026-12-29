package com.neo.browser.browser

import android.content.Context
import android.webkit.WebResourceResponse
import com.neo.browser.engine.EngineAdFilter
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

/** WebView only. Gecko evaluates the original, contextual rules through its extensions. */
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
        "/beacon.js", "/ad_status.js", "/popunder", "/vast.xml"
    )

    internal fun shouldBlock(
        host: String,
        path: String,
        pageHost: String,
        isMainFrame: Boolean,
        domains: Set<String> = fullDomains
    ): Boolean {
        if (isMainFrame || host.isBlank()) return false
        val lowerPath = path.lowercase()
        if (ADGUARD_URL_KEYWORDS.any { lowerPath.contains(it) }) return true
        var cur = host.lowercase().trimEnd('.')
        val page = pageHost.lowercase().trimEnd('.')
        while (cur.isNotEmpty()) {
            if (cur in EngineAdFilter.blockedHosts || cur in ADGUARD_CORE_DOMAINS) return true
            // The extracted list loses path, cookie and request-type qualifiers.
            // A hit for the page's own domain must not break its scripts or API calls.
            if (cur in domains && page.isNotEmpty() && page != cur && !page.endsWith(".$cur")) return true
            val dot = cur.indexOf('.')
            if (dot < 0) break
            cur = cur.substring(dot + 1)
        }
        return false
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
}
