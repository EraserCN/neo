package com.neo.browser.ui

import android.content.Intent
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.neo.browser.NeoApp
import com.neo.browser.data.SearchEngine
import com.neo.browser.data.UserAgentPreset
import com.neo.browser.databinding.ActivitySettingsBinding
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val repo = (application as NeoApp).browserRepository

        lifecycleScope.launch {
            repo.settings.collectLatest { s ->
                binding.tvSearchEngineValue.text = SearchEngine.fromId(s.searchEngineId).displayName
                binding.tvUserAgentValue.text = UserAgentPreset.fromId(s.userAgentPresetId).displayName
                binding.swAdBlock.isChecked = s.adBlockEnabled
                binding.swEdgeSwipe.isChecked = s.edgeSwipeNavigation
                binding.swDarkWeb.isChecked = s.forceDarkWeb
                binding.swWifiOnly.isChecked = s.wifiOnlyDownload
                binding.tvThreadsValue.text = "${s.defaultDownloadThreads} 线程"
            }
        }

        binding.rowSearchEngine.setOnClickListener {
            val engines = SearchEngine.entries
            val labels = engines.map { it.displayName }.toTypedArray()
            val curIdx = engines.indexOf(SearchEngine.fromId(repo.settings.value.searchEngineId))
            MaterialAlertDialogBuilder(this)
                .setTitle("默认搜索引擎")
                .setSingleChoiceItems(labels, curIdx) { d, which ->
                    repo.updateSettings { it.copy(searchEngineId = engines[which].id) }
                    d.dismiss()
                }
                .show()
        }

        binding.rowUserAgent.setOnClickListener {
            val presets = UserAgentPreset.entries
            val labels = presets.map { it.displayName }.toTypedArray()
            val curIdx = presets.indexOf(UserAgentPreset.fromId(repo.settings.value.userAgentPresetId))
            MaterialAlertDialogBuilder(this)
                .setTitle("浏览器标识 (User-Agent)")
                .setSingleChoiceItems(labels, curIdx) { d, which ->
                    repo.updateSettings { it.copy(userAgentPresetId = presets[which].id) }
                    d.dismiss()
                }
                .show()
        }

        binding.swAdBlock.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(adBlockEnabled = checked) }
        }
        binding.swEdgeSwipe.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(edgeSwipeNavigation = checked) }
        }
        binding.swDarkWeb.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(forceDarkWeb = checked) }
        }
        binding.swWifiOnly.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(wifiOnlyDownload = checked) }
        }

        binding.rowDownloadThreads.setOnClickListener {
            val counts = arrayOf(1, 2, 4, 8)
            val labels = counts.map { "$it 线程" }.toTypedArray()
            val cur = counts.indexOf(repo.settings.value.defaultDownloadThreads).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle("默认并发下载线程数")
                .setSingleChoiceItems(labels, cur) { d, which ->
                    repo.updateSettings { it.copy(defaultDownloadThreads = counts[which]) }
                    d.dismiss()
                }
                .show()
        }

        binding.btnClearCache.setOnClickListener {
            WebView(this).apply {
                clearCache(true)
                destroy()
            }
            cacheDir.deleteRecursively()
            Toast.makeText(this, "已清除网页缓存", Toast.LENGTH_SHORT).show()
        }

        binding.btnClearCookies.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("清除全部 Cookie")
                .setMessage("这将退出所有已登录网站，确定继续吗？")
                .setPositiveButton("确定清除") { _, _ ->
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                    WebStorage.getInstance().deleteAllData()
                    Toast.makeText(this, "已清除全部 Cookie 和站点数据", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        val verName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.1"
        } catch (_: Exception) {
            "1.0.1"
        }
        binding.tvSettingsVersion.text = "v$verName  ›"

        binding.rowAbout.setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
    }
}
