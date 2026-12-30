package com.neo.browser.browser

import androidx.appcompat.app.AppCompatDelegate
import com.neo.browser.browser.DarkReaderEngine.DarkWebMode
import com.neo.browser.data.BrowserSettings
import org.junit.Assert.assertEquals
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

    @Test fun matrixForcesDarkExceptForWhitelistedPagesAndHonorsAdaptiveOff() {
        for (night in listOf(true, false)) for (manual in listOf(true, false)) {
            val settings = BrowserSettings(
                matrixThemeEnabled = true, adaptiveDarkModeEnabled = true,
                darkModeWhitelist = listOf("www.example.com"), forceDarkWeb = manual
            )
            assertEquals(AppCompatDelegate.MODE_NIGHT_YES, DarkReaderEngine.nightMode(settings))
            for (url in listOf(null, "neo://home", "about:blank", "moz-extension://addon/page",
                "https://example.com", "https://docs.example.com/books")
            ) {
                assertEquals(DarkWebMode.OFF, DarkReaderEngine.resolveWebMode(settings, url, night))
            }
            val other = "https://notexample.com"
            assertEquals(DarkWebMode.MATRIX_GREEN, DarkReaderEngine.resolveWebMode(settings, other, night))
            val light = settings.togglePageDark()
            assertTrue(light.matrixThemeEnabled)
            assertFalse(light.adaptiveDarkModeEnabled)
            assertEquals(manual, light.forceDarkWeb)
            assertEquals(AppCompatDelegate.MODE_NIGHT_NO, DarkReaderEngine.nightMode(light))
            assertEquals(DarkWebMode.OFF, DarkReaderEngine.resolveWebMode(light, other, night))
            assertEquals(settings, light.togglePageDark())
        }
    }

    @Test fun ordinaryModeFollowsSystemUnlessManuallyOverridden() {
        val page = "https://example.com"
        val ordinary = BrowserSettings()
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, DarkReaderEngine.nightMode(ordinary))
        assertEquals(DarkWebMode.OFF, DarkReaderEngine.resolveWebMode(ordinary, page, false))
        assertEquals(DarkWebMode.STANDARD, DarkReaderEngine.resolveWebMode(ordinary, page, true))
        val light = ordinary.copy(adaptiveDarkModeEnabled = false)
        assertEquals(DarkWebMode.OFF, DarkReaderEngine.resolveWebMode(light, page, true))
        val forced = light.togglePageDark()
        assertTrue(forced.forceDarkWeb)
        assertFalse(forced.adaptiveDarkModeEnabled)
        assertEquals(DarkWebMode.STANDARD, DarkReaderEngine.resolveWebMode(forced, page, false))
    }
}
