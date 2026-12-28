package com.neo.browser.browser

/** In-memory tab relationships, independent of each engine's page history. */
internal class TabNavigation {
    private class Tab(val incognito: Boolean, var openerId: Int?)

    private val tabs = linkedMapOf<Int, Tab>()
    private val visited = linkedSetOf<Int>()

    /** Only a newly opened link has an opener. Restoring or selecting tabs never creates one. */
    fun open(id: Int, incognito: Boolean, openerId: Int? = null) {
        // Edges always point to an older, still-open tab. Never reparent a live ID.
        if (id in tabs) return
        val parent = openerId?.takeIf { tabs[it]?.incognito == incognito }
        tabs[id] = Tab(incognito, parent)
    }

    fun select(id: Int) {
        if (id !in tabs) return
        visited.remove(id)
        visited.add(id)
    }

    fun openerOf(id: Int): Int? = tabs[id]?.openerId

    /**
     * Call for every close. Use the suggested replacement only when closing the active tab.
     * A null result means no tabs remain in this browsing mode.
     */
    fun close(id: Int): Int? {
        val closing = tabs[id] ?: return null
        var previous: Int? = null
        var next: Int? = null
        var passed = false
        for ((otherId, other) in tabs) {
            if (other.openerId == id) other.openerId = closing.openerId
            if (other.incognito != closing.incognito) continue
            if (otherId == id) passed = true
            else if (!passed) previous = otherId
            else if (next == null) next = otherId
        }
        tabs.remove(id)
        visited.remove(id)
        // When restoring a session, adjacent tabs may never have been selected.
        return closing.openerId
            ?: visited.lastOrNull { tabs[it]?.incognito == closing.incognito }
            ?: next ?: previous
    }

    fun clear() {
        tabs.clear()
        visited.clear()
    }
}
