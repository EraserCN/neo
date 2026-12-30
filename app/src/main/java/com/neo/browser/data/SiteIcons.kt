package com.neo.browser.data

import okhttp3.HttpUrl

internal object SiteIcons {
    private val unsafeFilename = Regex("[^a-zA-Z0-9._-]")

    fun key(page: HttpUrl): String {
        val host = page.host.replace(unsafeFilename, "_")
        return if (page.port == HttpUrl.defaultPort(page.scheme)) host else "$host-${page.port}"
    }

    private val tags = Regex("""<(base|link)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val attributes = Regex("""\s(rel|href)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", RegexOption.IGNORE_CASE)
    private val spaces = Regex("""\s+""")

    fun candidates(page: HttpUrl, head: String, requested: HttpUrl = page): List<HttpUrl> {
        var base: HttpUrl? = null
        val touch = linkedSetOf<HttpUrl>()
        val icons = linkedSetOf<HttpUrl>()
        for (tag in tags.findAll(head)) {
            val attrs = attributes.findAll(tag.value).associate { attr ->
                attr.groupValues[1].lowercase() to attr.groupValues.drop(2).joinToString("").trim()
            }
            val href = attrs["href"]?.replace("&amp;", "&")?.takeIf { it.isNotEmpty() } ?: continue
            if (tag.groupValues[1].equals("base", ignoreCase = true)) {
                if (base == null) base = page.resolve(href)
                continue
            }
            val rel = attrs["rel"]?.lowercase()?.split(spaces) ?: continue
            val url = (base ?: page).resolve(href) ?: continue
            if (url.encodedPath.endsWith(".svg", ignoreCase = true)) continue // BitmapFactory needs raster data.
            when {
                "apple-touch-icon" in rel || "apple-touch-icon-precomposed" in rel -> touch.add(url)
                "icon" in rel -> icons.add(url)
            }
        }
        // Bound requests, keeping the conventional site favicon even if earlier links fail.
        val fallbacks = listOfNotNull(requested.resolve("/favicon.ico"), page.resolve("/favicon.ico"))
        return ((icons + touch).take(4) + fallbacks).distinct()
    }
}
