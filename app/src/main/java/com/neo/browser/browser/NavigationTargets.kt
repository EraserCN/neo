package com.neo.browser.browser

import java.net.URI

/** File extensions belong to the URL path, not the query string or fragment. */
internal object NavigationTargets {
    fun remoteXpi(url: String, mime: String? = null): Boolean {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        return mime?.substringBefore(';')?.trim().equals("application/x-xpinstall", true) ||
            url.substringBefore('#').substringBefore('?').endsWith(".xpi", true)
    }

    fun restorable(url: String, downloads: Set<String>): Boolean {
        if (url.isBlank() || url == BrowserTab.HOME_URL || remoteXpi(url) || url in downloads) return false
        // Old builds saved transient extension and attachment navigations as normal tabs.
        if (url.startsWith("moz-extension:", true) || url.startsWith("blob:", true)) return false
        val host = runCatching { URI(url).host }.getOrNull()
        return host?.endsWith(".neo-ext.local", ignoreCase = true) != true
    }

    fun restoreIndexes(urls: List<String>, downloads: Set<String>): List<Int> =
        urls.indices.filter { restorable(urls[it], downloads) }
}
