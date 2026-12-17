package com.neo.browser.data

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class HistoryPeriodFilter(val label: String) {
    ALL("全部"),
    LAST_HOUR("1小时内"),
    TODAY("今天"),
    YESTERDAY("昨天"),
    LAST_7_DAYS("近7天"),
    EARLIER("更早")
}

data class HistorySectionGroup(
    val title: String,
    val items: List<HistoryItem>
)

object HistoryGroupingHelper {

    fun matchesKeywords(title: String, url: String, rawQuery: String): Boolean {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return true
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return true
        return tokens.all { token ->
            title.contains(token, ignoreCase = true) || url.contains(token, ignoreCase = true)
        }
    }

    fun matchesPeriod(visitedAt: Long, filter: HistoryPeriodFilter, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (filter == HistoryPeriodFilter.ALL) return true
        val bounds = computeDayBounds(nowMs)
        return when (filter) {
            HistoryPeriodFilter.ALL -> true
            HistoryPeriodFilter.LAST_HOUR -> (nowMs - visitedAt) in Long.MIN_VALUE until (60L * 60L * 1000L)
            HistoryPeriodFilter.TODAY -> visitedAt >= bounds.startOfToday
            HistoryPeriodFilter.YESTERDAY -> visitedAt >= bounds.startOfYesterday && visitedAt < bounds.startOfToday
            HistoryPeriodFilter.LAST_7_DAYS -> visitedAt >= bounds.startOf7Days && visitedAt < bounds.startOfYesterday
            HistoryPeriodFilter.EARLIER -> visitedAt < bounds.startOf7Days
        }
    }

    fun classifySection(visitedAt: Long, nowMs: Long = System.currentTimeMillis()): String {
        val bounds = computeDayBounds(nowMs)
        val diffMs = nowMs - visitedAt
        if (diffMs < 60L * 60L * 1000L && visitedAt >= bounds.startOfToday) {
            return "最近 1 小时"
        }
        if (visitedAt >= bounds.startOfToday) {
            val cal = Calendar.getInstance().apply { timeInMillis = visitedAt }
            return when (cal.get(Calendar.HOUR_OF_DAY)) {
                in 0..5 -> "今天 · 凌晨"
                in 6..11 -> "今天 · 上午"
                in 12..17 -> "今天 · 下午"
                else -> "今天 · 晚上"
            }
        }
        if (visitedAt >= bounds.startOfYesterday) return "昨天"
        if (visitedAt >= bounds.startOf7Days) return "最近 7 天"
        return "更早"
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
        nowMs: Long = System.currentTimeMillis()
    ): List<HistorySectionGroup> {
        val filtered = history
            .asSequence()
            .filter { matchesPeriod(it.visitedAt, periodFilter, nowMs) }
            .filter { matchesKeywords(it.title, it.url, rawQuery) }
            .sortedByDescending { it.visitedAt }
            .toList()

        if (filtered.isEmpty()) return emptyList()

        val grouped = LinkedHashMap<String, MutableList<HistoryItem>>()
        for (item in filtered) {
            val section = classifySection(item.visitedAt, nowMs)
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
