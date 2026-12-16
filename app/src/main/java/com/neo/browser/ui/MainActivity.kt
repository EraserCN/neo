package com.neo.browser.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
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
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.JsonParser
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.browser.BrowserTab
import com.neo.browser.browser.TabCallbacks
import com.neo.browser.data.BrowserSettings
import com.neo.browser.data.SearchEngine
import com.neo.browser.data.SpeedDialItem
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
import com.neo.browser.extensions.ExtensionSource
import com.neo.browser.extensions.InstalledExtension
import com.neo.browser.extensions.TabSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class MainActivity : AppCompatActivity(), TabCallbacks, BrowserTabHost {

    private lateinit var binding: ActivityMainBinding
    private lateinit var app: NeoApp

    private val tabs = mutableListOf<BrowserTab>()
    private val closedTabUrls = ArrayDeque<String>()
    private var activeTabIndex = -1
    private var blockedAdsCount = 0

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var pendingAmoXpiUrl: String? = null
    private var pendingAmoName: String? = null
    private var suggestJob: kotlinx.coroutines.Job? = null
    private var isBottomBarHidden = false
    private lateinit var backCallback: OnBackPressedCallback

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
        filePathCallback?.onReceiveValue(uris)
        filePathCallback = null
    }

    private val openUrlActivityLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val url = result.data?.getStringExtra("open_url")
        if (result.resultCode == RESULT_OK && !url.isNullOrBlank()) {
            loadInActiveTab(url)
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app = application as NeoApp
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupInsets()
        app.extensionManager.tabHost = this

        setupStartPage()
        setupBottomBarAndGestures()
        setupSearchOverlay()
        setupFindInPage()
        setupAmoBanner()
        setupBackHandler()
        observeRepositories()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        handleIncomingIntent(intent)
        if (tabs.isEmpty()) {
            openNewTab(BrowserTab.HOME_URL, incognito = false, switchTo = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val data = intent.data ?: return
        val str = data.toString()
        if (str.endsWith(".xpi", ignoreCase = true) || intent.type == "application/x-xpinstall") {
            lifecycleScope.launch {
                try {
                    val ext = withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(data)?.use { stream ->
                            app.extensionManager.installXpiStream(stream, ExtensionSource.LOCAL_XPI, str)
                        }
                    }
                    if (ext != null) {
                        Toast.makeText(this@MainActivity, "已安装 Firefox 扩展: ${ext.name}", Toast.LENGTH_LONG).show()
                    }
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "安装 .xpi 失败: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        } else if (str.startsWith("http://") || str.startsWith("https://")) {
            openNewTab(str, incognito = false, switchTo = true)
        }
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val imeAndBars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            binding.contentArea.setPadding(bars.left, bars.top, bars.right, 0)
            binding.bottomBar.setPadding(bars.left, 0, bars.right, bars.bottom)
            binding.searchOverlay.setPadding(imeAndBars.left, imeAndBars.top, imeAndBars.right, imeAndBars.bottom)
            insets
        }
    }

    private fun setupStartPage() {
        binding.rvSpeedDial.layoutManager = GridLayoutManager(this, 4)
        binding.rvSpeedDial.adapter = speedDialAdapter

        binding.startSearchBox.setOnClickListener { openSearchOverlay() }
        binding.tvStartEngineBadge.setOnClickListener { anchor ->
            HapticHelper.tick(anchor)
            val popup = android.widget.PopupMenu(this, anchor)
            SearchEngine.entries.forEachIndexed { idx, engine ->
                popup.menu.add(0, idx, idx, "${engine.shortLabel} · ${engine.displayName}")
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
            Toast.makeText(this, if (next) "已开启广告拦截" else "已关闭广告拦截", Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBottomBarAndGestures() {
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            val tab = currentTab()
            tab == null || tab.isHome || tab.webView.scrollY > 0
        }
        binding.swipeRefresh.setOnRefreshListener {
            val tab = currentTab()
            if (tab != null && !tab.isHome) {
                tab.reload()
            } else {
                binding.swipeRefresh.isRefreshing = false
            }
        }

        binding.btnBack.setOnClickListener {
            HapticHelper.tick(it)
            currentTab()?.goBack()
        }
        binding.btnBack.setOnLongClickListener {
            HapticHelper.confirm(it)
            showTabHistoryDialog()
            true
        }

        binding.btnHome.setOnClickListener {
            HapticHelper.tick(it)
            currentTab()?.goHome()
            syncUiToActiveTab()
        }

        binding.btnRefreshStop.setOnClickListener {
            val tab = currentTab() ?: return@setOnClickListener
            if (tab.progress in 1..99 && !tab.isHome) {
                tab.stopLoading()
            } else if (!tab.isHome) {
                tab.reload()
            }
        }

        binding.btnExtQuick.setOnClickListener {
            showQuickExtensionSheet()
        }

        binding.btnTabs.setOnClickListener {
            HapticHelper.tick(it)
            showTabSwitcher()
        }
        binding.btnTabs.setOnLongClickListener {
            HapticHelper.confirm(it)
            openNewTab(BrowserTab.HOME_URL, incognito = false, switchTo = true)
            Toast.makeText(this, "已新建标签页", Toast.LENGTH_SHORT).show()
            true
        }

        binding.btnMenu.setOnClickListener {
            HapticHelper.tick(it)
            showGridMenu()
        }

        // Address bar: tap to search, horizontal swipe to switch tabs, upward swipe for tab switcher
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var handledGesture = false
        binding.addressBarPill.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    handledGesture = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!handledGesture) {
                        val dx = ev.rawX - downX
                        val dy = ev.rawY - downY
                        if (abs(dx) > touchSlop * 3 && abs(dx) > abs(dy) * 1.5f) {
                            handledGesture = true
                            if (dx < 0 && activeTabIndex < tabs.size - 1) {
                                HapticHelper.tick(binding.addressBarPill)
                                switchToTab(activeTabIndex + 1)
                            } else if (dx > 0 && activeTabIndex > 0) {
                                HapticHelper.tick(binding.addressBarPill)
                                switchToTab(activeTabIndex - 1)
                            }
                        } else if (dy < -touchSlop * 3 && abs(dy) > abs(dx) * 1.5f) {
                            handledGesture = true
                            HapticHelper.confirm(binding.addressBarPill)
                            showTabSwitcher()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!handledGesture) {
                        openSearchOverlay()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun setupSearchOverlay() {
        binding.rvSuggestions.layoutManager = LinearLayoutManager(this)
        binding.rvSuggestions.adapter = suggestionAdapter

        // Populate search engine chips
        SearchEngine.entries.forEach { engine ->
            val chip = Chip(this).apply {
                text = engine.displayName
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
                binding.btnSearchGo.text = if (txt.isBlank()) "取消" else if (looksLikeUrl(txt)) "访问" else "搜索"
                applySmartAddressTextSize(txt)
                updateSuggestions(txt)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.etSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH) {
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

    private fun openSearchOverlay() {
        val tab = currentTab()
        val initial = if (tab != null && !tab.isHome) tab.currentUrl else ""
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
        if (q.isEmpty() || q.startsWith("http://") || q.startsWith("https://") || q.startsWith("neo://")) {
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
            val label = if (q.startsWith("http") || looksLikeUrl(q)) {
                "访问网址: $targetUrl"
            } else {
                "使用 ${engine.displayName} 搜索: $q"
            }
            list.add(SuggestionRow(label, targetUrl, SuggestionKind.DIRECT_ACTION, queryText = q))
        }

        val bookmarks = app.browserRepository.bookmarks.value
        val history = app.browserRepository.history.value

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

    private fun resolveUserInputToUrl(input: String): String {
        if (input.startsWith("http://") || input.startsWith("https://") || input.startsWith("neo://")) {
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
        return Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(/.*)?$").matches(input) ||
            input.startsWith("localhost:") ||
            Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+(:\\d+)?(/.*)?$").matches(input)
    }

    private fun setupFindInPage() {
        binding.etFindQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString().orEmpty()
                val tab = currentTab() ?: return
                if (q.isEmpty()) {
                    tab.webView.clearMatches()
                    binding.tvFindCount.text = "0/0"
                } else {
                    tab.webView.findAllAsync(q)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnFindPrev.setOnClickListener { currentTab()?.webView?.findNext(false) }
        binding.btnFindNext.setOnClickListener { currentTab()?.webView?.findNext(true) }
        binding.btnFindClose.setOnClickListener {
            currentTab()?.webView?.clearMatches()
            binding.findInPageBar.visibility = View.GONE
            updateBackCallbackState()
        }
    }

    private fun setupAmoBanner() {
        binding.btnAmoDismiss.setOnClickListener {
            binding.amoInstallBanner.visibility = View.GONE
        }
        binding.btnAmoInstall.setOnClickListener {
            val url = pendingAmoXpiUrl ?: return@setOnClickListener
            binding.amoInstallBanner.visibility = View.GONE
            downloadAndInstallXpi(url, pendingAmoName)
        }
    }

    private fun setupBackHandler() {
        backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackProgressed(backEvent: androidx.activity.BackEventCompat) {
                val p = backEvent.progress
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
                if (binding.searchOverlay.visibility == View.VISIBLE) {
                    closeSearchOverlay()
                    return
                }
                if (binding.findInPageBar.visibility == View.VISIBLE) {
                    binding.btnFindClose.performClick()
                    return
                }
                val tab = currentTab()
                if (tab != null && tab.goBack()) {
                    syncUiToActiveTab()
                    return
                }
                if (tabs.size > 1 && tab != null) {
                    closeTab(tab.id)
                    return
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
        updateBackCallbackState()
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
            binding.searchOverlay.visibility == View.VISIBLE ||
            binding.findInPageBar.visibility == View.VISIBLE ||
            (tab != null && (!tab.isHome || tab.canGoBack)) ||
            tabs.size > 1
        backCallback.isEnabled = canHandleInApp
    }

    private fun observeRepositories() {
        lifecycleScope.launch {
            app.browserRepository.settings.collectLatest { settings ->
                tabs.forEach { it.applySettings(settings) }
                val engine = SearchEngine.fromId(settings.searchEngineId)
                binding.tvStartEngineBadge.text = engine.shortLabel
                binding.cardSpeedDial.visibility = if (settings.homepageShowSpeedDial) View.VISIBLE else View.GONE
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
        lifecycleScope.launch {
            app.extensionManager.extensions.collectLatest { exts ->
                val enabledCount = exts.count { it.enabled }
                binding.tvStartExtCount.text = "已启用 $enabledCount 个"
                binding.btnExtQuick.visibility = if (enabledCount > 0) View.VISIBLE else View.GONE
            }
        }
        lifecycleScope.launch {
            app.downloadEngine.tasks.collectLatest { tasks ->
                val hasActive = tasks.any {
                    it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED
                }
                binding.viewMenuBadge.visibility = if (hasActive) View.VISIBLE else View.GONE
            }
        }
    }

    // --- Tab Management ---

    private fun currentTab(): BrowserTab? =
        tabs.getOrNull(activeTabIndex)

    private fun openNewTab(url: String, incognito: Boolean, switchTo: Boolean): BrowserTab {
        val tab = BrowserTab(
            context = this,
            isIncognito = incognito,
            extensionManager = app.extensionManager,
            callbacks = this
        )
        tab.applySettings(app.browserRepository.settings.value)
        attachEdgeSwipeAndContextMenu(tab)
        tabs.add(tab)

        binding.webViewContainer.addView(
            tab.webView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        tab.webView.visibility = View.GONE

        if (switchTo || activeTabIndex < 0) {
            switchToTab(tabs.size - 1)
        } else {
            updateTabBadge()
        }

        if (url != BrowserTab.HOME_URL) {
            tab.loadUrl(url)
        } else {
            tab.goHome()
        }
        syncUiToActiveTab()
        return tab
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        activeTabIndex = index
        tabs.forEachIndexed { i, tab ->
            tab.webView.visibility = if (i == index && !tab.isHome) View.VISIBLE else View.GONE
        }
        val active = tabs[index]
        active.webView.setFindListener { activeOrdinal, numberOfMatches, _ ->
            binding.tvFindCount.text = if (numberOfMatches > 0) "${activeOrdinal + 1}/$numberOfMatches" else "0/0"
        }
        app.extensionManager.notifyTabActivated(active.id)
        syncUiToActiveTab()
    }

    private fun loadInActiveTab(url: String) {
        val tab = currentTab() ?: openNewTab(url, incognito = false, switchTo = true)
        binding.amoInstallBanner.visibility = View.GONE
        // Auto-apply Firefox Android UA on addons.mozilla.org so AMO enables extension download
        if (url.contains("addons.mozilla.org", ignoreCase = true)) {
            tab.webView.settings.userAgentString =
                "Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0"
        } else {
            tab.applySettings(app.browserRepository.settings.value)
        }
        tab.loadUrl(url)
        syncUiToActiveTab()
    }

    private fun setBottomBarVisible(visible: Boolean) {
        if (binding.searchOverlay.visibility == View.VISIBLE) return
        if (visible && isBottomBarHidden) {
            isBottomBarHidden = false
            binding.bottomBar.animate().translationY(0f).alpha(1f).setDuration(180).start()
        } else if (!visible && !isBottomBarHidden) {
            isBottomBarHidden = true
            val dist = binding.bottomBar.height.takeIf { it > 0 }?.toFloat() ?: 220f
            binding.bottomBar.animate().translationY(dist).alpha(0f).setDuration(180).start()
        }
    }

    private fun syncUiToActiveTab() {
        val tab = currentTab() ?: return
        updateTabBadge()

        if (tab.isHome) {
            setBottomBarVisible(true)
            binding.startPageOverlay.visibility = View.VISIBLE
            tab.webView.visibility = View.GONE
            binding.progressBar.visibility = View.GONE
            binding.tvAddressTitle.text = if (tab.isIncognito) "无痕浏览 · 搜索或输入网址" else "搜索或输入网址"
            binding.ivSecurity.setImageResource(if (tab.isIncognito) R.drawable.ic_incognito else R.drawable.ic_search)
            binding.btnRefreshStop.setImageResource(R.drawable.ic_refresh)
        } else {
            binding.startPageOverlay.visibility = View.GONE
            tab.webView.visibility = View.VISIBLE
            binding.tvAddressTitle.text = tab.title.ifBlank { tab.currentUrl }
            val isSecure = tab.currentUrl.startsWith("https://")
            binding.ivSecurity.setImageResource(
                when {
                    tab.isIncognito -> R.drawable.ic_incognito
                    isSecure -> R.drawable.ic_lock
                    else -> R.drawable.ic_search
                }
            )
            binding.btnRefreshStop.setImageResource(
                if (tab.progress in 1..99) R.drawable.ic_close else R.drawable.ic_refresh
            )
        }

        binding.tvStartIncognitoBadge.visibility = if (tab.isIncognito) View.VISIBLE else View.GONE
        binding.tvStartAdCount.text = "已拦截 $blockedAdsCount 次广告"
        binding.btnBack.alpha = if (!tab.isHome || tab.canGoBack) 1.0f else 0.45f
        updateBackCallbackState()
    }

    private fun updateTabBadge() {
        binding.tvTabCount.text = tabs.size.toString()
    }

    // --- Edge Swipe & Long Press Context Menu ---

    @SuppressLint("ClickableViewAccessibility")
    private fun attachEdgeSwipeAndContextMenu(tab: BrowserTab) {
        val edgePx = (28 * resources.displayMetrics.density)
        val triggerPx = (72 * resources.displayMetrics.density)
        var startX = 0f
        var startY = 0f
        var edgeMode = 0 // 0=none, 1=left(back), 2=right(forward)

        tab.webView.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            if (currentTab()?.id != tab.id || tab.isHome) return@setOnScrollChangeListener
            if (scrollY <= 16) {
                setBottomBarVisible(true)
            } else if (scrollY - oldScrollY > 18) {
                setBottomBarVisible(false)
            } else if (oldScrollY - scrollY > 18) {
                setBottomBarVisible(true)
            }
        }

        tab.webView.setOnTouchListener { _, ev ->
            if (!app.browserRepository.settings.value.edgeSwipeNavigation) return@setOnTouchListener false
            val w = tab.webView.width
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = ev.rawX
                    startY = ev.rawY
                    edgeMode = when {
                        startX <= edgePx -> 1
                        startX >= w - edgePx -> 2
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
                            HapticHelper.confirm(tab.webView)
                            tab.goBack()
                            syncUiToActiveTab()
                            true
                        } else if (edgeMode == 2 && -dx > triggerPx) {
                            HapticHelper.confirm(tab.webView)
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

        tab.webView.setOnLongClickListener {
            val hit = tab.webView.hitTestResult
            val extra = hit.extra ?: return@setOnLongClickListener false
            val isLink = hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            val isImage = hit.type == WebView.HitTestResult.IMAGE_TYPE ||
                hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            if (!isLink && !isImage) return@setOnLongClickListener false

            val options = mutableListOf<Pair<String, () -> Unit>>()
            if (isLink) {
                options.add("新标签页打开" to { openNewTab(extra, tab.isIncognito, switchTo = true) })
                options.add("后台标签页打开" to { openNewTab(extra, tab.isIncognito, switchTo = false) })
                options.add("复制链接地址" to { copyToClipboard(extra) })
                options.add("下载链接内容" to { showNewDownloadDialog(extra, "", "", -1L, tab.currentUrl) })
            }
            if (isImage) {
                options.add("保存图片到下载" to { showNewDownloadDialog(extra, "", "image/jpeg", -1L, tab.currentUrl) })
                options.add("复制图片地址" to { copyToClipboard(extra) })
            }

            // Include extension contextMenus items
            app.extensionManager.contextMenus.value.forEach { menuItem ->
                options.add("[扩展] ${menuItem.title}" to {
                    val snap = getTabSnapshots().firstOrNull { it.id == tab.id }
                    app.extensionManager.triggerContextMenuClicked(menuItem, tab.currentUrl, extra, snap)
                })
            }

            MaterialAlertDialogBuilder(this)
                .setTitle(extra)
                .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                    options[which].second.invoke()
                }
                .show()
            true
        }
    }

    // --- Dialogs: Tab Switcher, Chinese Grid Menu, Extension Popup, New Download ---

    private fun showTabSwitcher() {
        val dialog = BottomSheetDialog(this, R.style.NeoBottomSheetDialog)
        val b = DialogTabSwitcherBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)

        val tabAdapter = object : RecyclerView.Adapter<TabVH>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TabVH {
                return TabVH(ItemTabCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))
            }

            override fun getItemCount(): Int = tabs.size

            override fun onBindViewHolder(holder: TabVH, position: Int) {
                val t = tabs[position]
                val cb = holder.b
                val isActive = (position == activeTabIndex)
                cb.tvTabTitle.text = t.title.ifBlank { t.currentUrl }
                cb.tvTabUrl.text = if (t.isHome) "起始页" else t.currentUrl
                cb.tvTabTypeBadge.visibility = if (t.isIncognito) View.VISIBLE else View.GONE
                cb.tvTabActiveDot.visibility = if (isActive && !t.isIncognito) View.VISIBLE else View.GONE
                cb.tabCardRoot.setBackgroundResource(
                    if (isActive) R.drawable.bg_tab_card_active else R.drawable.bg_card
                )
                cb.tvTabTitle.setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (isActive) R.color.neo_primary else R.color.neo_on_surface
                    )
                )
                cb.root.setOnClickListener {
                    HapticHelper.tick(it)
                    switchToTab(position)
                    dialog.dismiss()
                }
                cb.btnCloseTab.setOnClickListener {
                    HapticHelper.tick(it)
                    closeTab(t.id)
                    if (tabs.isEmpty()) {
                        openNewTab(BrowserTab.HOME_URL, incognito = false, switchTo = true)
                    }
                    b.tvTabsHeader.text = "标签页 (${tabs.size})"
                    b.btnRestoreClosedTab.visibility = if (closedTabUrls.isNotEmpty()) View.VISIBLE else View.GONE
                    notifyDataSetChanged()
                }
            }
        }

        b.tvTabsHeader.text = "标签页 (${tabs.size})"
        b.rvTabs.layoutManager = GridLayoutManager(this, 2)
        b.rvTabs.adapter = tabAdapter
        b.btnRestoreClosedTab.visibility = if (closedTabUrls.isNotEmpty()) View.VISIBLE else View.GONE

        b.btnRestoreClosedTab.setOnClickListener {
            val url = closedTabUrls.removeLastOrNull() ?: return@setOnClickListener
            openNewTab(url, incognito = false, switchTo = true)
            dialog.dismiss()
        }

        b.btnCloseAllTabs.setOnClickListener {
            tabs.toList().forEach {
                if (!it.isHome) closedTabUrls.addLast(it.currentUrl)
                binding.webViewContainer.removeView(it.webView)
                it.destroy()
            }
            tabs.clear()
            activeTabIndex = -1
            openNewTab(BrowserTab.HOME_URL, incognito = false, switchTo = true)
            dialog.dismiss()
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

        b.chipToggleIncognito.isChecked = tab?.isIncognito == true
        b.chipToggleDarkWeb.isChecked = settings.forceDarkWeb
        b.chipToggleDesktop.isChecked = tab?.isDesktopUaOverride == true
        b.chipToggleAdBlock.isChecked = settings.adBlockEnabled
        b.chipToggleNoImage.isChecked = settings.blockImages

        b.chipToggleIncognito.setOnClickListener {
            dialog.dismiss()
            val curUrl = if (tab != null && !tab.isHome) tab.currentUrl else BrowserTab.HOME_URL
            openNewTab(curUrl, incognito = true, switchTo = true)
            Toast.makeText(this, "已打开无痕标签页", Toast.LENGTH_SHORT).show()
        }
        b.chipToggleDarkWeb.setOnClickListener {
            val next = !app.browserRepository.settings.value.forceDarkWeb
            app.browserRepository.updateSettings { it.copy(forceDarkWeb = next) }
            currentTab()?.reload()
        }
        b.chipToggleDesktop.setOnClickListener {
            if (tab != null) {
                tab.isDesktopUaOverride = !(tab.isDesktopUaOverride ?: false)
                tab.applySettings(app.browserRepository.settings.value)
                tab.reload()
                Toast.makeText(
                    this,
                    if (tab.isDesktopUaOverride == true) "已切换为电脑版网页" else "已恢复手机版网页",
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

        val isBookmarked = tab != null && !tab.isHome && app.browserRepository.isBookmarked(tab.currentUrl)
        val activeDownloads = app.downloadEngine.tasks.value.count {
            it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED
        }
        val enabledExts = app.extensionManager.extensions.value.count { it.enabled }

        data class MenuEntry(
            val title: String,
            val iconRes: Int,
            val badge: String? = null,
            val action: () -> Unit
        )

        val entries = listOf(
            MenuEntry(
                if (isBookmarked) "已收藏" else "添加书签",
                if (isBookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark
            ) {
                if (tab == null || tab.isHome) {
                    Toast.makeText(this, "主页无法收藏", Toast.LENGTH_SHORT).show()
                } else {
                    val added = app.browserRepository.toggleBookmark(tab.title, tab.currentUrl)
                    Toast.makeText(this, if (added) "已添加到书签" else "已取消收藏", Toast.LENGTH_SHORT).show()
                }
            },
            MenuEntry("书签/历史", R.drawable.ic_history) {
                openUrlActivityLauncher.launch(Intent(this, BookmarksHistoryActivity::class.java))
            },
            MenuEntry(
                "下载管理",
                R.drawable.ic_download,
                badge = if (activeDownloads > 0) activeDownloads.toString() else null
            ) {
                startActivity(Intent(this, DownloadManagerActivity::class.java))
            },
            MenuEntry(
                "Firefox 扩展",
                R.drawable.ic_extension,
                badge = if (enabledExts > 0) enabledExts.toString() else null
            ) {
                openUrlActivityLauncher.launch(Intent(this, ExtensionsActivity::class.java))
            },
            MenuEntry("页内查找", R.drawable.ic_find) {
                if (tab != null && !tab.isHome) {
                    binding.findInPageBar.visibility = View.VISIBLE
                    binding.etFindQuery.requestFocus()
                    updateBackCallbackState()
                }
            },
            MenuEntry("分享链接", R.drawable.ic_share) {
                if (tab != null && !tab.isHome) {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, tab.title)
                        putExtra(Intent.EXTRA_TEXT, "${tab.title}\n${tab.currentUrl}")
                    }
                    startActivity(Intent.createChooser(sendIntent, "分享网页"))
                }
            },
            MenuEntry("网页截图", R.drawable.ic_image_off) {
                captureWebViewScreenshot()
            },
            MenuEntry("字体缩放", R.drawable.ic_zoom) {
                showTextZoomDialog()
            },
            MenuEntry("前进", R.drawable.ic_forward) {
                tab?.goForward()
                syncUiToActiveTab()
            },
            MenuEntry("网页源码", R.drawable.ic_code) {
                showPageSourceDialog()
            },
            MenuEntry("添加到首页", R.drawable.ic_add) {
                if (tab != null && !tab.isHome) {
                    app.browserRepository.addSpeedDial(tab.title, tab.currentUrl)
                    Toast.makeText(this, "已添加到首页快捷访问", Toast.LENGTH_SHORT).show()
                } else {
                    promptAddSpeedDial()
                }
            },
            MenuEntry("设置", R.drawable.ic_settings) {
                startActivity(Intent(this, SettingsActivity::class.java))
            }
        )

        entries.forEach { entry ->
            val itemBinding = ItemGridMenuBinding.inflate(layoutInflater, b.menuGrid, false)
            itemBinding.tvMenuItemTitle.text = entry.title
            itemBinding.ivMenuItemIcon.setImageResource(entry.iconRes)
            if (!entry.badge.isNullOrBlank()) {
                itemBinding.tvMenuItemBadge.visibility = View.VISIBLE
                itemBinding.tvMenuItemBadge.text = entry.badge
            }
            itemBinding.root.setOnClickListener {
                dialog.dismiss()
                entry.action()
            }
            b.menuGrid.addView(itemBinding.root)
        }

        dialog.show()
    }

    private fun showQuickExtensionSheet() {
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
                val rangeLabel = if (probedRange) "支持多线程断点续传" else "单流下载"
                b.tvDlProbeInfo.text = "大小: ${DownloadFormatter.formatBytes(probedLength)} · $rangeLabel"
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
            Toast.makeText(this, "已开始下载: $finalName", Toast.LENGTH_SHORT).show()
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
        val ua = currentTab()?.webView?.settings?.userAgentString.orEmpty()
        showNewDownloadDialog(url, ua, contentDisposition, mimeType, contentLength, referer)
    }

    // --- AMO & .xpi Support ---

    private fun checkAmoPageForAddon(url: String) {
        val match = Regex("addons\\.mozilla\\.org/[^/]+/(?:firefox|android)/addon/([^/?#]+)").find(url)
            ?: return
        val slug = match.groupValues[1]
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val req = Request.Builder()
                        .url("https://addons.mozilla.org/api/v5/addons/addon/$slug/")
                        .build()
                    amoClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@withContext null
                        val body = resp.body?.string() ?: return@withContext null
                        val json = JsonParser.parseString(body).asJsonObject
                        val nameObj = json.get("name")
                        val name = when {
                            nameObj == null -> slug
                            nameObj.isJsonPrimitive -> nameObj.asString
                            nameObj.isJsonObject -> {
                                val obj = nameObj.asJsonObject
                                obj.get("zh-CN")?.asString ?: obj.get("en-US")?.asString ?: obj.entrySet().firstOrNull()?.value?.asString ?: slug
                            }
                            else -> slug
                        }
                        val xpiUrl = json.getAsJsonObject("current_version")
                            ?.getAsJsonObject("file")
                            ?.get("url")?.asString
                        if (xpiUrl != null) name to xpiUrl else null
                    }
                } catch (_: Exception) {
                    null
                }
            }
            if (result != null && currentTab()?.currentUrl == url) {
                pendingAmoName = result.first
                pendingAmoXpiUrl = result.second
                binding.tvAmoAddonTitle.text = result.first
                binding.tvAmoAddonSub.text = "检测到 Firefox 扩展 (.xpi)，点击一键安装到 Neo"
                binding.amoInstallBanner.visibility = View.VISIBLE
            }
        }
    }

    private fun downloadAndInstallXpi(url: String, label: String?) {
        Toast.makeText(this, "正在下载并安装 ${label ?: "Firefox 扩展"}...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            try {
                val ext = withContext(Dispatchers.IO) {
                    val req = Request.Builder().url(url).build()
                    amoClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                        val stream = resp.body?.byteStream() ?: throw IllegalStateException("空安装包")
                        app.extensionManager.installXpiStream(stream, ExtensionSource.AMO, url)
                    }
                }
                Toast.makeText(this@MainActivity, "安装成功: ${ext.name} v${ext.version}", Toast.LENGTH_LONG).show()
                currentTab()?.reload()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "安装失败: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // --- Extra Browser Utilities ---

    private fun showTabHistoryDialog() {
        val tab = currentTab() ?: return
        val list = tab.webView.copyBackForwardList()
        if (list.size == 0) return
        val titles = (0 until list.size).map { idx ->
            val item = list.getItemAtIndex(idx)
            val prefix = if (idx == list.currentIndex) "▶ " else ""
            "$prefix${item.title.ifBlank { item.url }}"
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("当前标签页导航历史")
            .setItems(titles) { _, which ->
                val steps = which - list.currentIndex
                if (steps != 0) tab.webView.goBackOrForward(steps)
            }
            .show()
    }

    private fun showTextZoomDialog() {
        val levels = arrayOf(80, 90, 100, 115, 130, 150)
        val labels = levels.map { "$it%" }.toTypedArray()
        val cur = levels.indexOf(app.browserRepository.settings.value.textZoomPercent).coerceAtLeast(2)
        MaterialAlertDialogBuilder(this)
            .setTitle("网页字体缩放")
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

    private fun captureWebViewScreenshot() {
        val tab = currentTab() ?: return
        val targetView: View = if (tab.isHome) binding.startPageOverlay else tab.webView
        if (targetView.width <= 0 || targetView.height <= 0) return
        val bmp = Bitmap.createBitmap(targetView.width, targetView.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        targetView.draw(canvas)

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val fileName = "Neo_${System.currentTimeMillis()}.png"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/NeoBrowser")
                    }
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                    }
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "截图已保存到相册 ($fileName)", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "截图保存失败: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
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
        if (currentTab()?.id == tabId) syncUiToActiveTab()
    }

    override fun onTabUrlChanged(tabId: Int, url: String) {
        if (currentTab()?.id == tabId) syncUiToActiveTab()
    }

    override fun onTabProgressChanged(tabId: Int, progress: Int) {
        if (currentTab()?.id != tabId) return
        val tab = currentTab() ?: return
        if (tab.isHome || progress >= 100) {
            binding.progressBar.visibility = View.GONE
            binding.swipeRefresh.isRefreshing = false
            binding.btnRefreshStop.setImageResource(R.drawable.ic_refresh)
        } else {
            binding.progressBar.visibility = View.VISIBLE
            binding.progressBar.progress = progress
            binding.btnRefreshStop.setImageResource(R.drawable.ic_close)
        }
    }

    override fun onTabFaviconChanged(tabId: Int, icon: Bitmap?) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        if (icon != null && !tab.isHome && tab.currentUrl.startsWith("http")) {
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
            binding.amoInstallBanner.visibility = View.GONE
            syncUiToActiveTab()
        }
    }

    override fun onTabPageFinished(tabId: Int, url: String) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        if (!tab.isIncognito) {
            app.browserRepository.addHistory(tab.title, url)
        }
        if (currentTab()?.id == tabId) {
            binding.swipeRefresh.isRefreshing = false
            syncUiToActiveTab()
            if (url.contains("addons.mozilla.org", ignoreCase = true)) {
                checkAmoPageForAddon(url)
            }
        }
    }

    override fun onRequestNewTab(url: String, incognito: Boolean) {
        openNewTab(url, incognito = incognito, switchTo = true)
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
        showNewDownloadDialog(url, userAgent, contentDisposition, mimeType, contentLength, referer)
    }

    override fun onXpiUrlIntercepted(url: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle("发现 Firefox 扩展 (.xpi)")
            .setMessage("是否直接下载并安装此扩展到 Neo 浏览器？\n\n$url")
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
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams
    ) {
        filePathCallback?.onReceiveValue(null)
        filePathCallback = callback
        try {
            fileChooserLauncher.launch(params.createIntent())
        } catch (_: Exception) {
            filePathCallback = null
        }
    }

    override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        binding.fullscreenContainer.addView(view)
        binding.fullscreenContainer.visibility = View.VISIBLE
        updateBackCallbackState()
    }

    override fun onHideCustomView() {
        customView?.let { binding.fullscreenContainer.removeView(it) }
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        binding.fullscreenContainer.visibility = View.GONE
        updateBackCallbackState()
    }

    override fun onJsAlert(message: String, result: JsResult) {
        MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setPositiveButton("确定") { _, _ -> result.confirm() }
            .setOnCancelListener { result.cancel() }
            .show()
    }

    override fun onJsConfirm(message: String, result: JsResult) {
        MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setPositiveButton("确定") { _, _ -> result.confirm() }
            .setNegativeButton("取消") { _, _ -> result.cancel() }
            .setOnCancelListener { result.cancel() }
            .show()
    }

    override fun onJsPrompt(message: String, defaultValue: String, result: JsPromptResult) {
        val input = EditText(this).apply { setText(defaultValue) }
        MaterialAlertDialogBuilder(this)
            .setMessage(message)
            .setView(input)
            .setPositiveButton("确定") { _, _ -> result.confirm(input.text.toString()) }
            .setNegativeButton("取消") { _, _ -> result.cancel() }
            .setOnCancelListener { result.cancel() }
            .show()
    }

    override fun onBlockedAdIncrement() {
        blockedAdsCount++
        runOnUiThread {
            if (currentTab()?.isHome == true) {
                binding.tvStartAdCount.text = "已拦截 $blockedAdsCount 次广告"
            }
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
    }

    override fun activateTab(tabId: Int) {
        val idx = tabs.indexOfFirst { it.id == tabId }
        if (idx >= 0) switchToTab(idx)
    }

    override fun closeTab(tabId: Int) {
        val idx = tabs.indexOfFirst { it.id == tabId }
        if (idx < 0) return
        val target = tabs.removeAt(idx)
        if (!target.isHome) closedTabUrls.addLast(target.currentUrl)
        binding.webViewContainer.removeView(target.webView)
        target.destroy()

        if (tabs.isEmpty()) {
            activeTabIndex = -1
            openNewTab(BrowserTab.HOME_URL, incognito = false, switchTo = true)
        } else {
            val nextIdx = activeTabIndex.coerceAtMost(tabs.size - 1)
            switchToTab(nextIdx)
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
        app.extensionManager.injectCssIntoWebView(t.webView, css)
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
            t.webView.post { t.webView.evaluateJavascript(js, null) }
        }
    }

    override fun captureActiveTabPngBase64(callback: (String?) -> Unit) {
        val tab = currentTab()
        if (tab == null || tab.isHome || tab.webView.width <= 0 || tab.webView.height <= 0) {
            callback(null)
            return
        }
        try {
            val w = tab.webView.width.coerceAtMost(720)
            val h = ((tab.webView.height.toFloat() / tab.webView.width) * w).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            val scale = w.toFloat() / tab.webView.width
            canvas.scale(scale, scale)
            tab.webView.draw(canvas)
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
            if (position == items.size) {
                b.ivDialFavicon.visibility = View.GONE
                b.tvDialBadge.visibility = View.VISIBLE
                b.tvDialBadge.text = "+"
                b.tvDialBadge.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 16 * resources.displayMetrics.density
                    setColor(ContextCompat.getColor(this@MainActivity, R.color.neo_surface_variant))
                }
                b.tvDialBadge.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.neo_on_surface))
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
                    val bgColor = try { Color.parseColor(item.colorHex) } catch (_: Exception) { Color.parseColor("#2563EB") }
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
            holder.b.tvSuggestUrl.text = row.url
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
        app.extensionManager.tabHost = null
        tabs.forEach { it.destroy() }
        tabs.clear()
        super.onDestroy()
    }
}
