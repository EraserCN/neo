package com.neo.browser.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabLocationTest {
    private val page = "http://localhost/page"
    private val next = "http://localhost/next"
    private val location = TabLocation()

    @Test fun firstRequestLeavesHomeBeforeEitherEngineResponds() {
        for (gecko in listOf(true, false)) {
            location.home()
            assertTrue(location.isHome)
            location.request(page, restoring = false, keepVisibleDocument = gecko)
            assertFalse(location.isHome)
            assertTrue(location.awaitingFirstDocument)
            assertEquals(page, location.currentUrl)
            assertEquals(BrowserTab.HOME_URL, location.sessionUrl)

            location.started(next)
            assertFalse(location.isHome)
            assertEquals(next, location.currentUrl)
            assertEquals(BrowserTab.HOME_URL, location.sessionUrl)
            location.commit(next)
            assertFalse(location.awaitingFirstDocument)
            assertEquals(next, location.sessionUrl)
        }
    }

    @Test fun replacingOrCancellingAPendingRequestNeverSavesIt() {
        location.request(page, restoring = false, keepVisibleDocument = true)
        location.request(next, restoring = false, keepVisibleDocument = true)
        assertEquals(next, location.currentUrl)
        location.home()
        assertTrue(location.isHome)
        assertFalse(location.awaitingFirstDocument)
        assertEquals(BrowserTab.HOME_URL, location.sessionUrl)
    }

    @Test fun geckoKeepsExistingDocumentUntilTheResponseIsKnown() {
        location.commit(page)
        location.request(next, restoring = false, keepVisibleDocument = true)
        assertEquals(page, location.currentUrl)
        assertEquals(page, location.sessionUrl)
        assertFalse(location.awaitingFirstDocument)
        location.commit(next)
        assertEquals(next, location.currentUrl)
        assertEquals(next, location.sessionUrl)
    }

    @Test fun webViewProvisionalUrlDoesNotReplaceTheSavedDocument() {
        location.commit(page)
        location.request(next, restoring = false, keepVisibleDocument = false)
        assertEquals(next, location.currentUrl)
        assertEquals(page, location.sessionUrl)
    }

    @Test fun restoringASavedPageSkipsHomeAndPreservesTheSessionOnFailure() {
        location.request(page, restoring = true, keepVisibleDocument = true)
        assertFalse(location.isHome)
        assertEquals(page, location.currentUrl)
        assertEquals(page, location.sessionUrl)
        location.home(keepSavedPage = true)
        assertTrue(location.isHome)
        assertEquals(page, location.sessionUrl)
        location.home()
        assertEquals(BrowserTab.HOME_URL, location.sessionUrl)
    }
}
