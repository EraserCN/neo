package com.neo.browser.browser

import org.junit.Assert.*
import org.junit.Test

class NavigationTargetsTest {
    @Test fun xpiDetectionUsesPathAndResponseType() {
        assertTrue(NavigationTargets.remoteXpi("https://example.test/a.XPI?q=1#test"))
        assertTrue(NavigationTargets.remoteXpi("http://localhost/file", "Application/X-Xpinstall; charset=UTF-8"))
        assertFalse(NavigationTargets.remoteXpi("https://example.test/?next=a.xpi"))
        assertFalse(NavigationTargets.remoteXpi("https://example.test/#a.xpi"))
        assertFalse(NavigationTargets.remoteXpi("content://test/a.xpi", "application/x-xpinstall"))
    }

    @Test fun restoreSkipsAttachmentsAndExtensionPagesButPreservesDuplicateTabs() {
        val page = "http://localhost/page"
        val file = "http://localhost/file"
        val urls = listOf("$page.xpi", page, file, "moz-extension://x/index.html", page,
            "https://test.neo-ext.local/start", "blob:$page", BrowserTab.HOME_URL, "$file?view=1")
        assertEquals(listOf(1, 4, 8), NavigationTargets.restoreIndexes(urls, setOf(file)))
    }
}
