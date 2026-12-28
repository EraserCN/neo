package com.neo.browser.ui

import com.neo.browser.extensions.InstalledExtension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmoAddonTest {
    private val page = "https://addons.mozilla.org/zh-CN/android/addon/darkreader/"
    private val response = """{
        "guid":"addon@darkreader.org",
        "name":{"en-US":"Dark Reader","zh-CN":"暗色阅读"},
        "current_version":{"version":"4.9.138","file":{"url":"https://addons.mozilla.org/file/example.xpi"}}
    }"""

    @Test fun detailPageKeepsItsIdentityAcrossQueryAndFragmentChanges() {
        assertEquals("darkreader", AmoAddon.slug("$page?src=home#about"))
        assertEquals("darkreader", AmoAddon.slug("https://addons.mozilla.org/firefox/addon/darkreader"))
        assertNull(AmoAddon.slug("https://example.test/?url=$page"))
        assertNull(AmoAddon.slug("${page}reviews/"))
        assertNull(AmoAddon.slug("https://addons.mozilla.org/zh-CN/android/"))
    }

    @Test fun avoidsReinstallingSameVersionOrDowngradingNewerInstall() {
        val addon = requireNotNull(AmoAddon.parse(response, "darkreader"))
        assertEquals("暗色阅读", addon.name)
        assertEquals("addon@darkreader.org", addon.guid)
        assertTrue(addon.shouldOffer(null))
        assertTrue(addon.shouldOffer("4.9.90"))
        assertFalse(addon.shouldOffer("4.9.138"))
        assertFalse(addon.shouldOffer("4.9.138.0"))
        assertFalse(addon.shouldOffer("4.10"))
    }

    @Test fun disabledWebViewInstallMatchesOriginalManifestGuidEvenIfImportedOffline() {
        val addon = requireNotNull(AmoAddon.parse(response, "darkreader"))
        val extension = InstalledExtension(
            id = "addon_darkreader.org", name = "Dark Reader", version = "4.9.138",
            installDir = "/test", enabled = false,
            rawManifestJson = """{"browser_specific_settings":{"gecko":{"id":"addon@darkreader.org"}}}"""
        )
        assertTrue(addon.matches(extension))
        assertFalse(addon.matches(extension.copy(rawManifestJson = "{}")))
    }
}
