package com.neo.browser.extensions

import com.neo.browser.download.DownloadCategory
import com.neo.browser.download.DownloadFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionUrlMatcherTest {

    @Test
    fun testAllUrlsAndWildcards() {
        assertTrue(ExtensionUrlMatcher.matchesPattern("https://www.baidu.com/s?wd=test", "<all_urls>"))
        assertFalse(ExtensionUrlMatcher.matchesPattern("neo://home", "<all_urls>"))
        assertTrue(ExtensionUrlMatcher.matchesPattern("https://m.bilibili.com/video/123", "*://*.bilibili.com/*"))
        assertTrue(ExtensionUrlMatcher.matchesPattern("https://bilibili.com/", "*://*.bilibili.com/*"))
        assertFalse(ExtensionUrlMatcher.matchesPattern("https://notbilibili.com/", "*://*.bilibili.com/*"))
    }

    @Test
    fun testExcludeAndGlobRules() {
        val rule = ContentScriptRule(
            matches = listOf("*://*.example.com/*"),
            excludeMatches = listOf("*://admin.example.com/*"),
            includeGlobs = listOf("*/article/*")
        )
        assertTrue(ExtensionUrlMatcher.matchesRule("https://blog.example.com/article/42", rule))
        assertFalse(ExtensionUrlMatcher.matchesRule("https://admin.example.com/article/42", rule))
        assertFalse(ExtensionUrlMatcher.matchesRule("https://blog.example.com/home", rule))
    }

    @Test
    fun testDnrRules() {
        val rule = DnrRule(
            id = 1,
            actionType = "block",
            urlFilter = "||doubleclick.net^",
            excludedRequestDomains = listOf("safe.example.com")
        )
        assertTrue(ExtensionUrlMatcher.matchesDnrRule("https://ad.doubleclick.net/pixel.js", rule))
        assertFalse(ExtensionUrlMatcher.matchesDnrRule("https://safe.example.com/ok.js", rule))
    }

    @Test
    fun testDownloadCategoryAndFormatting() {
        assertEquals(DownloadCategory.EXTENSION, DownloadCategory.classify("ublock.xpi", "application/octet-stream"))
        assertEquals(DownloadCategory.APK, DownloadCategory.classify("app-release.apk", "application/octet-stream"))
        assertEquals("1.50 MB", DownloadFormatter.formatBytes(1572864L))
        assertEquals("剩余 1分5秒", DownloadFormatter.formatEta(65L))
    }
}
