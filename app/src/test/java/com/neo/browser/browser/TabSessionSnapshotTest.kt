package com.neo.browser.browser

import com.neo.browser.data.TabSessionStore.Session
import org.junit.Assert.assertEquals
import org.junit.Test

class TabSessionSnapshotTest {
    private val pages = (1..33).map { it to "http://localhost/page/$it" }
    private val snapshot = TabSessionSnapshot()

    @Test fun preservesAll33PagesAndChangesOnlyTheSelection() {
        val urls = pages.map { it.second }
        assertEquals(Session(urls, 32), snapshot.capture(pages, 33, emptySet()))
        assertEquals(Session(urls, 31), snapshot.capture(pages, 32, emptySet()))
    }

    @Test fun provisionalOrPrivateSelectionKeepsTheLastRegularPageById() {
        val tabs = pages + (34 to pages.last().second)
        assertEquals(33, snapshot.capture(tabs, 34, emptySet()).active)
        val loading = tabs.drop(1) + (35 to BrowserTab.HOME_URL)
        val current = snapshot.capture(loading, 35, emptySet())
        // The second copy stays selected even after removing the first tab.
        assertEquals(32, current.active)
        assertEquals(33, current.urls.size)
        assertEquals(current, snapshot.capture(loading, 36, emptySet()))
        assertEquals(33, snapshot.capture(loading.dropLast(1) + (35 to "http://localhost/next"), 35, emptySet()).active)
    }

    @Test fun filtersDownloadsAndResetsAfterAllRegularPagesClose() {
        val url = "http://localhost/normal"
        val tabs = listOf(1 to "http://localhost/x.xpi", 2 to url, 3 to "http://localhost/file")
        assertEquals(Session(listOf(url), 0), snapshot.capture(tabs, 2, setOf(tabs.last().second)))
        assertEquals(Session(), snapshot.capture(listOf(4 to BrowserTab.HOME_URL), 4, emptySet()))
        assertEquals(0, snapshot.capture(pages, null, emptySet()).active)
    }
}
