package com.neo.browser.browser

import android.webkit.WebSettings
import com.neo.browser.data.UserAgentPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewTabSurfaceTest {

    @Test
    fun isDesktopUserAgent_disablesPinchZoomForAllMobilePresets() {
        assertFalse(WebViewTabSurface.isDesktopUserAgent(null))
        assertFalse(WebViewTabSurface.isDesktopUserAgent(""))
        assertFalse(WebViewTabSurface.isDesktopUserAgent(UserAgentPreset.ANDROID.userAgent))
        assertFalse(WebViewTabSurface.isDesktopUserAgent(UserAgentPreset.IPHONE.userAgent))
        assertFalse(WebViewTabSurface.isDesktopUserAgent(UserAgentPreset.FIREFOX_ANDROID.userAgent))
    }

    @Test
    fun isDesktopUserAgent_enablesPinchZoomForDesktopPreset() {
        assertTrue(WebViewTabSurface.isDesktopUserAgent(UserAgentPreset.DESKTOP.userAgent))
        assertTrue(
            WebViewTabSurface.isDesktopUserAgent(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            )
        )
    }

    @Test
    fun resolveCacheMode_matchesNetworkAndIncognitoState() {
        assertEquals(WebSettings.LOAD_NO_CACHE, WebViewTabSurface.resolveCacheMode(isIncognito = true, isOnline = true))
        assertEquals(WebSettings.LOAD_NO_CACHE, WebViewTabSurface.resolveCacheMode(isIncognito = true, isOnline = false))
        assertEquals(WebSettings.LOAD_DEFAULT, WebViewTabSurface.resolveCacheMode(isIncognito = false, isOnline = true))
        assertEquals(WebSettings.LOAD_CACHE_ELSE_NETWORK, WebViewTabSurface.resolveCacheMode(isIncognito = false, isOnline = false))
    }
}
