package com.neo.browser.browser

import com.neo.browser.data.TabSessionStore

/**
 * Use live tab IDs only to compute the saved position. A private, new or loading tab must
 * not reset the selection to the first page, even when several tabs share a URL.
 */
internal class TabSessionSnapshot {
    private var lastRegularId: Int? = null

    fun capture(
        regularTabs: List<Pair<Int, String>>,
        activeId: Int?,
        downloads: Set<String>
    ): TabSessionStore.Session {
        val pages = regularTabs.filter { NavigationTargets.restorable(it.second, downloads) }
        val selected = pages.indexOfFirst { it.first == activeId }.takeIf { it >= 0 }
            ?: pages.indexOfFirst { it.first == lastRegularId }.coerceAtLeast(0)
        lastRegularId = pages.getOrNull(selected)?.first
        return TabSessionStore.Session(pages.map { it.second }, selected)
    }
}
