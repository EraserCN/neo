package com.neo.browser.browser

import com.neo.browser.data.BrowserSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkReaderEngineTest {

    @Test
    fun isWhitelisted_matchesExactAndSubdomains() {
        val whitelist = listOf("github.com", "news.ycombinator.com", "www.bilibili.com")
        assertTrue(DarkReaderEngine.isWhitelisted("https://github.com/EraserCN/neo", whitelist))
        assertTrue(DarkReaderEngine.isWhitelisted("https://gist.github.com/user", whitelist))
        assertTrue(DarkReaderEngine.isWhitelisted("https://bilibili.com/video/123", whitelist))
        assertTrue(DarkReaderEngine.isWhitelisted("https://www.bilibili.com", whitelist))
        assertFalse(DarkReaderEngine.isWhitelisted("https://mygithub.com", whitelist))
        assertFalse(DarkReaderEngine.isWhitelisted("https://zhihu.com", whitelist))
    }

    @Test
    fun settingsDefaults_preserveAdaptiveDarkMode() {
        val s = BrowserSettings()
        assertTrue(s.adaptiveDarkModeEnabled)
        assertFalse(s.forceDarkWeb)
        assertTrue(s.darkModeWhitelist.isEmpty())
    }
}
