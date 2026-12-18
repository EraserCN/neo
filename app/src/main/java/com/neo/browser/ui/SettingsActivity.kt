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
import com.neo.browser.data.LocaleHelper
import com.neo.browser.data.SearchEngine
import com.neo.browser.data.UserAgentPreset
import com.neo.browser.databinding.ActivitySettingsBinding
import com.neo.browser.engine.EngineType
import com.neo.browser.engine.GeckoPluginLoader
import com.neo.browser.engine.PasskeyHookManager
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
    private var isDownloadingHook = false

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
        ThemeAccentHelper.applyEngineAccentTheme(this)
        enableEdgeToEdge()
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.applySystemBarPadding(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val app = application as NeoApp
        val repo = app.browserRepository

        setupEngineControls(app)

        // 从主页“插件可更新”弹窗跳入时自动触发下载/安装（消费 extra 避免旋转重建时重复触发）
        if (intent?.getBooleanExtra("auto_update_plugin", false) == true) {
            intent.removeExtra("auto_update_plugin")
            startDownloadAndInstallPlugin(GeckoPluginLoader.getPluginDownloadUrl(this))
        }

        lifecycleScope.launch {
            repo.settings.collectLatest { s ->
                val isEn = LocaleHelper.isEnglish(this@SettingsActivity)
                binding.tvSearchEngineValue.text = SearchEngine.fromId(s.searchEngineId).label(isEn)
                binding.tvUserAgentValue.text = UserAgentPreset.fromId(s.userAgentPresetId).label(isEn)
                binding.swAdBlock.isChecked = s.adBlockEnabled
                binding.swEdgeSwipe.isChecked = s.edgeSwipeNavigation
                binding.swTopBarMode.isChecked = s.topBarModeEnabled
                binding.swAdaptiveDark.isChecked = s.adaptiveDarkModeEnabled
                binding.swDarkWeb.isChecked = s.forceDarkWeb
                binding.tvDarkWhitelistCount.text = getString(R.string.whitelist_count_fmt, s.darkModeWhitelist.size)
                binding.swAiAutoPrompt.isChecked = s.aiAutoPromptEnabled
                binding.swHomePillBadge.isChecked = s.showHomePillBadge
                binding.swPasskeySupport.isChecked = s.passkeySupportEnabled
                binding.tvLanguageValue.text = when (s.appLanguage) {
                    "en" -> getString(R.string.lang_en)
                    "zh" -> getString(R.string.lang_zh)
                    else -> getString(R.string.lang_system)
                }
                val glassTarget = s.bottomBarGlassOpacity.toFloat()
                if (kotlin.math.abs(binding.sliderGlassOpacity.value - glassTarget) > 0.5f) {
                    binding.sliderGlassOpacity.value = glassTarget
                }
                binding.tvGlassOpacityValue.text = "${s.bottomBarGlassOpacity}%"
                ThemeAccentHelper.styleSlider(
                    binding.sliderGlassOpacity,
                    s.matrixThemeEnabled,
                    ThemeAccentHelper.resolveAccentColor(this@SettingsActivity, app)
                )
                val scaleTarget = s.dockButtonScalePercent.toFloat()
                if (kotlin.math.abs(binding.sliderButtonScale.value - scaleTarget) > 0.5f) {
                    binding.sliderButtonScale.value = scaleTarget
                }
                binding.tvButtonScaleValue.text = "${s.dockButtonScalePercent}%"
                ThemeAccentHelper.styleSlider(
                    binding.sliderButtonScale,
                    s.matrixThemeEnabled,
                    ThemeAccentHelper.resolveAccentColor(this@SettingsActivity, app)
                )
                binding.swMatrixTheme.isChecked = s.matrixThemeEnabled
                binding.swMatrixCrt.isChecked = s.matrixCrtEnabled
                binding.swMatrixGlitch.isChecked = s.matrixGlitchEnabled
                binding.swMatrixCrt.isEnabled = s.matrixThemeEnabled
                binding.swMatrixGlitch.isEnabled = s.matrixThemeEnabled
                binding.swWifiOnly.isChecked = s.wifiOnlyDownload
                binding.tvThreadsValue.text = getString(R.string.threads_fmt, s.defaultDownloadThreads)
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
            val isEn = LocaleHelper.isEnglish(this)
            val labels = engines.map { it.label(isEn) }.toTypedArray()
            val curIdx = engines.indexOf(SearchEngine.fromId(repo.settings.value.searchEngineId))
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.default_search_engine)
                .setSingleChoiceItems(labels, curIdx) { d, which ->
                    repo.updateSettings { it.copy(searchEngineId = engines[which].id) }
                    d.dismiss()
                }
                .show()
        }

        binding.rowUserAgent.setOnClickListener {
            val presets = UserAgentPreset.entries
            val isEn = LocaleHelper.isEnglish(this)
            val labels = presets.map { it.label(isEn) }.toTypedArray()
            val curIdx = presets.indexOf(UserAgentPreset.fromId(repo.settings.value.userAgentPresetId))
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.browser_ua)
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
        binding.swTopBarMode.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(topBarModeEnabled = checked) }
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
        binding.swPasskeySupport.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.passkeySupportEnabled != checked) {
                repo.updateSettings { it.copy(passkeySupportEnabled = checked) }
            }
        }
        binding.btnPasskeyInstall.setOnClickListener { startDownloadAndInstallHook() }
        binding.btnPasskeyUninstall.setOnClickListener {
            if (!PasskeyHookManager.uninstallHook(this)) {
                Toast.makeText(this, R.string.passkey_uninstall_failed, Toast.LENGTH_SHORT).show()
            }
        }
        binding.rowAppLanguage.setOnClickListener {
            val options = arrayOf(
                getString(R.string.lang_system),
                getString(R.string.lang_zh),
                getString(R.string.lang_en)
            )
            val codes = arrayOf("system", "zh", "en")
            val curIdx = codes.indexOf(repo.settings.value.appLanguage).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.app_language)
                .setSingleChoiceItems(options, curIdx) { d, which ->
                    val code = codes[which]
                    if (repo.settings.value.appLanguage != code) {
                        repo.updateSettings { it.copy(appLanguage = code) }
                        LocaleHelper.applyAppLanguage(code)
                    }
                    d.dismiss()
                }
                .show()
        }
        binding.sliderGlassOpacity.addOnChangeListener { _, value, _ ->
            val pct = value.toInt()
            binding.tvGlassOpacityValue.text = "$pct%"
            if (repo.settings.value.bottomBarGlassOpacity != pct) {
                repo.updateSettings { it.copy(bottomBarGlassOpacity = pct) }
            }
        }
        binding.sliderButtonScale.addOnChangeListener { _, value, _ ->
            val pct = value.toInt()
            binding.tvButtonScaleValue.text = "$pct%"
            if (repo.settings.value.dockButtonScalePercent != pct) {
                repo.updateSettings { it.copy(dockButtonScalePercent = pct) }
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
            val labels = counts.map { getString(R.string.threads_fmt, it) }.toTypedArray()
            val cur = counts.indexOf(repo.settings.value.defaultDownloadThreads).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.default_threads)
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
            Toast.makeText(this, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
        }

        binding.btnClearCookies.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clear_cookies_title)
                .setMessage(R.string.clear_cookies_message)
                .setPositiveButton(R.string.clear_cookies_confirm) { _, _ ->
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                    WebStorage.getInstance().deleteAllData()
                    app.geckoRuntime?.clearCookies(this)
                    Toast.makeText(this, R.string.cookies_cleared, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(R.string.cancel, null)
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
                    is OtaUpdateManager.CheckResult.Available -> getString(
                        R.string.update_available_fmt,
                        res.plan.versionName
                    )

                    else -> getString(R.string.up_to_date)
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
                .setTitle(R.string.whitelist_title)
                .setMessage(R.string.whitelist_empty_message)
                .setPositiveButton(R.string.whitelist_add_domain) { _, _ -> promptAddWhitelistDomain(repo) }
                .setNegativeButton(R.string.whitelist_close, null)
                .show()
        } else {
            val items = list.map { getString(R.string.whitelist_item_fmt, it) }.toTypedArray()
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.whitelist_title_count_fmt, list.size))
                .setItems(items) { _, which ->
                    val target = list[which]
                    repo.removeDarkWhitelist(target)
                    Toast.makeText(this, getString(R.string.whitelist_removed_fmt, target), Toast.LENGTH_SHORT).show()
                }
                .setPositiveButton(R.string.whitelist_add_domain) { _, _ -> promptAddWhitelistDomain(repo) }
                .setNegativeButton(R.string.whitelist_close, null)
                .show()
        }
    }

    private fun promptAddWhitelistDomain(repo: com.neo.browser.data.BrowserRepository) {
        val input = EditText(this).apply {
            hint = getString(R.string.whitelist_domain_hint)
            setPadding(48, 32, 48, 32)
            isSingleLine = true
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.whitelist_add_title)
            .setView(input)
            .setPositiveButton(R.string.whitelist_add) { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                if (repo.addDarkWhitelist(raw)) {
                    Toast.makeText(
                        this,
                        getString(R.string.whitelist_added_fmt, repo.extractHost(raw)),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(this, R.string.whitelist_invalid, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        refreshEngineUi(application as NeoApp)
        updatePasskeyUi()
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
                    .setTitle(getString(R.string.dialog_switch_back_title_fmt, webViewName))
                    .setMessage(getString(R.string.dialog_switch_back_message_fmt, webViewName))
                    .setPositiveButton(R.string.dialog_restart_now) { _, _ ->
                        GeckoPluginLoader.setPreferredEngine(this, EngineType.WEBVIEW)
                        GeckoPluginLoader.restartApp(this)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            } else if (GeckoPluginLoader.isPluginInstalled(this)) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(getString(R.string.dialog_switch_to_title_fmt, geckoName))
                    .setMessage(getString(R.string.dialog_switch_to_message_fmt, geckoName))
                    .setPositiveButton(R.string.dialog_restart_now) { _, _ ->
                        GeckoPluginLoader.setPreferredEngine(this, EngineType.GECKO)
                        GeckoPluginLoader.restartApp(this)
                    }
                    .setNegativeButton(R.string.cancel, null)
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
                    .setTitle(getString(R.string.dialog_uninstall_title_fmt, geckoName))
                    .setMessage(getString(R.string.dialog_uninstall_message_fmt, geckoName, webViewName))
                    .setPositiveButton(R.string.dialog_uninstall_confirm) { _, _ ->
                        if (app.activeEngineType == EngineType.GECKO) {
                            GeckoPluginLoader.setPreferredEngine(this, EngineType.WEBVIEW)
                        }
                        val intent = Intent(Intent.ACTION_DELETE).apply {
                            data = Uri.parse("package:${GeckoPluginLoader.PLUGIN_PACKAGE}")
                        }
                        startActivity(intent)
                    }
                    .setNegativeButton(R.string.cancel, null)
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
            binding.tvCurrentEngine.text = getString(R.string.engine_current_fmt, geckoName)
            binding.tvEngineStatus.text = getString(R.string.engine_status_enabled_fmt, pluginVer ?: "1.0.8")
            binding.btnSwitchEngine.text = getString(R.string.btn_switch_back_fmt, webViewName)
            binding.btnSecondaryEngineAction.text = getString(R.string.btn_uninstall_plugin)
        } else if (installed) {
            binding.tvCurrentEngine.text = getString(R.string.engine_current_fmt, webViewName)
            binding.tvEngineStatus.text = getString(R.string.engine_status_installed_fmt, pluginVer ?: "1.0.8")
            binding.btnSwitchEngine.text = getString(R.string.btn_switch_to_fmt, geckoName)
            binding.btnSecondaryEngineAction.text = getString(R.string.btn_uninstall_plugin)
        } else {
            binding.tvCurrentEngine.text = getString(R.string.engine_current_fmt, webViewName)
            val errHint = GeckoPluginLoader.injectionError?.let { " · $it" }.orEmpty()
            binding.tvEngineStatus.text = getString(R.string.engine_status_not_installed) + errHint
            binding.btnSwitchEngine.text = getString(R.string.btn_download_engine_fmt, geckoName)
            binding.btnSecondaryEngineAction.text = getString(R.string.local_install)
        }
    }

    private fun showPluginUrlDialog() {
        val input = EditText(this).apply {
            setText(GeckoPluginLoader.getPluginDownloadUrl(this@SettingsActivity))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.plugin_url_title)
            .setView(input)
            .setPositiveButton(R.string.plugin_url_save_download) { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    GeckoPluginLoader.setPluginDownloadUrl(this, url)
                    startDownloadAndInstallPlugin(url)
                } else {
                    Toast.makeText(this, R.string.plugin_url_invalid, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startDownloadAndInstallPlugin(url: String) {
        isDownloadingPlugin = true
        binding.btnSwitchEngine.isEnabled = false
        binding.btnSwitchEngine.text = getString(R.string.downloading_ellipsis)
        binding.progressEngineDownload.visibility = View.VISIBLE
        binding.progressEngineDownload.isIndeterminate = true
        binding.tvEngineStatus.text = getString(R.string.engine_connecting_download)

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
                                        binding.tvEngineStatus.text =
                                            getString(R.string.engine_download_progress_fmt, mbDone, mbTotal, pct)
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
                        getString(R.string.engine_download_failed_fmt, t.message ?: getString(R.string.network_error)),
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

    private fun updatePasskeyUi() {
        val installed = PasskeyHookManager.isHookInstalled(this)
        binding.tvPasskeyHookStatus.text = if (installed) {
            getString(R.string.passkey_hook_status_installed)
        } else {
            getString(R.string.passkey_hook_status_missing)
        }
        binding.btnPasskeyUninstall.visibility = if (installed) View.VISIBLE else View.GONE
    }

    private fun startDownloadAndInstallHook() {
        if (isDownloadingHook) return
        isDownloadingHook = true
        binding.btnPasskeyInstall.isEnabled = false
        binding.btnPasskeyInstall.text = getString(R.string.downloading_ellipsis)
        binding.tvPasskeyHookStatus.text = getString(R.string.passkey_downloading)
        val url = PasskeyHookManager.getHookDownloadUrl(this)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val outDir = File(cacheDir, "gms-fido-hook").apply { mkdirs() }
                val outFile = File(outDir, "neo-gms-fido-hook.apk")
                val req = Request.Builder().url(url).build()
                pluginHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("empty response")
                    outFile.outputStream().use { output ->
                        body.byteStream().use { input -> input.copyTo(output) }
                    }
                }
                withContext(Dispatchers.Main) {
                    isDownloadingHook = false
                    launchApkInstaller(outFile)
                    updatePasskeyUi()
                }
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) {
                    isDownloadingHook = false
                    updatePasskeyUi()
                    Toast.makeText(
                        this@SettingsActivity,
                        getString(R.string.passkey_download_failed_fmt, t.message ?: getString(R.string.network_error)),
                        Toast.LENGTH_LONG
                    ).show()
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
