package com.neo.browser.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.util.Rational
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.JsonParser
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.ai.AiSummarizerClient
import com.neo.browser.browser.BrowserTab
import com.neo.browser.browser.TabNavigation
import com.neo.browser.browser.TabSessionSnapshot
import com.neo.browser.browser.DarkReaderEngine
import com.neo.browser.browser.DeepAdFilter
import com.neo.browser.browser.TabCallbacks
import com.neo.browser.browser.WebViewTabSurface
import com.neo.browser.engine.EngineType
import com.neo.browser.engine.GeckoPluginLoader
import com.neo.browser.data.BrowserSettings
import com.neo.browser.data.LocaleHelper
import com.neo.browser.data.SearchEngine
import com.neo.browser.data.SpeedDialItem
import com.neo.browser.data.TabSessionStore
import com.neo.browser.data.UserAgentPreset
import com.neo.browser.data.WeatherClient
import com.neo.browser.databinding.ActivityMainBinding
import com.neo.browser.databinding.DialogGridMenuBinding
import com.neo.browser.databinding.DialogNewDownloadBinding
import com.neo.browser.databinding.DialogTabSwitcherBinding
import com.neo.browser.databinding.ItemGridMenuBinding
import com.neo.browser.databinding.ItemSpeedDialBinding
import com.neo.browser.databinding.ItemSuggestionBinding
import com.neo.browser.databinding.ItemTabCardBinding
import com.neo.browser.download.DownloadFormatter
import com.neo.browser.download.DownloadStatus
import com.neo.browser.extensions.BrowserTabHost
import com.neo.browser.extensions.XpiInstaller
import com.neo.browser.download.ManagedDownloads
import com.neo.browser.browser.NavigationTargets
import com.neo.browser.engine.GeckoExtensionActions
import com.neo.browser.extensions.InstalledExtension
import com.neo.browser.extensions.TabSnapshot
import com.neo.browser.passkey.CreatePasskeyActivity
import com.neo.browser.passkey.Fido2Ops
import com.neo.browser.passkey.GetPasskeyActivity
import com.neo.browser.passkey.PasskeyStore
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
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class MainActivity : AppCompatActivity(), TabCallbacks, BrowserTabHost {

    private lateinit var binding: ActivityMainBinding
    private lateinit var app: NeoApp

    private val tabs = mutableListOf<BrowserTab>()
    private val tabNavigation = TabNavigation()
    private lateinit var toolbar: BrowserToolbar
    private val closedTabUrls = ArrayDeque<String>()
    private var activeTabIndex = -1
    private var blockedAdsCount = 0
    private var pickerActiveTabId = -1

    private var filePathCallback: ((Array<Uri>?) -> Unit)? = null
    private var customView: View? = null
    private var customViewExitCallback: (() -> Unit)? = null

    private var amoPage: Pair<Int, String>? = null
    private var amoRequest: kotlinx.coroutines.Job? = null
    private var pendingAmoAddon: AmoAddon? = null
    private var amoDownloading = false
    private var amoBottomInset = 0
    private var geckoVersions: Map<String, String>? = null
    private var geckoRefresh = 0
    private var suggestJob: kotlinx.coroutines.Job? = null
    private var aiSummaryJob: kotlinx.coroutines.Job? = null
    private var aiSummarySession: AiSummarizerClient.CancellableSession? = null
    private lateinit var articleActions: ArticleActions
    private var isAiStreaming = false
    private var lastAiQuestion: String? = null
    private var weatherLoadJob: kotlinx.coroutines.Job? = null
    private var weatherFetchedOnce = false
    private var weatherLastFailAt = 0L
    private var previouslyCompletedDownloadIds: Set<String> = emptySet()
    private var downloadObserverReady = false
    private var pendingUpdatePlan: OtaUpdateManager.UpdatePlan? = null
    private var isBottomBarHidden = false
    private var isTopBarMode = false
    private var lastStatusBarTop = 0
    private lateinit var backCallback: OnBackPressedCallback

    companion object {
        internal const val ACTION_MANAGE_EXTENSIONS = "com.neo.browser.MANAGE_EXTENSIONS"
        // 暂时屏蔽主页天气与问 AI 功能，改回 true 即可恢复
        private const val HOME_WEATHER_ASK_AI_ENABLED = false
    }

    private val speedDialAdapter = SpeedDialAdapter()
    private val suggestionAdapter = SuggestionAdapter()

    private val amoClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        filePathCallback?.invoke(uris)
        filePathCallback = null
    }

    private val openUrlActivityLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val url = result.data?.getStringExtra("open_url")
        if (result.resultCode == RESULT_OK && !url.isNullOrBlank()) {
            if (result.data?.getBooleanExtra("open_in_new_tab", false) == true) {
                openNewTab(url, currentTab()?.isIncognito == true, switchTo = true, openerId = currentTab()?.id)
            } else loadInActiveTab(url)
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeAccentHelper.applyEngineAccentTheme(this)
        enableEdgeToEdge()
        app = application as NeoApp
        com.neo.browser.browser.AdBlocker.init(this)
        if (AppLockManager.needsDataRecovery(this)) {
            recoverSealedData()
            return
        }
        initMainActivity()
    }

    /**
     * 一次性数据恢复：指纹锁功能已停用（FORCE_DISABLED），但历史数据可能仍处于
     * 加密态；验证一次指纹将数据解密还原，此后不再触发。
     */
    private fun recoverSealedData() {
        AppLockManager.promptAuth(this, getString(R.string.lock_title)) { ok ->
            if (ok) {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching { app.browserRepository.unsealAll(this@MainActivity) }
                    withContext(Dispatchers.Main) {
                        app.browserRepository.reloadAll()
                        initMainActivity()
                    }
                }
            } else {
                initMainActivity()
            }
        }
    }

    /** 指纹锁门禁：验证通过前不加载主界面。 */
    private fun setupLockGate() {
        setContentView(R.layout.activity_lock)
        val btn = findViewById<View>(R.id.btnUnlock)
        btn.setOnClickListener { promptUnlock() }
        btn.post { promptUnlock() }
    }

    private fun promptUnlock() {
        AppLockManager.promptAuth(this, getString(R.string.lock_title)) { ok ->
            if (ok) {
                app.browserRepository.reloadAll()
                initMainActivity()
            }
            // 验证失败/取消：停留在锁屏，点按“解锁”重试
        }
    }

    override fun onStart() {
        super.onStart()
        // 验证超时：回前台时重新上锁（杀进程后冷启动自然走门禁）
        if (::binding.isInitialized &&
            AppLockManager.isLockActive(this) &&
            AppLockManager.isAuthExpired(this)
        ) {
            finishAffinity()
        }
    }

    private fun initMainActivity() {
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        toolbar = BrowserToolbar(binding)
        articleActions = ArticleActions(this, binding, ::currentTab, ::loadInActiveTab, ::startAiPageSummary)

        blockedAdsCount = app.browserRepository.settings.value.blockedAdsTotal

        // Gecko 本地代理拦截计数 → 复用已有拦截计数 UI/落盘管线
        com.neo.browser.browser.GeckoAdProxy.blockedListener = { url ->
            if (!isFinishing && !isDestroyed) {
                runOnUiThread { onBlockedAdIncrement() }
            }
        }

        setupInsets()
        app.extensionManager.tabHost = this
        unsubscribeExtensions = (app.geckoRuntime as? GeckoExtensionActions)
            ?.observeExtensionChanges { refreshGeckoExtensions() }

        setupStartPage()
        setupBottomBarAndGestures()
        setupSearchOverlay()
        setupFindInPage()
        setupAmoBanner()
        setupAiSummaryOverlay()
        setupHomeWeatherAndAskAi()
        setupBackHandler()
        observeRepositories()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val incoming = intent?.takeUnless {
            it.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        }
        val data = incoming?.data
        val externalPage = data != null && data.scheme in setOf("http", "https") &&
            !NavigationTargets.remoteXpi(data.toString(), incoming.type)
        restoreSessionOrHome(createHomeIfEmpty = !externalPage)
        sessionReady = true
        // Capture the restored selection before an incoming intent opens a provisional tab.
        persistTabSession(flush = false)
        handleIncomingIntent(incoming)
        // Configuration changes should not reopen an attachment, import, or external tab.
        if (data != null || incoming?.action == ACTION_MANAGE_EXTENSIONS) {
            setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
        }
        OtaUpdateManager.scheduleSilentStartupCheck(this) { plan ->
            pendingUpdatePlan = plan
            syncUiToActiveTab()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        currentTab()?.setBackgrounded(false)
        if (::binding.isInitialized) refreshGeckoExtensions()
        checkGeckoPluginUpdate()
    }

    private var geckoPluginUpdateCheckedThisSession = false

    /**
     * 启动时静默检查 Gecko 内核插件是否有可用 OTA 更新；
     * 不与主应用版本号强制同步，未检测到更新时绝不打扰用户。
     */
    private fun checkGeckoPluginUpdate() {
        if (geckoPluginUpdateCheckedThisSession) return
        if (com.neo.browser.BuildConfig.DEBUG) return
        geckoPluginUpdateCheckedThisSession = true
        lifecycleScope.launch {
            val plan = runCatching {
                OtaUpdateManager.fetchPluginUpdatePlan(this@MainActivity)
            }.getOrNull() ?: return@launch
            if (isFinishing || isDestroyed) return@launch
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("Gecko 内核插件可更新")
                .setMessage("检测到新版本 Gecko 内核插件（${plan.versionName}），是否现在下载更新？")
                .setPositiveButton("更新") { _, _ ->
                    OtaUpdateManager.startPluginUpdate(this@MainActivity, plan)
                }
                .setNegativeButton("稍后", null)
                .show()
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == ACTION_MANAGE_EXTENSIONS) {
            openUrlActivityLauncher.launch(Intent(this, ExtensionsActivity::class.java))
            return
        }
        val data = intent.data ?: return
        val str = data.toString()
        when {
            NavigationTargets.remoteXpi(str, intent.type) -> onXpiUrlIntercepted(str)
            data.scheme == "http" || data.scheme == "https" ->
                openNewTab(str, incognito = false, switchTo = true)
            data.scheme == "content" || data.scheme == "file" -> {
                if (data.lastPathSegment?.endsWith(".xpi", true) != true &&
                    intent.type != "application/x-xpinstall") return
                lifecycleScope.launch {
                    try {
                        val name = XpiInstaller.install(app, data)
                        refreshGeckoExtensions()
                        Toast.makeText(this@MainActivity, "已安装到 ${app.activeEngineType.displayName} · $name", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, "扩展安装失败 · ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun setupInsets() {
        EdgeToEdgeHelper.configureSystemBars(this)
        // 允许网页内容绘制到 contentArea 的顶部 padding 区域（状态栏后方），否则负 margin 的部分会被裁剪
        binding.contentArea.clipToPadding = false
        val horizPad = (8 * resources.displayMetrics.density).toInt()
        val bottomPadExtra = (8 * resources.displayMetrics.density).toInt()
        val topPad8 = (8 * resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val imeAndBars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            binding.contentArea.setPadding(bars.left, bars.top, bars.right, 0)
            lastStatusBarTop = bars.top
            if (isTopBarMode) {
                // 顶栏模式：dock 全宽贴边，玻璃面与状态栏完全融合（左右无缝隙）
                binding.bottomBar.setPadding(0, 0, 0, 0)
                applyDockTopInset(bars.top)
            } else {
                binding.bottomBar.setPadding(
                    bars.left + horizPad,
                    (6 * resources.displayMetrics.density).toInt(),
                    bars.right + horizPad,
                    imeAndBars.bottom + bottomPadExtra
                )
                applyDockTopInset(0)
            }
            amoBottomInset = imeAndBars.bottom
            positionToolbarCompanions()
            updateWebViewport()
            positionAmoBanner()
            binding.aiSummaryOverlay.setPadding(
                bars.left,
                bars.top + topPad8,
                bars.right,
                bars.bottom
            )
            binding.searchOverlay.setPadding(imeAndBars.left, imeAndBars.top, imeAndBars.right, imeAndBars.bottom)
            val islandLp =
                binding.downloadIsland.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            val islandGap = (6 * resources.displayMetrics.density).toInt()
            val topMargin = if (isTopBarMode) {
                binding.bottomBarDock.layoutParams.height + islandGap
            } else {
                bars.top + islandGap
            }
            if (islandLp.topMargin != topMargin) {
                islandLp.topMargin = topMargin
                binding.downloadIsland.layoutParams = islandLp
            }
            insets
        }
    }

    /** 顶栏模式下把 dock 向上延伸覆盖状态栏区域（配合直角背景与状态栏合成一体）；底栏模式恢复 56dp 常规高度。 */
    private fun applyDockTopInset(statusBarTop: Int) {
        val d = resources.displayMetrics.density
        val lp = binding.bottomBarDock.layoutParams as FrameLayout.LayoutParams
        val scale = if (::app.isInitialized) {
            app.browserRepository.settings.value.dockButtonScalePercent.coerceIn(70, 150) / 100f
        } else 1f
        val baseH = (56 * scale).coerceIn(52f, 82f).times(d).toInt()
        val targetH = if (isTopBarMode) statusBarTop + baseH else baseH
        if (lp.height != targetH) {
            lp.height = targetH
            binding.bottomBarDock.layoutParams = lp
        }
        val pad = (4 * d).toInt()
        val left = if (isTopBarMode) binding.contentArea.paddingLeft else 0
        val right = if (isTopBarMode) binding.contentArea.paddingRight else 0
        binding.bottomBarDock.setPadding(pad + left, if (isTopBarMode) statusBarTop else 0, pad + right, 0)
    }

    // Bottom sheets, find-in-page and contextual prompts stay above the keyboard in either mode.
    private fun positionToolbarCompanions() {
        val parent = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
        val unset = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
        for (view in listOf(binding.findInPageBar, binding.articlePrompt, binding.tvPillQuoteToast)) {
            val lp = view.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            lp.bottomToTop = if (isTopBarMode) unset else binding.bottomBar.id
            lp.bottomToBottom = if (isTopBarMode) parent else unset
            lp.bottomMargin = (8 * resources.displayMetrics.density).toInt() + if (isTopBarMode) amoBottomInset else 0
            view.layoutParams = lp
        }
    }

    /** Keep fixed page headers and footers clear of both toolbar positions. */
    private fun updateWebViewport() {
        val lp = binding.webViewContainer.layoutParams as FrameLayout.LayoutParams
        val dockHeight = binding.bottomBarDock.layoutParams.height
        val visible = !isBottomBarHidden && !inPipMode
        val top = if (visible && isTopBarMode) (dockHeight - lastStatusBarTop).coerceAtLeast(0) else 0
        val bottom = if (visible && !isTopBarMode) dockHeight + binding.bottomBar.paddingTop + binding.bottomBar.paddingBottom else amoBottomInset
        if (lp.topMargin != top || lp.bottomMargin != bottom) {
            lp.topMargin = top
            lp.bottomMargin = bottom
            binding.webViewContainer.layoutParams = lp
        }
    }

    /** 底栏 dock 的玻璃背景；顶栏模式下扁平化（全直角、无描边），与状态栏完全融合。 */
    private fun applyDockGlassBackground(matrixEnabled: Boolean) {
        if (isTopBarMode && !matrixEnabled) {
            binding.bottomBarDock.setBackgroundColor(ContextCompat.getColor(this, R.color.neo_surface))
            return
        }
        binding.bottomBarDock.background = LiquidGlassDrawable(
            this,
            cornerDp = 28f,
            isInnerPill = false,
            isMatrixTheme = matrixEnabled,
            opacityPercent = app.browserRepository.settings.value.bottomBarGlassOpacity,
            flat = isTopBarMode
        )
    }

    /**
     * 液态玻璃库（QWEA0/Liquid-Glass-Android）背景模式切换：
     * 底栏模式且未开启 Matrix 时，主页（普通视图，库可真实折射）与
     * System WebView 引擎（Bluepill）下启用库玻璃；
     * Gecko（Redpill）网页页因 SurfaceView 像素不在视图树中无法捕获，回退自绘 LiquidGlassDrawable。
     */
    private fun updateDockGlassMode() {
        val settings = app.browserRepository.settings.value
        val matrix = settings.matrixThemeEnabled
        val isHome = currentTab()?.isHome == true ||
                binding.startPageOverlay.visibility == View.VISIBLE
        binding.bottomBar.setBackgroundColor(when {
            isHome || isTopBarMode -> Color.TRANSPARENT
            matrix -> MatrixThemeManager.BG_CANVAS
            else -> ContextCompat.getColor(this, R.color.neo_surface)
        })
        val webViewEngine = app.activeEngineType == com.neo.browser.engine.EngineType.WEBVIEW
        val useLibraryGlass = !isTopBarMode && !matrix && (isHome || webViewEngine)
        if (useLibraryGlass) {
            configureDockGlass()
            binding.dockGlass.visibility = View.VISIBLE
            binding.bottomBarDock.background = null
            // v2.0.11 的 WebView 背景缓存要求：有界背景容器开启硬件层，捕获源指向其上方祖先
            binding.webViewContainer.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        } else {
            binding.dockGlass.visibility = View.GONE
            binding.webViewContainer.setLayerType(View.LAYER_TYPE_NONE, null)
            applyDockGlassBackground(matrix)
            applyDockForegroundColors(null)
        }
    }

    /** 库玻璃参数：背景源为 contentArea（网页与起始页都在其中），不透明度滑杆映射为染色强度。 */
    private fun configureDockGlass() {
        val glass = binding.dockGlass
        glass.backdropSource = binding.contentArea
        glass.enableDynamicBackground = true
        glass.collectFrameStats = false
        glass.enableAdaptiveTint = true
        // 关闭边缘高光与折返镜像环：避免 dock 圆角处出现游离白弧/尖刺伪影（可读性优先）
        glass.enableEdgeHighlight = false
        glass.refractionNoFold = true
        // 背景明暗翻转时联动底栏前景图标配色，保证任意网页背景下的可读性
        glass.glassAppearanceListener = { overLight -> applyDockForegroundColors(overLight) }
        val d = resources.displayMetrics.density
        glass.cornerRadius = 28f * d
        val surface = ContextCompat.getColor(this, R.color.neo_surface)
        val pct = app.browserRepository.settings.value.bottomBarGlassOpacity.coerceIn(0, 100) / 100f
        glass.setGlassTint(surface, pct)
        syncDockGlassBounds()
    }

    /**
     * 底栏前景图标配色：isOverLight=null 恢复主题默认；
     * 库玻璃开启时按背景明暗翻转（亮背景深图标 / 暗背景白图标）。
     */
    private fun applyDockForegroundColors(isOverLight: Boolean?) {
        toolbar.tint(isOverLight, app.browserRepository.settings.value.matrixThemeEnabled)
    }

    /** 玻璃背景尺寸同步为 dock 实测大小（dock 高度随顶栏模式/按钮缩放动态变化）。 */
    private fun syncDockGlassBounds() {
        val w = binding.bottomBarDock.width
        val h = binding.bottomBarDock.height
        if (w <= 0 || h <= 0) return
        val lp = binding.dockGlass.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            binding.dockGlass.layoutParams = lp
        }
    }

    private fun applyAddressPillBackground(matrixEnabled: Boolean) {
        binding.addressBarPill.background = if (matrixEnabled) {
            MatrixThemeManager.createHudCardDrawable(this, cornerDp = 14f,
                fillColor = MatrixThemeManager.BG_PILL, strokeColor = MatrixThemeManager.BORDER_CYAN)
        } else GradientDrawable().apply {
            cornerRadius = 32 * resources.displayMetrics.density
            setColor(ContextCompat.getColor(this@MainActivity, R.color.neo_surface_variant))
        }
    }

    private fun setupStartPage() {
        binding.rvSpeedDial.layoutManager = GridLayoutManager(this, 4)
        binding.rvSpeedDial.adapter = speedDialAdapter

        binding.startSearchBox.setOnClickListener { openSearchOverlay() }
        binding.ivStartEngineIcon.setOnClickListener { anchor ->
            HapticHelper.tick(anchor)
            val popup = android.widget.PopupMenu(this, anchor)
            SearchEngine.entries.forEachIndexed { idx, engine ->
                popup.menu.add(0, idx, idx, engine.displayName)
            }
            popup.setOnMenuItemClickListener { item ->
                val chosen = SearchEngine.entries[item.itemId]
                app.browserRepository.updateSettings { it.copy(searchEngineId = chosen.id) }
                Toast.makeText(this, "已切换搜索引擎为 ${chosen.displayName}", Toast.LENGTH_SHORT).show()
                true
            }
            popup.show()
        }
        binding.chipStartAmo.setOnClickListener {
            loadInActiveTab("https://addons.mozilla.org/zh-CN/android/")
        }
        binding.chipStartDownloads.setOnClickListener {
            startActivity(Intent(this, DownloadManagerActivity::class.java))
        }
        binding.chipStartBookmarks.setOnClickListener {
            openUrlActivityLauncher.launch(Intent(this, BookmarksHistoryActivity::class.java))
        }
        binding.cardStartExtensions.setOnClickListener {
            HapticHelper.tick(it)
            openUrlActivityLauncher.launch(Intent(this, ExtensionsActivity::class.java))
        }
        binding.cardStartPrivacy.setOnClickListener {
            HapticHelper.tick(it)
            val next = !app.browserRepository.settings.value.adBlockEnabled
            app.browserRepository.updateSettings { s -> s.copy(adBlockEnabled = next) }
            Toast.makeText(
                this,
                if (next) R.string.adblock_toast_on else R.string.adblock_toast_off,
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.pillEngineBadge.setOnClickListener {
            HapticHelper.confirm(it)
            binding.pillEngineBadge.playTapFeedback()
            val isRedPill = app.activeEngineType == com.neo.browser.engine.EngineType.GECKO
            if (app.browserRepository.settings.value.matrixThemeEnabled) {
                binding.matrixCrtOverlay.triggerGlitchBurst()
                launchPillEffect(isRedPill, matrixMode = true)
            } else {
                launchPillEffect(isRedPill, matrixMode = false)
                showMatrixQuoteToast()
            }
        }
        binding.pillEngineBadge.setOnLongClickListener {
            HapticHelper.tick(it)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.pill_hide_title)
                .setMessage(R.string.pill_hide_message)
                .setPositiveButton(R.string.pill_hide_confirm) { _, _ ->
                    app.browserRepository.updateSettings { s -> s.copy(showHomePillBadge = false) }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            true
        }

        binding.btnDockBookmarks.setOnClickListener {
            HapticHelper.tick(it)
            openUrlActivityLauncher.launch(Intent(this, BookmarksHistoryActivity::class.java))
        }
        binding.btnDockDownloads.setOnClickListener {
            HapticHelper.tick(it)
            startActivity(Intent(this, DownloadManagerActivity::class.java))
        }
        binding.btnDockExtensions.setOnClickListener {
            HapticHelper.tick(it)
            showQuickExtensionSheet()
        }
        binding.btnDockSettings.setOnClickListener {
            HapticHelper.tick(it)
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.startPageOverlay.setOnScrollChangeListener { _, _, _, _, _ ->
            binding.matrixCrtOverlay.notifyScrolling()
            updateHomeDockSwap()
        }

        // Layout order: neo -> 留白(homeTopSpacer) -> 搜索栏 -> 书签栏 -> 留白(homeFoldSpacer) -> 其他设置
        // Ensure 其他设置 starts strictly below startPageOverlay.height so it never overlaps bottomBar
        binding.startPageOverlay.viewTreeObserver.addOnGlobalLayoutListener {
            // 顶栏模式下把主页内容整体下移，避免被悬浮顶栏遮挡
            val fallbackBarH = (76 * resources.displayMetrics.density).toInt()
            val desiredTopPad = if (isTopBarMode) {
                (binding.bottomBarDock.layoutParams.height - lastStatusBarTop).coerceAtLeast(0)
            } else 0
            if (binding.startPageOverlay.paddingTop != desiredTopPad) {
                binding.startPageOverlay.setPadding(0, desiredTopPad, 0, 0)
                return@addOnGlobalLayoutListener
            }
            val fullH = binding.startPageOverlay.height
            val bottomBarH = binding.bottomBar.height.takeIf { it > 0 } ?: fallbackBarH
            val usableTopH = if (isTopBarMode) fullH else fullH - bottomBarH
            val speedDialH = binding.cardSpeedDial.height
            val searchH = binding.startSearchBox.height
            val heroBottom = binding.homeTopSpacer.top

            if (fullH > 0 && speedDialH > 0 && searchH > 0 && heroBottom > 0) {
                val minGap = (16 * resources.displayMetrics.density).toInt()
                val rawRemaining = (usableTopH - heroBottom - searchH - speedDialH - minGap * 2)
                val topSpacerH = (rawRemaining * 0.35f).toInt()
                    .coerceIn(
                        (16 * resources.displayMetrics.density).toInt(),
                        (56 * resources.displayMetrics.density).toInt()
                    )
                val lpTop = binding.homeTopSpacer.layoutParams
                if (kotlin.math.abs(lpTop.height - topSpacerH) > 6) {
                    lpTop.height = topSpacerH
                    binding.homeTopSpacer.layoutParams = lpTop
                    return@addOnGlobalLayoutListener
                }

                val speedDialBottom = binding.cardSpeedDial.bottom
                if (speedDialBottom > 0) {
                    val desiredFold = (fullH - speedDialBottom).coerceAtLeast(minGap)
                    val lpFold = binding.homeFoldSpacer.layoutParams
                    if (kotlin.math.abs(lpFold.height - desiredFold) > 6) {
                        lpFold.height = desiredFold
                        binding.homeFoldSpacer.layoutParams = lpFold
                    }
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBottomBarAndGestures() {
        updateDockGlassMode()
        applyAddressPillBackground(false)
        binding.bottomBarDock.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncDockGlassBounds()
        }

        binding.btnSeekBack.setOnClickListener {
            HapticHelper.tick(it)
            currentTab()?.evaluateScript(seekVideoJs(-10), null)
        }
        binding.btnSeekFwd.setOnClickListener {
            HapticHelper.tick(it)
            currentTab()?.evaluateScript(seekVideoJs(10), null)
        }
        binding.btnVideoPlayPause.setOnClickListener {
            HapticHelper.tick(it)
            currentTab()?.evaluateScript(toggleVideoJs(), null)
            videoBarShowingPause = !videoBarShowingPause
            binding.btnVideoPlayPause.setImageResource(
                if (videoBarShowingPause) R.drawable.ic_pause else R.drawable.ic_play
            )
        }
        binding.btnVideoSpeed.setOnClickListener { anchor ->
            HapticHelper.tick(anchor)
            val rates = floatArrayOf(0.8f, 1f, 1.25f, 1.7f, 1.75f, 2f)
            val popup = android.widget.PopupMenu(this, anchor)
            rates.forEachIndexed { i, rate -> popup.menu.add(i, i, i, formatSpeed(rate)) }
            popup.setOnMenuItemClickListener { mi ->
                val rate = rates[mi.itemId]
                videoBarSpeed = rate
                binding.btnVideoSpeed.text = formatSpeed(rate)
                currentTab()?.evaluateScript(speedVideoJs(rate), null)
                true
            }
            popup.show()
        }

        binding.btnBrowseForward.setOnClickListener {
            HapticHelper.tick(it)
            currentTab()?.goForward()
            syncUiToActiveTab()
        }
        binding.btnBrowseForward.setOnLongClickListener {
            if (currentTab()?.isHome == true) return@setOnLongClickListener false
            showTabHistoryDialog()
            true
        }
        binding.btnAddressReload.setOnClickListener {
            val tab = currentTab() ?: return@setOnClickListener
            HapticHelper.tick(it)
            if (tab.progress in 1..99) tab.stopLoading() else tab.reload()
        }
        binding.btnQuickNewTab.setOnClickListener {
            HapticHelper.tick(it)
            openNewTab(BrowserTab.HOME_URL, incognito = currentTab()?.isIncognito == true, switchTo = true)
        }

        binding.btnTabs.setOnClickListener {
            HapticHelper.tick(it)
            showTabSwitcher()
        }
        binding.btnTabs.setOnLongClickListener {
            HapticHelper.confirm(it)
            openNewTab(BrowserTab.HOME_URL, incognito = currentTab()?.isIncognito == true, switchTo = true)
            true
        }

        binding.btnMenu.setOnLongClickListener { anchor ->
            HapticHelper.confirm(anchor)
            android.widget.PopupMenu(this, anchor).apply {
                menu.add(if (isTopBarMode) R.string.toolbar_move_down else R.string.toolbar_move_up)
                setOnMenuItemClickListener {
                    app.browserRepository.updateSettings { it.copy(topBarModeEnabled = !it.topBarModeEnabled) }
                    true
                }
                show()
            }
            true
        }
        binding.btnMenu.setOnClickListener {
            HapticHelper.tick(it)
            showGridMenu()
        }

        binding.addressBarPill.setOnClickListener { openSearchOverlay() }
        // Swipe toward the page to show tabs, in either toolbar position.
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var handledGesture = false
        var moved = false
        val longPressRunnable = Runnable {
            if (!handledGesture && app.browserRepository.settings.value.circleToSearchEnabled) {
                handledGesture = true
                binding.addressBarPill.animate()
                    .scaleX(1f).scaleY(1f)
                    .setDuration(220)
                    .setInterpolator(android.view.animation.OvershootInterpolator(2.2f))
                    .start()
                HapticHelper.confirm(binding.addressBarPill)
                startCircleToSearch()
            }
        }
        binding.addressBarPill.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    handledGesture = false
                    moved = false
                    binding.addressBarPill.animate()
                        .scaleX(0.985f).scaleY(0.985f)
                        .setDuration(140)
                        .start()
                    binding.addressBarPill.removeCallbacks(longPressRunnable)
                    binding.addressBarPill.postDelayed(
                        longPressRunnable,
                        ViewConfiguration.getLongPressTimeout().toLong()
                    )
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!handledGesture) {
                        val dx = ev.rawX - downX
                        val dy = ev.rawY - downY
                        if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                            moved = true
                            binding.addressBarPill.removeCallbacks(longPressRunnable)
                            binding.addressBarPill.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
                        }
                        if (abs(dx) > touchSlop * 3 && abs(dx) > abs(dy) * 1.5f) {
                            handledGesture = true
                            if (dx < 0 && activeTabIndex < tabs.size - 1) {
                                HapticHelper.tick(binding.addressBarPill)
                                switchToTab(activeTabIndex + 1)
                            } else if (dx > 0 && activeTabIndex > 0) {
                                HapticHelper.tick(binding.addressBarPill)
                                switchToTab(activeTabIndex - 1)
                            }
                        } else if ((if (isTopBarMode) dy else -dy) > touchSlop * 3 && abs(dy) > abs(dx) * 1.5f) {
                            handledGesture = true
                            HapticHelper.confirm(binding.addressBarPill)
                            showTabSwitcher()
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    binding.addressBarPill.removeCallbacks(longPressRunnable)
                    binding.addressBarPill.animate()
                        .scaleX(1f).scaleY(1f)
                        .setDuration(220)
                        .setInterpolator(android.view.animation.OvershootInterpolator(2.2f))
                        .start()
                    if (!handledGesture && !moved) binding.addressBarPill.performClick()
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    binding.addressBarPill.removeCallbacks(longPressRunnable)
                    binding.addressBarPill.animate()
                        .scaleX(1f).scaleY(1f)
                        .setDuration(200)
                        .setInterpolator(android.view.animation.OvershootInterpolator(2.0f))
                        .start()
                    false
                }

                else -> false
            }
        }
    }

    private fun setupSearchOverlay() {
        binding.rvSuggestions.layoutManager = LinearLayoutManager(this)
        binding.rvSuggestions.adapter = suggestionAdapter

        // Populate search engine chips with pre-embedded favicons
        SearchEngine.entries.forEach { engine ->
            val chip = Chip(this).apply {
                text = engine.displayName
                chipIcon = androidx.core.content.ContextCompat.getDrawable(this@MainActivity, engineIconRes(engine))
                isChipIconVisible = true
                isCheckable = true
                tag = engine.id
                isChecked = (engine.id == app.browserRepository.settings.value.searchEngineId)
                setOnClickListener {
                    app.browserRepository.updateSettings { it.copy(searchEngineId = engine.id) }
                    updateSuggestions(binding.etSearchInput.text?.toString().orEmpty())
                }
            }
            binding.chipGroupEngines.addView(chip)
        }

        binding.etSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val txt = s?.toString().orEmpty()
                binding.btnClearInput.visibility = if (txt.isEmpty()) View.GONE else View.VISIBLE
                binding.btnSearchGo.setText(when {
                    txt.isBlank() -> R.string.cancel
                    isExplicitAddress(txt) || looksLikeUrl(txt) -> R.string.toolbar_visit
                    else -> R.string.toolbar_search
                })
                applySmartAddressTextSize(txt)
                updateSuggestions(txt)
            }

            override fun afterTextChanged(s: Editable?) {}
        })

        binding.etSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE
            ) {
                submitSearchInput()
                true
            } else false
        }
        binding.etSearchInput.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN) {
                submitSearchInput()
                true
            } else false
        }

        binding.btnClearInput.setOnClickListener {
            binding.etSearchInput.setText("")
        }

        binding.btnSearchGo.setOnClickListener {
            val txt = binding.etSearchInput.text?.toString()?.trim().orEmpty()
            if (txt.isEmpty()) {
                closeSearchOverlay()
            } else {
                submitSearchInput()
            }
        }
    }

    private fun applySmartAddressTextSize(txt: String) {
        val sp = when {
            txt.length > 70 -> 12f
            txt.length > 35 -> 13.5f
            else -> 15f
        }
        binding.etSearchInput.textSize = sp
    }

    private fun openSearchOverlay(prefill: String? = null) {
        articleActions.hidePrompt()
        val tab = currentTab()
        val initial = prefill ?: if (tab != null && !tab.isHome) tab.currentUrl else ""
        binding.etSearchInput.setText(initial)
        applySmartAddressTextSize(initial)
        binding.etSearchInput.selectAll()
        binding.bottomBar.visibility = View.GONE
        binding.searchOverlay.visibility = View.VISIBLE
        binding.searchOverlay.bringToFront()
        updateBackCallbackState()

        // Sync engine selection
        val curEngineId = app.browserRepository.settings.value.searchEngineId
        for (i in 0 until binding.chipGroupEngines.childCount) {
            val chip = binding.chipGroupEngines.getChildAt(i) as? Chip
            if (chip?.tag == curEngineId) {
                chip.isChecked = true
            }
        }

        // Check clipboard URL
        checkClipboardPrompt()
        updateSuggestions(initial)

        binding.etSearchInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        binding.etSearchInput.post {
            imm.showSoftInput(binding.etSearchInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun closeSearchOverlay() {
        suggestJob?.cancel()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.etSearchInput.windowToken, 0)
        binding.searchOverlay.visibility = View.GONE
        binding.bottomBar.visibility = View.VISIBLE
        updateWebViewport()
        updateBackCallbackState()
    }

    private fun checkClipboardPrompt() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.trim()
        if (!clipText.isNullOrBlank() && (clipText.startsWith("http://") || clipText.startsWith("https://"))) {
            binding.clipboardBanner.visibility = View.VISIBLE
            binding.tvClipboardUrl.text = clipText
            binding.clipboardBanner.setOnClickListener {
                closeSearchOverlay()
                loadInActiveTab(clipText)
            }
        } else {
            binding.clipboardBanner.visibility = View.GONE
        }
    }

    private fun updateSuggestions(rawQuery: String) {
        val q = rawQuery.trim()
        val localList = buildLocalSuggestions(q)
        suggestionAdapter.submit(localList)

        suggestJob?.cancel()
        if (q.isEmpty() || isExplicitAddress(q) || looksLikeUrl(q) || currentTab()?.isIncognito == true) {
            return
        }

        val engine = SearchEngine.fromId(app.browserRepository.settings.value.searchEngineId)
        suggestJob = lifecycleScope.launch {
            kotlinx.coroutines.delay(180)
            val remote = withContext(Dispatchers.IO) { fetchOnlineSuggestions(q, engine) }
            if (binding.searchOverlay.visibility == View.VISIBLE &&
                binding.etSearchInput.text?.toString()?.trim() == q &&
                remote.isNotEmpty()
            ) {
                val merged = buildLocalSuggestions(q).toMutableList()
                remote.forEach { word ->
                    val searchUrl = engine.searchUrlTemplate.replace("%s", Uri.encode(word))
                    if (merged.none { it.title.equals(word, ignoreCase = true) }) {
                        merged.add(SuggestionRow(word, searchUrl, SuggestionKind.ONLINE_SEARCH, queryText = word))
                    }
                }
                suggestionAdapter.submit(merged)
            }
        }
    }

    private fun buildLocalSuggestions(q: String): List<SuggestionRow> {
        val list = mutableListOf<SuggestionRow>()
        if (q.isNotEmpty()) {
            val engine = SearchEngine.fromId(app.browserRepository.settings.value.searchEngineId)
            val targetUrl = resolveUserInputToUrl(q)
            val label = if (isExplicitAddress(q) || looksLikeUrl(q)) {
                targetUrl
            } else {
                getString(R.string.toolbar_search_with, engine.displayName, q)
            }
            list.add(SuggestionRow(label, targetUrl, SuggestionKind.DIRECT_ACTION, queryText = q))
        }

        val bookmarks = app.browserRepository.bookmarks.value
        val history = if (currentTab()?.isIncognito == true) emptyList() else app.browserRepository.history.value

        bookmarks.filter {
            q.isEmpty() || it.title.contains(q, true) || it.url.contains(q, true)
        }.take(4).forEach {
            list.add(SuggestionRow(it.title, it.url, SuggestionKind.BOOKMARK))
        }

        history.asSequence()
            .filter { q.isEmpty() || it.title.contains(q, true) || it.url.contains(q, true) }
            .distinctBy { it.url }
            .filter { h -> list.none { it.url == h.url } }
            .take(if (q.isEmpty()) 6 else 3)
            .forEach {
                list.add(SuggestionRow(it.title, it.url, SuggestionKind.HISTORY))
            }
        return list
    }

    private fun fetchOnlineSuggestions(query: String, engine: SearchEngine): List<String> {
        val encoded = Uri.encode(query)
        val url = when (engine) {
            SearchEngine.BAIDU, SearchEngine.SOGOU ->
                "https://suggestion.baidu.com/su?wd=$encoded&action=opensearch"

            SearchEngine.GOOGLE ->
                "https://suggestqueries.google.com/complete/search?client=firefox&q=$encoded"

            else ->
                "https://api.bing.com/osjson.aspx?query=$encoded&market=zh-CN"
        }
        return try {
            val req = Request.Builder().url(url).build()
            amoClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string() ?: return emptyList()
                val arr = JsonParser.parseString(body).asJsonArray
                if (arr.size() < 2 || !arr[1].isJsonArray) return emptyList()
                arr[1].asJsonArray.mapNotNull {
                    if (it.isJsonPrimitive) it.asString else null
                }.take(8)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun submitSearchInput() {
        val raw = binding.etSearchInput.text?.toString()?.trim().orEmpty()
        closeSearchOverlay()
        if (raw.isEmpty()) return
        val targetUrl = resolveUserInputToUrl(raw)
        loadInActiveTab(targetUrl)
    }

    private fun isExplicitAddress(input: String) = input.startsWith("http://", true) ||
        input.startsWith("https://", true) || input.startsWith("neo://", true)

    private fun resolveUserInputToUrl(input: String): String {
        if (isExplicitAddress(input)) {
            return input
        }
        if (looksLikeUrl(input)) {
            return "https://$input"
        }
        val engine = SearchEngine.fromId(app.browserRepository.settings.value.searchEngineId)
        val encoded = Uri.encode(input)
        return engine.searchUrlTemplate.replace("%s", encoded)
    }

    private fun looksLikeUrl(input: String): Boolean {
        if (input.contains(' ')) return false
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return false
        // localhost（含端口/路径）
        if (Regex("^localhost(:\\d+)?(/.*)?$", RegexOption.IGNORE_CASE).matches(trimmed)) return true
        // 域名（含端口/路径/查询），要求存在 TLD
        if (Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(:\\d+)?(/.*)?$").matches(trimmed)) return true
        // IPv4（含端口）
        return Regex("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}(:\\d+)?(/.*)?$").matches(trimmed)
    }

    private fun engineIconRes(engine: SearchEngine): Int = when (engine) {
        SearchEngine.BAIDU -> R.drawable.ic_engine_baidu
        SearchEngine.BING -> R.drawable.ic_engine_bing
        SearchEngine.GOOGLE -> R.drawable.ic_engine_google
        SearchEngine.SOGOU -> R.drawable.ic_engine_sogou
        SearchEngine.DUCKDUCKGO -> R.drawable.ic_engine_duckduckgo
    }

    private fun setupFindInPage() {
        binding.etFindQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString().orEmpty()
                val tab = currentTab() ?: return
                tab.setFindListener { activeOrdinal, numberOfMatches ->
                    runOnUiThread {
                        binding.tvFindCount.text =
                            if (numberOfMatches > 0) "${activeOrdinal + 1}/$numberOfMatches" else "0/0"
                    }
                }
                if (q.isEmpty()) {
                    tab.clearMatches()
                    binding.tvFindCount.text = "0/0"
                } else {
                    tab.findAllAsync(q)
                }
            }

            override fun afterTextChanged(s: Editable?) {}
        })
        binding.etFindQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val q = binding.etFindQuery.text?.toString().orEmpty()
                if (q.isNotEmpty()) {
                    currentTab()?.findNext(true)
                }
                true
            } else false
        }
        binding.btnFindPrev.setOnClickListener { currentTab()?.findNext(false) }
        binding.btnFindNext.setOnClickListener { currentTab()?.findNext(true) }
        binding.btnFindClose.setOnClickListener {
            currentTab()?.clearMatches()
            binding.etFindQuery.setText("")
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(binding.etFindQuery.windowToken, 0)
            binding.findInPageBar.visibility = View.GONE
            updateBackCallbackState()
        }
    }

    private fun setupAmoBanner() {
        binding.bottomBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            positionAmoBanner()
        }
        binding.bottomBar.animate().setUpdateListener { positionAmoBanner() }
        binding.btnAmoDismiss.setOnClickListener {
            amoRequest?.cancel()
            pendingAmoAddon = null
            binding.amoInstallBanner.visibility = View.GONE
        }
        binding.btnAmoInstall.setOnClickListener {
            val addon = pendingAmoAddon ?: return@setOnClickListener
            binding.amoInstallBanner.visibility = View.GONE
            downloadAndInstallXpi(addon.xpiUrl, addon.name)
        }
    }

    private fun positionAmoBanner() {
        val bar = binding.bottomBar
        val occupied = if (isTopBarMode || bar.visibility != View.VISIBLE ||
            (isBottomBarHidden && bar.alpha == 0f)
        ) 0f else bar.height - bar.translationY
        // contentArea already accounts for the side insets. The measured dock includes
        // its bottom padding, so count the navigation bar / IME only once.
        binding.amoInstallBanner.translationY = -maxOf(amoBottomInset.toFloat(), occupied)
    }

    private fun setupAiSummaryOverlay() {
        binding.btnAiModelChip.text = AiSummarizerClient.DEFAULT_MODEL

        binding.aiSummaryOverlay.setOnClickListener {
            closeAiSummaryOverlay()
        }
        binding.btnAiClose.setOnClickListener {
            closeAiSummaryOverlay()
        }
        binding.btnAiCopy.setOnClickListener {
            val txt = binding.tvAiOutput.text?.toString().orEmpty()
            if (txt.isNotBlank()) copyToClipboard(txt)
        }
        binding.btnAiStopOrRetry.setOnClickListener {
            if (isAiStreaming) {
                interruptAiSummary()
            } else {
                val question = lastAiQuestion
                when {
                    question != null -> startAiAsk(question)
                    else -> currentTab()?.takeIf { !it.isHome }?.let { startAiPageSummary(it) }
                }
            }
        }
    }

    private fun setupHomeWeatherAndAskAi() {
        binding.btnAskAiHome.setOnClickListener { showAskAiDialog() }
        binding.homeWeatherWidget.setOnClickListener { openSearchOverlay(prefill = "") }
        binding.homeUpdateBanner.setOnClickListener {
            val plan = pendingUpdatePlan ?: return@setOnClickListener
            OtaUpdateManager.presentUpdatePlan(this, plan)
        }
        binding.btnDismissUpdateBanner.setOnClickListener {
            val plan = pendingUpdatePlan ?: return@setOnClickListener
            OtaUpdateManager.setDismissedBannerVersion(this, plan.versionName)
            binding.homeUpdateBanner.visibility = View.GONE
        }
        if (HOME_WEATHER_ASK_AI_ENABLED) {
            refreshHomeWeather()
        } else {
            binding.homeInfoRow.visibility = View.GONE
        }
    }

    private fun refreshHomeWeather(force: Boolean = false) {
        if (weatherLoadJob?.isActive == true) return
        if (weatherFetchedOnce && !force) return
        if (!force && System.currentTimeMillis() - weatherLastFailAt < 60_000L) return
        weatherLoadJob = lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) { WeatherClient.fetchWeather(this@MainActivity) }
            if (info == null) {
                weatherLastFailAt = System.currentTimeMillis()
                binding.homeWeatherWidget.visibility = View.GONE
                return@launch
            }
            weatherFetchedOnce = true
            val english = LocaleHelper.isEnglish(this@MainActivity)
            val desc = if (english) {
                WeatherClient.describeEn(info.weatherCode)
            } else {
                WeatherClient.describeZh(info.weatherCode)
            }
            val temp = info.temperatureC.toInt()
            val cityPart = info.city.takeIf { it.isNotBlank() && it != "—" }?.let { " · $it" }.orEmpty()
            binding.tvHomeWeatherText.text =
                "${WeatherClient.iconFor(info.weatherCode)} $temp°C · $desc$cityPart"
            binding.homeWeatherWidget.visibility = View.VISIBLE
        }
    }

    private fun showAskAiDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.ai_question_hint)
            setSingleLine(false)
            maxLines = 3
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val container = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ai_ask_title)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ai_ask_send) { _, _ ->
                val question = input.text?.toString()?.trim().orEmpty()
                if (question.isNotEmpty()) startAiAsk(question)
            }
            .show()
        input.postDelayed({
            if (input.windowToken != null) {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }, 250)
    }

    private fun startAiAsk(question: String) {
        interruptAiSummary()
        lastAiQuestion = question
        val model = AiSummarizerClient.DEFAULT_MODEL

        val rootH = binding.rootContainer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        binding.svAiOutput.layoutParams = binding.svAiOutput.layoutParams.apply {
            height = (rootH * 0.22f).toInt()
        }
        articleActions.hidePrompt()
        binding.aiSummaryOverlay.visibility = View.VISIBLE
        binding.btnAiModelChip.text = model
        binding.tvAiOutput.text = ""
        binding.btnAiCopy.visibility = View.GONE
        binding.btnAiStopOrRetry.text = getString(R.string.stop_summary)
        binding.tvAiStatus.text = getString(R.string.ai_answering_fmt, model)
        binding.aiGlowView.setStreaming(true)
        isAiStreaming = true
        updateBackCallbackState()

        val session = AiSummarizerClient.CancellableSession()
        aiSummarySession = session
        aiSummaryJob = lifecycleScope.launch(Dispatchers.IO) {
            val sb = StringBuilder()
            AiSummarizerClient.askAi(
                question = question,
                session = session,
                isEnglish = LocaleHelper.isEnglish(this@MainActivity),
                onChunk = { chunk ->
                    sb.append(chunk)
                    val snapshot = sb.toString()
                    runOnUiThread {
                        if (!session.isCancelled) {
                            binding.tvAiOutput.text = snapshot
                            binding.svAiOutput.post {
                                adjustAiScrollHeight()
                                binding.svAiOutput.fullScroll(View.FOCUS_DOWN)
                            }
                        }
                    }
                },
                onComplete = {
                    runOnUiThread {
                        isAiStreaming = false
                        binding.aiGlowView.setStreaming(false)
                        binding.tvAiStatus.text = getString(R.string.ai_answer_done_fmt, model)
                        binding.btnAiStopOrRetry.text = getString(R.string.retry_summary)
                        binding.btnAiCopy.visibility =
                            if (binding.tvAiOutput.text.isNotBlank()) View.VISIBLE else View.GONE
                    }
                },
                onError = { err ->
                    runOnUiThread {
                        isAiStreaming = false
                        binding.aiGlowView.setStreaming(false)
                        binding.tvAiStatus.text = err
                        binding.btnAiStopOrRetry.text = getString(R.string.ai_retry)
                        binding.btnAiCopy.visibility =
                            if (binding.tvAiOutput.text.isNotBlank()) View.VISIBLE else View.GONE
                    }
                }
            )
        }
    }

    private fun startAiPageSummary(tab: BrowserTab) {
        interruptAiSummary()
        lastAiQuestion = null
        val model = AiSummarizerClient.DEFAULT_MODEL

        val rootH = binding.rootContainer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val initialScrollH = (rootH * 0.22f).toInt()
        binding.svAiOutput.layoutParams = binding.svAiOutput.layoutParams.apply {
            height = initialScrollH
        }
        articleActions.hidePrompt()
        binding.aiSummaryOverlay.visibility = View.VISIBLE
        binding.btnAiModelChip.text = model
        binding.tvAiOutput.text = ""
        binding.btnAiCopy.visibility = View.GONE
        binding.btnAiStopOrRetry.text = getString(R.string.stop_summary)
        binding.tvAiStatus.text = getString(R.string.ai_extracting)
        binding.aiGlowView.setStreaming(true)
        isAiStreaming = true
        updateBackCallbackState()

        val js =
            "(function(){return (document.title||'') + '\\n\\n' + ((document.body&&document.body.innerText)||'').slice(0,10000);})();"
        tab.evaluateScript(js) { raw ->
            if (!isAiStreaming) return@evaluateScript
            val extracted = try {
                if (raw.isNullOrBlank() || raw == "null") "" else JsonParser.parseString(raw).asString
            } catch (_: Exception) {
                raw.orEmpty()
            }

            val session = AiSummarizerClient.CancellableSession()
            aiSummarySession = session
            aiSummaryJob = lifecycleScope.launch(Dispatchers.IO) {
                val pageText = if (extracted.isNotBlank()) {
                    extracted
                } else {
                    AiSummarizerClient.fetchReadableTextFallback(tab.currentUrl)
                }

                if (session.isCancelled) return@launch
                if (pageText.isBlank()) {
                    withContext(Dispatchers.Main) {
                        isAiStreaming = false
                        binding.aiGlowView.setStreaming(false)
                        binding.tvAiStatus.text = getString(R.string.ai_no_content)
                        binding.btnAiStopOrRetry.text = getString(R.string.retry_summary)
                    }
                    return@launch
                }

                withContext(Dispatchers.Main) {
                    binding.tvAiStatus.text = getString(R.string.ai_summarizing_fmt, model)
                }

                val sb = StringBuilder()
                AiSummarizerClient.summarizePage(
                    pageTitle = tab.title,
                    pageUrl = tab.currentUrl,
                    pageText = pageText,
                    session = session,
                    isEnglish = LocaleHelper.isEnglish(this@MainActivity),
                    onChunk = { chunk ->
                        sb.append(chunk)
                        val snapshot = sb.toString()
                        runOnUiThread {
                            if (!session.isCancelled) {
                                binding.tvAiOutput.text = snapshot
                                binding.svAiOutput.post {
                                    adjustAiScrollHeight()
                                    binding.svAiOutput.fullScroll(View.FOCUS_DOWN)
                                }
                            }
                        }
                    },
                    onComplete = {
                        runOnUiThread {
                            isAiStreaming = false
                            binding.aiGlowView.setStreaming(false)
                            binding.tvAiStatus.text = getString(R.string.ai_done_fmt, model)
                            binding.btnAiStopOrRetry.text = getString(R.string.retry_summary)
                            binding.btnAiCopy.visibility =
                                if (binding.tvAiOutput.text.isNotBlank()) View.VISIBLE else View.GONE
                        }
                    },
                    onError = { err ->
                        runOnUiThread {
                            isAiStreaming = false
                            binding.aiGlowView.setStreaming(false)
                            binding.tvAiStatus.text = err
                            binding.btnAiStopOrRetry.text = getString(R.string.ai_retry)
                            binding.btnAiCopy.visibility =
                                if (binding.tvAiOutput.text.isNotBlank()) View.VISIBLE else View.GONE
                        }
                    }
                )
            }
        }
    }

    private var quoteIndex = 0
    private var quoteToast: Toast? = null
    private val quoteResIds by lazy {
        intArrayOf(
            R.string.pill_quote_1, R.string.pill_quote_2, R.string.pill_quote_3, R.string.pill_quote_4,
            R.string.pill_quote_5, R.string.pill_quote_6, R.string.pill_quote_7, R.string.pill_quote_8
        )
    }

    private fun launchPillEffect(isRedPill: Boolean, matrixMode: Boolean) {
        val pillLoc = IntArray(2)
        binding.pillEngineBadge.getLocationOnScreen(pillLoc)
        val overlayLoc = IntArray(2)
        binding.pillEffectOverlay.getLocationOnScreen(overlayLoc)
        val x = pillLoc[0] + binding.pillEngineBadge.width / 2f - overlayLoc[0]
        val y = pillLoc[1] + binding.pillEngineBadge.height / 2f - overlayLoc[1]
        if (matrixMode) {
            binding.pillEffectOverlay.launchCodeOverflow(x, y, isRedPill)
        } else {
            binding.pillEffectOverlay.launchConfetti(x, y, isRedPill)
        }
    }

    private fun showMatrixQuoteToast() {
        quoteToast?.cancel()
        val d = resources.displayMetrics.density
        val screenW = resources.displayMetrics.widthPixels
        val tv = TextView(this).apply {
            setText(quoteResIds[quoteIndex % quoteResIds.size])
            quoteIndex++
            setTextColor(Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            setBackgroundResource(R.drawable.bg_toast_quote)
            gravity = android.view.Gravity.CENTER
            layoutParams = android.widget.FrameLayout.LayoutParams(
                (screenW * 0.3f).toInt().coerceAtLeast((150 * d).toInt()),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val toast = Toast(this)
        @Suppress("DEPRECATION")
        toast.view = tv
        toast.setGravity(android.view.Gravity.BOTTOM, 0, (96 * d).toInt())
        toast.duration = Toast.LENGTH_SHORT
        toast.show()
        quoteToast = toast
    }

    /**
     * On the homepage, the bottom address bar is redundant while the large home search
     * capsule is on screen, so it is swapped for quick-action buttons. Scrolling the home
     * page down until the capsule leaves the viewport restores the address bar.
     */
    private fun updateHomeDockSwap() {
        val homeVisible = binding.startPageOverlay.visibility == View.VISIBLE
        val rect = android.graphics.Rect()
        val searchVisible = homeVisible &&
                binding.startSearchBox.getGlobalVisibleRect(rect) &&
                rect.height() * 2 > binding.startSearchBox.height
        toolbar.showShortcuts(searchVisible)
    }

    private fun adjustAiScrollHeight() {
        val rootH = binding.rootContainer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val minScrollH = (rootH * 0.22f).toInt()
        val maxScrollH = (rootH * 0.60f).toInt()
        val contentH = binding.tvAiOutput.height + (16 * resources.displayMetrics.density).toInt()
        val targetH = contentH.coerceIn(minScrollH, maxScrollH)
        val lp = binding.svAiOutput.layoutParams
        if (kotlin.math.abs(lp.height - targetH) > 10) {
            lp.height = targetH
            binding.svAiOutput.layoutParams = lp
        }
    }

    private fun interruptAiSummary() {
        isAiStreaming = false
        aiSummarySession?.cancel()
        aiSummarySession = null
        aiSummaryJob?.cancel()
        aiSummaryJob = null
        binding.aiGlowView.setStreaming(false)
        binding.btnAiStopOrRetry.text = "重新总结"
        if (binding.tvAiOutput.text.isNotBlank()) {
            binding.tvAiStatus.text = "已打断生成（保留已输出内容）"
            binding.btnAiCopy.visibility = View.VISIBLE
        } else {
            binding.tvAiStatus.text = "已取消"
        }
    }

    private fun closeAiSummaryOverlay() {
        interruptAiSummary()
        lastAiQuestion = null
        binding.aiSummaryOverlay.visibility = View.GONE
        updateBackCallbackState()
    }

    private fun setupBackHandler() {
        backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackProgressed(backEvent: androidx.activity.BackEventCompat) {
                val p = backEvent.progress
                if (binding.aiSummaryOverlay.visibility == View.VISIBLE || customView != null) return
                if (binding.searchOverlay.visibility == View.VISIBLE) {
                    val s = 1f - 0.05f * p
                    binding.searchOverlay.scaleX = s
                    binding.searchOverlay.scaleY = s
                    binding.searchOverlay.alpha = 1f - 0.2f * p
                } else {
                    val s = 1f - 0.04f * p
                    binding.contentArea.scaleX = s
                    binding.contentArea.scaleY = s
                }
            }

            override fun handleOnBackCancelled() {
                resetPredictiveBackTransform()
            }

            override fun handleOnBackPressed() {
                resetPredictiveBackTransform()
                if (customView != null) {
                    onHideCustomView()
                    return
                }
                if (binding.aiSummaryOverlay.visibility == View.VISIBLE) {
                    closeAiSummaryOverlay()
                    return
                }
                if (binding.searchOverlay.visibility == View.VISIBLE) {
                    closeSearchOverlay()
                    return
                }
                if (binding.findInPageBar.visibility == View.VISIBLE) {
                    binding.btnFindClose.performClick()
                    return
                }
                navigateBack()
            }
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
        updateBackCallbackState()
    }

    /** System back and the left-edge gesture unwind the same stack. */
    private fun navigateBack() {
        if (binding.findInPageBar.visibility == View.VISIBLE) {
            binding.btnFindClose.performClick()
            return
        }
        val tab = currentTab() ?: return
        setBottomBarVisible(true)
        when {
            tab.canGoBack -> tab.goBack()
            tabNavigation.openerOf(tab.id) != null -> closeTab(tab.id)
            !tab.isHome -> tab.goHome()
            tabs.size > 1 -> closeTab(tab.id)
        }
        syncUiToActiveTab()
    }

    private fun resetPredictiveBackTransform() {
        binding.searchOverlay.scaleX = 1f
        binding.searchOverlay.scaleY = 1f
        binding.searchOverlay.alpha = 1f
        binding.contentArea.scaleX = 1f
        binding.contentArea.scaleY = 1f
    }

    private fun updateBackCallbackState() {
        if (!::backCallback.isInitialized) return
        val tab = currentTab()
        val canHandleInApp = customView != null ||
                binding.aiSummaryOverlay.visibility == View.VISIBLE ||
                binding.searchOverlay.visibility == View.VISIBLE ||
                binding.findInPageBar.visibility == View.VISIBLE ||
                (tab != null && !tab.isHome) ||
                tabs.size > 1
        backCallback.isEnabled = canHandleInApp
    }

    private var lastDockButtonScalePercent = -1

    private fun applyDockButtonScale(settings: BrowserSettings) {
        val pct = settings.dockButtonScalePercent.coerceIn(70, 150)
        if (pct == lastDockButtonScalePercent) return
        lastDockButtonScalePercent = pct
        toolbar.applyScale(pct)
        applyDockTopInset(lastStatusBarTop)
        updateWebViewport()
    }

    private fun applyTopBarMode(settings: BrowserSettings) {
        if (settings.topBarModeEnabled == isTopBarMode) return
        isTopBarMode = settings.topBarModeEnabled
        // Editing should start where the user tapped, without jumping to the opposite edge.
        with(binding) {
            val rows = listOf(searchBottomRow, searchEngineStrip, clipboardBanner, rvSuggestions)
            rows.forEach { searchOverlay.removeView(it) }
            (if (isTopBarMode) rows else rows.asReversed()).forEach { searchOverlay.addView(it) }
        }
        val lp = binding.bottomBar.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        if (isTopBarMode) {
            lp.topToTop = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
            lp.bottomToBottom = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
        } else {
            lp.topToTop = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET
            lp.bottomToBottom = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID
        }
        binding.bottomBar.layoutParams = lp
        binding.bottomBar.animate().cancel()
        binding.bottomBar.translationY = 0f
        binding.bottomBar.alpha = 1f
        isBottomBarHidden = false
        positionToolbarCompanions()
        updateStatusBarThemeColor(currentTab()?.themeColor ?: 0)
        positionAmoBanner()
        updateDockGlassMode()
        applyAddressPillBackground(settings.matrixThemeEnabled)
        binding.rootContainer.requestApplyInsets()
        syncUiToActiveTab()
    }

    private fun applyMatrixTheme(settings: BrowserSettings) {
        val enabled = settings.matrixThemeEnabled
        binding.matrixCrtOverlay.configure(
            crt = settings.matrixCrtEnabled,
            glitch = settings.matrixGlitchEnabled,
            visible = enabled
        )
        binding.matrixBgView.setThemeEnabled(enabled)
        speedDialAdapter.setMatrixTheme(enabled)

        if (enabled) {
            binding.rootContainer.setBackgroundColor(MatrixThemeManager.BG_CANVAS)
            EdgeToEdgeHelper.setLightStatusBar(this, false)
        } else {
            updateStatusBarThemeColor(currentTab()?.themeColor ?: 0)
        }

        val surface = ContextCompat.getColor(this, R.color.neo_surface)
        val onSurface = ContextCompat.getColor(this, R.color.neo_on_surface)
        val onMuted = ContextCompat.getColor(this, R.color.neo_on_surface_muted)
        val primary = ThemeAccentHelper.resolveAccentColor(this, app)

        binding.startPageOverlay.setBackgroundColor(
            if (enabled) android.graphics.Color.TRANSPARENT else surface
        )

        if (enabled) {
            binding.ivBrandTitle.setColorFilter(MatrixThemeManager.ACCENT_CYAN)
        } else {
            binding.ivBrandTitle.clearColorFilter()
        }

        binding.pillEngineBadge.visibility = if (settings.showHomePillBadge) View.VISIBLE else View.GONE
        binding.pillEngineBadge.configure(
            isRedPill = (app.activeEngineType == com.neo.browser.engine.EngineType.GECKO),
            isMatrixMode = enabled
        )

        // Apply crisp bordered HUD surfaces + high-contrast text across all containers
        MatrixThemeManager.applyCardColors(binding.startSearchBox, enabled, R.drawable.bg_capsule_dock, cornerDp = 25f)
        binding.tvStartSearchHint.setTextColor(if (enabled) MatrixThemeManager.TEXT_SECONDARY else onMuted)
        binding.ivStartSearchIcon.imageTintList = android.content.res.ColorStateList.valueOf(
            if (enabled) MatrixThemeManager.ACCENT_CYAN else primary
        )

        MatrixThemeManager.applyCardColors(binding.cardSpeedDial, enabled, R.drawable.bg_card, cornerDp = 20f)
        MatrixThemeManager.applyCardColors(binding.cardStartPrivacy, enabled, R.drawable.bg_card, cornerDp = 20f)
        MatrixThemeManager.applyReadableContrastTree(binding.cardStartPrivacy, enabled)
        MatrixThemeManager.applyCardColors(binding.cardStartExtensions, enabled, R.drawable.bg_card, cornerDp = 20f)
        MatrixThemeManager.applyReadableContrastTree(binding.cardStartExtensions, enabled)
        binding.tvStartExtCount.setTextColor(if (enabled) MatrixThemeManager.ACCENT_CYAN else primary)

        MatrixThemeManager.applyCardColors(binding.cardQuickAccessRow, enabled, R.drawable.bg_card, cornerDp = 20f)
        MatrixThemeManager.applyReadableContrastTree(binding.cardQuickAccessRow, enabled)

        // Bottom dock & address bar (Liquid Glass + Matrix Theme adaptation)
        binding.bottomBarDock.backgroundTintList = null
        updateDockGlassMode()
        binding.addressBarPill.backgroundTintList = null
        applyAddressPillBackground(enabled)
        binding.tvAddressTitle.setTextColor(if (enabled) MatrixThemeManager.TEXT_PRIMARY else onSurface)
        val seekTint = android.content.res.ColorStateList.valueOf(
            if (enabled) MatrixThemeManager.TEXT_PRIMARY else onSurface
        )
        binding.btnSeekBack.setTextColor(seekTint)
        binding.btnSeekFwd.setTextColor(seekTint)
        binding.btnVideoSpeed.setTextColor(seekTint)
        val iconTint = android.content.res.ColorStateList.valueOf(
            if (enabled) MatrixThemeManager.TEXT_PRIMARY else onSurface
        )
        binding.btnVideoPlayPause.imageTintList = iconTint
        toolbar.tint(null, enabled)
        binding.viewAddressProgress.setBackgroundColor(ThemeAccentHelper.resolveAccentColor(this, app))

        binding.searchOverlay.setBackgroundColor(if (enabled) MatrixThemeManager.BG_CANVAS else surface)
        binding.etSearchInput.setTextColor(if (enabled) MatrixThemeManager.TEXT_PRIMARY else onSurface)
        binding.etSearchInput.setHintTextColor(if (enabled) MatrixThemeManager.TEXT_SECONDARY else onMuted)

        // Article prompt, AI Siri card, Find bar & AMO banner
        MatrixThemeManager.applyCardColors(
            binding.articlePrompt,
            enabled,
            R.drawable.bg_capsule_dock,
            cornerDp = 20f,
            strokeColor = MatrixThemeManager.BORDER_CYAN
        )
        val promptTint = if (enabled) MatrixThemeManager.ACCENT_CYAN else onSurface
        listOf(binding.btnReaderFloatingPrompt, binding.btnAiFloatingPrompt).forEach {
            it.setTextColor(promptTint)
            androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(
                it, android.content.res.ColorStateList.valueOf(promptTint)
            )
        }

        MatrixThemeManager.applyCardColors(
            binding.aiCardSurface,
            enabled,
            R.drawable.bg_capsule_dock,
            cornerDp = 24f,
            fillColor = MatrixThemeManager.BG_CARD_ALT,
            strokeColor = MatrixThemeManager.BORDER_CYAN
        )
        binding.tvAiTitle.setTextColor(if (enabled) MatrixThemeManager.TEXT_PRIMARY else onSurface)
        binding.tvAiStatus.setTextColor(if (enabled) MatrixThemeManager.TEXT_SECONDARY else onMuted)
        binding.tvAiOutput.setTextColor(if (enabled) MatrixThemeManager.TEXT_PRIMARY else onSurface)
        binding.btnAiClose.imageTintList = iconTint
        if (enabled) {
            binding.btnAiModelChip.background = MatrixThemeManager.createHudCardDrawable(
                this,
                cornerDp = 14f,
                fillColor = MatrixThemeManager.BG_PILL,
                strokeColor = MatrixThemeManager.BORDER_CYAN
            )
            binding.btnAiModelChip.setTextColor(MatrixThemeManager.ACCENT_CYAN)
        } else {
            binding.btnAiModelChip.background = ContextCompat.getDrawable(this, R.drawable.bg_pill)
            binding.btnAiModelChip.setTextColor(primary)
        }

        MatrixThemeManager.applyCardColors(
            binding.findInPageBar,
            enabled,
            R.drawable.bg_capsule_dock,
            cornerDp = 24f,
            strokeColor = MatrixThemeManager.BORDER_CYAN
        )
        binding.etFindQuery.setTextColor(if (enabled) MatrixThemeManager.TEXT_PRIMARY else onSurface)
        binding.etFindQuery.setHintTextColor(if (enabled) MatrixThemeManager.TEXT_SECONDARY else onMuted)
        binding.tvFindCount.setTextColor(if (enabled) MatrixThemeManager.ACCENT_CYAN else onMuted)
        binding.btnFindPrev.imageTintList = iconTint
        binding.btnFindNext.imageTintList = iconTint
        binding.btnFindClose.imageTintList = iconTint

        updateMatrixGlitchState()
        if (enabled) {
            binding.matrixCrtOverlay.triggerGlitchBurst()
        }
    }

    private fun updateMatrixGlitchState() {
        val tab = currentTab()
        val active = app.browserRepository.settings.value.matrixThemeEnabled &&
                tab != null &&
                !tab.isHome &&
                (!tab.isSurfaceReadyForDisplay || tab.progress in 1..99)
        binding.matrixCrtOverlay.setWebLoadingOrBlankWait(active)
    }

    private fun observeRepositories() {
        lifecycleScope.launch {
            app.browserRepository.settings.collectLatest { settings ->
                DarkReaderEngine.applyAppNightMode(settings)
                tabs.forEach { tab ->
                    tab.applySettings(settings)
                    if (!tab.isHome) {
                        DarkReaderEngine.applyToTab(this@MainActivity, tab, settings)
                    }
                }
                val engine = SearchEngine.fromId(settings.searchEngineId)
                binding.ivStartEngineIcon.setImageResource(engineIconRes(engine))
                binding.cardSpeedDial.visibility = if (settings.homepageShowSpeedDial) View.VISIBLE else View.GONE
                applyMatrixTheme(settings)
                applyDockButtonScale(settings)
                applyTopBarMode(settings)
                syncGeckoAdGuardToggle(settings.adBlockEnabled)
            }
        }
        lifecycleScope.launch {
            app.browserRepository.speedDials.collectLatest { list ->
                speedDialAdapter.submit(list)
                // Eagerly pre-fetch all speed dial favicons in background even before scrolling
                list.forEach { dial ->
                    if (app.faviconManager.getCachedFavicon(dial.url) == null) {
                        launch(Dispatchers.IO) {
                            val bmp = app.faviconManager.fetchFavicon(dial.url)
                            if (bmp != null) {
                                withContext(Dispatchers.Main) {
                                    speedDialAdapter.notifyDataSetChanged()
                                }
                            }
                        }
                    }
                }
            }
        }
        if (app.geckoRuntime == null) lifecycleScope.launch {
            app.extensionManager.extensions.collectLatest { exts ->
                val enabledCount = exts.count { it.enabled }
                binding.tvStartExtCount.text = "已启用 $enabledCount 个"
                renderAmoBanner()
            }
        }
        lifecycleScope.launch {
            app.downloadEngine.tasks.collectLatest { tasks ->
                val active = tasks.filter {
                    it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED
                }
                val hasActive = active.isNotEmpty()
                binding.viewMenuBadge.visibility = if (hasActive) View.VISIBLE else View.GONE

                // 下载进度上岛：顶部悬浮胶囊实时显示主任务进度，点击进入下载管理
                if (hasActive) {
                    val primary = active.first()
                    binding.downloadIsland.visibility = View.VISIBLE
                    val speedText = if (primary.status == DownloadStatus.RUNNING && primary.speedBytesPerSec > 0) {
                        " · ${DownloadFormatter.formatSpeed(primary.speedBytesPerSec)}"
                    } else ""
                    val status = when {
                        primary.installingExtension -> "正在安装扩展"
                        primary.totalBytes <= 0 -> DownloadFormatter.formatBytes(primary.downloadedBytes)
                        else -> "${primary.progressPercent}%"
                    }
                    binding.tvDownloadIslandText.text = "${primary.fileName} $status$speedText"
                    binding.pgDownloadIsland.isIndeterminate = primary.totalBytes <= 0L || primary.installingExtension
                    if (!binding.pgDownloadIsland.isIndeterminate) {
                        binding.pgDownloadIsland.progress = primary.progressPercent
                    }
                } else {
                    binding.downloadIsland.visibility = View.GONE
                }

                // 下载完成后立刻跳转到下载菜单（仅限 Neo 前台时）
                val completedIds = tasks
                    .filter { it.managed == null && it.status == DownloadStatus.COMPLETED }
                    .map { it.id }
                    .toSet()
                if (downloadObserverReady) {
                    val newlyCompleted = completedIds - previouslyCompletedDownloadIds
                    if (newlyCompleted.isNotEmpty() && active.isEmpty() &&
                        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    ) {
                        startActivity(Intent(this@MainActivity, DownloadManagerActivity::class.java))
                    }
                } else {
                    downloadObserverReady = true
                }
                previouslyCompletedDownloadIds = completedIds
            }
        }
        binding.downloadIsland.setOnClickListener {
            startActivity(Intent(this, DownloadManagerActivity::class.java))
        }
    }

    // --- Tab Management ---

    private fun currentTab(): BrowserTab? =
        tabs.getOrNull(activeTabIndex)

    private fun openNewTab(
        url: String, incognito: Boolean, switchTo: Boolean,
        restoring: Boolean = false, openerId: Int? = null
    ): BrowserTab {
        val tab = BrowserTab(
            context = this,
            isIncognito = incognito,
            extensionManager = app.extensionManager,
            geckoRuntime = app.geckoRuntime,
            callbacks = this
        )
        tab.applySettings(app.browserRepository.settings.value)
        attachEdgeSwipeAndContextMenu(tab)
        tabs.add(tab)
        tabNavigation.open(tab.id, incognito, openerId)

        // switchToTab binds the toolbar and home overlay synchronously. Give it the
        // actual destination even when the engine is still waiting for a response.
        tab.loadUrl(url, restoring)

        // Fenix 式：新建标签不立即挂视图，由 switchToTab 的 ensureSurfaceAttached
        // 按需挂载（活动标签挂载，后台标签保持 detach）。
        if (switchTo || activeTabIndex < 0) {
            switchToTab(tabs.size - 1)
        } else {
            updateTabBadge()
        }
        return tab
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        articleActions.reset()
        if (customView != null) onHideCustomView()
        if (::binding.isInitialized) setVideoBarVisible(false)
        currentTab()?.refreshThumbnail()
        activeTabIndex = index
        scheduleTabSessionSave()
        val active = tabs[index]
        tabNavigation.select(active.id)
        setBottomBarVisible(true)
        checkAmoPageForAddon(active)
        active.lastActiveAtMs = System.currentTimeMillis()
        wakeTabIfNeeded(active)
        tabs.forEachIndexed { i, tab ->
            tab.isActiveTab = (i == index)
            tab.setBackgrounded(i != index)
            if (i == index) {
                ensureSurfaceAttached(tab)
                tab.surfaceView.visibility = when {
                    tab.isHome -> View.GONE
                    tab.isSurfaceReadyForDisplay -> View.VISIBLE
                    else -> View.INVISIBLE
                }
            } else {
                // Fenix 式标签生命周期：非活动标签的 surface 从视图树 detach，
                // 保证同一时刻只有活动 GeckoView 处于可聚焦状态，
                // 否则 Gecko 的 focused-tab 门控会认错焦点对象拒绝全屏。
                detachSurface(tab)
            }
        }
        enforceTabMemoryBudget(maxLiveTabs = 5)
        active.setFindListener { activeOrdinal, numberOfMatches ->
            binding.tvFindCount.text = if (numberOfMatches > 0) "${activeOrdinal + 1}/$numberOfMatches" else "0/0"
        }
        app.extensionManager.notifyTabActivated(active.id)
        updateStatusBarThemeColor(active.themeColor)
        syncUiToActiveTab()
        focusActiveSurface()
        updateMediaPolling()
    }

    /**
     * GeckoView 只在自身持有 view 焦点时才向内容进程发 SetFocused，
     * 浏览上下文未 focused 时 requestFullscreen 会被 Gecko 拒绝
     * （"not in the currently focused tab"）。多标签下切换/恢复后需显式请求焦点。
     */
    private fun focusActiveSurface() {
        val v = currentTab()?.surfaceView ?: return
        // INVISIBLE 也可持有焦点；仅 GONE 时跳过
        if (v.visibility != View.GONE) v.requestFocus()
    }

    /** 确保标签 surface 挂在 webViewContainer 上（切回活动标签时重挂）。 */
    private fun ensureSurfaceAttached(tab: BrowserTab) {
        val v = tab.surfaceView
        val container = binding.webViewContainer
        if (v.parent === container) return
        (v.parent as? android.view.ViewGroup)?.removeView(v)
        container.addView(
            v,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    /** 从视图树摘掉标签 surface（非活动标签，Fenix 式 detach）。 */
    private fun detachSurface(tab: BrowserTab) {
        val v = tab.surfaceView
        if (v.parent != null) (v.parent as android.view.ViewGroup).removeView(v)
    }

    private fun loadInActiveTab(url: String) {
        val tab = currentTab() ?: run {
            openNewTab(url, incognito = false, switchTo = true)
            return
        }
        resetAmoBanner()
        // Auto-apply Firefox Android UA on addons.mozilla.org so AMO enables extension download
        if (url.contains("addons.mozilla.org", ignoreCase = true)) {
            tab.applySettings(
                app.browserRepository.settings.value.copy(
                    userAgentPresetId = UserAgentPreset.FIREFOX_ANDROID.id
                )
            )
        } else {
            tab.applySettings(app.browserRepository.settings.value)
        }
        tab.loadUrl(url)
        syncUiToActiveTab()
    }

    private fun setBottomBarVisible(visible: Boolean) {
        if (binding.searchOverlay.visibility == View.VISIBLE) return
        if (!visible && binding.findInPageBar.visibility == View.VISIBLE) return
        if (visible && isBottomBarHidden) {
            isBottomBarHidden = false
            binding.bottomBar.animate().translationY(0f).alpha(1f).setDuration(180).withEndAction {
                // 顶栏完全就位后立刻把网页内容收回到顶栏下方；收回发生在顶栏遮挡之下，无可见抖动
                if (!isBottomBarHidden) updateWebViewport()
            }.start()
        } else if (!visible && !isBottomBarHidden) {
            isBottomBarHidden = true
            // Expand the viewport under the departing toolbar.
            updateWebViewport()
            val dist = binding.bottomBar.height.takeIf { it > 0 }?.toFloat() ?: 220f
            val hideDir = if (isTopBarMode) -dist else dist
            binding.bottomBar.animate().translationY(hideDir).alpha(0f).setDuration(180).start()
        }
    }

    private fun syncUiToActiveTab() {
        val tab = currentTab() ?: return
        val settings = app.browserRepository.settings.value
        updateTabBadge()

        if (tab.isHome) {
            setBottomBarVisible(true)
            binding.startPageOverlay.visibility = View.VISIBLE
            tab.surfaceView.visibility = View.GONE
            binding.viewAddressProgress.visibility = View.GONE
            setVideoBarVisible(false)
        } else {
            binding.startPageOverlay.visibility = View.GONE
            tab.surfaceView.visibility = if (tab.isSurfaceReadyForDisplay) View.VISIBLE else View.INVISIBLE
        }
        toolbar.bind(tab)

        binding.tvStartIncognitoBadge.visibility = if (tab.isIncognito) View.VISIBLE else View.GONE
        binding.tvStartAdCount.visibility = if (tab.isHome) View.VISIBLE else View.GONE
        binding.tvStartAdCount.text = getString(R.string.blocked_ads_fmt, blockedAdsCount)
        if (tab.isHome) binding.startSearchBox.post { updateHomeDockSwap() }
        updateHomeDockSwap()

        if (tab.isHome && HOME_WEATHER_ASK_AI_ENABLED) {
            binding.homeInfoRow.visibility = View.VISIBLE
            binding.btnAskAiHome.visibility = if (settings.aiGlobalEnabled) View.VISIBLE else View.GONE
            if (!weatherFetchedOnce && binding.tvHomeWeatherText.text.isNullOrBlank()) {
                refreshHomeWeather()
            }
        } else {
            binding.homeInfoRow.visibility = View.GONE
        }

        // 主页顶部更新公告横幅：发现新版本时展示，可按版本关闭/跳过
        val plan = pendingUpdatePlan
        if (tab.isHome && plan != null &&
            plan.versionName != OtaUpdateManager.getDismissedBannerVersion(this) &&
            !OtaUpdateManager.isVersionSkipped(this, plan.versionName)
        ) {
            binding.homeUpdateBanner.visibility = View.VISIBLE
            binding.tvUpdateBannerText.text = getString(R.string.banner_update_fmt, plan.versionName)
        } else {
            binding.homeUpdateBanner.visibility = View.GONE
        }

        articleActions.refresh()

        updateBackCallbackState()
        updateMatrixGlitchState()
        updateDockGlassMode()
    }

    private fun updateTabBadge() {
        toolbar.count(tabs.size)
    }

    // --- Edge Swipe & Long Press Context Menu ---

    @SuppressLint("ClickableViewAccessibility")
    private fun attachEdgeSwipeAndContextMenu(tab: BrowserTab) {
        val edgePx = (28 * resources.displayMetrics.density)
        val triggerPx = (72 * resources.displayMetrics.density)
        var startX = 0f
        var startY = 0f
        var edgeMode = 0 // 0=none, 1=left(back), 2=right(forward)

        val revealThreshold = 10 * resources.displayMetrics.density
        val hideThreshold = 24 * resources.displayMetrics.density
        var travel = 0
        tab.surface.setOnScrollChangeListener { scrollY, oldScrollY ->
            if (currentTab()?.id != tab.id || tab.isHome) return@setOnScrollChangeListener
            binding.matrixCrtOverlay.notifyScrolling()
            val delta = scrollY - oldScrollY
            if ((delta > 0 && travel < 0) || (delta < 0 && travel > 0)) travel = 0
            travel += delta
            when {
                scrollY <= revealThreshold || travel <= -revealThreshold -> {
                    travel = 0
                    setBottomBarVisible(true)
                }
                scrollY >= hideThreshold && travel >= hideThreshold -> {
                    travel = 0
                    setBottomBarVisible(false)
                }
            }
        }

        tab.surfaceView.setOnTouchListener { _, ev ->
            if (!app.browserRepository.settings.value.edgeSwipeNavigation) return@setOnTouchListener false
            val w = tab.surfaceView.width
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = ev.rawX
                    startY = ev.rawY
                    edgeMode = when {
                        startX <= edgePx -> 1
                        startX >= w - edgePx && tab.canGoForward -> 2
                        else -> 0
                    }
                    false
                }

                MotionEvent.ACTION_MOVE -> {
                    if (edgeMode != 0) {
                        val dx = ev.rawX - startX
                        val dy = ev.rawY - startY
                        if (abs(dy) > abs(dx) * 1.3f && abs(dy) > 30) {
                            edgeMode = 0
                            binding.tvEdgeSwipeHint.visibility = View.GONE
                            return@setOnTouchListener false
                        }
                        if (edgeMode == 1 && dx > 24) {
                            binding.tvEdgeSwipeHint.visibility = View.VISIBLE
                            binding.tvEdgeSwipeHint.text = if (dx > triggerPx) "松手后退 ←" else "← 后退"
                            (binding.tvEdgeSwipeHint.layoutParams as FrameLayout.LayoutParams).gravity =
                                android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                            return@setOnTouchListener true
                        } else if (edgeMode == 2 && dx < -24) {
                            binding.tvEdgeSwipeHint.visibility = View.VISIBLE
                            binding.tvEdgeSwipeHint.text = if (-dx > triggerPx) "松手前进 →" else "前进 →"
                            (binding.tvEdgeSwipeHint.layoutParams as FrameLayout.LayoutParams).gravity =
                                android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.END
                            return@setOnTouchListener true
                        }
                    }
                    false
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = ev.rawX - startX
                    binding.tvEdgeSwipeHint.visibility = View.GONE
                    val triggered = if (ev.actionMasked == MotionEvent.ACTION_UP) {
                        if (edgeMode == 1 && dx > triggerPx) {
                            HapticHelper.confirm(tab.surfaceView)
                            navigateBack()
                            true
                        } else if (edgeMode == 2 && -dx > triggerPx) {
                            HapticHelper.confirm(tab.surfaceView)
                            tab.goForward()
                            syncUiToActiveTab()
                            true
                        } else false
                    } else false
                    edgeMode = 0
                    triggered
                }

                else -> false
            }
        }

        // Long press link/image is delivered via TabCallbacks.onLongPressLinkOrImage
    }

    override fun onLongPressLinkOrImage(tabId: Int, url: String?, imageUrl: String?) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        val extra = url ?: imageUrl ?: return
        val isLink = !url.isNullOrBlank()
        val isImage = !imageUrl.isNullOrBlank()

        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (isLink && url != null) {
            options.add(getString(R.string.ctx_open_new_tab) to { openNewTab(url, tab.isIncognito, switchTo = true, openerId = tab.id) })
            options.add(getString(R.string.ctx_open_bg_tab) to { openNewTab(url, tab.isIncognito, switchTo = false, openerId = tab.id) })
            options.add(getString(R.string.ctx_copy_link) to { copyToClipboard(url) })
            options.add(getString(R.string.ctx_download_link) to {
                showNewDownloadDialog(
                    url,
                    "",
                    "",
                    -1L,
                    tab.currentUrl
                )
            })
        }
        if (isImage && imageUrl != null) {
            options.add(getString(R.string.ctx_save_image) to {
                showNewDownloadDialog(
                    imageUrl,
                    "",
                    "image/jpeg",
                    -1L,
                    tab.currentUrl
                )
            })
            options.add(getString(R.string.ctx_copy_image) to { copyToClipboard(imageUrl) })
        }

        app.extensionManager.contextMenus.value.forEach { menuItem ->
            options.add(getString(R.string.ctx_extension_fmt, menuItem.title) to {
                val snap = getTabSnapshots().firstOrNull { it.id == tab.id }
                app.extensionManager.triggerContextMenuClicked(menuItem, tab.currentUrl, extra, snap)
            })
        }

        if (options.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle(extra)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                options[which].second.invoke()
            }
            .show()
    }

    // --- Dialogs: Tab Switcher, Chinese Grid Menu, Extension Popup, New Download ---

    private fun showTabSwitcher() {
        currentTab()?.refreshThumbnail()
        val dialog = BottomSheetDialog(this, R.style.NeoBottomSheetDialog)
        val b = DialogTabSwitcherBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)

        val matrixEnabled = app.browserRepository.settings.value.matrixThemeEnabled
        val accent = ThemeAccentHelper.resolveAccentColor(this, app)
        val d = resources.displayMetrics.density
        val screenH = resources.displayMetrics.heightPixels

        fun updateSheetListHeight() {
            val rows = ((tabs.size + 1) / 2).coerceAtLeast(1)
            val rowH = (194 * d).toInt()
            val maxRvH = minOf((screenH * 0.68f).toInt(), screenH - (182 * d).toInt()).coerceAtLeast((60 * d).toInt())
            val targetRvH = (rows * rowH).coerceAtMost(maxRvH)
            val lp = b.rvTabs.layoutParams
            if (lp.height != targetRvH) {
                lp.height = targetRvH
                b.rvTabs.layoutParams = lp
            }
        }

        if (matrixEnabled) {
            b.root.setBackgroundColor(MatrixThemeManager.BG_CANVAS)
            b.tvTabsHeader.setTextColor(MatrixThemeManager.TEXT_PRIMARY)
        } else {
            b.btnRestoreClosedTab.setTextColor(accent)
            b.btnCloseAllTabs.setTextColor(ContextCompat.getColor(this, R.color.neo_danger))
            b.btnNewNormalTab.backgroundTintList = android.content.res.ColorStateList.valueOf(accent)
        }

        val tabAdapter = object : RecyclerView.Adapter<TabVH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TabVH {
                return TabVH(ItemTabCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))
            }

            override fun getItemCount(): Int = tabs.size

            override fun onBindViewHolder(holder: TabVH, position: Int) {
                val t = tabs[position]
                val cb = holder.b
                val isActive = (position == activeTabIndex)
                cb.tvTabTitle.text = if (t.isHome && t.sessionUrl == BrowserTab.HOME_URL) {
                    t.title.ifBlank { getString(R.string.tab_fallback_home) }
                } else {
                    tabCardLabel(if (t.isHome) "" else t.title,
                        if (t.isHome) t.sessionUrl else t.currentUrl, getString(R.string.tab_fallback_page))
                }
                cb.root.isSelected = isActive
                cb.tvTabTypeBadge.visibility = if (t.isIncognito) View.VISIBLE else View.GONE
                cb.tvTabActiveDot.visibility = if (isActive && !t.isIncognito) View.VISIBLE else View.GONE
                cb.tvTabActiveDot.backgroundTintList = android.content.res.ColorStateList.valueOf(accent)

                if (matrixEnabled) {
                    MatrixThemeManager.applyCardColors(
                        cb.tabCardRoot,
                        true,
                        R.drawable.bg_card,
                        cornerDp = 18f,
                        fillColor = if (isActive) MatrixThemeManager.BG_CARD_ALT else MatrixThemeManager.BG_CARD,
                        strokeColor = if (isActive) MatrixThemeManager.ACCENT_CYAN else MatrixThemeManager.BORDER_CARD
                    )
                    cb.tvTabTitle.setTextColor(
                        if (isActive) MatrixThemeManager.ACCENT_CYAN else MatrixThemeManager.TEXT_PRIMARY
                    )
                    cb.btnCloseTab.imageTintList =
                        android.content.res.ColorStateList.valueOf(MatrixThemeManager.TEXT_SECONDARY)
                    cb.tabThumbFrame.background = MatrixThemeManager.createHudCardDrawable(
                        this@MainActivity,
                        cornerDp = 12f,
                        fillColor = MatrixThemeManager.BG_PILL,
                        strokeColor = MatrixThemeManager.BORDER_CARD
                    )
                } else {
                    if (isActive) {
                        cb.tabCardRoot.background = GradientDrawable().apply {
                            cornerRadius = 20f * d
                            setColor(ContextCompat.getColor(this@MainActivity, R.color.neo_surface_card))
                            setStroke((1.5f * d).toInt(), accent)
                        }
                    } else cb.tabCardRoot.setBackgroundResource(R.drawable.bg_card)
                    cb.tvTabTitle.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.neo_on_surface))
                }

                val thumb = t.getOrRestoreThumbnail()
                if (!t.isHome && thumb != null && !thumb.isRecycled) {
                    cb.ivTabThumb.setImageBitmap(thumb)
                    cb.ivTabThumb.visibility = View.VISIBLE
                    cb.ivTabHomePlaceholder.visibility = View.GONE
                } else {
                    cb.ivTabThumb.visibility = View.GONE
                    cb.ivTabHomePlaceholder.visibility = View.VISIBLE
                    if (!t.isHome && t.favicon != null) {
                        cb.ivTabHomePlaceholder.setImageBitmap(t.favicon)
                    } else {
                        cb.ivTabHomePlaceholder.setImageResource(R.drawable.ic_neo_brand)
                    }
                }

                cb.root.setOnClickListener {
                    val curPos = holder.bindingAdapterPosition
                    if (curPos != RecyclerView.NO_POSITION && curPos < tabs.size) {
                        HapticHelper.tick(it)
                        switchToTab(curPos)
                        dialog.dismiss()
                    }
                }
                cb.btnCloseTab.setOnClickListener {
                    val curPos = holder.bindingAdapterPosition
                    val targetTab = tabs.getOrNull(curPos) ?: return@setOnClickListener
                    HapticHelper.tick(it)
                    closeTab(targetTab.id)
                    if (tabs.isEmpty()) {
                        dialog.dismiss()
                        return@setOnClickListener
                    }
                    b.tvTabsHeader.text = getString(R.string.tabs_header_fmt, tabs.size)
                    b.btnRestoreClosedTab.visibility = if (closedTabUrls.isNotEmpty()) View.VISIBLE else View.GONE
                    updateSheetListHeight()
                    notifyDataSetChanged()
                }
            }
        }

        b.tvTabsHeader.text = getString(R.string.tabs_header_fmt, tabs.size)
        b.rvTabs.layoutManager = GridLayoutManager(this, 2)
        b.rvTabs.adapter = tabAdapter
        if (activeTabIndex >= 0) {
            (b.rvTabs.layoutManager as GridLayoutManager).scrollToPositionWithOffset(activeTabIndex, 0)
        }
        b.btnRestoreClosedTab.visibility = if (closedTabUrls.isNotEmpty()) View.VISIBLE else View.GONE
        updateSheetListHeight()

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            0,
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                val width = viewHolder.itemView.width.toFloat().coerceAtLeast(1f)
                viewHolder.itemView.alpha = (1f - (abs(dX) / width) * 0.72f).coerceIn(0.25f, 1f)
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.alpha = 1f
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION || pos !in tabs.indices) {
                    tabAdapter.notifyDataSetChanged()
                    return
                }
                val targetTab = tabs[pos]
                HapticHelper.tick(viewHolder.itemView)
                closeTab(targetTab.id)
                if (tabs.isEmpty()) {
                    dialog.dismiss()
                    return
                }
                b.tvTabsHeader.text = getString(R.string.tabs_header_fmt, tabs.size)
                b.btnRestoreClosedTab.visibility = if (closedTabUrls.isNotEmpty()) View.VISIBLE else View.GONE
                updateSheetListHeight()
                tabAdapter.notifyDataSetChanged()
            }
        }).attachToRecyclerView(b.rvTabs)

        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        b.btnRestoreClosedTab.setOnClickListener {
            val url = closedTabUrls.removeLastOrNull() ?: return@setOnClickListener
            openNewTab(url, incognito = false, switchTo = true)
            dialog.dismiss()
        }

        fun closeAllTabs() {
            // A confirmed close-all must survive an immediate process exit.
            TabSessionStore.clear(this@MainActivity)
            tabs.toList().forEach {
                if (!it.isHome && !it.isIncognito) closedTabUrls.addLast(it.currentUrl)
                binding.webViewContainer.removeView(it.surfaceView)
                it.destroy()
            }
            tabs.clear()
            tabNavigation.clear()
            activeTabIndex = -1
            openNewTab(BrowserTab.HOME_URL, incognito = false, switchTo = true)
            dialog.dismiss()
        }

        b.btnCloseAllTabs.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.toolbar_close_all_confirm, tabs.size))
                .apply { if (tabs.any { it.isIncognito }) setMessage(R.string.toolbar_close_all_message) }
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.close_all) { _, _ -> closeAllTabs() }
                .show()
        }
        b.btnNewNormalTab.setOnClickListener {
            openNewTab(BrowserTab.HOME_URL, incognito = false, switchTo = true)
            dialog.dismiss()
        }
        b.btnNewIncognitoTab.setOnClickListener {
            openNewTab(BrowserTab.HOME_URL, incognito = true, switchTo = true)
            dialog.dismiss()
        }

        dialog.show()
    }

    private class TabVH(val b: ItemTabCardBinding) : RecyclerView.ViewHolder(b.root)

    private fun showGridMenu() {
        val dialog = BottomSheetDialog(this, R.style.NeoBottomSheetDialog)
        val b = DialogGridMenuBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)

        val tab = currentTab()
        val settings = app.browserRepository.settings.value
        val matrix = settings.matrixThemeEnabled

        if (matrix) {
            b.root.setBackgroundColor(MatrixThemeManager.BG_CANVAS)
            MatrixThemeManager.styleChip(b.chipToggleIncognito, true)
            MatrixThemeManager.styleChip(b.chipToggleDarkWeb, true)
            MatrixThemeManager.styleChip(b.chipToggleDesktop, true)
            MatrixThemeManager.styleChip(b.chipToggleAdBlock, true)
            MatrixThemeManager.styleChip(b.chipToggleNoImage, true)
            MatrixThemeManager.styleChip(b.chipToggleAi, true)
            MatrixThemeManager.styleChip(b.chipTogglePick, true)
            val cardParent = b.menuGrid.parent as? View
            cardParent?.let { MatrixThemeManager.applyCardColors(it, true, R.drawable.bg_card, cornerDp = 20f) }
        }

        b.chipToggleIncognito.isChecked = tab?.isIncognito == true
        b.chipToggleDarkWeb.isChecked = settings.forceDarkWeb
        b.chipToggleDesktop.isChecked = tab?.isDesktopUaOverride == true
        b.chipToggleAdBlock.isChecked = settings.adBlockEnabled
        b.chipToggleNoImage.isChecked = settings.blockImages
        b.chipToggleAi.isChecked = settings.aiGlobalEnabled

        b.chipToggleIncognito.setOnClickListener {
            dialog.dismiss()
            val curUrl = if (tab != null && !tab.isHome) tab.currentUrl else BrowserTab.HOME_URL
            openNewTab(curUrl, incognito = true, switchTo = true)
            Toast.makeText(this, getString(R.string.toast_incognito_opened), Toast.LENGTH_SHORT).show()
        }
        b.chipToggleDarkWeb.setOnClickListener {
            val next = !app.browserRepository.settings.value.forceDarkWeb
            app.browserRepository.updateSettings { it.copy(forceDarkWeb = next) }
            val updated = app.browserRepository.settings.value
            DarkReaderEngine.applyAppNightMode(updated)
            tab?.let { t ->
                if (!t.isHome) DarkReaderEngine.applyToTab(this, t, updated)
            }
        }
        b.chipToggleDesktop.setOnClickListener {
            if (tab != null) {
                tab.isDesktopUaOverride = !(tab.isDesktopUaOverride ?: false)
                tab.applySettings(app.browserRepository.settings.value)
                tab.reload()
                Toast.makeText(
                    this,
                    if (tab.isDesktopUaOverride == true) getString(R.string.toast_desktop_ua_on) else getString(R.string.toast_desktop_ua_off),
                    Toast.LENGTH_SHORT
                ).show()
            }
            dialog.dismiss()
        }
        b.chipToggleAdBlock.setOnClickListener {
            val next = !app.browserRepository.settings.value.adBlockEnabled
            app.browserRepository.updateSettings { it.copy(adBlockEnabled = next) }
            currentTab()?.reload()
        }
        b.chipToggleNoImage.setOnClickListener {
            val next = !app.browserRepository.settings.value.blockImages
            app.browserRepository.updateSettings { it.copy(blockImages = next) }
            currentTab()?.reload()
        }
        b.chipToggleAi.setOnClickListener {
            val next = !app.browserRepository.settings.value.aiGlobalEnabled
            app.browserRepository.updateSettings { it.copy(aiGlobalEnabled = next) }
            syncUiToActiveTab()
        }
        b.chipTogglePick.isChecked = pickerActiveTabId == tab?.id
        b.chipTogglePick.setOnClickListener {
            val t = currentTab()
            dialog.dismiss()
            if (t == null || t.isHome) {
                Toast.makeText(this, R.string.pick_need_page, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (pickerActiveTabId == t.id) {
                pickerActiveTabId = -1
                DeepAdFilter.exitPicker(t)
            } else {
                pickerActiveTabId = t.id
                DeepAdFilter.enterPicker(t)
                Toast.makeText(this, R.string.pick_hint, Toast.LENGTH_SHORT).show()
            }
        }

        val isBookmarked = tab != null && !tab.isHome && app.browserRepository.isBookmarked(tab.currentUrl)
        val activeDownloads = app.downloadEngine.tasks.value.count {
            it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED
        }
        val enabledExts = if (app.geckoRuntime != null) geckoExtensionCount else app.extensionManager.extensions.value.count { it.enabled }

        data class MenuEntry(
            val title: String,
            val iconRes: Int,
            val badge: String? = null,
            val visible: Boolean = true,
            val action: () -> Unit
        )

        val isLoading = tab != null && !tab.isHome && tab.progress in 1..99
        val isWhitelisted = tab != null && !tab.isHome && app.browserRepository.isDarkWhitelisted(tab.currentUrl)
        val aiEnabled = app.browserRepository.settings.value.aiGlobalEnabled
        val entries = listOf(
            MenuEntry(
                if (isLoading) getString(R.string.menu_stop_loading) else getString(R.string.menu_refresh),
                if (isLoading) R.drawable.ic_close else R.drawable.ic_refresh
            ) {
                if (tab == null || tab.isHome) {
                    Toast.makeText(this, getString(R.string.toast_on_home), Toast.LENGTH_SHORT).show()
                } else if (isLoading) {
                    tab.stopLoading()
                } else {
                    tab.reload()
                }
            },
            MenuEntry(getString(R.string.reader_mode), R.drawable.ic_reader) {
                articleActions.openReader()
            },
            MenuEntry(getString(R.string.ai_summarize), R.drawable.ic_chatgpt, visible = aiEnabled) {
                if (tab == null || tab.isHome) {
                    Toast.makeText(this, getString(R.string.toast_ai_need_page), Toast.LENGTH_SHORT).show()
                } else {
                    startAiPageSummary(tab)
                }
            },
            *(if (settings.circleToSearchEnabled) arrayOf(
                MenuEntry(getString(R.string.menu_circle_to_search), R.drawable.ic_search) {
                    startCircleToSearch()
                }
            ) else emptyArray()),
            MenuEntry(
                if (isBookmarked) getString(R.string.menu_bookmarked) else getString(R.string.menu_add_bookmark),
                if (isBookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark
            ) {
                if (tab == null || tab.isHome) {
                    Toast.makeText(this, getString(R.string.toast_home_cannot_bookmark), Toast.LENGTH_SHORT).show()
                } else {
                    val added = app.browserRepository.toggleBookmark(tab.title, tab.currentUrl)
                    Toast.makeText(
                        this,
                        if (added) getString(R.string.toast_bookmark_added) else getString(R.string.toast_bookmark_removed),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            MenuEntry(getString(R.string.menu_bookmarks_history), R.drawable.ic_history) {
                openUrlActivityLauncher.launch(Intent(this, BookmarksHistoryActivity::class.java))
            },
            MenuEntry(
                getString(R.string.download_manager),
                R.drawable.ic_download,
                badge = if (activeDownloads > 0) activeDownloads.toString() else null
            ) {
                startActivity(Intent(this, DownloadManagerActivity::class.java))
            },
            MenuEntry(
                getString(R.string.extensions_title),
                R.drawable.ic_extension,
                badge = if (enabledExts > 0) enabledExts.toString() else null
            ) {
                openUrlActivityLauncher.launch(Intent(this, ExtensionsActivity::class.java))
            },
            MenuEntry(getString(R.string.menu_find_in_page), R.drawable.ic_find) {
                if (tab != null && !tab.isHome) {
                    setBottomBarVisible(true)
                    articleActions.hidePrompt()
                    binding.findInPageBar.visibility = View.VISIBLE
                    binding.findInPageBar.bringToFront()
                    binding.etFindQuery.postDelayed({
                        binding.etFindQuery.requestFocus()
                        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                        imm.showSoftInput(binding.etFindQuery, InputMethodManager.SHOW_IMPLICIT)
                        val existing = binding.etFindQuery.text?.toString().orEmpty()
                        if (existing.isNotEmpty()) {
                            tab.findAllAsync(existing)
                        }
                    }, 220)
                    updateBackCallbackState()
                }
            },
            MenuEntry(getString(R.string.menu_share_link), R.drawable.ic_share) {
                if (tab != null && !tab.isHome) {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, tab.title)
                        putExtra(Intent.EXTRA_TEXT, "${tab.title}\n${tab.currentUrl}")
                    }
                    startActivity(Intent.createChooser(sendIntent, getString(R.string.share_webpage_title)))
                }
            },
            MenuEntry(getString(R.string.menu_font_zoom), R.drawable.ic_zoom) {
                showTextZoomDialog()
            },
            if (tab?.canGoForward == true) {
                MenuEntry(getString(R.string.menu_forward), R.drawable.ic_forward) {
                    tab.goForward()
                    syncUiToActiveTab()
                }
            } else {
                MenuEntry(getString(R.string.trail_title), R.drawable.ic_tab_trail) {
                    showTabHistoryDialog()
                }
            },
            MenuEntry(getString(R.string.menu_go_home), R.drawable.ic_home) {
                tab?.goHome()
                syncUiToActiveTab()
            },
            MenuEntry(
                if (isWhitelisted) getString(R.string.menu_dark_whitelist_remove) else getString(R.string.menu_dark_whitelist_add),
                R.drawable.ic_dark_mode
            ) {
                if (tab == null || tab.isHome) {
                    Toast.makeText(this, getString(R.string.toast_whitelist_manage_hint), Toast.LENGTH_SHORT).show()
                } else {
                    val added = app.browserRepository.toggleDarkWhitelist(tab.currentUrl)
                    DarkReaderEngine.applyToTab(this, tab, app.browserRepository.settings.value)
                    Toast.makeText(
                        this,
                        if (added) getString(R.string.toast_dark_whitelist_added) else getString(R.string.toast_dark_whitelist_removed),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            },
            MenuEntry(getString(R.string.menu_add_to_home), R.drawable.ic_add) {
                if (tab != null && !tab.isHome) {
                    app.browserRepository.addSpeedDial(tab.title, tab.currentUrl)
                    Toast.makeText(this, getString(R.string.toast_speed_dial_added), Toast.LENGTH_SHORT).show()
                } else {
                    promptAddSpeedDial()
                }
            },
            MenuEntry(getString(R.string.settings_short), R.drawable.ic_settings) {
                startActivity(Intent(this, SettingsActivity::class.java))
            }
        )

        entries.filter { it.visible }.forEach { entry ->
            val itemBinding = ItemGridMenuBinding.inflate(layoutInflater, b.menuGrid, false)
            itemBinding.tvMenuItemTitle.text = entry.title
            itemBinding.ivMenuItemIcon.setImageResource(entry.iconRes)
            if (matrix) {
                itemBinding.tvMenuItemTitle.setTextColor(MatrixThemeManager.TEXT_PRIMARY)
                itemBinding.ivMenuItemIcon.imageTintList =
                    android.content.res.ColorStateList.valueOf(MatrixThemeManager.ACCENT_CYAN)
            }
            if (!entry.badge.isNullOrBlank()) {
                itemBinding.tvMenuItemBadge.visibility = View.VISIBLE
                itemBinding.tvMenuItemBadge.text = entry.badge
            }
            itemBinding.root.setOnClickListener {
                dialog.dismiss()
                entry.action()
            }
            if (entry.iconRes == R.drawable.ic_forward) {
                itemBinding.root.setOnLongClickListener {
                    dialog.dismiss()
                    showTabHistoryDialog()
                    true
                }
            }
            b.menuGrid.addView(itemBinding.root)
        }

        dialog.show()
    }

    private var unsubscribeExtensions: (() -> Unit)? = null
    private var geckoExtensionCount = 0

    internal fun refreshGeckoExtensions() {
        val generation = ++geckoRefresh
        app.geckoRuntime?.listExtensions { extensions ->
            if (generation == geckoRefresh && !isFinishing && !isDestroyed && ::binding.isInitialized) {
                geckoExtensionCount = extensions.count { it.enabled }
                geckoVersions = extensions.associate { it.id to it.version }
                binding.tvStartExtCount.text = "已启用 $geckoExtensionCount 个"
                renderAmoBanner()
            }
        }
    }

    private fun showQuickExtensionSheet() {
        val runtime = app.geckoRuntime
        if (runtime != null) {
            runtime.listExtensions { extensions ->
                if (isFinishing || isDestroyed) return@listExtensions
                val active = extensions.filter { it.enabled && it.hasAction }
                if (active.isEmpty() || runtime !is GeckoExtensionActions) {
                    openUrlActivityLauncher.launch(Intent(this, ExtensionsActivity::class.java))
                    return@listExtensions
                }
                val labels = active.map { it.name } + "管理全部 Firefox 扩展…"
                MaterialAlertDialogBuilder(this)
                    .setTitle("GeckoView 扩展")
                    .setItems(labels.toTypedArray()) { _, index ->
                        if (index == active.size) {
                            openUrlActivityLauncher.launch(Intent(this, ExtensionsActivity::class.java))
                        } else if (!runtime.showExtensionAction(this, active[index].id)) {
                            Toast.makeText(this, "该扩展在当前页面不可用", Toast.LENGTH_SHORT).show()
                        }
                    }.show()
            }
            return
        }
        val enabled = app.extensionManager.extensions.value.filter { it.enabled }
        if (enabled.isEmpty()) {
            openUrlActivityLauncher.launch(Intent(this, ExtensionsActivity::class.java))
            return
        }
        val activeSnap = getTabSnapshots().firstOrNull { it.active }
        val names = enabled.map { ext ->
            val badge = app.extensionManager.badges.value[ext.id]?.text
            if (!badge.isNullOrBlank()) "${ext.name} [$badge]" else ext.name
        } + listOf("管理全部 Firefox 扩展...")

        MaterialAlertDialogBuilder(this)
            .setTitle("运行中的 Firefox 扩展")
            .setItems(names.toTypedArray()) { _, which ->
                if (which == enabled.size) {
                    openUrlActivityLauncher.launch(Intent(this, ExtensionsActivity::class.java))
                } else {
                    val ext = enabled[which]
                    ExtensionPopupDialog.showPopup(
                        this,
                        app.extensionManager,
                        ext,
                        activeSnap
                    ) { optExt -> openExtensionOptionsPage(optExt) }
                }
            }
            .show()
    }

    private fun showNewDownloadDialog(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String,
        contentLength: Long,
        referer: String?
    ) {
        val dialog = BottomSheetDialog(this, R.style.NeoBottomSheetDialog)
        val b = DialogNewDownloadBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)

        val initialGuess = app.downloadEngine.guessFileName(url, contentDisposition, mimeType)
        b.etDlFileName.setText(initialGuess)
        b.tvDlSourceUrl.text = url

        val defaultThreads = app.browserRepository.settings.value.defaultDownloadThreads
        when (defaultThreads) {
            1 -> b.chipT1.isChecked = true
            8 -> b.chipT8.isChecked = true
            else -> b.chipT4.isChecked = true
        }

        var probedLength = contentLength
        var probedRange = false
        var probedMime = mimeType.ifBlank { "application/octet-stream" }

        lifecycleScope.launch {
            val probe = withContext(Dispatchers.IO) {
                app.downloadEngine.probeUrl(
                    url = url,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType,
                    cookies = CookieManager.getInstance().getCookie(url),
                    userAgent = userAgent.ifBlank { null },
                    referer = referer
                )
            }
            if (dialog.isShowing) {
                if (b.etDlFileName.text?.toString() == initialGuess && probe.fileName.isNotBlank()) {
                    b.etDlFileName.setText(probe.fileName)
                }
                probedLength = probe.contentLength
                probedRange = probe.supportsRange
                probedMime = probe.mimeType
                val rangeLabel =
                    if (probedRange) getString(R.string.dl_range_multithread) else getString(R.string.dl_range_single)
                if (!probedRange) {
                    b.chipT1.isChecked = true
                }
                b.tvDlProbeInfo.text =
                    getString(
                        R.string.dl_size_fmt,
                        DownloadFormatter.formatBytes(probedLength, this@MainActivity),
                        rangeLabel
                    )
            }
        }

        b.btnDlCancel.setOnClickListener { dialog.dismiss() }
        b.btnDlStart.setOnClickListener {
            val finalName = b.etDlFileName.text?.toString()?.trim().orEmpty().ifBlank { initialGuess }
            val threads = when {
                b.chipT1.isChecked -> 1
                b.chipT8.isChecked -> 8
                else -> 4
            }
            app.downloadEngine.enqueueDownload(
                url = url,
                fileName = finalName,
                mimeType = probedMime,
                totalBytes = probedLength,
                supportsRange = probedRange,
                threadCount = threads,
                cookies = CookieManager.getInstance().getCookie(url),
                userAgent = userAgent.ifBlank { null },
                referer = referer
            )
            Toast.makeText(this, getString(R.string.dl_started_fmt, finalName), Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun showNewDownloadDialog(
        url: String,
        contentDisposition: String,
        mimeType: String,
        contentLength: Long,
        referer: String?
    ) {
        val ua = currentTab()?.effectiveUserAgent(app.browserRepository.settings.value).orEmpty()
        showNewDownloadDialog(url, ua, contentDisposition, mimeType, contentLength, referer)
    }

    // --- AMO & .xpi Support ---

    private fun resetAmoBanner() {
        amoRequest?.cancel()
        amoRequest = null
        amoPage = null
        pendingAmoAddon = null
        amoDownloading = false
        binding.amoInstallBanner.visibility = View.GONE
    }

    private fun checkAmoPageForAddon(tab: BrowserTab) {
        val slug = AmoAddon.slug(tab.currentUrl)
        val page = slug?.let { tab.id to it }
        if (amoPage == page) return
        resetAmoBanner()
        if (slug == null) return
        amoPage = page
        if (app.geckoRuntime != null && geckoVersions == null) refreshGeckoExtensions()
        amoRequest = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val req = Request.Builder()
                        .url("https://addons.mozilla.org/api/v5/addons/addon/$slug/")
                        .build()
                    amoClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@withContext null
                        AmoAddon.parse(resp.body?.string() ?: return@withContext null, slug)
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (amoPage != page || currentTab() !== tab || AmoAddon.slug(tab.currentUrl) != slug) return@launch
            if (result == null) {
                amoPage = null
                return@launch
            }
            pendingAmoAddon = result
            // Only watch this offer while its tab is selected. A cancelled or failed
            // download should make the banner actionable again without a page reload.
            app.downloadEngine.tasks.map { tasks ->
                tasks.firstOrNull { task ->
                    task.managed?.kind == ManagedDownloads.XPI && task.managed.payload == app.activeEngineType.id &&
                        task.url.substringBefore('?') == result.xpiUrl.substringBefore('?')
                }?.status
            }.distinctUntilChanged().collectLatest { status ->
                amoDownloading = status == DownloadStatus.RUNNING || status == DownloadStatus.QUEUED ||
                    status == DownloadStatus.PAUSED
                if (status == DownloadStatus.COMPLETED && app.geckoRuntime != null) {
                    refreshGeckoExtensions()
                } else {
                    renderAmoBanner()
                }
            }
        }
    }

    private fun renderAmoBanner() {
        val addon = pendingAmoAddon ?: return
        val installed = if (app.geckoRuntime != null) {
            val versions = geckoVersions ?: return
            versions[addon.guid]
        } else {
            app.extensionManager.extensions.value.firstOrNull(addon::matches)?.version
        }
        if (amoDownloading || !addon.shouldOffer(installed)) {
            binding.amoInstallBanner.visibility = View.GONE
            return
        }
        binding.tvAmoAddonTitle.text = addon.name
        binding.tvAmoAddonSub.text = "${app.activeEngineType.displayName} · v${addon.version}"
        binding.btnAmoInstall.setText(if (installed == null) R.string.install_addon else R.string.update_addon)
        positionAmoBanner()
        articleActions.hidePrompt()
        binding.amoInstallBanner.visibility = View.VISIBLE
    }

    private fun downloadAndInstallXpi(url: String, label: String?) {
        ManagedDownloads.enqueueExtension(app, url, label)
    }

    // --- Extra Browser Utilities ---

    private fun showTabHistoryDialog() {
        val tab = currentTab() ?: return
        TabHistorySheet.show(this, tab) {
            openUrlActivityLauncher.launch(
                Intent(this, BookmarksHistoryActivity::class.java).putExtra("initial_tab", 0)
            )
        }
    }

    private fun showTextZoomDialog() {
        val levels = arrayOf(80, 90, 100, 115, 130, 150)
        val labels = levels.map { "$it%" }.toTypedArray()
        val cur = levels.indexOf(app.browserRepository.settings.value.textZoomPercent).coerceAtLeast(2)
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.dialog_font_zoom_title))
            .setSingleChoiceItems(labels, cur) { d, which ->
                app.browserRepository.updateSettings { it.copy(textZoomPercent = levels[which]) }
                d.dismiss()
            }
            .show()
    }

    private fun showPageSourceDialog() {
        val tab = currentTab() ?: return
        if (tab.isHome) return
        tab.evaluateScript("document.documentElement.outerHTML") { raw ->
            val text = try {
                JsonParser.parseString(raw).asString
            } catch (_: Exception) {
                raw ?: ""
            }
            MaterialAlertDialogBuilder(this)
                .setTitle("网页源码")
                .setMessage(text.take(12000))
                .setPositiveButton("复制") { _, _ -> copyToClipboard(text) }
                .setNegativeButton("关闭", null)
                .show()
        }
    }

    private fun promptAddSpeedDial() {
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val etTitle = EditText(this).apply { hint = "网站名称" }
        val etUrl = EditText(this).apply { hint = "网址 (如 https://example.com)" }
        container.addView(etTitle)
        container.addView(etUrl)
        MaterialAlertDialogBuilder(this)
            .setTitle("添加首页快捷方式")
            .setView(container)
            .setPositiveButton("添加") { _, _ ->
                val title = etTitle.text.toString().trim()
                val url = etUrl.text.toString().trim()
                if (url.isNotEmpty()) {
                    app.browserRepository.addSpeedDial(title.ifEmpty { url }, url)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("neo", text))
        Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
    }

    // --- TabCallbacks ---

    override fun onTabTitleChanged(tabId: Int, title: String) {
        val tab = tabs.firstOrNull { it.id == tabId }
        if (tab != null && !tab.isIncognito && !tab.isHome && title.isNotBlank()) {
            app.browserRepository.updateHistoryTitle(tab.currentUrl, title)
        }
        if (currentTab()?.id == tabId) syncUiToActiveTab()
    }

    override fun onTabNavigationChanged(tabId: Int) {
        currentTab()?.takeIf { it.id == tabId }?.let { toolbar.bind(it) }
    }

    override fun onTabUrlChanged(tabId: Int, url: String) {
        scheduleTabSessionSave()
        if (currentTab()?.id == tabId) {
            currentTab()?.let(::checkAmoPageForAddon)
            syncUiToActiveTab()
            updateMediaPolling()
        }
    }

    override fun onTabProgressChanged(tabId: Int, progress: Int) {
        if (currentTab()?.id != tabId) return
        val tab = currentTab() ?: return
        updateMatrixGlitchState()
        toolbar.progress(progress)
        if (progress in 80..99) articleActions.consider(tab, finished = false)
    }

    override fun onTabFaviconChanged(tabId: Int, icon: Bitmap?) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        if (icon != null && !tab.isHome && !tab.isIncognito && tab.currentUrl.startsWith("http")) {
            lifecycleScope.launch(Dispatchers.IO) {
                app.faviconManager.saveFavicon(tab.currentUrl, icon)
                withContext(Dispatchers.Main) {
                    speedDialAdapter.notifyDataSetChanged()
                }
            }
        }
    }

    override fun onTabPageStarted(tabId: Int, url: String) {
        if (currentTab()?.id == tabId) {
            setBottomBarVisible(true)
            resetAmoBanner()
            articleActions.reset()
            setVideoBarVisible(false)
            val s = app.browserRepository.settings.value
            val isSysDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val expectDark = s.matrixThemeEnabled || s.forceDarkWeb || (s.adaptiveDarkModeEnabled && isSysDark)
            binding.webViewContainer.setBackgroundColor(
                if (expectDark) Color.parseColor("#121212") else Color.TRANSPARENT
            )
            syncUiToActiveTab()
        }
    }

    /** 注入网页全屏拦截层；须在文档就绪后（commit/finish）注入，PageStart 时新文档未建、
     *  javascript: 求值会落在旧上下文里白打。脚本自带 __neoFsI  guards 可重复注入。 */
    private fun injectFsIntercept(tab: BrowserTab) {
        if (neoFsInterceptJs.isEmpty()) return
        runCatching { tab.surface.evaluateJavascript(neoFsInterceptJs) }
    }

    private val neoPasskeyInterceptJs: String by lazy {
        runCatching { assets.open("neo_passkey_intercept.js").bufferedReader().use { it.readText() } }
            .getOrDefault("")
    }

    /** 注入免 hook 通行密钥拦截层（设置中启用 Passkey 且方案为 native 时）。 */
    private fun injectPasskeyIntercept(tab: BrowserTab) {
        if (neoPasskeyInterceptJs.isEmpty()) return
        val s = app.browserRepository.settings.value
        if (!s.passkeySupportEnabled || s.passkeyMode != "native") return
        runCatching { tab.surface.evaluateJavascript(neoPasskeyInterceptJs) }
    }

    override fun onTabPageCommitVisible(tabId: Int, url: String) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        scheduleTabSessionSave()
        injectFsIntercept(tab)
        injectPasskeyIntercept(tab)
        DarkReaderEngine.applyToTab(this, tab, app.browserRepository.settings.value)
        DeepAdFilter.applyToTab(tab, url, app.browserRepository.settings.value)
        if (currentTab()?.id == tabId) {
            updateMatrixGlitchState()
        }
    }

    override fun onTabPageFinished(tabId: Int, url: String, restored: Boolean) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        scheduleTabSessionSave()
        injectFsIntercept(tab)
        injectPasskeyIntercept(tab)
        DarkReaderEngine.applyToTab(this, tab, app.browserRepository.settings.value)
        DeepAdFilter.applyToTab(tab, url, app.browserRepository.settings.value)
        // Loading a saved session or waking an inactive tab is not a new visit.
        if (!tab.isIncognito && !restored) {
            app.browserRepository.addHistory(tab.title, url)
        }
        if (currentTab()?.id == tabId) {
            syncUiToActiveTab()
            updateMediaPolling()
            checkAmoPageForAddon(tab)
            if (tab.currentUrl == url) articleActions.consider(tab, finished = true)
        }
    }

    override fun onRequestNewTab(openerId: Int, url: String, incognito: Boolean) {
        openNewTab(url, incognito = incognito, switchTo = true, openerId = openerId)
    }

    override fun onRequestCloseTab(tabId: Int) {
        closeTab(tabId)
    }

    override fun onDownloadRequested(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String,
        contentLength: Long,
        referer: String?
    ) {
        if (url.startsWith("blob:", true)) {
            Toast.makeText(this, "请使用支持网页文件保存的新版 Gecko 内核", Toast.LENGTH_LONG).show()
            return
        }
        showNewDownloadDialog(url, userAgent, contentDisposition, mimeType, contentLength, referer)
    }

    override fun onStreamDownload(
        url: String,
        contentDisposition: String,
        mimeType: String,
        contentLength: Long,
        body: java.io.InputStream?
    ) {
        if (body == null || isFinishing || isDestroyed) {
            runCatching { body?.close() }
            if (body == null) Toast.makeText(this, "网页文件不可用，请重新生成", Toast.LENGTH_LONG).show()
            return
        }

        val dialog = BottomSheetDialog(this, R.style.NeoBottomSheetDialog)
        val b = DialogNewDownloadBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)
        val name = app.downloadEngine.guessFileName("", contentDisposition, mimeType)
        b.etDlFileName.setText(name)
        b.tvDlProbeInfo.text = if (contentLength >= 0L) {
            "网页生成的文件 · ${DownloadFormatter.formatBytes(contentLength, this)}"
        } else "网页生成的文件"
        b.tvDlSourceUrl.visibility = View.GONE
        b.tvDlThreads.visibility = View.GONE
        b.chipGroupThreads.visibility = View.GONE

        var confirmed = false
        val owner = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) = dialog.dismiss()
        }
        lifecycle.addObserver(owner)
        dialog.setOnDismissListener {
            lifecycle.removeObserver(owner)
            if (!confirmed) runCatching { body.close() }
        }
        b.btnDlCancel.setOnClickListener { dialog.dismiss() }
        b.btnDlStart.setOnClickListener {
            if (confirmed) return@setOnClickListener
            confirmed = true
            val finalName = b.etDlFileName.text?.toString()?.trim().orEmpty().ifBlank { name }
            app.savePageFile(body, contentLength, finalName, mimeType)
            dialog.dismiss()
        }
        dialog.show()
    }

    override fun onXpiUrlIntercepted(url: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("发现 Firefox 扩展 (.xpi)")
            .setMessage("是否下载并安装此扩展到 ${app.activeEngineType.displayName}？\n\n$url")
            .setPositiveButton("直接安装插件") { _, _ ->
                downloadAndInstallXpi(url, null)
            }
            .setNeutralButton("仅下载文件") { _, _ ->
                showNewDownloadDialog(url, "", "application/x-xpinstall", -1L, currentTab()?.currentUrl)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onShowFileChooser(
        acceptTypes: Array<String>,
        allowMultiple: Boolean,
        onResult: (Array<Uri>?) -> Unit
    ) {
        filePathCallback?.invoke(null)
        filePathCallback = onResult
        try {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = if (acceptTypes.size == 1 && acceptTypes[0].isNotBlank()) acceptTypes[0] else "*/*"
                if (allowMultiple) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            fileChooserLauncher.launch(Intent.createChooser(intent, "选择文件"))
        } catch (_: Exception) {
            filePathCallback = null
            onResult(null)
        }
    }

    override fun onShowCustomView(view: View, onExit: () -> Unit) {
        if (customView != null) {
            onExit()
            return
        }
        customView = view
        customViewExitCallback = onExit
        // GeckoView 全屏时直接传入自身，此时仍挂在标签容器里；
        // 必须先移除旧父级再 addView，否则抛 IllegalStateException 闪退
        (view.parent as? ViewGroup)?.removeView(view)
        binding.fullscreenContainer.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        binding.fullscreenContainer.visibility = View.VISIBLE
        setFullscreenImmersive(true)
        updateBackCallbackState()
    }

    override fun onHideCustomView() {
        val v = customView
        customView?.let { binding.fullscreenContainer.removeView(it) }
        customView = null
        if (v != null && tabs.any { it.surfaceView === v }) {
            // 全屏退出后把 GeckoView 归还标签容器，并按标签状态恢复可见性
            binding.webViewContainer.addView(
                v,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            syncUiToActiveTab()
            focusActiveSurface()
        }
        customViewExitCallback?.invoke()
        customViewExitCallback = null
        binding.fullscreenContainer.visibility = View.GONE
        setFullscreenImmersive(false)
        updateBackCallbackState()
    }

    /** 全屏视频进入/退出时隐藏/恢复系统状态栏与导航栏（沉浸式）。 */
    private fun setFullscreenImmersive(enter: Boolean) {
        val controller = WindowInsetsControllerCompat(window, binding.root)
        if (enter) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // --- 方案 B：网页全屏拦截层 ---
    // GeckoView 140 的 focused-tab 门控拒绝 requestFullscreen，App 公开 API 喂不对它的
    // 内部焦点信号；改由注入脚本（assets/neo_fs_intercept.js）拦截全屏请求，伪造全屏态
    // 通知这里复用 fullscreenContainer + 沉浸式，播放仍留在 Gecko。

    private val neoFsInterceptJs: String by lazy {
        runCatching { assets.open("neo_fs_intercept.js").bufferedReader().use { it.readText() } }
            .getOrDefault("")
    }

    private fun enterWebFullscreen() {
        val tab = currentTab() ?: return
        if (customView != null) return
        onShowCustomView(tab.surfaceView) { notifyPageExitFullscreen() }
    }

    private fun exitWebFullscreen() {
        if (customView == null) return
        onHideCustomView()
    }

    /** 返回键退出时页面不知道自己"退过"全屏，通知它复位伪造态（不回调原生，避免循环）。 */
    private fun notifyPageExitFullscreen() {
        val tab = currentTab() ?: return
        runCatching {
            tab.surface.evaluateJavascript(
                "try{window.__neoFsNativeCleanup&&window.__neoFsNativeCleanup()}catch(e){}"
            )
        }
    }

    private fun handleNeoFsMessage(type: String) {
        when (type) {
            "enter" -> enterWebFullscreen()
            "exit" -> exitWebFullscreen()
        }
    }

    // --- 免 hook Passkey 桥：JS 拦截 navigator.credentials，原生 Keystore FIDO2 完成签名 ---

    private val passkeyCreateLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { onPasskeyActivityResult(it) }

    private val passkeyGetLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { onPasskeyActivityResult(it) }

    private fun handleNeoPkMessage(raw: String) {
        val parts = raw.split("|", limit = 3)
        if (parts.size < 3) return
        val type = parts[0]
        val reqId = parts[1].toIntOrNull() ?: return
        val o = runCatching { JSONObject(parts[2]) }.getOrNull() ?: return
        val tabId = currentTab()?.id ?: -1
        when (type) {
            "create" -> {
                val i = Intent(this, CreatePasskeyActivity::class.java)
                    .putExtra(CreatePasskeyActivity.EXTRA_TAB_ID, tabId)
                    .putExtra(CreatePasskeyActivity.EXTRA_REQ_ID, reqId)
                    .putExtra(CreatePasskeyActivity.EXTRA_RP_ID, o.optString("rpId"))
                    .putExtra(CreatePasskeyActivity.EXTRA_ORIGIN, o.optString("origin"))
                    .putExtra(CreatePasskeyActivity.EXTRA_CHALLENGE, o.optString("challenge"))
                    .putExtra(CreatePasskeyActivity.EXTRA_USER_ID, o.optString("userId"))
                    .putExtra(CreatePasskeyActivity.EXTRA_USER_NAME, o.optString("userName"))
                    .putExtra(CreatePasskeyActivity.EXTRA_DISPLAY_NAME, o.optString("displayName"))
                    .putExtra(CreatePasskeyActivity.EXTRA_UV, o.optBoolean("uv", true))
                o.optJSONArray("exclude")?.let { arr ->
                    i.putExtra(
                        CreatePasskeyActivity.EXTRA_EXCLUDE,
                        Array(arr.length()) { arr.optString(it) }
                    )
                }
                passkeyCreateLauncher.launch(i)
            }

            "get" -> {
                val rpId = o.optString("rpId")
                val origin = o.optString("origin")
                val challenge = o.optString("challenge")
                val allow = o.optJSONArray("allow")?.let { arr ->
                    (0 until arr.length()).map { arr.optString(it) }
                }.orEmpty()
                val records = PasskeyStore.list(this, rpId, allow)
                when {
                    records.isEmpty() -> resolvePasskey(tabId, reqId, false, "{\"error\":\"no_passkey\"}")
                    records.size == 1 -> {
                        val rec = records[0]
                        val doSign = {
                            lifecycleScope.launch(Dispatchers.IO) {
                                val r = runCatching {
                                    Fido2Ops.signAssertion(this@MainActivity, rpId, origin, challenge, rec.id)
                                }
                                val (ok, json) = r.fold(
                                    onSuccess = { true to it.toJson() },
                                    onFailure = {
                                        false to "{\"error\":" + JSONObject.quote(
                                            it.message ?: "passkey failed"
                                        ) + "}"
                                    }
                                )
                                withContext(Dispatchers.Main) { resolvePasskey(tabId, reqId, ok, json) }
                            }
                        }
                        if (rec.userVerified) {
                            com.neo.browser.passkey.PasskeyAuth.authenticate(this) { ok ->
                                if (ok) doSign()
                            }
                        } else {
                            doSign()
                        }
                    }

                    else -> {
                        val i = Intent(this, GetPasskeyActivity::class.java)
                            .putExtra(GetPasskeyActivity.EXTRA_TAB_ID, tabId)
                            .putExtra(GetPasskeyActivity.EXTRA_REQ_ID, reqId)
                            .putExtra(GetPasskeyActivity.EXTRA_RP_ID, rpId)
                            .putExtra(GetPasskeyActivity.EXTRA_ORIGIN, origin)
                            .putExtra(GetPasskeyActivity.EXTRA_CHALLENGE, challenge)
                            .putExtra("pk_allow", Array(allow.size) { allow[it] })
                        passkeyGetLauncher.launch(i)
                    }
                }
            }
        }
    }

    private fun onPasskeyActivityResult(result: ActivityResult) {
        val d = result.data ?: return
        resolvePasskey(
            d.getIntExtra(CreatePasskeyActivity.EXTRA_TAB_ID, -1),
            d.getIntExtra(CreatePasskeyActivity.EXTRA_REQ_ID, -1),
            d.getBooleanExtra(CreatePasskeyActivity.EXTRA_OK, false),
            d.getStringExtra(CreatePasskeyActivity.EXTRA_JSON) ?: "{}"
        )
    }

    private fun resolvePasskey(tabId: Int, reqId: Int, ok: Boolean, json: String) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        runCatching {
            tab.surface.evaluateJavascript(
                "window.__neoPkResolve($reqId,$ok," + JSONObject.quote(json) + ")"
            )
        }
    }

    override fun onJsAlert(message: String, onDone: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setPositiveButton("确定") { _, _ -> onDone() }
            .setOnCancelListener { onDone() }
            .show()
    }

    override fun onJsConfirm(message: String, onResult: (Boolean) -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setPositiveButton("确定") { _, _ -> onResult(true) }
            .setNegativeButton("取消") { _, _ -> onResult(false) }
            .setOnCancelListener { onResult(false) }
            .show()
    }

    override fun onJsPrompt(message: String, defaultValue: String, onResult: (String?) -> Unit) {
        if (message.startsWith("NEO_FS::")) {
            onResult("")
            val type = message.removePrefix("NEO_FS::")
            runOnUiThread { handleNeoFsMessage(type) }
            return
        }
        if (message.startsWith("NEO_PK::")) {
            onResult("")
            runOnUiThread { handleNeoPkMessage(message.removePrefix("NEO_PK::")) }
            return
        }
        val picked = DeepAdFilter.parsePickerMessage(message)
        if (picked != null) {
            onResult("")
            runOnUiThread { handlePickedFilterRule(picked) }
            return
        }
        val input = EditText(this).apply { setText(defaultValue) }
        MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setView(input)
            .setPositiveButton("确定") { _, _ -> onResult(input.text.toString()) }
            .setNegativeButton("取消") { _, _ -> onResult(null) }
            .setOnCancelListener { onResult(null) }
            .show()
    }

    private fun handlePickedFilterRule(rule: com.neo.browser.data.FilterRuleItem) {
        val repo = app.browserRepository
        val exists = repo.settings.value.customFilterRules.any {
            it.host == rule.host && it.selector == rule.selector
        }
        if (exists) {
            Toast.makeText(this, R.string.pick_dup, Toast.LENGTH_SHORT).show()
        } else {
            repo.updateSettings { it.copy(customFilterRules = it.customFilterRules + rule) }
            Toast.makeText(this, R.string.pick_added, Toast.LENGTH_SHORT).show()
        }
        pickerActiveTabId = -1
        currentTab()?.let {
            if (!it.isHome) DeepAdFilter.exitPicker(it)
            if (!it.isHome) DeepAdFilter.applyToTab(it, it.currentUrl, repo.settings.value)
        }
    }

    override fun onThemeColorChanged(tabId: Int, color: Int) {
        if (currentTab()?.id == tabId) {
            updateStatusBarThemeColor(color)
        }
    }

    private fun updateStatusBarThemeColor(color: Int) {
        val settings = app.browserRepository.settings.value
        if (settings.matrixThemeEnabled) return

        val finalColor = if (color == 0 || isTopBarMode) {
            ContextCompat.getColor(this, R.color.neo_surface)
        } else {
            color
        }

        binding.rootContainer.setBackgroundColor(finalColor)
        val isLight = androidx.core.graphics.ColorUtils.calculateLuminance(finalColor) > 0.5
        EdgeToEdgeHelper.setLightStatusBar(this, isLight)
    }

    // --- 媒体播放器同步系统：网页媒体播放状态 → 系统媒体会话（通知栏/锁屏控制） ---

    private val mediaPollHandler = Handler(Looper.getMainLooper())
    private var systemMediaSession: MediaSession? = null
    private var systemMediaTabId: Int = -1
    private var mediaPollRunning: Boolean = false
    private var lastWebMediaPlaying: Boolean = false

    // --- 画中画（PiP）：视频播放中按 Home/多任务键自动进入 ---
    private var inPipMode = false
    private val pipHiddenViews = LinkedHashMap<View, Int>()
    private var lastPipAspect: Rational? = null
    private var lastVideoPlaying = false
    private var pipStyleApplied = false

    private val mediaPollRunnable = object : Runnable {
        override fun run() {
            if (!mediaPollRunning) return
            val tab = currentTab()
            if (tab == null || tab.isHome || tab.engineType != EngineType.WEBVIEW) {
                updateMediaPolling()
                return
            }
            tab.evaluateScript(WebViewTabSurface.MEDIA_STATE_JS) { result ->
                handleWebMediaState(tab, result)
            }
            mediaPollHandler.postDelayed(this, 2000)
        }
    }

    private fun updateMediaPolling() {
        val tab = currentTab()
        val shouldPoll = tab != null && !tab.isHome && tab.engineType == EngineType.WEBVIEW
        if (shouldPoll && !mediaPollRunning) {
            mediaPollRunning = true
            mediaPollHandler.removeCallbacks(mediaPollRunnable)
            mediaPollHandler.post(mediaPollRunnable)
        } else if (!shouldPoll && mediaPollRunning) {
            mediaPollRunning = false
            mediaPollHandler.removeCallbacks(mediaPollRunnable)
        }
    }

    /**
     * 视频控制条可见性：页面存在媒体元素即显示，暂停后保持显示；
     * 仅在页面跳转/刷新/切标签/回主页时还原地址栏。
     */
    private var videoBarActive = false
    private var videoBarShowingPause = false
    private var videoBarSpeed = 1f

    private fun setVideoBarVisible(active: Boolean) {
        videoBarActive = active
        val show = active && currentTab()?.isHome != true
        toolbar.showVideo(show)
        if (!active) {
            videoBarSpeed = 1f
            binding.btnVideoSpeed.text = "1x"
            videoBarShowingPause = false
            binding.btnVideoPlayPause.setImageResource(R.drawable.ic_play)
        }
    }

    private fun setVideoBarPlaying(playing: Boolean) {
        videoBarShowingPause = playing
        binding.btnVideoPlayPause.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private val videoFindJs =
        "var m=null;var els=document.querySelectorAll('video');" +
                "for(var i=0;i<els.length;i++){var e=els[i];if(!e.paused){m=e;break}}" +
                "if(!m&&els.length>0)m=els[0];"

    private fun seekVideoJs(deltaSec: Int): String =
        "(function(){try{" + videoFindJs +
                "if(m&&isFinite(m.currentTime)){var t=m.currentTime+" + deltaSec + ";" +
                "if(t<0)t=0;var d=m.duration;if(isFinite(d)&&d>0&&t>d-0.5)t=d-0.5;" +
                "m.currentTime=t;}}catch(e){}})();"

    private fun toggleVideoJs(): String =
        "(function(){try{" + videoFindJs +
                "if(m){if(m.paused){var p=m.play();if(p&&p.catch)p.catch(function(){});}else{m.pause();}}" +
                "}catch(e){}})();"

    private fun speedVideoJs(rate: Float): String =
        "(function(){try{" + videoFindJs + "if(m){m.playbackRate=$rate;}}catch(e){}})();"

    private fun formatSpeed(rate: Float): String =
        if (rate % 1f == 0f) "${rate.toInt()}x" else "${rate}x"

    private fun handleWebMediaState(tab: BrowserTab, result: String?) {
        if (result.isNullOrBlank() || result == "null") {
            if (currentTab()?.id == tab.id) setVideoBarVisible(false)
            // 页面无媒体：若系统会话仍在暂停态则释放，播放态则降为暂停
            if (systemMediaSession != null && systemMediaTabId == tab.id) {
                if (lastWebMediaPlaying) {
                    setSystemPlaybackState(PlaybackState.STATE_PAUSED)
                    lastWebMediaPlaying = false
                } else {
                    releaseSystemMediaSession()
                }
            }
            return
        }
        try {
            // WebView.evaluateJavascript 回调值为 JSON 编码：JS 返回字符串时会被再包一层引号并转义，
            // 需先解码一层再用 JSONObject 解析（与 AI 提取/HTML 导出的处理方式一致）。
            val decoded = if (result.startsWith("\"")) JsonParser.parseString(result).asString else result
            val o = JSONObject(decoded)
            val playing = o.optBoolean("p")
            val durationMs = (o.optDouble("d", 0.0) * 1000).toLong()
            lastWebMediaPlaying = playing
            // PiP 候选状态：仅视频元素（非纯音频）播放中才允许按 Home 自动画中画
            val tag = o.optString("t", "")
            val vw = o.optInt("vw", 0)
            val vh = o.optInt("vh", 0)
            lastVideoPlaying = playing && tag == "VIDEO" && vw > 0 && vh > 0
            if (currentTab()?.id == tab.id) {
                setVideoBarVisible(true)
                setVideoBarPlaying(playing)
            }
            lastPipAspect = if (vw > 0 && vh > 0) Rational(vw, vh) else null
            ensureSystemMediaSession(tab.id)
            updateSystemMediaMetadata(tab.title, null, durationMs)
            setSystemPlaybackState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED)
        } catch (_: Exception) {
        }
    }

    override fun onTabMediaStateChanged(
        tabId: Int,
        playing: Boolean,
        title: String?,
        artist: String?,
        durationMs: Long
    ) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        if (currentTab()?.id == tabId) {
            setVideoBarVisible(true)
            setVideoBarPlaying(playing)
        }
        if (playing) {
            ensureSystemMediaSession(tabId)
            updateSystemMediaMetadata(title?.takeIf { it.isNotBlank() } ?: tab.title, artist, durationMs)
            setSystemPlaybackState(PlaybackState.STATE_PLAYING)
        } else if (systemMediaSession != null && systemMediaTabId == tabId) {
            setSystemPlaybackState(PlaybackState.STATE_PAUSED)
        }
    }

    private fun ensureSystemMediaSession(tabId: Int) {
        if (systemMediaSession != null && systemMediaTabId == tabId) return
        releaseSystemMediaSession()
        val session = MediaSession(this, "Neo Web Media")
        // 远程控制按钮应作用于“正在播放媒体的标签页”，而非当前显示的标签页（用户可能已切走）
        val mediaTabProvider: () -> BrowserTab? = {
            tabs.firstOrNull { it.id == systemMediaTabId } ?: currentTab()
        }
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() {
                mediaTabProvider()?.surface?.playMedia()
            }

            override fun onPause() {
                mediaTabProvider()?.surface?.pauseMedia()
            }

            override fun onStop() {
                mediaTabProvider()?.surface?.pauseMedia()
                releaseSystemMediaSession()
            }

            override fun onSeekTo(pos: Long) {
                mediaTabProvider()?.surface?.seekMedia(pos)
            }
        })
        systemMediaSession = session
        systemMediaTabId = tabId
        // 未激活的会话在部分系统/ROM 上不会进入媒体通知与锁屏控制，创建后即置为活动会话
        session.isActive = true
    }

    private fun updateSystemMediaMetadata(title: String?, artist: String?, durationMs: Long) {
        val session = systemMediaSession ?: return
        val builder = MediaMetadata.Builder()
            .putText(MediaMetadata.METADATA_KEY_TITLE, title ?: getString(R.string.tab_fallback_page))
        if (!artist.isNullOrBlank()) {
            builder.putText(MediaMetadata.METADATA_KEY_ARTIST, artist)
            builder.putText(MediaMetadata.METADATA_KEY_ALBUM, artist)
        }
        if (durationMs > 0) {
            builder.putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
        }
        session.setMetadata(builder.build())
    }

    private fun setSystemPlaybackState(state: Int) {
        val session = systemMediaSession ?: return
        val actions = PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SEEK_TO
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .setActions(actions)
                .build()
        )
    }

    private fun releaseSystemMediaSession() {
        try {
            systemMediaSession?.release()
        } catch (_: Exception) {
        }
        systemMediaSession = null
        systemMediaTabId = -1
        lastWebMediaPlaying = false
    }

    // --- 画中画（PiP）：播放中按 Home/多任务键自动进入悬浮小窗（类似 YouTube） ---

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        maybeEnterPipOnLeave()
    }

    private fun maybeEnterPipOnLeave() {
        if (inPipMode) return
        if (!lastVideoPlaying) return
        val tab = currentTab() ?: return
        if (tab.isHome || tab.engineType != EngineType.WEBVIEW) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(lastPipAspect ?: Rational(16, 9))
            .build()
        try {
            // 进入前把视频元素固定铺满 WebView，避免 PiP 小窗里显示整个浏览器 UI 的缩略图
            tab.evaluateScript(WebViewTabSurface.PIP_APPLY_STYLE_JS) { _ -> }
            pipStyleApplied = true
            enterPictureInPictureMode(params)
        } catch (_: Exception) {
            pipStyleApplied = false
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureMode, newConfig)
        inPipMode = isInPictureMode
        if (isInPictureMode) {
            hideBrowserChromeForPip()
        } else {
            restoreBrowserChromeFromPip()
            if (pipStyleApplied) {
                pipStyleApplied = false
                currentTab()?.evaluateScript(WebViewTabSurface.PIP_RESTORE_STYLE_JS)
            }
        }
    }

    /** PiP 模式下只保留网页内容区域，隐藏其余浏览器 UI（工具栏/底栏/主页覆盖层等）。 */
    private fun hideBrowserChromeForPip() {
        updateWebViewport()
        val root = binding.rootContainer
        pipHiddenViews.clear()
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child === binding.contentArea) continue
            if (child === binding.fullscreenContainer && customView != null) continue
            if (child.visibility == View.VISIBLE) {
                pipHiddenViews[child] = child.visibility
                child.visibility = View.GONE
            }
        }
    }

    private fun restoreBrowserChromeFromPip() {
        pipHiddenViews.forEach { (v, vis) -> v.visibility = vis }
        pipHiddenViews.clear()
        updateWebViewport()
    }

    override fun onBlockedAdIncrement() {
        blockedAdsCount++
        runOnUiThread {
            if (currentTab()?.isHome == true) {
                binding.tvStartAdCount.text = getString(R.string.blocked_ads_fmt, blockedAdsCount)
            }
        }
        mediaPollHandler.removeCallbacks(adCountPersistRunnable)
        mediaPollHandler.postDelayed(adCountPersistRunnable, 3000)
    }

    /** 拦截计数防抖落盘，避免高频请求逐个写文件。 */
    private val adCountPersistRunnable = Runnable {
        if (::app.isInitialized) {
            app.browserRepository.updateSettings { it.copy(blockedAdsTotal = blockedAdsCount) }
        }
    }

    override fun onTabLoadError(tabId: Int, url: String, description: String) {
        if (currentTab()?.id != tabId) return
        runOnUiThread {
            Toast.makeText(this, "无法加载页面，请检查网络连接", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= TRIM_MEMORY_COMPLETE || level == TRIM_MEMORY_RUNNING_CRITICAL -> {
                enforceTabMemoryBudget(maxLiveTabs = 1)
                tabs.filter { it !== currentTab() }.forEach { it.trimThumbnailMemory() }
                if (::app.isInitialized) app.faviconManager.trimMemory(evictAll = true)
            }

            level >= TRIM_MEMORY_MODERATE || level == TRIM_MEMORY_RUNNING_LOW -> {
                enforceTabMemoryBudget(maxLiveTabs = 2)
                tabs.filter { it !== currentTab() && it.isHibernated }.forEach { it.trimThumbnailMemory() }
                if (::app.isInitialized) app.faviconManager.trimMemory(evictAll = false)
            }

            level == TRIM_MEMORY_UI_HIDDEN -> {
                currentTab()?.setBackgrounded(true)
                if (::app.isInitialized) {
                    persistTabSession(flush = true)
                    app.faviconManager.trimMemory(evictAll = false)
                }
                tabs.filter { it.isHibernated }.forEach { it.trimThumbnailMemory() }
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        enforceTabMemoryBudget(maxLiveTabs = 1)
        tabs.filter { it !== currentTab() }.forEach { it.trimThumbnailMemory() }
        if (::app.isInitialized) app.faviconManager.trimMemory(evictAll = true)
    }

    private fun wakeTabIfNeeded(tab: BrowserTab) {
        if (!tab.isHibernated) return
        val settings = app.browserRepository.settings.value
        tab.wakeIfNeeded(
            attachView = { v ->
                binding.webViewContainer.addView(
                    v,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
            },
            settings = settings
        )
    }

    /**
     * 按 LRU 顺序休眠超出预算或超龄（>30分钟未激活）的后台标签页，
     * 跳过正在播放音视频的标签页，保证多标签页流畅度与内存可控。
     */
    private fun enforceTabMemoryBudget(maxLiveTabs: Int) {
        val active = currentTab()
        val now = System.currentTimeMillis()
        val idleThresholdMs = 30L * 60 * 1000L
        val candidates = tabs.filter {
            it !== active && !it.isHome && !it.isHibernated && !it.hasActiveMedia
        }.sortedBy { it.lastActiveAtMs }

        val liveCount = tabs.count { !it.isHome && !it.isHibernated }
        var toDiscard = (liveCount - maxLiveTabs).coerceAtLeast(0)
        for (tab in candidates) {
            val isStale = (now - tab.lastActiveAtMs) > idleThresholdMs
            if (toDiscard <= 0 && !isStale) continue
            if (tab.hibernate()) {
                if (toDiscard > 0) toDiscard--
            }
        }
    }

    private fun startCircleToSearch() {
        val tab = currentTab()
        if (tab == null || tab.isHome) {
            Toast.makeText(this@MainActivity, "请先打开一个网页", Toast.LENGTH_SHORT).show()
            return
        }
        val isMatrix = app.browserRepository.settings.value.matrixThemeEnabled
        val syncBmp = tab.surface.captureThumbnail(1080)
        if (syncBmp != null) {
            CircleToSearchDialog(this@MainActivity, syncBmp, isMatrix) { cropped ->
                LensResultDialog(this@MainActivity, cropped, lifecycleScope, isMatrix).show()
            }.show()
            return
        }
        // GeckoView 异步截屏
        try {
            val view = tab.surfaceView
            val captureMethod = view.javaClass.getMethod("capturePixels")
            val geckoResult = captureMethod.invoke(view) ?: return
            val consumerClass = Class.forName("org.mozilla.geckoview.GeckoResult\$Consumer")
            val acceptMethod = geckoResult.javaClass.getMethod("accept", consumerClass)
            val consumer = java.lang.reflect.Proxy.newProxyInstance(
                view.javaClass.classLoader,
                arrayOf(consumerClass)
            ) { _, method, args ->
                if (method.name == "accept") {
                    val raw = args?.firstOrNull() as? android.graphics.Bitmap
                    runOnUiThread {
                        if (raw != null && raw.width > 0 && raw.height > 0) {
                            CircleToSearchDialog(this@MainActivity, raw, isMatrix) { cropped ->
                                LensResultDialog(this@MainActivity, cropped, lifecycleScope, isMatrix).show()
                            }.show()
                        } else {
                            Toast.makeText(this@MainActivity, "当前页面暂不支持截屏识图", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                null
            }
            acceptMethod.invoke(geckoResult, consumer)
        } catch (_: Throwable) {
            Toast.makeText(this@MainActivity, "当前页面暂不支持截屏识图", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPause() {
        super.onPause()
        if (::app.isInitialized) {
            persistTabSession(flush = true)
            mediaPollHandler.removeCallbacks(adCountPersistRunnable)
            app.browserRepository.updateSettings { it.copy(blockedAdsTotal = blockedAdsCount) }
        }
    }

    /**
     * 将系统广告拦截总开关同步到 Gecko 内核内置的 AdGuard 扩展。
     */
    private var lastAdBlockSetting: Boolean? = null

    private fun syncGeckoAdGuardToggle(enabled: Boolean) {
        val rt = app.geckoRuntime ?: return
        val previous = lastAdBlockSetting
        lastAdBlockSetting = enabled
        if (previous == null || previous == enabled) return
        rt.listExtensions { exts ->
            exts.filter { it.id.equals("adguardadblocker@adguard.com", ignoreCase = true) }.forEach { ext ->
                rt.setExtensionEnabled(ext.id, enabled) {}
            }
        }
    }

    // --- 标签页会话持久化（类 Firefox/Chrome 会话恢复） ---

    private val tabSession = TabSessionSnapshot()
    private var sessionReady = false
    private var sessionSavePosted = false
    private val tabSessionSaveRunnable = Runnable {
        sessionSavePosted = false
        persistTabSession(flush = false)
    }

    private fun persistTabSession(flush: Boolean) {
        if (!sessionReady || tabs.isEmpty()) return
        if (flush && sessionSavePosted) {
            mediaPollHandler.removeCallbacks(tabSessionSaveRunnable)
            sessionSavePosted = false
        }
        val snapshot = tabSession.capture(
            regularTabs = tabs.mapNotNull { if (it.isIncognito) null else it.id to it.sessionUrl },
            activeId = currentTab()?.id,
            downloads = app.downloadEngine.tasks.value.mapTo(mutableSetOf()) { it.url }
        )
        TabSessionStore.save(this, snapshot, flush)
    }

    private fun scheduleTabSessionSave() {
        // Coalesce callbacks from this UI turn, without extending a timer on every page event.
        if (!sessionReady || sessionSavePosted) return
        sessionSavePosted = true
        mediaPollHandler.post(tabSessionSaveRunnable)
    }

    /** 从会话记录恢复非无痕标签页；无记录时回主页。 */
    private fun restoreSessionOrHome(createHomeIfEmpty: Boolean) {
        if (app.browserRepository.settings.value.restoreTabsOnStart) {
            val saved = TabSessionStore.load(this)
            val downloads = app.downloadEngine.tasks.value.mapTo(mutableSetOf()) { it.url }
            val indexes = NavigationTargets.restoreIndexes(saved.urls, downloads)
            val active = saved.active.takeIf { it in indexes } ?: indexes.firstOrNull()
            indexes.forEach { i ->
                openNewTab(saved.urls[i], incognito = false, switchTo = i == active, restoring = true)
            }
        }
        if (tabs.isEmpty() && createHomeIfEmpty) {
            openNewTab(BrowserTab.HOME_URL, incognito = false, switchTo = true)
        }
    }

    // --- BrowserTabHost (for WebExtension `browser.tabs.*` API) ---

    override fun getTabSnapshots(): List<TabSnapshot> {
        return tabs.mapIndexed { idx, t ->
            TabSnapshot(
                id = t.id,
                url = t.currentUrl,
                title = t.title,
                active = (idx == activeTabIndex),
                incognito = t.isIncognito
            )
        }
    }

    override fun getActiveTabId(): Int = currentTab()?.id ?: -1

    override fun createNewTab(url: String, active: Boolean): Int {
        val tab = openNewTab(url, incognito = false, switchTo = active)
        return tab.id
    }

    override fun updateTabUrl(tabId: Int, url: String) {
        tabs.firstOrNull { it.id == tabId }?.loadUrl(url)
        if (currentTab()?.id == tabId) syncUiToActiveTab()
    }

    override fun activateTab(tabId: Int) {
        val idx = tabs.indexOfFirst { it.id == tabId }
        if (idx >= 0) switchToTab(idx)
    }

    override fun closeTab(tabId: Int) {
        val idx = tabs.indexOfFirst { it.id == tabId }
        if (idx < 0) return
        if (customView != null && tabs[idx].surfaceView === customView) onHideCustomView()
        if (systemMediaTabId == tabId) releaseSystemMediaSession()
        val activeId = currentTab()?.id
        val target = tabs.removeAt(idx)
        val fallbackId = tabNavigation.close(tabId)
        // Do not refresh or snapshot a destroyed surface in switchToTab.
        activeTabIndex = tabs.indexOfFirst { it.id == activeId }
        scheduleTabSessionSave()
        if (!target.isHome && !target.isIncognito) closedTabUrls.addLast(target.currentUrl)
        binding.webViewContainer.removeView(target.surfaceView)
        target.destroy()

        if (tabs.isEmpty()) {
            activeTabIndex = -1
            TabSessionStore.clear(this)
            finishAndRemoveTask()
        } else {
            if (activeTabIndex >= 0) {
                updateTabBadge()
                updateBackCallbackState()
                return
            }
            val nextIdx = tabs.indexOfFirst { it.id == fallbackId }.takeIf { it >= 0 }
                ?: tabs.indexOfLast { !it.isIncognito }
            if (nextIdx >= 0) switchToTab(nextIdx)
            else openNewTab(BrowserTab.HOME_URL, incognito = false, switchTo = true)
        }
    }

    override fun reloadTab(tabId: Int) {
        tabs.firstOrNull { it.id == tabId }?.reload()
    }

    override fun evaluateScriptInTab(tabId: Int, js: String, callback: (String?) -> Unit) {
        val t = tabs.firstOrNull { it.id == tabId }
        if (t == null) {
            callback(null)
            return
        }
        t.evaluateScript(js, callback)
    }

    override fun insertCssInTab(tabId: Int, css: String) {
        val t = tabs.firstOrNull { it.id == tabId } ?: return
        t.injectCss(css)
    }

    override fun sendRuntimeMessageToTab(tabId: Int, extId: String, payloadJson: String, onDone: (String?) -> Unit) {
        val t = tabs.firstOrNull { it.id == tabId }
        t?.sendExtensionMessageToContent(extId, payloadJson)
        onDone(null)
    }

    override fun emitEventToExtensionTabs(extId: String, eventName: String, dataJson: String) {
        val ext = app.extensionManager.getExtensionById(extId) ?: return
        val origin = ext.virtualOrigin
        val extKeyLit = org.json.JSONObject.quote("$extId:options")
        val eventLit = org.json.JSONObject.quote(eventName)
        val dataLit = org.json.JSONObject.quote(dataJson)
        val js = "window.__neoExtEmit && window.__neoExtEmit($extKeyLit, $eventLit, $dataLit);"
        tabs.filter { it.currentUrl.startsWith(origin) }.forEach { t ->
            t.evaluateScript(js)
        }
    }

    override fun captureActiveTabPngBase64(callback: (String?) -> Unit) {
        val tab = currentTab()
        if (tab == null || tab.isHome) {
            callback(null)
            return
        }
        try {
            val bmp = tab.captureThumbnail(720)
            if (bmp == null) {
                callback(null)
                return
            }
            val baos = java.io.ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 70, baos)
            val b64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)
            callback("data:image/jpeg;base64,$b64")
        } catch (_: Exception) {
            callback(null)
        }
    }

    override fun openExtensionOptionsPage(extension: InstalledExtension) {
        val opt = extension.optionsPage ?: return
        openNewTab(extension.resolveVirtualUrl(opt), incognito = false, switchTo = true)
    }

    // --- Adapters ---

    private inner class SpeedDialAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var items: List<SpeedDialItem> = emptyList()
        private var matrixEnabled: Boolean = false

        fun setMatrixTheme(enabled: Boolean) {
            if (matrixEnabled != enabled) {
                matrixEnabled = enabled
                notifyDataSetChanged()
            }
        }

        fun submit(list: List<SpeedDialItem>) {
            items = list
            notifyDataSetChanged()
        }

        inner class DialVH(val b: ItemSpeedDialBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return DialVH(ItemSpeedDialBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun getItemCount(): Int = items.size + 1

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val b = (holder as DialVH).b
            val titleColor = if (matrixEnabled) {
                MatrixThemeManager.TEXT_PRIMARY
            } else {
                ContextCompat.getColor(this@MainActivity, R.color.neo_on_surface)
            }
            b.tvDialTitle.setTextColor(titleColor)
            if (matrixEnabled) {
                b.ivDialFavicon.background = MatrixThemeManager.createHudCardDrawable(
                    this@MainActivity,
                    cornerDp = 16f,
                    fillColor = MatrixThemeManager.BG_PILL,
                    strokeColor = MatrixThemeManager.BORDER_CYAN
                )
            } else {
                b.ivDialFavicon.background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_pill)
            }

            if (position == items.size) {
                b.ivDialFavicon.visibility = View.GONE
                b.tvDialBadge.visibility = View.VISIBLE
                b.tvDialBadge.text = "+"
                if (matrixEnabled) {
                    b.tvDialBadge.background = MatrixThemeManager.createHudCardDrawable(
                        this@MainActivity,
                        cornerDp = 16f,
                        fillColor = MatrixThemeManager.BG_PILL,
                        strokeColor = MatrixThemeManager.BORDER_CYAN
                    )
                    b.tvDialBadge.setTextColor(MatrixThemeManager.ACCENT_CYAN)
                } else {
                    b.tvDialBadge.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 16 * resources.displayMetrics.density
                        setColor(ContextCompat.getColor(this@MainActivity, R.color.neo_surface_variant))
                    }
                    b.tvDialBadge.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.neo_on_surface))
                }
                b.tvDialTitle.text = "添加"
                b.root.setOnClickListener { promptAddSpeedDial() }
                b.root.setOnLongClickListener(null)
            } else {
                val item = items[position]
                b.tvDialTitle.text = item.title
                val cachedFavicon = app.faviconManager.getCachedFavicon(item.url)
                if (cachedFavicon != null) {
                    b.ivDialFavicon.setImageBitmap(cachedFavicon)
                    b.ivDialFavicon.visibility = View.VISIBLE
                    b.tvDialBadge.visibility = View.GONE
                } else {
                    b.ivDialFavicon.visibility = View.GONE
                    b.tvDialBadge.visibility = View.VISIBLE
                    b.tvDialBadge.text = item.badgeText
                    b.tvDialBadge.setTextColor(Color.WHITE)
                    val bgColor = try {
                        Color.parseColor(item.colorHex)
                    } catch (_: Exception) {
                        Color.parseColor("#2563EB")
                    }
                    b.tvDialBadge.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 16 * resources.displayMetrics.density
                        setColor(bgColor)
                    }
                    b.root.tag = item.url
                    lifecycleScope.launch {
                        val fetched = app.faviconManager.fetchFavicon(item.url)
                        if (fetched != null && b.root.tag == item.url) {
                            b.ivDialFavicon.setImageBitmap(fetched)
                            b.ivDialFavicon.visibility = View.VISIBLE
                            b.tvDialBadge.visibility = View.GONE
                        }
                    }
                }
                b.root.setOnClickListener { loadInActiveTab(item.url) }
                b.root.setOnLongClickListener {
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("删除快捷方式")
                        .setMessage("确定从首页移除「${item.title}」吗？")
                        .setPositiveButton("移除") { _, _ ->
                            app.browserRepository.removeSpeedDial(item.id)
                        }
                        .setNegativeButton("取消", null)
                        .show()
                    true
                }
            }
        }
    }

    private enum class SuggestionKind {
        DIRECT_ACTION,
        BOOKMARK,
        HISTORY,
        ONLINE_SEARCH
    }

    private data class SuggestionRow(
        val title: String,
        val url: String,
        val kind: SuggestionKind,
        val queryText: String? = null
    )

    private inner class SuggestionAdapter : RecyclerView.Adapter<SuggestionAdapter.VH>() {
        private var items: List<SuggestionRow> = emptyList()

        fun submit(list: List<SuggestionRow>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(val b: ItemSuggestionBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(ItemSuggestionBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val row = items[position]
            holder.b.tvSuggestTitle.text = row.title
            // 搜索建议与直达操作不展示网址（直达项标题中已包含网址/查询内容）
            val hideUrl = row.kind == SuggestionKind.ONLINE_SEARCH ||
                    row.kind == SuggestionKind.DIRECT_ACTION
            holder.b.tvSuggestUrl.text = row.url
            holder.b.tvSuggestUrl.visibility = if (hideUrl) View.GONE else View.VISIBLE
            holder.b.ivSuggestIcon.setImageResource(
                when (row.kind) {
                    SuggestionKind.BOOKMARK -> R.drawable.ic_bookmark_filled
                    SuggestionKind.HISTORY -> R.drawable.ic_history
                    SuggestionKind.DIRECT_ACTION, SuggestionKind.ONLINE_SEARCH -> R.drawable.ic_search
                }
            )
            holder.b.root.setOnClickListener {
                closeSearchOverlay()
                loadInActiveTab(row.url)
            }
        }
    }

    override fun onDestroy() {
        sessionReady = false
        if (::articleActions.isInitialized) articleActions.reset()
        com.neo.browser.browser.GeckoAdProxy.blockedListener = null
        unsubscribeExtensions?.invoke()
        if (app.extensionManager.tabHost === this) app.extensionManager.tabHost = null
        mediaPollRunning = false
        mediaPollHandler.removeCallbacksAndMessages(null)
        releaseSystemMediaSession()
        if (::binding.isInitialized) {
            binding.webViewContainer.removeAllViews()
        }
        tabs.forEach { it.destroy() }
        tabs.clear()
        tabNavigation.clear()
        closedTabUrls.clear()
        super.onDestroy()
    }
}
