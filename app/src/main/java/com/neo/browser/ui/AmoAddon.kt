package com.neo.browser.ui

import com.google.gson.JsonParser
import com.neo.browser.extensions.InstalledExtension
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The store lists a version of an add-on. Its name and download URL can change. */
internal data class AmoAddon(val guid: String, val version: String, val name: String, val xpiUrl: String) {
    fun matches(extension: InstalledExtension): Boolean {
        // WebView's filesystem ID normalizes characters such as '@' and '{'. Use the
        // manifest's original Gecko ID, including for XPI files imported from disk.
        if (extension.id == guid || extension.sourceUrl?.substringBefore('?') == xpiUrl.substringBefore('?')) return true
        val manifest = runCatching { JsonParser.parseString(extension.rawManifestJson).asJsonObject }.getOrNull()
            ?: return false
        return listOf("browser_specific_settings", "applications").any { field ->
            runCatching { manifest.getAsJsonObject(field)?.getAsJsonObject("gecko")?.get("id")?.asString }
                .getOrNull() == guid
        }
    }

    /** Offer an update only when the store has a newer numeric version. Never suggest a downgrade. */
    fun shouldOffer(installedVersion: String?): Boolean {
        if (installedVersion == null) return true
        if (installedVersion == version) return false
        val local = installedVersion.split('.').map { it.toLongOrNull() ?: return false }
        val remote = version.split('.').map { it.toLongOrNull() ?: return false }
        for (i in 0 until maxOf(local.size, remote.size)) {
            val diff = remote.getOrElse(i) { 0L }.compareTo(local.getOrElse(i) { 0L })
            if (diff != 0) return diff > 0
        }
        return false
    }

    companion object {
        private val page = Regex("""/(?:[A-Za-z0-9-]+/)?(?:firefox|android)/addon/([a-zA-Z0-9_-]+)/?""")

        fun slug(url: String): String? {
            val parsed = url.toHttpUrlOrNull() ?: return null
            if (!parsed.isHttps || parsed.host != "addons.mozilla.org") return null
            return page.matchEntire(parsed.encodedPath)?.groupValues?.get(1)
        }

        fun parse(body: String, slug: String): AmoAddon? {
            val root = JsonParser.parseString(body).asJsonObject
            val current = root.getAsJsonObject("current_version") ?: return null
            val guid = root.get("guid")?.asString?.takeIf { it.isNotBlank() } ?: return null
            val version = current.get("version")?.asString?.takeIf { it.isNotBlank() } ?: return null
            val url = current.getAsJsonObject("file")?.get("url")?.asString ?: return null
            if (url.toHttpUrlOrNull()?.isHttps != true) return null
            val names = root.get("name")
            val name = when {
                names?.isJsonPrimitive == true -> names.asString
                names?.isJsonObject == true -> with(names.asJsonObject) {
                    get("zh-CN")?.asString ?: get("en-US")?.asString ?: entrySet().firstOrNull()?.value?.asString
                }
                else -> null
            }
            return AmoAddon(guid, version, name ?: slug, url)
        }
    }
}
