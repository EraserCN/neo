package com.neo.browser.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBlockerTest {
    private val domains = setOf("scholar.google.com", "shop.test", "metrics.example")

    @Test fun searchResultsAndRedirectsAreDocumentsEvenOnListedHosts() {
        for (host in listOf("scholar.google.com", "www.shop.test", "www.googleadservices.com")) {
            assertFalse(AdBlocker.shouldBlock(host, "/pagead/path", "www.google.com", true, domains))
        }
    }

    @Test fun mixedUseDomainsCanLoadTheirOwnResources() {
        assertFalse(AdBlocker.shouldBlock("cdn.shop.test", "/app.js", "www.shop.test", false, domains))
        assertFalse(AdBlocker.shouldBlock("SHOP.TEST.", "/api", "shop.test", false, domains))
        assertFalse(AdBlocker.shouldBlock("scholar.google.com", "/search", "scholar.google.com", false, domains))
    }

    @Test fun adHostsAndThirdPartyResourcesAreStillFiltered() {
        assertTrue(AdBlocker.shouldBlock("pagead2.googlesyndication.com", "/ad.js", "shop.test", false, domains))
        assertTrue(AdBlocker.shouldBlock("ads.metrics.example", "/a", "shop.test", false, domains))
        assertTrue(AdBlocker.shouldBlock("shop.test", "/pagead/ad.js", "shop.test", false, domains))
        assertTrue(AdBlocker.shouldBlock("shop.test", "/api", "notshop.test", false, domains))
        assertFalse(AdBlocker.shouldBlock("notshop.test", "/app.js", "shop.test", false, domains))
    }
}
