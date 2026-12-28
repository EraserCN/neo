package com.neo.browser.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabNavigationTest {
    private val nav = TabNavigation()

    @Test fun backgroundLinkReturnsToItsSourceEvenAfterOtherTabsWereSelected() {
        nav.open(1, false)
        nav.select(1)
        nav.open(2, false, openerId = 1)
        nav.open(3, false)
        nav.select(3)
        nav.select(2)
        assertEquals(1, nav.openerOf(2))
        assertEquals(1, nav.close(2))
        assertNull(nav.openerOf(2))
    }

    @Test fun intermediateCloseReconnectsAllChildrenAndPreservesNestedLinks() {
        nav.open(1, false)
        nav.open(2, false, openerId = 1)
        nav.open(3, false, openerId = 2)
        nav.open(4, false, openerId = 2)
        nav.open(5, false, openerId = 3)
        nav.select(5)
        nav.close(2)
        assertEquals(1, nav.openerOf(3))
        assertEquals(1, nav.openerOf(4))
        assertEquals(3, nav.close(5))
        assertEquals(1, nav.close(3))
        nav.close(1)
        assertNull(nav.openerOf(4))
        assertNull(nav.close(4))
    }

    @Test fun manualSelectionUsesVisitOrderAndIgnoresBackgroundCloses() {
        for (id in 1..5) nav.open(id, false)
        listOf(1, 4, 2, 4, 1, 3).forEach(nav::select)
        nav.close(1)
        assertNull(nav.openerOf(3))
        assertEquals(4, nav.close(3))
        assertEquals(2, nav.close(4))
        nav.select(2)
        nav.open(6, false)
        nav.select(6)
        assertEquals(2, nav.close(6))
    }

    @Test fun restoredTabsHaveNoImplicitParentAndFallBackToAdjacentTab() {
        for (id in 1..4) nav.open(id, false)
        nav.select(2)
        assertNull(nav.openerOf(2))
        assertEquals(3, nav.close(2))
        assertEquals(3, nav.close(4))
    }

    @Test fun privacyBoundariesApplyToLinksHistoryAndFallbacks() {
        nav.open(1, false)
        nav.open(2, true, openerId = 1)
        nav.open(3, false, openerId = 2)
        nav.open(4, true)
        listOf(1, 2, 3, 4).forEach(nav::select)
        assertNull(nav.openerOf(2))
        assertNull(nav.openerOf(3))
        assertEquals(2, nav.close(4))
        assertNull(nav.close(2))
        nav.open(5, true)
        nav.select(5)
        assertEquals(1, nav.close(3))
        assertNull(nav.close(1))
    }

    @Test fun staleOrRepeatedEventsCannotCreateCyclesOrSurviveReset() {
        nav.open(1, false, openerId = 1)
        nav.open(2, false, openerId = 1)
        nav.open(1, false, openerId = 2)
        assertNull(nav.openerOf(1))
        assertEquals(1, nav.close(2))
        nav.select(2)
        assertNull(nav.close(2))
        nav.select(1)
        nav.clear()
        nav.open(2, false, openerId = 1)
        assertNull(nav.openerOf(2))
        assertNull(nav.close(2))
    }
}
