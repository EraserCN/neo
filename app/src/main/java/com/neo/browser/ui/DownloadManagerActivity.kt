package com.neo.browser.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.download.DownloadCategory
import com.neo.browser.download.DownloadFormatter
import com.neo.browser.download.DownloadStatus
import com.neo.browser.download.DownloadTask
import com.neo.browser.download.ManagedDownloads
import com.neo.browser.extensions.XpiInstaller
import com.neo.browser.databinding.ActivityDownloadManagerBinding
import com.neo.browser.databinding.ItemDownloadTaskBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DownloadManagerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDownloadManagerBinding
    private var selectedTab = 0 // 0=all, 1=active, 2=completed
    private var selectedCategory = DownloadCategory.ALL
    private val adapter = DownloadAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeAccentHelper.applyEngineAccentTheme(this)
        enableEdgeToEdge()
        binding = ActivityDownloadManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        val addItem = binding.toolbar.menu.add(0, 1, 0, "新建下载")
        addItem.setIcon(R.drawable.ic_add)
        addItem.setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == 1) {
                promptManualDownload()
                true
            } else false
        }

        binding.rvDownloads.layoutManager = LinearLayoutManager(this)
        binding.rvDownloads.itemAnimator = null
        binding.rvDownloads.adapter = adapter
        binding.swipeContentContainer.bindTabLayout(binding.tabLayout, binding.rvDownloads)

        setupCategoryChips()

        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                selectedTab = tab.position
                refreshList((application as NeoApp).downloadEngine.tasks.value)
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })

        val app = application as NeoApp
        binding.btnPauseAll.setOnClickListener { app.downloadEngine.pauseAll() }
        binding.btnResumeAll.setOnClickListener { app.downloadEngine.resumeAll() }
        binding.btnClearCompleted.setOnClickListener { app.downloadRepository.clearCompleted() }

        lifecycleScope.launch {
            app.downloadEngine.tasks.collectLatest { list ->
                refreshList(list)
            }
        }
        lifecycleScope.launch {
            app.browserRepository.settings.collectLatest { s ->
                val m = s.matrixThemeEnabled
                MatrixThemeManager.applySubActivityTheme(binding.root, m, binding.toolbar)
                for (i in 0 until binding.chipGroupCategory.childCount) {
                    val chip = binding.chipGroupCategory.getChildAt(i) as? Chip ?: continue
                    MatrixThemeManager.styleChip(chip, m)
                }
            }
        }
    }

    private fun setupCategoryChips() {
        val matrix = (application as NeoApp).browserRepository.settings.value.matrixThemeEnabled
        DownloadCategory.entries.forEach { cat ->
            val chip = Chip(this).apply {
                text = cat.label
                isCheckable = true
                isChecked = (cat == DownloadCategory.ALL)
                MatrixThemeManager.styleChip(this, matrix)
                setOnClickListener {
                    selectedCategory = cat
                    refreshList((application as NeoApp).downloadEngine.tasks.value)
                }
            }
            binding.chipGroupCategory.addView(chip)
        }
    }

    private fun refreshList(all: List<DownloadTask>) {
        val filtered = all.filter { task ->
            val tabOk = when (selectedTab) {
                1 -> task.status != DownloadStatus.COMPLETED
                2 -> task.status == DownloadStatus.COMPLETED
                else -> true
            }
            val catOk = (selectedCategory == DownloadCategory.ALL || task.category == selectedCategory)
            tabOk && catOk
        }
        adapter.submit(filtered)
        binding.tvEmptyDownloads.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE

        val activeCount = all.count { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED }
        val totalSpeed = all.filter { it.status == DownloadStatus.RUNNING }.sumOf { it.speedBytesPerSec }
        binding.tvDlSummary.text = if (activeCount > 0) {
            "进行中 $activeCount 个 · 总速度 ${DownloadFormatter.formatSpeed(totalSpeed)}"
        } else {
            "共 ${filtered.size} 个任务"
        }
    }

    private fun promptManualDownload() {
        val input = EditText(this).apply {
            hint = "输入 http:// 或 https:// 下载链接"
            setPadding(48, 32, 48, 32)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("新建下载任务")
            .setView(input)
            .setPositiveButton("探测并下载") { _, _ ->
                val url = input.text.toString().trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    Toast.makeText(this, "请输入有效的 http/https 链接", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val app = application as NeoApp
                lifecycleScope.launch {
                    val probe = withContext(Dispatchers.IO) {
                        app.downloadEngine.probeUrl(url, null, null, null, null, null)
                    }
                    app.downloadEngine.enqueueDownload(
                        url = url,
                        fileName = probe.fileName,
                        mimeType = probe.mimeType,
                        totalBytes = probe.contentLength,
                        supportsRange = probe.supportsRange,
                        threadCount = app.browserRepository.settings.value.defaultDownloadThreads,
                        cookies = null,
                        userAgent = null,
                        referer = null
                    )
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openDownloadedFile(task: DownloadTask) {
        val uri = resolveTaskUri(task)
        if (uri == null) {
            Toast.makeText(this, "找不到本地文件，可能已被移动或删除", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, task.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "打开文件"))
        } catch (_: Exception) {
            Toast.makeText(this, "没有找到可打开此类型文件的应用", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareDownloadedFile(task: DownloadTask) {
        val uri = resolveTaskUri(task) ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = task.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "分享文件"))
    }

    private fun installXpiFromTask(task: DownloadTask) {
        val uri = resolveTaskUri(task)
        if (uri == null) {
            Toast.makeText(this, "无法读取插件文件", Toast.LENGTH_SHORT).show()
            return
        }
        val app = application as NeoApp
        lifecycleScope.launch {
            try {
                val name = XpiInstaller.install(app, uri)
                Toast.makeText(
                    this@DownloadManagerActivity,
                    "已安装到 ${app.activeEngineType.displayName} · $name",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this@DownloadManagerActivity,
                    "安装失败: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun resolveTaskUri(task: DownloadTask): Uri? {
        task.contentUriString?.let { str ->
            val u = Uri.parse(str)
            if (u.scheme == "content") return u
            if (u.scheme == "file" && u.path != null) {
                val f = File(u.path!!)
                if (f.exists()) {
                    return FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
                }
            }
        }
        return null
    }

    private fun showDetailsDialog(task: DownloadTask) {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        val msg = buildString {
            append("文件名: ${task.fileName}\n")
            append("状态: ${task.status}\n")
            append("大小: ${DownloadFormatter.formatBytes(task.totalBytes)}\n")
            if (!task.isLocalFile) append("线程: ${task.threadCount} 线程 (${if (task.supportsRange) "支持断点续传" else "单流"})\n")
            append("位置: ${task.localPath ?: if (task.managed != null) "应用内管理" else "下载目录"}\n")
            append("创建时间: ${df.format(Date(task.createdAt))}\n")
            task.errorMessage?.let { append("错误: $it\n") }
            if (task.url.isNotBlank()) append("\n链接:\n${task.url}")
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("下载详情")
            .setMessage(msg)
            .setPositiveButton("确定", null)
            .show()
    }

    private inner class DownloadAdapter : RecyclerView.Adapter<DownloadAdapter.VH>() {
        private var items: List<DownloadTask> = emptyList()

        fun submit(list: List<DownloadTask>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(val b: ItemDownloadTaskBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(ItemDownloadTaskBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val t = items[position]
            val b = holder.b
            b.tvDlFileName.text = t.fileName
            b.tvDlTypeBadge.text = when (t.category) {
                DownloadCategory.APK -> "APK"
                DownloadCategory.EXTENSION -> "XPI"
                DownloadCategory.IMAGE -> "IMG"
                DownloadCategory.MEDIA -> "AV"
                DownloadCategory.ARCHIVE -> "ZIP"
                DownloadCategory.DOCUMENT -> "DOC"
                else -> "FILE"
            }

            val sizeText = if (t.totalBytes > 0) {
                "${DownloadFormatter.formatBytes(t.downloadedBytes)} / ${DownloadFormatter.formatBytes(t.totalBytes)}"
            } else {
                DownloadFormatter.formatBytes(t.downloadedBytes)
            }

            val dp = resources.displayMetrics.density
            b.root.setPadding((14 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt())

            b.tvDlStatusMeta.visibility = if (t.status == DownloadStatus.COMPLETED && t.managed == null) View.GONE else View.VISIBLE
            b.tvDlStatusMeta.text = if (t.installingExtension) "正在安装扩展" else when (t.status) {
                DownloadStatus.RUNNING -> "$sizeText · ${DownloadFormatter.formatSpeed(t.speedBytesPerSec)} · ${DownloadFormatter.formatEta(t.etaSeconds)} (${t.threadCount}线程)"
                DownloadStatus.QUEUED -> "等待中..."
                DownloadStatus.PAUSED -> "已暂停 · $sizeText${t.errorMessage?.let { " · $it" } ?: ""}"
                DownloadStatus.COMPLETED -> when (t.managed?.kind) {
                    ManagedDownloads.XPI -> "已安装到 ${com.neo.browser.engine.EngineType.fromId(t.managed.payload).displayName} · 管理扩展"
                    null -> ""
                    else -> "更新包已就绪 · 点击安装"
                }
                DownloadStatus.FAILED -> "失败: ${t.errorMessage ?: "未知错误"}"
            }

            b.pbDlProgress.visibility = if (t.status == DownloadStatus.COMPLETED) View.GONE else View.VISIBLE
            b.pbDlProgress.isIndeterminate = (t.status == DownloadStatus.RUNNING && t.totalBytes <= 0)
            b.pbDlProgress.progress = t.progressPercent

            when (t.status) {
                DownloadStatus.RUNNING, DownloadStatus.QUEUED -> {
                    b.btnDlAction.visibility = if (t.installingExtension) View.GONE else View.VISIBLE
                    b.btnDlAction.setImageResource(R.drawable.ic_pause)
                    b.btnDlAction.setOnClickListener {
                        (application as NeoApp).downloadEngine.pauseTask(t.id)
                    }
                }
                DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                    b.btnDlAction.visibility = View.VISIBLE
                    b.btnDlAction.setImageResource(R.drawable.ic_play)
                    b.btnDlAction.setOnClickListener {
                        (application as NeoApp).downloadEngine.startTask(t.id)
                    }
                }
                DownloadStatus.COMPLETED -> {
                    b.btnDlAction.visibility = View.GONE
                }
            }

            // 紧凑模式：隐藏底部按钮条，点击整行直接打开文件，更多操作收进右侧三个点
            b.layoutDlActionChips.visibility = View.GONE
            b.root.setOnClickListener {
                if (t.installingExtension) return@setOnClickListener
                when (t.status) {
                    DownloadStatus.COMPLETED -> {
                        if (t.managed != null) {
                            ManagedDownloads.open(this@DownloadManagerActivity, t)
                        } else if (t.category == DownloadCategory.EXTENSION) {
                            installXpiFromTask(t)
                        } else {
                            openDownloadedFile(t)
                        }
                    }
                    DownloadStatus.RUNNING, DownloadStatus.QUEUED ->
                        (application as NeoApp).downloadEngine.pauseTask(t.id)
                    DownloadStatus.PAUSED, DownloadStatus.FAILED ->
                        (application as NeoApp).downloadEngine.startTask(t.id)
                }
            }

            b.btnDlMore.setOnClickListener { anchor ->
                val pop = PopupMenu(this@DownloadManagerActivity, anchor)
                if (t.status == DownloadStatus.COMPLETED && t.managed != null) {
                    pop.menu.add(0, 8, 0, if (t.managed.kind == ManagedDownloads.XPI) "管理扩展" else "安装更新")
                } else if (t.status == DownloadStatus.COMPLETED) {
                    pop.menu.add(0, 1, 0, "打开文件")
                    if (t.category == DownloadCategory.EXTENSION) {
                        pop.menu.add(0, 7, 1, "安装扩展")
                    }
                    pop.menu.add(0, 2, 2, "分享文件")
                }
                if (t.url.isNotBlank()) pop.menu.add(0, 3, 3, "复制下载链接")
                pop.menu.add(0, 4, 4, "任务详情")
                if (!t.installingExtension) pop.menu.add(0, 5, 5, "仅删除记录")
                if (t.managed?.kind != ManagedDownloads.XPI) pop.menu.add(0, 6, 6, "删除记录与本地文件")
                pop.setOnMenuItemClickListener { item ->
                    val engine = (application as NeoApp).downloadEngine
                    when (item.itemId) {
                        1 -> openDownloadedFile(t)
                        2 -> shareDownloadedFile(t)
                        3 -> {
                            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("url", t.url))
                            Toast.makeText(this@DownloadManagerActivity, "已复制下载链接", Toast.LENGTH_SHORT).show()
                        }
                        4 -> showDetailsDialog(t)
                        5 -> engine.deleteTask(t.id, deleteLocalFile = false)
                        6 -> engine.deleteTask(t.id, deleteLocalFile = true)
                        7 -> installXpiFromTask(t)
                        8 -> ManagedDownloads.open(this@DownloadManagerActivity, t)
                    }
                    true
                }
                pop.show()
            }
        }
    }
}
