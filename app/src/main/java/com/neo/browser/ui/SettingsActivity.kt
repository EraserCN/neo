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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.browser.DarkReaderEngine
import com.neo.browser.data.BrowserRepository
import com.neo.browser.data.LocaleHelper
import com.neo.browser.data.SearchEngine
import com.neo.browser.data.UserAgentPreset
import com.neo.browser.databinding.ActivitySettingsBinding
import com.neo.browser.download.DownloadStatus
import com.neo.browser.download.DownloadTask
import com.neo.browser.engine.EngineType
import com.neo.browser.engine.GeckoPluginLoader
import com.neo.browser.engine.PasskeyHookManager
import com.neo.browser.security.AppLockManager
import com.neo.browser.update.OtaUpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    private var suppressLockSwitch = false

    private fun lockTimeoutLabel(sec: Int): String = when (sec) {
        0 -> getString(R.string.lock_t_0)
        30 -> getString(R.string.lock_t_30)
        300 -> getString(R.string.lock_t_300)
        900 -> getString(R.string.lock_t_900)
        else -> getString(R.string.lock_t_120)
    }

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
            OtaUpdateManager.downloadPlugin(this, GeckoPluginLoader.getPluginDownloadUrl(this))
        }

        lifecycleScope.launch {
            repo.settings.collectLatest { s ->
                val isEn = LocaleHelper.isEnglish(this@SettingsActivity)
                binding.tvSearchEngineValue.text = SearchEngine.fromId(s.searchEngineId).label(isEn)
                binding.tvUserAgentValue.text = UserAgentPreset.fromId(s.userAgentPresetId).label(isEn)
                binding.swAdBlock.isChecked = s.adBlockEnabled
                binding.swEdgeSwipe.isChecked = s.edgeSwipeNavigation
                binding.swTopBarMode.isChecked = s.topBarModeEnabled
                suppressLockSwitch = true
                binding.swFingerprintLock.isChecked = s.fingerprintLockEnabled
                suppressLockSwitch = false
                binding.rowFingerprintLock.visibility =
                    if (com.neo.browser.security.AppLockManager.FORCE_DISABLED) View.GONE else View.VISIBLE
                binding.rowLockTimeout.visibility = if (s.fingerprintLockEnabled) View.VISIBLE else View.GONE
                binding.tvLockTimeoutValue.text = lockTimeoutLabel(s.fingerprintLockTimeoutSec)
                binding.rowPasskeyButtons.visibility =
                    if (s.passkeySupportEnabled && s.passkeyMode == "hook") View.VISIBLE else View.GONE
                passkeyModeRow?.visibility = if (s.passkeySupportEnabled) View.VISIBLE else View.GONE
                passkeyModeValue?.text =
                    if (s.passkeyMode == "hook") getString(R.string.passkey_mode_gms) else getString(R.string.passkey_mode_native)
                passkeyManageRow?.visibility =
                    if (s.passkeySupportEnabled && s.passkeyMode == "native") View.VISIBLE else View.GONE
                passkeyManageCount?.text = getString(R.string.passkey_count_fmt, com.neo.browser.passkey.PasskeyStore.listAll(this@SettingsActivity).size)
                // customRules removed from settings UI
                binding.swAdaptiveDark.isChecked = s.adaptiveDarkModeEnabled
                binding.swDarkWeb.isEnabled = !s.matrixThemeEnabled
                binding.swDarkWeb.isChecked = s.forcePageDark
                binding.tvDarkWhitelistCount.text = getString(R.string.whitelist_count_fmt, s.darkModeWhitelist.size)
                binding.swAiAutoPrompt.isChecked = s.aiAutoPromptEnabled
                binding.swReaderAutoPrompt.isChecked = s.readerAutoPromptEnabled
                binding.swHomePillBadge.isChecked = s.showHomePillBadge
                binding.swRoundSpeedDialIcons.isChecked = s.roundSpeedDialIcons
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
                binding.swMatrixHomeIconTint.isChecked = s.matrixHomeIconTint
                binding.swMatrixHomeIconTint.isEnabled = s.matrixThemeEnabled
                binding.swHomeRabbit.isChecked = s.showHomeRabbit
                binding.swHomeRabbit.isEnabled = s.matrixThemeEnabled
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
        (binding.swAdBlock.parent as? android.view.ViewGroup)?.let { adRow ->
            (adRow.parent as? android.view.ViewGroup)?.let { card ->
                val idx = card.indexOfChild(adRow)
                val swCircle = com.google.android.material.materialswitch.MaterialSwitch(this).apply {
                    isChecked = repo.settings.value.circleToSearchEnabled
                    setOnCheckedChangeListener { _, checked ->
                        repo.updateSettings { it.copy(circleToSearchEnabled = checked) }
                    }
                }
                val label = android.widget.TextView(this).apply {
                    text = getString(R.string.circle_to_search_title)
                    textSize = 15f
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0,
                        android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                }
                val row = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    minimumHeight = (52 * resources.displayMetrics.density).toInt()
                    addView(label)
                    addView(swCircle)
                }
                card.addView(row, idx + 1)
            }
        }
        if (!repo.settings.value.matrixThemeEnabled) {
            applyAccentToSwitches(binding.root)
        }
        binding.swEdgeSwipe.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(edgeSwipeNavigation = checked) }
        }
        binding.swTopBarMode.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(topBarModeEnabled = checked) }
        }
        binding.swFingerprintLock.setOnCheckedChangeListener { _, checked ->
            if (suppressLockSwitch) return@setOnCheckedChangeListener
            if (checked) {
                if (!AppLockManager.biometricSupported(this)) {
                    Toast.makeText(this, R.string.lock_unsupported, Toast.LENGTH_SHORT).show()
                    suppressLockSwitch = true
                    binding.swFingerprintLock.isChecked = false
                    suppressLockSwitch = false
                    return@setOnCheckedChangeListener
                }
                AppLockManager.promptAuth(this, getString(R.string.lock_setting_title)) { ok ->
                    runOnUiThread {
                        if (!ok) {
                            suppressLockSwitch = true
                            binding.swFingerprintLock.isChecked = false
                            suppressLockSwitch = false
                            return@runOnUiThread
                        }
                        // KeyStore 生成/加密可能较慢（StrongBox 探测），放 IO 线程避免卡 UI
                        binding.swFingerprintLock.isEnabled = false
                        lifecycleScope.launch(Dispatchers.IO) {
                            val okKey = AppLockManager.ensureKey()
                            if (okKey) {
                                repo.sealAll(this@SettingsActivity)
                                repo.updateSettings { it.copy(fingerprintLockEnabled = true) }
                            }
                            withContext(Dispatchers.Main) {
                                binding.swFingerprintLock.isEnabled = true
                                if (!okKey) {
                                    Toast.makeText(this@SettingsActivity, R.string.lock_key_failed, Toast.LENGTH_SHORT)
                                        .show()
                                    suppressLockSwitch = true
                                    binding.swFingerprintLock.isChecked = false
                                    suppressLockSwitch = false
                                }
                            }
                        }
                    }
                }
            } else {
                AppLockManager.promptAuth(this, getString(R.string.lock_setting_title)) { ok ->
                    runOnUiThread {
                        if (ok) {
                            binding.swFingerprintLock.isEnabled = false
                            lifecycleScope.launch(Dispatchers.IO) {
                                repo.unsealAll(this@SettingsActivity)
                                repo.updateSettings { it.copy(fingerprintLockEnabled = false) }
                                withContext(Dispatchers.Main) {
                                    binding.swFingerprintLock.isEnabled = true
                                }
                            }
                        } else {
                            suppressLockSwitch = true
                            binding.swFingerprintLock.isChecked = true
                            suppressLockSwitch = false
                        }
                    }
                }
            }
        }
        binding.rowLockTimeout.setOnClickListener {
            val options = listOf(
                0 to R.string.lock_t_0,
                30 to R.string.lock_t_30,
                120 to R.string.lock_t_120,
                300 to R.string.lock_t_300,
                900 to R.string.lock_t_900
            )
            val labels = options.map { getString(it.second) }.toTypedArray()
            val curIdx = options.indexOfFirst { it.first == repo.settings.value.fingerprintLockTimeoutSec }
                .coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.lock_timeout_title)
                .setSingleChoiceItems(labels, curIdx) { d, which ->
                    val sec = options[which].first
                    if (repo.settings.value.fingerprintLockTimeoutSec != sec) {
                        repo.updateSettings { it.copy(fingerprintLockTimeoutSec = sec) }
                        repo.updateLockTimeout(this, sec)
                    }
                    d.dismiss()
                }
                .show()
        }
        binding.swAdaptiveDark.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.adaptiveDarkModeEnabled != checked) {
                repo.updateSettings { it.copy(adaptiveDarkModeEnabled = checked) }
                DarkReaderEngine.applyAppNightMode(repo.settings.value)
            }
        }
        binding.swDarkWeb.setOnCheckedChangeListener { _, checked ->
            if (!repo.settings.value.matrixThemeEnabled && repo.settings.value.forceDarkWeb != checked) {
                repo.updateSettings { it.copy(forceDarkWeb = checked) }
                DarkReaderEngine.applyAppNightMode(repo.settings.value)
            }
        }
        binding.rowDarkWhitelist.setOnClickListener {
            showDarkWhitelistDialog(repo)
        }
        binding.rowCustomRules.visibility = View.GONE
        binding.swReaderAutoPrompt.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.readerAutoPromptEnabled != checked) {
                repo.updateSettings { it.copy(readerAutoPromptEnabled = checked) }
            }
        }
        binding.swAiAutoPrompt.setOnCheckedChangeListener { _, checked ->
            repo.updateSettings { it.copy(aiAutoPromptEnabled = checked) }
        }
        binding.swHomePillBadge.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.showHomePillBadge != checked) {
                repo.updateSettings { it.copy(showHomePillBadge = checked) }
            }
        }
        binding.swRoundSpeedDialIcons.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.roundSpeedDialIcons != checked) {
                repo.updateSettings { it.copy(roundSpeedDialIcons = checked) }
            }
        }
        binding.swPasskeySupport.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.passkeySupportEnabled != checked) {
                repo.updateSettings { it.copy(passkeySupportEnabled = checked) }
            }
        }
        setupPasskeyModeAndManagerRows(repo)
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
            if (repo.matrixAccess.unlocked && repo.settings.value.matrixThemeEnabled != checked) {
                repo.updateSettings { it.copy(matrixThemeEnabled = checked) }
                binding.swMatrixTheme.isChecked = repo.settings.value.matrixThemeEnabled
                DarkReaderEngine.applyAppNightMode(repo.settings.value)
            }
        }
        binding.swMatrixHomeIconTint.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.matrixHomeIconTint != checked) {
                repo.updateSettings { it.copy(matrixHomeIconTint = checked) }
            }
        }
        binding.swHomeRabbit.setOnCheckedChangeListener { _, checked ->
            if (repo.settings.value.showHomeRabbit != checked) {
                repo.updateSettings { it.copy(showHomeRabbit = checked) }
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

                    is OtaUpdateManager.CheckResult.DebugBuild -> getString(R.string.ota_debug_unsupported)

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

    private fun applyAccentToSwitches(view: android.view.View) {
        if (view is com.google.android.material.materialswitch.MaterialSwitch) {
            MatrixThemeManager.styleMaterialSwitch(view, matrixEnabled = false)
            return
        }
        if (view is android.view.ViewGroup) {
            for (i in 0 until view.childCount) {
                applyAccentToSwitches(view.getChildAt(i))
            }
        }
    }

    private var passkeyModeRow: android.view.View? = null
    private var passkeyModeValue: android.widget.TextView? = null
    private var passkeyManageRow: android.view.View? = null
    private var passkeyManageCount: android.widget.TextView? = null

    private fun setupPasskeyModeAndManagerRows(repo: BrowserRepository) {
        val swRow = binding.swPasskeySupport.parent as? android.view.ViewGroup ?: return
        val card = swRow.parent as? android.view.ViewGroup ?: return
        val insertIdx = card.indexOfChild(swRow) + 1
        val d = resources.displayMetrics.density

        fun makeRow(titleText: String, rightText: String, onClick: () -> Unit): Pair<android.widget.LinearLayout, android.widget.TextView> {
            val tvTitle = android.widget.TextView(this).apply {
                text = titleText
                textSize = 15f
                setTextColor(getColor(R.color.neo_on_surface))
                layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvRight = android.widget.TextView(this).apply {
                text = rightText
                textSize = 14f
                setTextColor(getColor(R.color.neo_on_surface_muted))
            }
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = (52 * d).toInt()
                setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
                addView(tvTitle)
                addView(tvRight)
            }
            return row to tvRight
        }

        val (modeRow, modeVal) = makeRow(getString(R.string.passkey_mode_title), getString(R.string.passkey_mode_native)) {
            val options = arrayOf(getString(R.string.passkey_mode_native), getString(R.string.passkey_mode_gms))
            val values = arrayOf("native", "hook")
            val cur = values.indexOf(repo.settings.value.passkeyMode).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.passkey_mode_title)
                .setSingleChoiceItems(options, cur) { dialog, which ->
                    repo.updateSettings { it.copy(passkeyMode = values[which]) }
                    dialog.dismiss()
                }
                .show()
        }
        val (manageRow, manageVal) = makeRow(getString(R.string.passkey_manage_title), getString(R.string.passkey_count_fmt, 0)) {
            showPasskeyManagerDialog()
        }
        passkeyModeRow = modeRow
        passkeyModeValue = modeVal
        passkeyManageRow = manageRow
        passkeyManageCount = manageVal
        card.addView(modeRow, insertIdx)
        card.addView(manageRow, insertIdx + 1)

        val s = repo.settings.value
        modeRow.visibility = if (s.passkeySupportEnabled) View.VISIBLE else View.GONE
        modeVal.text = if (s.passkeyMode == "hook") getString(R.string.passkey_mode_gms) else getString(R.string.passkey_mode_native)
        manageRow.visibility = if (s.passkeySupportEnabled && s.passkeyMode == "native") View.VISIBLE else View.GONE
        manageVal.text = getString(R.string.passkey_count_fmt, com.neo.browser.passkey.PasskeyStore.listAll(this).size)
    }

    private fun showPasskeyManagerDialog() {
        val records = com.neo.browser.passkey.PasskeyStore.listAll(this)
        val labels = records.map { r ->
            val tag = if (r.isExportable()) "可导出" else "旧版硬件"
            "${r.rpId}  ·  ${r.displayName()}  [$tag]"
        }.toMutableList()
        val actions = arrayOf("新增", "导出备份", "导入备份")
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle("管理 Passkey (${records.size})")
        if (records.isEmpty()) {
            builder.setMessage("暂无已保存的 Passkey。可在网页中创建，或点击下方新增 / 导入备份。")
        } else {
            builder.setItems(labels.toTypedArray()) { _, which ->
                showEditPasskeyDialog(records[which])
            }
        }
        builder.setPositiveButton(actions[0]) { _, _ -> showAddPasskeyDialog() }
        builder.setNeutralButton(actions[1]) { _, _ -> showExportPasskeyDialog() }
        builder.setNegativeButton(actions[2]) { _, _ -> showImportPasskeyDialog() }
        builder.show()
    }

    private fun showAddPasskeyDialog() {
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), 0)
        }
        val etRp = android.widget.EditText(this).apply { hint = "站点域名（如 example.com）" }
        val etUser = android.widget.EditText(this).apply { hint = "账号名 / 邮箱" }
        box.addView(etRp)
        box.addView(etUser)
        MaterialAlertDialogBuilder(this)
            .setTitle("新增 Passkey")
            .setView(box)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("创建") { _, _ ->
                val rp = etRp.text.toString().trim()
                val user = etUser.text.toString().trim()
                if (rp.isBlank() || user.isBlank()) {
                    Toast.makeText(this, "请填写站点和账号", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val ch = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                runCatching {
                    com.neo.browser.passkey.Fido2Ops.createCredential(
                        this,
                        rpId = rp,
                        rpName = rp,
                        origin = "https://$rp",
                        challengeB64u = com.neo.browser.passkey.Fido2Ops.b64uEncode(ch),
                        userIdB64u = com.neo.browser.passkey.Fido2Ops.b64uEncode(user.toByteArray()),
                        userName = user,
                        displayName = user,
                        excludeB64u = emptyList(),
                        requireUv = true
                    )
                    Toast.makeText(this, "已创建", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this, "创建失败：${it.message}", Toast.LENGTH_SHORT).show()
                }
                passkeyManageCount?.text = "${com.neo.browser.passkey.PasskeyStore.listAll(this).size} 个"
            }
            .show()
    }

    private fun showEditPasskeyDialog(rec: com.neo.browser.passkey.PasskeyRecord) {
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), 0)
        }
        val etRpName = android.widget.EditText(this).apply {
            hint = "站点显示名（rpId 绑定不可修改）"
            setText(rec.rpName)
        }
        val etUser = android.widget.EditText(this).apply {
            hint = "账号显示名"
            setText(rec.userName)
        }
        box.addView(etRpName)
        box.addView(etUser)
        MaterialAlertDialogBuilder(this)
            .setTitle(rec.rpId)
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                com.neo.browser.passkey.PasskeyStore.update(
                    this,
                    rec.copy(
                        rpName = etRpName.text.toString().trim().ifBlank { rec.rpId },
                        userName = etUser.text.toString().trim()
                    )
                )
                Toast.makeText(this, "已更新", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("删除") { _, _ ->
                com.neo.browser.passkey.PasskeyStore.delete(this, rec.id)
                passkeyManageCount?.text = "${com.neo.browser.passkey.PasskeyStore.listAll(this).size} 个"
                Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showExportPasskeyDialog() {
        val etPwd = android.widget.EditText(this).apply {
            hint = "设置备份加密密码"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("加密导出 Passkey")
            .setView(etPwd)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("导出并分享") { _, _ ->
                val pwd = etPwd.text.toString()
                if (pwd.isEmpty()) {
                    Toast.makeText(this, "请输入密码", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                runCatching {
                    val (count, json) = com.neo.browser.passkey.PasskeyStore.exportEncrypted(this, pwd)
                    if (count == 0) {
                        Toast.makeText(this, R.string.passkey_export_empty, Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    val outFile = java.io.File(cacheDir, "neo_passkeys_backup.json")
                    outFile.writeText(json, Charsets.UTF_8)
                    val uri = androidx.core.content.FileProvider.getUriForFile(
                        this, "$packageName.fileprovider", outFile
                    )
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = android.content.ClipData.newRawUri("neo_passkeys_backup", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(share, "导出 $count 个 Passkey"))
                }.onFailure {
                    Toast.makeText(this, "导出失败：${it.message}", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun showImportPasskeyDialog() {
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), 0)
        }
        val etJson = android.widget.EditText(this).apply {
            hint = "粘贴加密备份 JSON 内容"
            minLines = 3
            maxLines = 6
        }
        val etPwd = android.widget.EditText(this).apply {
            hint = "备份解密密码"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(etJson)
        box.addView(etPwd)
        MaterialAlertDialogBuilder(this)
            .setTitle("导入 Passkey 备份")
            .setView(box)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("导入") { _, _ ->
                runCatching {
                    val n = com.neo.browser.passkey.PasskeyStore.importEncrypted(
                        this, etJson.text.toString().trim(), etPwd.text.toString()
                    )
                    passkeyManageCount?.text = "${com.neo.browser.passkey.PasskeyStore.listAll(this).size} 个"
                    Toast.makeText(this, "已导入 $n 个 Passkey", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this, "导入失败：${it.message}", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
        refreshEngineUi(application as NeoApp)
        updatePasskeyUi()
        val unlocked = (application as NeoApp).browserRepository.matrixAccess.unlocked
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
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.downloadEngine.tasks.map { tasks ->
                    tasks.firstOrNull { task ->
                        task.managed?.kind == OtaUpdateManager.KIND_GECKO &&
                            (task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.RUNNING)
                    }
                }.distinctUntilChanged().collect { renderPluginDownload(app, it) }
            }
        }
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
                OtaUpdateManager.downloadPlugin(this, GeckoPluginLoader.getPluginDownloadUrl(this))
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
                    OtaUpdateManager.downloadPlugin(this, url)
                } else {
                    Toast.makeText(this, R.string.plugin_url_invalid, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun renderPluginDownload(app: NeoApp, task: DownloadTask?) {
        isDownloadingPlugin = task != null
        if (task == null) {
            refreshEngineUi(app)
            return
        }
        binding.btnSwitchEngine.isEnabled = false
        binding.btnSwitchEngine.text = getString(R.string.downloading_ellipsis)
        binding.progressEngineDownload.visibility = View.VISIBLE
        binding.progressEngineDownload.isIndeterminate = task.totalBytes <= 0
        binding.progressEngineDownload.progress = task.progressPercent
        binding.tvEngineStatus.text = if (task.totalBytes > 0) {
            getString(
                R.string.engine_download_progress_fmt,
                String.format("%.1f", task.downloadedBytes / (1024f * 1024f)),
                String.format("%.1f", task.totalBytes / (1024f * 1024f)),
                task.progressPercent
            )
        } else getString(R.string.engine_connecting_download)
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

    /** 自定义过滤规则管理：列表 + 逐条删除。 */
    private fun showCustomRulesDialog(repo: BrowserRepository) {
        val rules = repo.settings.value.customFilterRules
        if (rules.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.custom_rules_title)
                .setMessage(R.string.custom_rules_empty)
                .setPositiveButton(R.string.custom_rules_done, null)
                .show()
            return
        }
        val scroll = android.widget.ScrollView(this)
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        fun rebuild() {
            container.removeAllViews()
            val current = repo.settings.value.customFilterRules
            current.forEachIndexed { index, rule ->
                val row = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                }
                val text = android.widget.TextView(this).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                    )
                    text = "${rule.host}\n${rule.selector}"
                    textSize = 12f
                    setTextColor(
                        androidx.core.content.ContextCompat.getColor(
                            this@SettingsActivity,
                            R.color.neo_on_surface
                        )
                    )
                }
                val del = android.widget.ImageButton(this).apply {
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    setImageResource(R.drawable.ic_delete)
                    background = null
                    contentDescription = getString(R.string.delete_item)
                    setOnClickListener {
                        repo.updateSettings {
                            it.copy(customFilterRules = it.customFilterRules.filterIndexed { i, _ -> i != index })
                        }
                        rebuild()
                    }
                }
                row.addView(text)
                row.addView(del)
                container.addView(row)
            }
        }
        rebuild()
        scroll.addView(container)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.custom_rules_title)
            .setView(scroll)
            .setPositiveButton(R.string.custom_rules_done, null)
            .show()
    }

    private fun updatePasskeyUi() {
        val installed = PasskeyHookManager.isHookInstalled(this)
        binding.btnPasskeyUninstall.visibility = if (installed) View.VISIBLE else View.GONE
    }

    private fun startDownloadAndInstallHook() {
        if (isDownloadingHook) return
        isDownloadingHook = true
        binding.btnPasskeyInstall.isEnabled = false
        binding.btnPasskeyInstall.text = getString(R.string.downloading_ellipsis)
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
