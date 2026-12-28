package com.neo.browser.data

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class HistoryPeriodFilter(val label: String, val englishLabel: String) {
    ALL("全部", "All"),
    LAST_HOUR("近 1 小时", "Last Hour"),
    TODAY("今天", "Today"),
    YESTERDAY("昨天", "Yesterday"),
    LAST_7_DAYS("近 7 天", "Last 7 Days"),
    EARLIER("更早", "Earlier");

    fun displayLabel(isEnglish: Boolean): String = if (isEnglish) englishLabel else label
}

data class HistorySectionGroup(
    val title: String,
    val items: List<HistoryItem>
)

object HistoryGroupingHelper {

    private val whitespace = Regex("\\s+")

    fun matchesKeywords(title: String, url: String, rawQuery: String): Boolean =
        matchesKeywords(title, url, rawQuery.trim().split(whitespace))

    private fun matchesKeywords(title: String, url: String, tokens: List<String>) = tokens.all { token ->
        title.contains(token, ignoreCase = true) || url.contains(token, ignoreCase = true)
    }

    fun matchesPeriod(visitedAt: Long, filter: HistoryPeriodFilter, nowMs: Long = System.currentTimeMillis()): Boolean {
        return matchesPeriod(visitedAt, filter, nowMs, computeDayBounds(nowMs))
    }

    private fun matchesPeriod(visitedAt: Long, filter: HistoryPeriodFilter, nowMs: Long, bounds: DayBounds): Boolean {
        return when (filter) {
            HistoryPeriodFilter.ALL -> true
            HistoryPeriodFilter.LAST_HOUR -> visitedAt in (nowMs - 60L * 60L * 1000L)..nowMs
            HistoryPeriodFilter.TODAY -> visitedAt in bounds.startOfToday..nowMs
            HistoryPeriodFilter.YESTERDAY -> visitedAt >= bounds.startOfYesterday && visitedAt < bounds.startOfToday
            HistoryPeriodFilter.LAST_7_DAYS -> visitedAt in bounds.startOf7Days..nowMs
            HistoryPeriodFilter.EARLIER -> visitedAt < bounds.startOf7Days
        }
    }

    fun classifySection(
        visitedAt: Long,
        nowMs: Long = System.currentTimeMillis(),
        isEnglish: Boolean = false
    ): String {
        val bounds = computeDayBounds(nowMs)
        val diffMs = nowMs - visitedAt
        if (diffMs < 60L * 60L * 1000L && visitedAt >= bounds.startOfToday) {
            return if (isEnglish) "Last Hour" else "最近 1 小时"
        }
        if (visitedAt >= bounds.startOfToday) {
            val cal = Calendar.getInstance().apply { timeInMillis = visitedAt }
            return when (cal.get(Calendar.HOUR_OF_DAY)) {
                in 0..5 -> if (isEnglish) "Today · Late Night" else "今天 · 凌晨"
                in 6..11 -> if (isEnglish) "Today · Morning" else "今天 · 上午"
                in 12..17 -> if (isEnglish) "Today · Afternoon" else "今天 · 下午"
                else -> if (isEnglish) "Today · Evening" else "今天 · 晚上"
            }
        }
        if (visitedAt >= bounds.startOfYesterday) return if (isEnglish) "Yesterday" else "昨天"
        if (visitedAt >= bounds.startOf7Days) return if (isEnglish) "Last 7 Days" else "最近 7 天"
        return if (isEnglish) "Earlier" else "更早"
    }

    fun formatCompactTime(visitedAt: Long, nowMs: Long = System.currentTimeMillis()): String {
        val bounds = computeDayBounds(nowMs)
        val pattern = if (visitedAt >= bounds.startOfToday) "HH:mm" else "MM-dd HH:mm"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(visitedAt))
    }

    fun groupAndFilter(
        history: List<HistoryItem>,
        rawQuery: String,
        periodFilter: HistoryPeriodFilter,
        nowMs: Long = System.currentTimeMillis(),
        isEnglish: Boolean = false,
        calendarDates: Boolean = false
    ): List<HistorySectionGroup> {
        val bounds = computeDayBounds(nowMs)
        val tokens = rawQuery.trim().split(whitespace)
        val filtered = history
            .asSequence()
            .filter { matchesPeriod(it.visitedAt, periodFilter, nowMs, bounds) }
            .filter { matchesKeywords(it.title, it.url, tokens) }
            .sortedByDescending { it.visitedAt }
            .toList()

        if (filtered.isEmpty()) return emptyList()

        val grouped = LinkedHashMap<String, MutableList<HistoryItem>>()
        val date = SimpleDateFormat(if (isEnglish) "MMM d, yyyy" else "yyyy年M月d日", if (isEnglish) Locale.ENGLISH else Locale.CHINA)
        for (item in filtered) {
            val section = when {
                !calendarDates -> classifySection(item.visitedAt, nowMs, isEnglish)
                item.visitedAt in bounds.startOfToday..nowMs -> if (isEnglish) "Today" else "今天"
                item.visitedAt in bounds.startOfYesterday until bounds.startOfToday -> if (isEnglish) "Yesterday" else "昨天"
                else -> date.format(Date(item.visitedAt))
            }
            grouped.getOrPut(section) { mutableListOf() }.add(item)
        }
        return grouped.entries.map { (title, list) -> HistorySectionGroup(title, list) }
    }

    private data class DayBounds(
        val startOfToday: Long,
        val startOfYesterday: Long,
        val startOf7Days: Long
    )

    private fun computeDayBounds(nowMs: Long): DayBounds {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startToday = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, -1)
        val startYesterday = cal.timeInMillis
        cal.timeInMillis = startToday
        cal.add(Calendar.DAY_OF_YEAR, -6)
        val start7Days = cal.timeInMillis
        return DayBounds(startToday, startYesterday, start7Days)
    }
}
