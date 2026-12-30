package com.neo.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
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
import com.neo.browser.data.LocaleHelper
import com.neo.browser.databinding.ActivityBookmarksHistoryBinding
import com.neo.browser.databinding.ItemHistoryCompactBinding
import com.neo.browser.databinding.ItemHistorySectionBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

class BookmarksHistoryActivity : AppCompatActivity() {
    private lateinit var binding: ActivityBookmarksHistoryBinding
    private val app get() = application as NeoApp
    private val repo get() = app.browserRepository
    private val isEnglish get() = LocaleHelper.isEnglish(this)
    private var history = true
    private var query = ""
    private var selectedPeriod = HistoryPeriodFilter.ALL
    private val adapter = RowAdapter()
    private val matrix get() = repo.settings.value.matrixThemeEnabled
    private val primary get() = if (matrix) MatrixThemeManager.TEXT_PRIMARY else getColor(R.color.neo_on_surface)
    private val muted get() = if (matrix) MatrixThemeManager.TEXT_SECONDARY else getColor(R.color.neo_on_surface_muted)

    private sealed interface Row {
        data class Section(val title: String, val count: Int) : Row
        data class Page(val id: String, val title: String, val url: String, val time: String? = null) : Row
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeAccentHelper.applyEngineAccentTheme(this)
        enableEdgeToEdge()
        binding = ActivityBookmarksHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)
        binding.btnBack.setOnClickListener { finish() }
        binding.rvItems.layoutManager = LinearLayoutManager(this)
        binding.rvItems.adapter = adapter
        binding.swipeContentContainer.bindTabLayout(binding.tabLayout, binding.rvItems)

        selectedPeriod = HistoryPeriodFilter.entries.firstOrNull { it.name == savedInstanceState?.getString("period") }
            ?: HistoryPeriodFilter.ALL
        setupPeriodChips()
        val tab = savedInstanceState?.getInt("tab") ?: intent.getIntExtra("initial_tab", 0)
        history = tab != 1
        binding.tabLayout.getTabAt(if (history) 0 else 1)?.select()
        updateTabControls()
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                history = tab.position == 0
                updateTabControls()
                refreshList(scrollToTop = true)
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) = binding.rvItems.scrollToPosition(0)
        })

        val clearSearch = onBackPressedDispatcher.addCallback(this, enabled = false) { resetSearch() }
        binding.etFilter.doAfterTextChanged {
            query = it?.toString()?.trim().orEmpty()
            clearSearch.isEnabled = !it.isNullOrEmpty()
            binding.btnClearQuery.isVisible = clearSearch.isEnabled
            refreshList(scrollToTop = true)
        }
        binding.etFilter.setOnEditorActionListener { _, _, _ ->
            hideKeyboard()
            true
        }
        binding.btnClearQuery.setOnClickListener { binding.etFilter.text.clear() }
        binding.btnReset.setOnClickListener {
            if (history) {
                binding.chipGroupPeriods.getChildAt(0).performClick()
                binding.scrollHistoryPeriods.scrollTo(0, 0)
            }
            resetSearch()
        }
        binding.btnClearHistory.setOnClickListener { chooseClearRange() }
        lifecycleScope.launch {
            repo.settings.collectLatest {
                MatrixThemeManager.applySubActivityTheme(binding.root, matrix)
                binding.etFilter.setTextColor(primary)
                binding.etFilter.setHintTextColor(muted)
                val tint = ColorStateList.valueOf(muted)
                binding.ivFilterSearch.imageTintList = tint
                binding.btnClearQuery.imageTintList = tint
                binding.btnClearHistory.imageTintList = tint
                binding.ivEmpty.imageTintList = tint
                binding.btnBack.imageTintList = ColorStateList.valueOf(primary)
                binding.btnReset.setTextColor(ThemeAccentHelper.resolveAccentColor(this@BookmarksHistoryActivity))
                MatrixThemeManager.applySegmentedTabLayoutTheme(binding.tabLayout, matrix)
                // Keep the selected segment independent of the active browser engine's accent.
                binding.tabLayout.setSelectedTabIndicatorColor(android.graphics.Color.TRANSPARENT)
                refreshList()
            }
        }
        lifecycleScope.launch { repo.bookmarks.collectLatest { if (!history) refreshList() } }
        lifecycleScope.launch { repo.history.collectLatest { if (history) refreshList() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("tab", binding.tabLayout.selectedTabPosition)
        outState.putString("period", selectedPeriod.name)
        super.onSaveInstanceState(outState)
    }

    private fun hideKeyboard() {
        binding.etFilter.clearFocus()
        WindowCompat.getInsetsController(window, binding.root).hide(WindowInsetsCompat.Type.ime())
    }

    private fun resetSearch() {
        binding.etFilter.text.clear()
        hideKeyboard()
    }

    private fun chooseClearRange() {
        val options = intArrayOf(
            R.string.library_15_minutes, R.string.library_1_hour, R.string.library_3_hours,
            R.string.library_today, R.string.library_clear_all
        ).map { getString(it) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.library_clear_history)
            .setItems(options) { _, which ->
                MaterialAlertDialogBuilder(this)
                    .setTitle(getString(R.string.library_clear_confirm, options[which]))
                    .setMessage(R.string.library_clear_note)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete_item) { _, _ ->
                        when (which) {
                            3 -> repo.clearHistory(todayOnly = true)
                            4 -> repo.clearHistory()
                            else -> repo.clearHistory(sinceMs = System.currentTimeMillis() -
                                longArrayOf(15, 60, 180)[which] * 60_000L)
                        }
                    }
                    .show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun setupPeriodChips() {
        val density = resources.displayMetrics.density
        HistoryPeriodFilter.entries.forEach { period ->
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = period.displayLabel(isEnglish)
                isCheckable = true
                isCheckedIconVisible = false
                chipMinHeight = 32f * density
                setEnsureMinTouchTargetSize(true)
                textSize = 13f
                chipStartPadding = 6f * density
                chipEndPadding = 6f * density
                setOnClickListener {
                    selectedPeriod = period
                    refreshList(scrollToTop = true)
                }
            }
            binding.chipGroupPeriods.addView(chip)
            if (selectedPeriod == period) chip.isChecked = true
        }
    }

    private fun updateTabControls() {
        binding.btnClearHistory.visibility = if (history) View.VISIBLE else View.INVISIBLE
        binding.scrollHistoryPeriods.isVisible = history
        binding.etFilter.setHint(if (history) R.string.library_search_history else R.string.library_search_bookmarks)
    }

    private fun refreshList(scrollToTop: Boolean = false) {
        val rows = if (!history) {
            repo.bookmarks.value.filter { HistoryGroupingHelper.matchesKeywords(it.title, it.url, query) }
                .map { Row.Page(it.id, it.title, it.url) }
        } else {
            val clock = android.text.format.DateFormat.getTimeFormat(this)
            val groups = HistoryGroupingHelper.groupAndFilter(
                repo.history.value, query, selectedPeriod, isEnglish = isEnglish, calendarDates = true
            )
            buildList<Row> {
                groups.forEach { group ->
                    add(Row.Section(group.title, group.items.size))
                    group.items.forEach { add(Row.Page(it.id, it.title, it.url, clock.format(Date(it.visitedAt)))) }
                }
            }
        }
        adapter.submit(rows)
        if (scrollToTop) binding.rvItems.scrollToPosition(0)
        binding.btnClearHistory.isEnabled = repo.history.value.isNotEmpty()
        binding.btnClearHistory.alpha = if (binding.btnClearHistory.isEnabled) 1f else 0.4f
        binding.emptyState.isVisible = rows.isEmpty()
        if (rows.isNotEmpty()) return
        val filtering = query.isNotEmpty() || history && selectedPeriod != HistoryPeriodFilter.ALL
        binding.btnReset.isVisible = filtering
        binding.ivEmpty.setImageResource(when {
            filtering -> R.drawable.ic_search
            history -> R.drawable.ic_history
            else -> R.drawable.ic_bookmark
        })
        binding.tvEmpty.setText(when {
            filtering -> R.string.library_no_results
            history -> R.string.library_history_empty
            else -> R.string.library_bookmarks_empty
        })
    }

    private fun open(page: Row.Page, newTab: Boolean = false) {
        setResult(RESULT_OK, Intent().putExtra("open_url", page.url).putExtra("open_in_new_tab", newTab))
        finish()
    }

    private fun showActions(page: Row.Page) {
        val options = arrayOf(getString(R.string.ctx_open_new_tab), getString(R.string.ctx_copy_link), getString(R.string.delete_item))
        MaterialAlertDialogBuilder(this)
            .setTitle(page.title.ifBlank { page.url })
            .setItems(options) { _, which ->
                when (which) {
                    0 -> open(page, newTab = true)
                    1 -> {
                        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("URL", page.url))
                        if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(this, R.string.library_copied, Toast.LENGTH_SHORT).show()
                    }
                    2 -> MaterialAlertDialogBuilder(this)
                        .setTitle(if (page.time == null) R.string.library_ask_delete_bookmark else R.string.library_ask_delete_history)
                        .setMessage(page.url)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.delete_item) { _, _ ->
                            if (page.time == null) repo.removeBookmark(page.id) else repo.removeHistoryItem(page.id)
                        }.show()
                }
            }
            .show()
    }

    private inner class RowAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var rows: List<Row> = emptyList()

        fun submit(list: List<Row>) {
            rows = list
            notifyDataSetChanged()
        }

        inner class SectionVH(val b: ItemHistorySectionBinding) : RecyclerView.ViewHolder(b.root)
        inner class PageVH(val b: ItemHistoryCompactBinding) : RecyclerView.ViewHolder(b.root) {
            var iconJob: Job? = null
        }

        override fun getItemViewType(position: Int) = if (rows[position] is Row.Section) 0 else 1
        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) SectionVH(ItemHistorySectionBinding.inflate(inflater, parent, false))
                else PageVH(ItemHistoryCompactBinding.inflate(inflater, parent, false))
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            (holder as? PageVH)?.iconJob?.cancel()
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Section -> {
                    val h = (holder as SectionVH).b
                    h.tvSectionTitle.text = row.title
                    h.tvSectionTitle.setTextColor(if (matrix) MatrixThemeManager.ACCENT_CYAN else primary)
                    h.tvSectionCount.text = getString(R.string.library_count, row.count)
                    h.tvSectionCount.setTextColor(muted)
                }
                is Row.Page -> bindPage(holder as PageVH, row)
            }
        }

        private fun bindPage(holder: PageVH, page: Row.Page) {
            val h = holder.b
            val uri = Uri.parse(page.url)
            val host = uri.host?.let { if (uri.port == -1) it else "$it:${uri.port}" } ?: uri.scheme.orEmpty()
            val path = uri.encodedPath.orEmpty().removeSuffix("/")
            val fallback = page.title.isBlank() || page.title == page.url
            h.tvItemTitle.text = if (fallback) host else page.title
            h.tvItemUrl.text = if (fallback) path.ifBlank { "/" } else host + path
            h.tvItemTime.isVisible = page.time != null
            h.tvItemTime.text = page.time
            h.tvItemTitle.setTextColor(primary)
            h.tvItemUrl.setTextColor(muted)
            h.tvItemTime.setTextColor(muted)
            h.btnMore.imageTintList = ColorStateList.valueOf(muted)
            h.root.setOnClickListener { open(page) }
            h.root.setOnLongClickListener {
                showActions(page)
                true
            }
            h.btnMore.setOnClickListener { showActions(page) }

            h.ivSite.backgroundTintList = ColorStateList.valueOf(if (matrix) MatrixThemeManager.BG_CARD else getColor(R.color.neo_surface_card))
            h.ivSite.clearColorFilter()
            h.ivSite.setImageResource(if (page.time == null) R.drawable.ic_bookmark else R.drawable.ic_history)
            h.ivSite.imageTintList = ColorStateList.valueOf(muted)
            holder.iconJob?.cancel()
            // History must never contact visited sites to refresh their icons.
            holder.iconJob = lifecycleScope.launch {
                val bookmark = page.time == null
                val icon = if (bookmark) {
                    app.faviconManager.fetchFavicon(page.url)
                } else {
                    withContext(Dispatchers.IO) { app.faviconManager.getCachedFavicon(page.url) }
                } ?: return@launch
                h.ivSite.imageTintList = null
                h.ivSite.colorFilter = if (bookmark && HomeIconStyle(repo.settings.value).tinted) {
                    MatrixThemeManager.siteIconFilter
                } else null
                h.ivSite.setImageBitmap(icon)
            }
        }
    }
}
