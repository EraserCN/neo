package com.neo.browser.ui

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Engines may send the address itself when a document has no title. */
internal fun tabCardLabel(title: String, url: String, fallback: String): String {
    val label = title.trim()
    if (label.isNotEmpty() && label != url && label != "about:blank") return label
    return siteHost(url) ?: url.ifBlank { fallback }
}

internal fun siteHost(url: String): String? {
    val address = url.toHttpUrlOrNull() ?: return null
    val host = if (':' in address.host) "[${address.host}]" else address.host
    return if (address.port == (if (address.isHttps) 443 else 80)) host else "$host:${address.port}"
}
