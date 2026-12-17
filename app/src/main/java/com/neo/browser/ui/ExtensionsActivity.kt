package com.neo.browser.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.databinding.ActivityExtensionsBinding
import com.neo.browser.databinding.ItemExtensionBinding
import com.neo.browser.extensions.ExtensionSource
import com.neo.browser.extensions.InstalledExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ExtensionsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityExtensionsBinding
    private val adapter = ExtAdapter()

    private val pickXpiLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val app = application as NeoApp
        lifecycleScope.launch {
            try {
                val gecko = app.geckoRuntime
                if (gecko != null) {
                    // Gecko 引擎：安装到 GeckoView 原生扩展控制器
                    val tmpFile = withContext(Dispatchers.IO) {
                        val out = File(cacheDir, "xpi_${System.currentTimeMillis()}.xpi")
                        contentResolver.openInputStream(uri)?.use { input ->
                            out.outputStream().use { output -> input.copyTo(output) }
                        } ?: throw IllegalStateException("无法读取所选文件")
                        out
                    }
                    gecko.installXpiFile(tmpFile) { ok, msg ->
                        tmpFile.delete()
                        runOnUiThread {
                            Toast.makeText(
                                this@ExtensionsActivity,
                                if (ok) "已安装 Firefox 扩展 (Gecko): ${msg ?: ""}" else "安装失败: ${msg ?: "未知错误"}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                } else {
                    val ext = withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)?.use { stream ->
                            app.extensionManager.installXpiStream(stream, ExtensionSource.LOCAL_XPI, uri.toString())
                        } ?: throw IllegalStateException("无法读取所选文件")
                    }
                    Toast.makeText(
                        this@ExtensionsActivity,
                        "已安装 Firefox 扩展: ${ext.name} v${ext.version}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                MaterialAlertDialogBuilder(this@ExtensionsActivity)
                    .setTitle("插件安装失败")
                    .setMessage(e.message ?: "请确认所选文件是有效的 Firefox .xpi 扩展包")
                    .setPositiveButton("确定", null)
                    .show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeAccentHelper.applyEngineAccentTheme(this)
        enableEdgeToEdge()
        binding = ActivityExtensionsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.rvExtensions.layoutManager = LinearLayoutManager(this)
        binding.rvExtensions.adapter = adapter

        binding.btnImportXpi.setOnClickListener {
            pickXpiLauncher.launch(arrayOf("*/*"))
        }

        binding.btnOpenAmoStore.setOnClickListener {
            setResult(
                RESULT_OK,
                Intent().putExtra("open_url", "https://addons.mozilla.org/zh-CN/android/")
            )
            finish()
        }

        val app = application as NeoApp
        val manager = app.extensionManager
        lifecycleScope.launch {
            app.browserRepository.settings.collectLatest { s ->
                MatrixThemeManager.applySubActivityTheme(binding.root, s.matrixThemeEnabled, binding.toolbar)
            }
        }
        lifecycleScope.launch {
            manager.extensions.collectLatest { list ->
                adapter.submit(list)
                binding.tvEmptyExtensions.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun showLogsDialog(ext: InstalledExtension) {
        val manager = (application as NeoApp).extensionManager
        val logs = manager.getLogs(ext.id)
        val body = if (logs.isEmpty()) {
            "暂无运行日志。\n\nManifest 版本: MV${ext.manifestVersion}\n权限: ${ext.permissions.joinToString(", ").ifEmpty { "无" }}\n内容脚本数: ${ext.contentScripts.size}"
        } else {
            logs.joinToString("\n") { "[${it.level}/${it.source}] ${it.message}" }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("${ext.name} · 诊断与日志")
            .setMessage(body)
            .setPositiveButton("关闭", null)
            .setNeutralButton("清空日志") { _, _ -> manager.clearLogs(ext.id) }
            .show()
    }

    private inner class ExtAdapter : RecyclerView.Adapter<ExtAdapter.VH>() {
        private var items: List<InstalledExtension> = emptyList()

        fun submit(list: List<InstalledExtension>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(val b: ItemExtensionBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(ItemExtensionBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ext = items[position]
            val b = holder.b
            val manager = (application as NeoApp).extensionManager

            b.tvExtName.text = ext.name
            b.tvExtMeta.text = "v${ext.version} · MV${ext.manifestVersion} · ${if (ext.source == ExtensionSource.BUILTIN) "内置精选" else "已安装"}"
            b.tvExtDesc.text = ext.description.ifBlank { "无描述信息" }

            val iconFile = manager.getExtensionIconFile(ext)
            if (iconFile != null) {
                val bmp = BitmapFactory.decodeFile(iconFile.absolutePath)
                if (bmp != null) {
                    b.ivExtIcon.setImageBitmap(bmp)
                } else {
                    b.ivExtIcon.setImageResource(R.drawable.ic_extension)
                }
            } else {
                b.ivExtIcon.setImageResource(R.drawable.ic_extension)
            }

            b.switchExtEnabled.setOnCheckedChangeListener(null)
            b.switchExtEnabled.isChecked = ext.enabled
            b.switchExtEnabled.setOnCheckedChangeListener { _, checked ->
                manager.setExtensionEnabled(ext.id, checked)
            }

            val hasPopup = !ext.action?.defaultPopup.isNullOrBlank()
            b.btnExtPopup.visibility = if (hasPopup || ext.action != null) View.VISIBLE else View.GONE
            b.btnExtPopup.isEnabled = ext.enabled
            b.btnExtPopup.setOnClickListener {
                val activeTab = manager.tabHost?.getTabSnapshots()?.firstOrNull { it.active }
                ExtensionPopupDialog.showPopup(
                    this@ExtensionsActivity,
                    manager,
                    ext,
                    activeTab
                ) { optExt ->
                    optExt.optionsPage?.let { page ->
                        setResult(RESULT_OK, Intent().putExtra("open_url", optExt.resolveVirtualUrl(page)))
                        finish()
                    }
                }
            }

            b.btnExtOptions.visibility = if (!ext.optionsPage.isNullOrBlank()) View.VISIBLE else View.GONE
            b.btnExtOptions.setOnClickListener {
                ext.optionsPage?.let { page ->
                    setResult(RESULT_OK, Intent().putExtra("open_url", ext.resolveVirtualUrl(page)))
                    finish()
                }
            }

            b.btnExtLogs.setOnClickListener { showLogsDialog(ext) }

            b.btnExtUninstall.setOnClickListener {
                MaterialAlertDialogBuilder(this@ExtensionsActivity)
                    .setTitle("卸载扩展")
                    .setMessage("确定卸载「${ext.name}」吗？")
                    .setPositiveButton("卸载") { _, _ ->
                        manager.uninstallExtension(ext.id)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }
}
