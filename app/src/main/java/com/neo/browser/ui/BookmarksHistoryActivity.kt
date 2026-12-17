package com.neo.browser.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.neo.browser.NeoApp
import com.neo.browser.databinding.ActivityBookmarksHistoryBinding
import com.neo.browser.databinding.ItemBookmarkHistoryBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class BookmarksHistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityBookmarksHistoryBinding
    private var currentTab = 0 // 0 = bookmarks, 1 = history
    private var query = ""
    private val adapter = RowAdapter()

    data class RowItem(
        val id: String,
        val title: String,
        val url: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityBookmarksHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.rvItems.layoutManager = LinearLayoutManager(this)
        binding.rvItems.adapter = adapter
        binding.swipeContentContainer.bindTabLayout(binding.tabLayout, binding.rvItems)

        currentTab = intent.getIntExtra("initial_tab", 0)
        binding.tabLayout.getTabAt(currentTab)?.select()
        updateClearVisibility()

        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                currentTab = tab.position
                updateClearVisibility()
                refreshList()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        binding.etFilter.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString()?.trim().orEmpty()
                refreshList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnClearHistory.setOnClickListener {
            val repo = (application as NeoApp).browserRepository
            MaterialAlertDialogBuilder(this)
                .setTitle("清空历史记录")
                .setItems(arrayOf("仅清除今天", "清除全部历史")) { _, which ->
                    repo.clearHistory(todayOnly = (which == 0))
                }
                .show()
        }

        val repo = (application as NeoApp).browserRepository
        lifecycleScope.launch {
            repo.bookmarks.collectLatest { if (currentTab == 0) refreshList() }
        }
        lifecycleScope.launch {
            repo.history.collectLatest { if (currentTab == 1) refreshList() }
        }
    }

    private fun updateClearVisibility() {
        binding.btnClearHistory.visibility = if (currentTab == 1) View.VISIBLE else View.GONE
    }

    private fun refreshList() {
        val repo = (application as NeoApp).browserRepository
        val rows = if (currentTab == 0) {
            repo.bookmarks.value
                .filter { query.isEmpty() || it.title.contains(query, true) || it.url.contains(query, true) }
                .map { RowItem(it.id, it.title, it.url) }
        } else {
            repo.history.value
                .filter { query.isEmpty() || it.title.contains(query, true) || it.url.contains(query, true) }
                .map { RowItem(it.id, it.title, it.url) }
        }
        adapter.submit(rows)
        binding.tvEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
    }

    private inner class RowAdapter : RecyclerView.Adapter<RowAdapter.VH>() {
        private var items: List<RowItem> = emptyList()

        fun submit(list: List<RowItem>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(val b: ItemBookmarkHistoryBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemBookmarkHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.b.tvItemTitle.text = item.title
            holder.b.tvItemUrl.text = item.url
            holder.b.root.setOnClickListener {
                setResult(RESULT_OK, Intent().putExtra("open_url", item.url))
                finish()
            }
            holder.b.btnItemDelete.setOnClickListener {
                val repo = (application as NeoApp).browserRepository
                if (currentTab == 0) repo.removeBookmark(item.id) else repo.removeHistoryItem(item.id)
            }
        }
    }
}
