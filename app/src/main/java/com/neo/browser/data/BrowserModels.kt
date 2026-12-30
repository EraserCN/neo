package com.neo.browser.data

import java.util.UUID

enum class SearchEngine(
    val id: String,
    val displayName: String,
    val englishName: String,
    val searchUrlTemplate: String,
    val shortLabel: String
) {
    BAIDU("baidu", "百度", "Baidu", "https://www.baidu.com/s?wd=%s", "百"),
    BING("bing", "必应", "Bing", "https://cn.bing.com/search?q=%s", "必"),
    GOOGLE("google", "Google", "Google", "https://www.google.com/search?q=%s", "G"),
    SOGOU("sogou", "搜狗", "Sogou", "https://wap.sogou.com/web/searchList.jsp?keyword=%s", "搜"),
    DUCKDUCKGO("duckduckgo", "DuckDuckGo", "DuckDuckGo", "https://duckduckgo.com/?q=%s", "D");

    fun label(isEnglish: Boolean): String = if (isEnglish) englishName else displayName

    companion object {
        fun fromId(id: String?): SearchEngine =
            entries.firstOrNull { it.id == id } ?: BING
    }
}

enum class UserAgentPreset(
    val id: String,
    val displayName: String,
    val englishName: String,
    val userAgent: String?
) {
    ANDROID("android", "默认手机", "Mobile Android", null),
    DESKTOP(
        "desktop",
        "桌面版 Chrome",
        "Desktop Chrome",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    ),
    IPHONE(
        "iphone",
        "iPhone Safari",
        "iPhone Safari",
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
    ),
    FIREFOX_ANDROID(
        "firefox_android",
        "Firefox Android",
        "Firefox Android",
        "Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0"
    );

    fun label(isEnglish: Boolean): String = if (isEnglish) englishName else displayName

    companion object {
        fun fromId(id: String?): UserAgentPreset =
            entries.firstOrNull { it.id == id } ?: ANDROID
    }
}

data class BookmarkItem(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val url: String,
    val folder: String = "默认书签",
    val createdAt: Long = System.currentTimeMillis()
)

data class HistoryItem(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val url: String,
    val visitedAt: Long = System.currentTimeMillis()
)

data class SpeedDialItem(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val url: String
)

data class BrowserSettings(
    val searchEngineId: String = SearchEngine.BING.id,
    val userAgentPresetId: String = UserAgentPreset.ANDROID.id,
    val adBlockEnabled: Boolean = true,
    val circleToSearchEnabled: Boolean = true,
    val forceDarkWeb: Boolean = false,
    val adaptiveDarkModeEnabled: Boolean = true,
    val darkModeWhitelist: List<String> = emptyList(),
    val blockImages: Boolean = false,
    val autoHideToolbar: Boolean = false,
    val edgeSwipeNavigation: Boolean = true,
    val textZoomPercent: Int = 100,
    val wifiOnlyDownload: Boolean = false,
    val defaultDownloadThreads: Int = 4,
    val homepageShowSpeedDial: Boolean = true,
    val restoreTabsOnStart: Boolean = true,
    val javaScriptEnabled: Boolean = true,
    val aiAutoPromptEnabled: Boolean = true,
    val readerAutoPromptEnabled: Boolean = true,
    val aiGlobalEnabled: Boolean = true,
    val showHomePillBadge: Boolean = true,
    val showHomeRabbit: Boolean = false,
    val roundSpeedDialIcons: Boolean = false,
    val bottomBarGlassOpacity: Int = 80,
    val dockButtonScalePercent: Int = 100,
    val topBarModeEnabled: Boolean = false,
    val appLanguage: String = "system",
    val matrixThemeEnabled: Boolean = false,
    val matrixHomeIconTint: Boolean = true,
    val matrixCrtEnabled: Boolean = true,
    val matrixGlitchEnabled: Boolean = true,
    val passkeySupportEnabled: Boolean = false,
    /** Passkey 方案："native"（内置可导出）或 "hook"（GMS Hook）。 */
    val passkeyMode: String = "native",
    /** 用户通过元素拾取器自定义的过滤规则（host 后缀匹配 + CSS 选择器）。 */
    val customFilterRules: List<FilterRuleItem> = emptyList(),
    /** 指纹锁：启用后 app 数据加密存储（密钥存 TEE），每次打开需验证。 */
    val fingerprintLockEnabled: Boolean = false,
    /** 指纹验证超时（秒）：0 表示每次打开都必须验证。 */
    val fingerprintLockTimeoutSec: Int = 120,
    /** 累计拦截广告次数（持久化）。 */
    val blockedAdsTotal: Int = 0
) {
    // Matrix owns the override while active. Keep the user's ordinary override intact.
    val forcePageDark: Boolean
        get() = if (matrixThemeEnabled) adaptiveDarkModeEnabled else forceDarkWeb

    fun togglePageDark(): BrowserSettings =
        if (matrixThemeEnabled) copy(adaptiveDarkModeEnabled = !adaptiveDarkModeEnabled)
        else copy(forceDarkWeb = !forceDarkWeb)
}

/** 自定义过滤规则：host 为域名后缀匹配（如 youtube.com），selector 为 CSS 选择器。 */
data class FilterRuleItem(
    val host: String = "",
    val selector: String = ""
)
