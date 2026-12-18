package com.neo.browser.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.data.HistoryGroupingHelper
import com.neo.browser.data.HistoryPeriodFilter
import com.neo.browser.databinding.ActivityBookmarksHistoryBinding
import com.neo.browser.databinding.ItemBookmarkHistoryBinding
import com.neo.browser.databinding.ItemHistoryCompactBinding
import com.neo.browser.databinding.ItemHistorySectionBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class BookmarksHistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBookmarksHistoryBinding
    private var currentTab = 0 // 0 = history, 1 = bookmarks
    private var query = ""
    private var selectedPeriod = HistoryPeriodFilter.ALL
    private var matrixEnabled = false
    private val adapter = RowAdapter()

    sealed class ListRow {
        data class SectionHeader(val title: String, val count: Int) : ListRow()
        data class BookmarkRow(val id: String, val title: String, val url: String) : ListRow()
        data class HistoryRow(
            val id: String,
            val title: String,
            val url: String,
            val timeText: String
        ) : ListRow()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeAccentHelper.applyEngineAccentTheme(this)
        enableEdgeToEdge()
        binding = ActivityBookmarksHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.rvItems.layoutManager = LinearLayoutManager(this)
        binding.rvItems.adapter = adapter
        binding.swipeContentContainer.bindTabLayout(binding.tabLayout, binding.rvItems)

        setupPeriodChips()

        currentTab = intent.getIntExtra("initial_tab", 0)
        binding.tabLayout.getTabAt(currentTab)?.select()
        updateTabControls()

        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = tab.position
                updateTabControls()
                refreshList()
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        binding.etFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString()?.trim().orEmpty()
                binding.btnClearQuery.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                refreshList()
            }

            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnClearQuery.setOnClickListener {
            binding.etFilter.setText("")
        }

        binding.btnClearHistory.setOnClickListener {
            val repo = (application as NeoApp).browserRepository
            val options = arrayOf(
                "最近 15 分钟（含 Cookies）",
                "最近 1 小时（含 Cookies）",
                "最近 3 小时（含 Cookies）",
                "仅清除今天（含 Cookies）",
                "清除全部历史（含 Cookies）"
            )
            MaterialAlertDialogBuilder(this)
                .setTitle("清空历史记录")
                .setItems(options) { _, which ->
                    val now = System.currentTimeMillis()
                    when (which) {
                        0 -> repo.clearHistory(sinceMs = now - 15L * 60 * 1000)
                        1 -> repo.clearHistory(sinceMs = now - 60L * 60 * 1000)
                        2 -> repo.clearHistory(sinceMs = now - 3L * 60 * 60 * 1000)
                        3 -> repo.clearHistory(todayOnly = true)
                        else -> repo.clearHistory(todayOnly = false)
                    }
                    android.webkit.CookieManager.getInstance().apply {
                        removeAllCookies(null)
                        flush()
                    }
                }
                .show()
        }

        val repo = (application as NeoApp).browserRepository
        lifecycleScope.launch {
            repo.settings.collectLatest { settings ->
                matrixEnabled = settings.matrixThemeEnabled
                MatrixThemeManager.applySubActivityTheme(binding.root, matrixEnabled, binding.toolbar)
                applyThemeColors()
                refreshList()
            }
        }
        lifecycleScope.launch {
            repo.bookmarks.collectLatest { if (currentTab == 1) refreshList() }
        }
        lifecycleScope.launch {
            repo.history.collectLatest { if (currentTab == 0) refreshList() }
        }
    }

    private fun setupPeriodChips() {
        val d = resources.displayMetrics.density
        HistoryPeriodFilter.entries.forEach { period ->
            val chip = Chip(this).apply {
                text = period.label
                isCheckable = true
                isChecked = (period == HistoryPeriodFilter.ALL)
                chipMinHeight = 30f * d
                minHeight = (30f * d).toInt()
                textSize = 11.5f
                chipStartPadding = 8f * d
                chipEndPadding = 8f * d
                setEnsureMinTouchTargetSize(false)
                setOnClickListener {
                    selectedPeriod = period
                    refreshList()
                }
            }
            binding.chipGroupPeriods.addView(chip)
        }
    }

    private fun applyThemeColors() {
        val tintColor = if (matrixEnabled) MatrixThemeManager.ACCENT_CYAN
        else ContextCompat.getColor(this, R.color.neo_on_surface_muted)
        binding.ivFilterSearch.imageTintList = ColorStateList.valueOf(tintColor)
        binding.btnClearQuery.imageTintList = ColorStateList.valueOf(tintColor)
        binding.etFilter.setTextColor(
            if (matrixEnabled) MatrixThemeManager.TEXT_PRIMARY
            else ContextCompat.getColor(this, R.color.neo_on_surface)
        )
        binding.etFilter.setHintTextColor(
            if (matrixEnabled) MatrixThemeManager.TEXT_SECONDARY
            else ContextCompat.getColor(this, R.color.neo_on_surface_muted)
        )
        if (matrixEnabled) {
            MatrixThemeManager.applyCardColors(binding.searchBoxContainer, true, R.drawable.bg_card, cornerDp = 16f)
        } else {
            binding.searchBoxContainer.setBackgroundResource(R.drawable.bg_card)
        }
        MatrixThemeManager.applySegmentedTabLayoutTheme(binding.tabLayout, matrixEnabled)
        for (i in 0 until binding.chipGroupPeriods.childCount) {
            val chip = binding.chipGroupPeriods.getChildAt(i) as? Chip ?: continue
            MatrixThemeManager.styleChip(chip, matrixEnabled)
        }
    }

    private fun updateTabControls() {
        val isHistory = (currentTab == 0)
        binding.btnClearHistory.visibility = if (isHistory) View.VISIBLE else View.GONE
        binding.scrollHistoryPeriods.visibility = if (isHistory) View.VISIBLE else View.GONE
        binding.etFilter.hint = if (isHistory) "搜索历史关键词、标题或网址..." else "搜索书签标题或网址..."
    }

    private fun refreshList() {
        val repo = (application as NeoApp).browserRepository
        val rows: List<ListRow> = if (currentTab == 1) {
            repo.bookmarks.value
                .filter { HistoryGroupingHelper.matchesKeywords(it.title, it.url, query) }
                .map { ListRow.BookmarkRow(it.id, it.title, it.url) }
        } else {
            val nowMs = System.currentTimeMillis()
            val groups = HistoryGroupingHelper.groupAndFilter(
                history = repo.history.value,
                rawQuery = query,
                periodFilter = selectedPeriod,
                nowMs = nowMs
            )
            buildList {
                groups.forEach { group ->
                    add(ListRow.SectionHeader(group.title, group.items.size))
                    group.items.forEach { item ->
                        add(
                            ListRow.HistoryRow(
                                id = item.id,
                                title = item.title,
                                url = item.url,
                                timeText = HistoryGroupingHelper.formatCompactTime(item.visitedAt, nowMs)
                            )
                        )
                    }
                }
            }
        }

        adapter.submit(rows)
        binding.tvEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        binding.tvEmpty.text = when {
            rows.isNotEmpty() -> ""
            query.isNotEmpty() -> "未找到包含「$query」的记录"
            currentTab == 0 && selectedPeriod != HistoryPeriodFilter.ALL -> "${selectedPeriod.label}暂无历史记录"
            else -> "暂无记录"
        }
    }

    private inner class RowAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var items: List<ListRow> = emptyList()

        fun submit(list: List<ListRow>) {
            items = list
            notifyDataSetChanged()
        }

        inner class SectionVH(val b: ItemHistorySectionBinding) : RecyclerView.ViewHolder(b.root)
        inner class BookmarkVH(val b: ItemBookmarkHistoryBinding) : RecyclerView.ViewHolder(b.root)
        inner class HistoryCompactVH(val b: ItemHistoryCompactBinding) : RecyclerView.ViewHolder(b.root)

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is ListRow.SectionHeader -> 0
            is ListRow.BookmarkRow -> 1
            is ListRow.HistoryRow -> 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                0 -> SectionVH(ItemHistorySectionBinding.inflate(inflater, parent, false))
                1 -> BookmarkVH(ItemBookmarkHistoryBinding.inflate(inflater, parent, false))
                else -> HistoryCompactVH(ItemHistoryCompactBinding.inflate(inflater, parent, false))
            }
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val ctx = holder.itemView.context
            when (val row = items[position]) {
                is ListRow.SectionHeader -> {
                    val h = (holder as SectionVH).b
                    h.tvSectionTitle.text = row.title
                    h.tvSectionCount.text = "${row.count} 条"
                    h.tvSectionTitle.setTextColor(
                        if (matrixEnabled) MatrixThemeManager.ACCENT_CYAN
                        else ContextCompat.getColor(ctx, R.color.neo_primary)
                    )
                    h.tvSectionCount.setTextColor(
                        if (matrixEnabled) MatrixThemeManager.TEXT_SECONDARY
                        else ContextCompat.getColor(ctx, R.color.neo_on_surface_muted)
                    )
                }

                is ListRow.BookmarkRow -> {
                    val h = (holder as BookmarkVH).b
                    h.tvItemTitle.text = row.title
                    h.tvItemUrl.text = row.url
                    applyRowTheme(h.root, rowCornerDp = 18f)
                    h.tvItemTitle.setTextColor(
                        if (matrixEnabled) MatrixThemeManager.TEXT_PRIMARY
                        else ContextCompat.getColor(ctx, R.color.neo_on_surface)
                    )
                    h.tvItemUrl.setTextColor(
                        if (matrixEnabled) MatrixThemeManager.TEXT_SECONDARY
                        else ContextCompat.getColor(ctx, R.color.neo_on_surface_muted)
                    )
                    h.btnItemDelete.imageTintList = ColorStateList.valueOf(
                        if (matrixEnabled) MatrixThemeManager.TEXT_SECONDARY
                        else ContextCompat.getColor(ctx, R.color.neo_on_surface_muted)
                    )
                    h.root.setOnClickListener {
                        setResult(RESULT_OK, Intent().putExtra("open_url", row.url))
                        finish()
                    }
                    h.btnItemDelete.setOnClickListener {
                        (application as NeoApp).browserRepository.removeBookmark(row.id)
                    }
                }

                is ListRow.HistoryRow -> {
                    val h = (holder as HistoryCompactVH).b
                    h.tvItemTitle.text = row.title
                    h.tvItemUrl.text = row.url
                    h.tvItemTime.text = row.timeText
                    applyRowTheme(h.root, rowCornerDp = 12f)
                    val primaryText = if (matrixEnabled) MatrixThemeManager.TEXT_PRIMARY
                    else ContextCompat.getColor(ctx, R.color.neo_on_surface)
                    val mutedText = if (matrixEnabled) MatrixThemeManager.TEXT_SECONDARY
                    else ContextCompat.getColor(ctx, R.color.neo_on_surface_muted)
                    h.tvItemTitle.setTextColor(primaryText)
                    h.tvItemUrl.setTextColor(mutedText)
                    h.tvItemTime.setTextColor(
                        if (matrixEnabled) MatrixThemeManager.ACCENT_CYAN else mutedText
                    )
                    h.btnItemDelete.imageTintList = ColorStateList.valueOf(mutedText)
                    h.root.setOnClickListener {
                        setResult(RESULT_OK, Intent().putExtra("open_url", row.url))
                        finish()
                    }
                    h.btnItemDelete.setOnClickListener {
                        (application as NeoApp).browserRepository.removeHistoryItem(row.id)
                    }
                }
            }
        }

        private fun applyRowTheme(card: View, rowCornerDp: Float) {
            if (matrixEnabled) {
                MatrixThemeManager.applyCardColors(card, true, R.drawable.bg_card, cornerDp = rowCornerDp)
            } else {
                card.backgroundTintList = null
                card.setBackgroundResource(R.drawable.bg_card)
            }
        }
    }
}
