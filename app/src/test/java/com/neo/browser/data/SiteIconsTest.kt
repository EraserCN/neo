package com.neo.browser.data

import com.google.gson.Gson
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SiteIconsTest {
    @Test fun followsThePageAndItsBaseInsteadOfGuessingTheSiteRoot() {
        val page = "https://one.test:8443/docs/page".toHttpUrl()
        val head = """
            <base href='../static/'>
            <link rel='shortcut ICON' href=logo.ico>
            <link rel=icon href="/other.png?v=1&amp;size=64">
            <link href="//cdn.test/touch.png" rel="apple-touch-icon">
            <link rel=icon href=logo.ico>
        """
        assertEquals(
            listOf("https://one.test:8443/static/logo.ico", "https://one.test:8443/other.png?v=1&size=64",
                "https://cdn.test/touch.png", "https://one.test:8443/favicon.ico"),
            SiteIcons.candidates(page, head).map { it.toString() }
        )
    }

    @Test fun usesTheOriginalSiteAsFallbackAfterRedirects() {
        val original = "https://one.test/".toHttpUrl()
        val final = "https://two.test/path/page.html".toHttpUrl()
        val head = """
            <link rel=mask-icon href=mask.svg>
            <link rel=icon href="data:,">
            <link rel=stylesheet data-rel=icon href=main.css>
            <link rel=icon href='actual.png'>
        """
        assertEquals(
            listOf("https://two.test/path/actual.png", "https://one.test/favicon.ico", "https://two.test/favicon.ico"),
            SiteIcons.candidates(final, head, original).map { it.toString() }
        )
    }

    @Test fun oldBadgesNeverOverrideTheWebsiteUrl() {
        val old = """{"id":"1","title":"Site","url":"https://one.test","badgeText":"Fake","colorHex":"#fff"}"""
        val item = Gson().fromJson(old, SpeedDialItem::class.java)
        assertEquals(SpeedDialItem("1", "Site", "https://one.test"), item)
        assertFalse(Gson().toJson(item).contains("Fake"))
    }

    @Test fun preservesHostCacheAndSeparatesCustomPorts() {
        assertEquals("one.test", SiteIcons.key("https://ONE.test/page".toHttpUrl()))
        assertEquals("one.test-8443", SiteIcons.key("https://one.test:8443/page".toHttpUrl()))
    }
}
