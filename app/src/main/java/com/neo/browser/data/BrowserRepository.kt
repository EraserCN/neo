package com.neo.browser.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.neo.browser.security.AppLockManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class BrowserRepository(context: Context) {

    private val dataDir = File(context.filesDir, "browser_data").apply { mkdirs() }
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val lock = Any()

    private val bookmarksFile = File(dataDir, "bookmarks.json")
    private val historyFile = File(dataDir, "history.json")
    private val speedDialsFile = File(dataDir, "speed_dials.json")
    private val settingsFile = File(dataDir, "settings.json")

    private val _bookmarks = MutableStateFlow<List<BookmarkItem>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkItem>> = _bookmarks.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryItem>>(emptyList())
    val history: StateFlow<List<HistoryItem>> = _history.asStateFlow()

    private val _speedDials = MutableStateFlow<List<SpeedDialItem>>(emptyList())
    val speedDials: StateFlow<List<SpeedDialItem>> = _speedDials.asStateFlow()

    private val _settings = MutableStateFlow(BrowserSettings())
    val settings: StateFlow<BrowserSettings> = _settings.asStateFlow()

    /** 数据文件是否已加密落盘（指纹锁启用）。 */
    private var sealed: Boolean = false

    init {
        sealed = AppLockManager.isLockActive(context)
        loadAll()
    }

    private fun loadAll() {
        synchronized(lock) {
            _bookmarks.value = readJson(
                bookmarksFile,
                object : TypeToken<List<BookmarkItem>>() {}.type
            ) ?: defaultBookmarks()

            _history.value = readJson(
                historyFile,
                object : TypeToken<List<HistoryItem>>() {}.type
            ) ?: emptyList()

            _speedDials.value = readJson(
                speedDialsFile,
                object : TypeToken<List<SpeedDialItem>>() {}.type
            ) ?: defaultSpeedDials().also { saveSpeedDialsLocked(it) }

            _settings.value = readJson(
                settingsFile,
                BrowserSettings::class.java
            ) ?: BrowserSettings()
        }
    }

    private fun <T> readJson(file: File, type: java.lang.reflect.Type): T? {
        if (!file.exists()) return null
        return try {
            val text = if (sealed) {
                String(AppLockManager.decrypt(file.readBytes()), Charsets.UTF_8)
            } else {
                file.readText(Charsets.UTF_8)
            }
            gson.fromJson(text, type)
        } catch (_: Exception) {
            null
        }
    }

    private fun writeJson(file: File, data: Any) {
        try {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            val json = gson.toJson(data)
            if (sealed) {
                tmp.writeBytes(AppLockManager.encrypt(json.toByteArray(Charsets.UTF_8)))
            } else {
                tmp.writeText(json, Charsets.UTF_8)
            }
            tmp.renameTo(file)
        } catch (_: Exception) {
            // 验证过期等异常：内存状态保持，落盘下次重试
        }
    }

    /** 解锁后重新加载（解密）全部数据。 */
    fun reloadAll() {
        synchronized(lock) { loadAll() }
    }

    /** 启用指纹锁：明文文件就地加密，meta 标记 sealed。 */
    fun sealAll(ctx: Context) {
        synchronized(lock) {
            for (f in listOf(bookmarksFile, historyFile, speedDialsFile, settingsFile)) {
                runCatching {
                    if (f.exists()) {
                        val json = f.readText(Charsets.UTF_8)
                        f.writeBytes(AppLockManager.encrypt(json.toByteArray(Charsets.UTF_8)))
                    }
                }
            }
            sealed = true
            AppLockManager.writeMeta(
                ctx,
                enabled = true,
                sealed = true,
                timeoutSec = AppLockManager.readMeta(ctx).timeoutSec
            )
        }
    }

    /** 关闭指纹锁：密文文件就地解密。 */
    fun unsealAll(ctx: Context) {
        synchronized(lock) {
            for (f in listOf(bookmarksFile, historyFile, speedDialsFile, settingsFile)) {
                runCatching {
                    if (f.exists()) {
                        val json = String(AppLockManager.decrypt(f.readBytes()), Charsets.UTF_8)
                        f.writeText(json, Charsets.UTF_8)
                    }
                }
            }
            sealed = false
            AppLockManager.writeMeta(
                ctx,
                enabled = false,
                sealed = false,
                timeoutSec = AppLockManager.readMeta(ctx).timeoutSec
            )
        }
    }

    /** 更新验证超时（仅 meta，密钥不变）。 */
    fun updateLockTimeout(ctx: Context, seconds: Int) {
        val m = AppLockManager.readMeta(ctx)
        AppLockManager.writeMeta(ctx, m.enabled, m.sealed, seconds)
    }

    fun isBookmarked(url: String): Boolean {
        val norm = normalizeUrl(url)
        return _bookmarks.value.any { normalizeUrl(it.url) == norm }
    }

    fun toggleBookmark(title: String, url: String): Boolean {
        if (url.isBlank() || url.startsWith("neo://")) return false
        synchronized(lock) {
            val norm = normalizeUrl(url)
            val existing = _bookmarks.value.firstOrNull { normalizeUrl(it.url) == norm }
            val updated = if (existing != null) {
                _bookmarks.value.filterNot { it.id == existing.id }
            } else {
                listOf(BookmarkItem(title = title.ifBlank { url }, url = url)) + _bookmarks.value
            }
            _bookmarks.value = updated
            writeJson(bookmarksFile, updated)
            return existing == null
        }
    }

    fun addBookmark(title: String, url: String, folder: String = "默认书签") {
        synchronized(lock) {
            val norm = normalizeUrl(url)
            val filtered = _bookmarks.value.filterNot { normalizeUrl(it.url) == norm }
            val updated = listOf(BookmarkItem(title = title.ifBlank { url }, url = url, folder = folder)) + filtered
            _bookmarks.value = updated
            writeJson(bookmarksFile, updated)
        }
    }

    fun removeBookmark(id: String) {
        synchronized(lock) {
            val updated = _bookmarks.value.filterNot { it.id == id }
            _bookmarks.value = updated
            writeJson(bookmarksFile, updated)
        }
    }

    fun extractHost(urlOrHost: String): String {
        val raw = urlOrHost.trim().lowercase()
        if (raw.isEmpty()) return ""
        val candidate = if (raw.contains("://")) raw else "https://$raw"
        val host = try {
            java.net.URI(candidate).host.orEmpty()
        } catch (_: Exception) {
            ""
        }
        return host.ifBlank {
            raw.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':').trim()
        }.removePrefix("www.")
    }

    fun isDarkWhitelisted(url: String): Boolean {
        val host = extractHost(url)
        if (host.isEmpty()) return false
        return _settings.value.darkModeWhitelist.any { rawRule ->
            val rule = rawRule.trim().lowercase().removePrefix("www.")
            rule.isNotEmpty() && (host == rule || host.endsWith(".$rule"))
        }
    }

    fun toggleDarkWhitelist(urlOrHost: String): Boolean {
        val host = extractHost(urlOrHost)
        if (host.isEmpty()) return false
        var added = false
        updateSettings { cur ->
            val normalized = cur.darkModeWhitelist.map { it.trim().lowercase().removePrefix("www.") }
            val next = if (normalized.contains(host)) {
                added = false
                cur.darkModeWhitelist.filterNot { it.trim().lowercase().removePrefix("www.") == host }
            } else {
                added = true
                (listOf(host) + cur.darkModeWhitelist).distinct()
            }
            cur.copy(darkModeWhitelist = next)
        }
        return added
    }

    fun addDarkWhitelist(urlOrHost: String): Boolean {
        val host = extractHost(urlOrHost)
        if (host.isEmpty()) return false
        var changed = false
        updateSettings { cur ->
            val normalized = cur.darkModeWhitelist.map { it.trim().lowercase().removePrefix("www.") }
            if (normalized.contains(host)) {
                cur
            } else {
                changed = true
                cur.copy(darkModeWhitelist = listOf(host) + cur.darkModeWhitelist)
            }
        }
        return changed
    }

    fun removeDarkWhitelist(domain: String) {
        val norm = domain.trim().lowercase().removePrefix("www.")
        updateSettings { cur ->
            cur.copy(
                darkModeWhitelist = cur.darkModeWhitelist.filterNot {
                    it.trim().lowercase().removePrefix("www.") == norm
                }
            )
        }
    }

    fun addHistory(title: String, url: String) {
        if (url.isBlank() || url.startsWith("neo://") || url.startsWith("about:") || url.startsWith("https://") && url.contains(
                ".neo-ext.local"
            )
        ) {
            return
        }
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val cleanTitle = title.ifBlank { url }
            // Collapse immediate duplicate of same URL within 10 minutes
            val current = _history.value
            val filtered = current.filterIndexed { index, item ->
                !(index < 5 && item.url == url && (now - item.visitedAt) < 10 * 60 * 1000L)
            }
            val updated = (listOf(HistoryItem(title = cleanTitle, url = url, visitedAt = now)) + filtered).take(500)
            _history.value = updated
            writeJson(historyFile, updated)
        }
    }

    fun removeHistoryItem(id: String) {
        synchronized(lock) {
            val updated = _history.value.filterNot { it.id == id }
            _history.value = updated
            writeJson(historyFile, updated)
        }
    }

    fun updateHistoryTitle(url: String, title: String) {
        if (url.isBlank() || title.isBlank()) return
        if (title == "新标签页" || title == "New Tab" || title == "about:blank") return
        synchronized(lock) {
            val current = _history.value
            val idx = current.indexOfFirst { it.url == url }
            if (idx < 0) return
            val existing = current[idx]
            if (existing.title == title) return
            if (existing.title.isBlank() || existing.title == url || existing.title == "新标签页" || existing.title == "New Tab") {
                val updated = current.toMutableList()
                updated[idx] = existing.copy(title = title)
                _history.value = updated
                writeJson(historyFile, updated)
            }
        }
    }

    fun clearHistory(todayOnly: Boolean = false, sinceMs: Long? = null) {
        synchronized(lock) {
            val updated = when {
                sinceMs != null -> _history.value.filter { it.visitedAt < sinceMs }
                todayOnly -> {
                    val cal = java.util.Calendar.getInstance().apply {
                        set(java.util.Calendar.HOUR_OF_DAY, 0)
                        set(java.util.Calendar.MINUTE, 0)
                        set(java.util.Calendar.SECOND, 0)
                        set(java.util.Calendar.MILLISECOND, 0)
                    }
                    val startOfToday = cal.timeInMillis
                    _history.value.filter { it.visitedAt < startOfToday }
                }
                else -> emptyList()
            }
            _history.value = updated
            writeJson(historyFile, updated)
        }
    }

    fun addSpeedDial(title: String, url: String, colorHex: String = "#2563EB") {
        synchronized(lock) {
            val cleanUrl = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
            val badge = title.trim().take(1).ifEmpty { "网" }
            val updated = _speedDials.value + SpeedDialItem(
                title = title.ifBlank { cleanUrl },
                url = cleanUrl,
                badgeText = badge,
                colorHex = colorHex
            )
            _speedDials.value = updated
            saveSpeedDialsLocked(updated)
        }
    }

    fun removeSpeedDial(id: String) {
        synchronized(lock) {
            val updated = _speedDials.value.filterNot { it.id == id }
            _speedDials.value = updated
            saveSpeedDialsLocked(updated)
        }
    }

    private fun saveSpeedDialsLocked(list: List<SpeedDialItem>) {
        writeJson(speedDialsFile, list)
    }

    fun updateSettings(transform: (BrowserSettings) -> BrowserSettings) {
        synchronized(lock) {
            val updated = transform(_settings.value)
            _settings.value = updated
            writeJson(settingsFile, updated)
        }
    }

    private fun normalizeUrl(url: String): String = url.trim().trimEnd('/')

    private fun defaultBookmarks(): List<BookmarkItem> = listOf(
        BookmarkItem(
            title = "Firefox Android 扩展商店",
            url = "https://addons.mozilla.org/zh-CN/android/",
            folder = "扩展资源"
        ),
        BookmarkItem(title = "GitHub", url = "https://github.com", folder = "常用开发")
    )

    private fun defaultSpeedDials(): List<SpeedDialItem> = listOf(
        SpeedDialItem(
            title = "Firefox插件",
            url = "https://addons.mozilla.org/zh-CN/android/",
            badgeText = "Fx",
            colorHex = "#FF7139"
        ),
        SpeedDialItem(title = "百度", url = "https://www.baidu.com", badgeText = "度", colorHex = "#2932E1"),
        SpeedDialItem(title = "必应", url = "https://cn.bing.com", badgeText = "Bing", colorHex = "#008373"),
        SpeedDialItem(title = "哔哩哔哩", url = "https://m.bilibili.com", badgeText = "B", colorHex = "#FB7299"),
        SpeedDialItem(title = "知乎", url = "https://www.zhihu.com", badgeText = "知", colorHex = "#0066FF"),
        SpeedDialItem(title = "GitHub", url = "https://github.com", badgeText = "Git", colorHex = "#24292F"),
        SpeedDialItem(title = "微博", url = "https://m.weibo.cn", badgeText = "微", colorHex = "#E6162D"),
        SpeedDialItem(title = "IT之家", url = "https://m.ithome.com", badgeText = "IT", colorHex = "#D22222")
    )
}
