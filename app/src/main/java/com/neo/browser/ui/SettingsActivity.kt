package com.neo.browser.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.EditText
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.browser.DarkReaderEngine
import com.neo.browser.data.SearchEngine
import com.neo.browser.data.UserAgentPreset
import com.neo.browser.databinding.ActivitySettingsBinding
import com.neo.browser.engine.EngineType
import com.neo.browser.engine.GeckoPluginLoader
import com.neo.browser.update.OtaUpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private var isDownloadingPlugin = false

    private val pluginHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val pickLocalApkLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            installPluginFromContentUri(uri)
        }
    }

    private var pendingScrollToMatrix = false

    private val aboutLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK &&
            result.data?.getBooleanExtra("scroll_to_matrix", false) == true
        ) {
            pendingScrollToMatrix = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val app = application as NeoApp
        val repo = app.browserRepository

        setupEngineControls(app)

        lifecycleScope.launch {
            repo.settings.collectLatest { s ->
                binding.tvSearchEngineValue.text = SearchEngine.fromId(s.searchEngineId).displayName
                binding.tvUserAgentValue.text = UserAgentPreset.fromId(s.userAgentPresetId).displayName
                binding.swAdBlock.isChecked = s.adBlockEnabled
                binding.swEdgeSwipe.isChecked = s.edgeSwipeNavigation
                binding.swAdaptiveDark.isChecked = s.adaptiveDarkModeEnabled
                binding.swDarkWeb.isChecked = s.forceDarkWeb
                binding.tvDarkWhitelistCount.text = "${s.darkModeWhitelist.size} 个"
                binding.swAiAutoPrompt.isChecked = s.aiAutoPromptEnabled
                binding.swHomePillBadge.isChecked = s.showHomePillBadge
                binding.swMatrixTheme.isChecked = s.matrixThemeEnabled
                binding.swMatrixCrt.isChecked = s.matrixCrtEnabled
                binding.swMatrixGlitch.isChecked = s.matrixGlitchEnabled
                binding.swMatrixCrt.isEnabled = s.matrixThemeEnabled
                binding.swMatrixGlitch.isEnabled = s.matrixThemeEnabled
                binding.swWifiOnly.isChecked = s.wifiOnlyDownload
                binding.tvThreadsValue.text = "${s.defaultDownloadThreads} 线程"
                MatrixThemeManager.applySubActivityTheme(
                    binding.root,
                    s.matrixThemeEnabled,
                    binding.toolbar
                )
                applyFixedMatrixSectionTheme()
                refreshEngineUi(app)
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
                .setTitle("浏览器标识")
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
        binding.swAdaptiveDark.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.adaptiveDarkModeEnabled != checked) {
                repo.updateSettings { it.copy(adaptiveDarkModeEnabled = checked) }
                DarkReaderEngine.applyAppNightMode(repo.settings.value)
            }
        }
        binding.swDarkWeb.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.forceDarkWeb != checked) {
                repo.updateSettings { it.copy(forceDarkWeb = checked) }
                DarkReaderEngine.applyAppNightMode(repo.settings.value)
            }
        }
        binding.rowDarkWhitelist.setOnClickListener {
            showDarkWhitelistDialog(repo)
        }
        binding.swAiAutoPrompt.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(aiAutoPromptEnabled = checked) }
        }
        binding.swHomePillBadge.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.showHomePillBadge != checked) {
                repo.updateSettings { it.copy(showHomePillBadge = checked) }
            }
        }
        binding.swMatrixTheme.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.matrixThemeEnabled != checked) {
                repo.updateSettings { it.copy(matrixThemeEnabled = checked) }
                DarkReaderEngine.applyAppNightMode(repo.settings.value)
            }
        }
        binding.swMatrixCrt.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(matrixCrtEnabled = checked) }
        }
        binding.swMatrixGlitch.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(matrixGlitchEnabled = checked) }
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
            app.geckoRuntime?.clearCache(this)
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
                    app.geckoRuntime?.clearCookies(this)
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

        binding.rowCheckUpdate.setOnClickListener {
            OtaUpdateManager.checkManually(this) { checking, summary ->
                binding.rowCheckUpdate.isEnabled = !checking
                binding.tvUpdateStatus.text = summary
            }
        }

        // Silently populate the right-side status pill on open
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { OtaUpdateManager.checkForUpdate(this@SettingsActivity) }
            if (!isFinishing && !isDestroyed) {
                binding.tvUpdateStatus.text = when (res) {
                    is OtaUpdateManager.CheckResult.Available -> "发现新版本 v${res.plan.versionName}"
                    else -> "已是最新版本"
                }
            }
        }

        binding.rowChangelog.setOnClickListener {
            startActivity(Intent(this, ChangelogActivity::class.java))
        }

        binding.rowAbout.setOnClickListener {
            aboutLauncher.launch(Intent(this, AboutActivity::class.java))
        }
    }

    private fun applyFixedMatrixSectionTheme() {
        binding.tvMatrixThemeHeader.setTextColor(MatrixThemeManager.ACCENT_CYAN)
        MatrixThemeManager.applyCardColors(
            binding.cardMatrixTheme,
            true,
            R.drawable.bg_card,
            cornerDp = 20f
        )
        MatrixThemeManager.applyReadableContrastTree(binding.cardMatrixTheme, true)
    }

    private fun showDarkWhitelistDialog(repo: com.neo.browser.data.BrowserRepository) {
        val list = repo.settings.value.darkModeWhitelist
        if (list.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("深色模式网页白名单")
                .setMessage("暂未添加任何白名单域名。\n加入白名单的网站在深色模式下将保留原始网页配色。")
                .setPositiveButton("添加域名") { _, _ -> promptAddWhitelistDomain(repo) }
                .setNegativeButton("关闭", null)
                .show()
        } else {
            val items = list.map { "$it  （点击移除）" }.toTypedArray()
            MaterialAlertDialogBuilder(this)
                .setTitle("深色模式网页白名单 (${list.size})")
                .setItems(items) { _, which ->
                    val target = list[which]
                    repo.removeDarkWhitelist(target)
                    Toast.makeText(this, "已移出白名单：$target", Toast.LENGTH_SHORT).show()
                }
                .setPositiveButton("添加域名") { _, _ -> promptAddWhitelistDomain(repo) }
                .setNegativeButton("关闭", null)
                .show()
        }
    }

    private fun promptAddWhitelistDomain(repo: com.neo.browser.data.BrowserRepository) {
        val input = EditText(this).apply {
            hint = "例如：github.com 或 zhihu.com"
            setPadding(48, 32, 48, 32)
            isSingleLine = true
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("添加白名单域名")
            .setView(input)
            .setPositiveButton("添加") { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                if (repo.addDarkWhitelist(raw)) {
                    Toast.makeText(this, "已添加到白名单：${repo.extractHost(raw)}", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "域名无效或已在白名单中", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        refreshEngineUi(application as NeoApp)
        val unlocked = AboutActivity.isMatrixThemeUnlocked(this)
        val vis = if (unlocked) View.VISIBLE else View.GONE
        binding.tvMatrixThemeHeader.visibility = vis
        binding.cardMatrixTheme.visibility = vis
        if (unlocked) {
            applyFixedMatrixSectionTheme()
        }
        if (pendingScrollToMatrix && unlocked) {
            pendingScrollToMatrix = false
            binding.settingsScrollView.post {
                val offset = (16 * resources.displayMetrics.density).toInt()
                val targetY = (binding.tvMatrixThemeHeader.top - offset).coerceAtLeast(0)
                binding.settingsScrollView.smoothScrollTo(0, targetY)
            }
        }
    }

    private fun setupEngineControls(app: NeoApp) {
        refreshEngineUi(app)
        binding.btnSwitchEngine.setOnClickListener {
            if (isDownloadingPlugin) return@setOnClickListener
            val active = app.activeEngineType
            val matrix = app.browserRepository.settings.value.matrixThemeEnabled
            val geckoName = if (matrix) "Redpill" else "GeckoView"
            val webViewName = if (matrix) "Bluepill" else "System WebView"
            if (active == EngineType.GECKO) {
                MaterialAlertDialogBuilder(this)
                    .setTitle("切换回 $webViewName")
                    .setMessage("将切换为 $webViewName 内核并重启 Neo 浏览器。")
                    .setPositiveButton("立即切换并重启") { _, _ ->
                        GeckoPluginLoader.setPreferredEngine(this, EngineType.WEBVIEW)
                        GeckoPluginLoader.restartApp(this)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            } else if (GeckoPluginLoader.isPluginInstalled(this)) {
                MaterialAlertDialogBuilder(this)
                    .setTitle("切换至 $geckoName 内核")
                    .setMessage("将启用 $geckoName 内核并重启 Neo 浏览器。")
                    .setPositiveButton("立即切换并重启") { _, _ ->
                        GeckoPluginLoader.setPreferredEngine(this, EngineType.GECKO)
                        GeckoPluginLoader.restartApp(this)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            } else {
                startDownloadAndInstallPlugin(GeckoPluginLoader.getPluginDownloadUrl(this))
            }
        }

        binding.btnSwitchEngine.setOnLongClickListener {
            if (!GeckoPluginLoader.isPluginInstalled(this)) {
                showPluginUrlDialog()
                true
            } else {
                false
            }
        }

        binding.btnSecondaryEngineAction.setOnClickListener {
            if (isDownloadingPlugin) return@setOnClickListener
            val matrix = app.browserRepository.settings.value.matrixThemeEnabled
            val geckoName = if (matrix) "Redpill" else "GeckoView"
            val webViewName = if (matrix) "Bluepill" else "System WebView"
            if (GeckoPluginLoader.isPluginInstalled(this)) {
                MaterialAlertDialogBuilder(this)
                    .setTitle("卸载 $geckoName 内核插件")
                    .setMessage("卸载后将释放存储空间；若当前正在使用 $geckoName，会先切换回 $webViewName。")
                    .setPositiveButton("卸载") { _, _ ->
                        if (app.activeEngineType == EngineType.GECKO) {
                            GeckoPluginLoader.setPreferredEngine(this, EngineType.WEBVIEW)
                        }
                        val intent = Intent(Intent.ACTION_DELETE).apply {
                            data = Uri.parse("package:${GeckoPluginLoader.PLUGIN_PACKAGE}")
                        }
                        startActivity(intent)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            } else {
                pickLocalApkLauncher.launch("application/vnd.android.package-archive")
            }
        }
    }

    private fun refreshEngineUi(app: NeoApp) {
        if (isDownloadingPlugin) return
        val active = app.activeEngineType
        val installed = GeckoPluginLoader.isPluginInstalled(this)
        val pluginVer = GeckoPluginLoader.getPluginVersion(this)
        val matrix = app.browserRepository.settings.value.matrixThemeEnabled
        val geckoName = if (matrix) "Redpill" else "GeckoView"
        val webViewName = if (matrix) "Bluepill" else "System WebView"

        binding.progressEngineDownload.visibility = View.GONE
        binding.btnSwitchEngine.isEnabled = true

        if (active == EngineType.GECKO) {
            binding.tvCurrentEngine.text = "当前内核：$geckoName"
            binding.tvEngineStatus.text = "已启用 · v${pluginVer ?: "1.0.8"}"
            binding.btnSwitchEngine.text = "切换回 $webViewName"
            binding.btnSecondaryEngineAction.text = "卸载插件"
        } else if (installed) {
            binding.tvCurrentEngine.text = "当前内核：$webViewName"
            binding.tvEngineStatus.text = "已安装 · v${pluginVer ?: "1.0.8"}"
            binding.btnSwitchEngine.text = "切换至 $geckoName"
            binding.btnSecondaryEngineAction.text = "卸载插件"
        } else {
            binding.tvCurrentEngine.text = "当前内核：$webViewName"
            val errHint = GeckoPluginLoader.injectionError?.let { " · $it" }.orEmpty()
            binding.tvEngineStatus.text = "未安装$errHint"
            binding.btnSwitchEngine.text = "下载并安装 $geckoName"
            binding.btnSecondaryEngineAction.text = "本地安装"
        }
    }

    private fun showPluginUrlDialog() {
        val input = EditText(this).apply {
            setText(GeckoPluginLoader.getPluginDownloadUrl(this@SettingsActivity))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("GeckoView 插件 APK 下载地址")
            .setView(input)
            .setPositiveButton("保存并下载") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    GeckoPluginLoader.setPluginDownloadUrl(this, url)
                    startDownloadAndInstallPlugin(url)
                } else {
                    Toast.makeText(this, "请输入有效的 http/https 地址", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun startDownloadAndInstallPlugin(url: String) {
        isDownloadingPlugin = true
        binding.btnSwitchEngine.isEnabled = false
        binding.btnSwitchEngine.text = "正在下载..."
        binding.progressEngineDownload.visibility = View.VISIBLE
        binding.progressEngineDownload.isIndeterminate = true
        binding.tvEngineStatus.text = "正在连接下载 GeckoView 内核插件..."

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val outDir = File(cacheDir, "gecko-plugin").apply { mkdirs() }
                val outFile = File(outDir, "neo-gecko-engine.apk")
                val req = Request.Builder().url(url).build()
                pluginHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IllegalStateException("空响应")
                    val total = body.contentLength()
                    var downloaded = 0L
                    val buf = ByteArray(16 * 1024)
                    body.byteStream().use { input ->
                        outFile.outputStream().use { output ->
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                if (total > 0) {
                                    val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                    val mbDone = String.format("%.1f", downloaded / (1024f * 1024f))
                                    val mbTotal = String.format("%.1f", total / (1024f * 1024f))
                                    withContext(Dispatchers.Main) {
                                        binding.progressEngineDownload.isIndeterminate = false
                                        binding.progressEngineDownload.progress = pct
                                        binding.tvEngineStatus.text = "下载中：$mbDone MB / $mbTotal MB ($pct%)"
                                    }
                                }
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    isDownloadingPlugin = false
                    refreshEngineUi(application as NeoApp)
                    launchApkInstaller(outFile)
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                    isDownloadingPlugin = false
                    refreshEngineUi(application as NeoApp)
                    Toast.makeText(
                        this@SettingsActivity,
                        "下载失败：${t.message ?: "网络异常"}，可点击“本地安装”或长按按钮修改地址",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun installPluginFromContentUri(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val outDir = File(cacheDir, "gecko-plugin").apply { mkdirs() }
                val outFile = File(outDir, "neo-gecko-engine.apk")
                contentResolver.openInputStream(uri)?.use { input ->
                    outFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                } ?: throw IllegalStateException("无法读取所选文件")
                withContext(Dispatchers.Main) {
                    launchApkInstaller(outFile)
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@SettingsActivity, "读取 APK 失败：${t.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        val contentUri = FileProvider.getUriForFile(
            this,
            "${packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }
}
