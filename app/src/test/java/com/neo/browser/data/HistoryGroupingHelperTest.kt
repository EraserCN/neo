package com.neo.browser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class HistoryGroupingHelperTest {

    private fun millisAt(daysOffset: Int, hour: Int, minute: Int): Long {
        return Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 17, 14, 30, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, daysOffset)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
        }.timeInMillis
    }

    @Test
    fun matchesKeywords_supportsMultiTokenAndSearch() {
        assertTrue(HistoryGroupingHelper.matchesKeywords("Android Developer Guide", "https://developer.android.com/kotlin", "android kotlin"))
        assertFalse(HistoryGroupingHelper.matchesKeywords("Android Developer Guide", "https://developer.android.com/kotlin", "android ios"))
        assertTrue(HistoryGroupingHelper.matchesKeywords("Any", "https://example.com", "   "))
    }

    @Test
    fun classifySection_separatesTimePeriodsAccurately() {
        val now = millisAt(0, 14, 30)
        assertEquals("最近 1 小时", HistoryGroupingHelper.classifySection(millisAt(0, 14, 5), now))
        assertEquals("今天 · 下午", HistoryGroupingHelper.classifySection(millisAt(0, 12, 10), now))
        assertEquals("今天 · 上午", HistoryGroupingHelper.classifySection(millisAt(0, 9, 0), now))
        assertEquals("今天 · 凌晨", HistoryGroupingHelper.classifySection(millisAt(0, 2, 15), now))
        assertEquals("昨天", HistoryGroupingHelper.classifySection(millisAt(-1, 20, 0), now))
        assertEquals("最近 7 天", HistoryGroupingHelper.classifySection(millisAt(-4, 15, 0), now))
        assertEquals("更早", HistoryGroupingHelper.classifySection(millisAt(-12, 11, 0), now))
    }

    @Test
    fun groupAndFilter_combinesPeriodAndKeywordFilters() {
        val now = millisAt(0, 14, 30)
        val items = listOf(
            HistoryItem(id = "1", title = "Kotlin Docs", url = "https://kotlinlang.org", visitedAt = millisAt(0, 14, 10)),
            HistoryItem(id = "2", title = "Kotlin GitHub", url = "https://github.com/jetbrains/kotlin", visitedAt = millisAt(-1, 10, 0)),
            HistoryItem(id = "3", title = "News Portal", url = "https://news.example.com", visitedAt = millisAt(-1, 11, 0))
        )

        val allGroups = HistoryGroupingHelper.groupAndFilter(items, "kotlin", HistoryPeriodFilter.ALL, now)
        assertEquals(2, allGroups.size)
        assertEquals("最近 1 小时", allGroups[0].title)
        assertEquals("昨天", allGroups[1].title)

        val yesterdayOnly = HistoryGroupingHelper.groupAndFilter(items, "kotlin", HistoryPeriodFilter.YESTERDAY, now)
        assertEquals(1, yesterdayOnly.size)
        assertEquals("2", yesterdayOnly[0].items[0].id)
    }
}
