package com.neo.browser.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TabCardLabelTest {
    private val url = "https://news.example.test/section/article?ref=home#intro"
    private val fallback = "新标签页"

    @Test fun aRealTitleAppearsAlone() {
        assertEquals("今日新闻", tabCardLabel(" 今日新闻 ", url, fallback))
        assertEquals("Reading list", tabCardLabel("Reading list", "", fallback))
    }

    @Test fun missingAndPlaceholderTitlesShowOnlyTheHost() {
        for (title in listOf("", "  ", "about:blank", url, " $url ")) {
            assertEquals("news.example.test", tabCardLabel(title, url, fallback))
        }
    }

    @Test fun preservesNonDefaultPortsAndIpv6Brackets() {
        assertEquals("example.test", tabCardLabel("", "http://example.test:80/path", fallback))
        assertEquals("example.test", tabCardLabel("", "https://example.test:443/", fallback))
        assertEquals("example.test:8080", tabCardLabel("", "http://example.test:8080/", fallback))
        assertEquals("[::1]:8443", tabCardLabel("", "https://[::1]:8443/path", fallback))
    }

    @Test fun handlesInternalPagesAndMissingAddresses() {
        assertEquals("about:home", tabCardLabel("", "about:home", fallback))
        assertEquals(fallback, tabCardLabel("", "", fallback))
    }
}
