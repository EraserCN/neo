package com.neo.browser.extensions

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class TabSnapshot(
    val id: Int,
    val url: String,
    val title: String,
    val active: Boolean,
    val incognito: Boolean = false,
    val windowId: Int = 1,
    val index: Int = 0,
    val status: String = "complete",
    val favIconUrl: String = ""
)

interface BrowserTabHost {
    fun getTabSnapshots(): List<TabSnapshot>
    fun getActiveTabId(): Int
    fun createNewTab(url: String, active: Boolean): Int
    fun updateTabUrl(tabId: Int, url: String)
    fun activateTab(tabId: Int)
    fun closeTab(tabId: Int)
    fun reloadTab(tabId: Int)
    fun evaluateScriptInTab(tabId: Int, js: String, callback: (String?) -> Unit)
    fun insertCssInTab(tabId: Int, css: String)
    fun sendRuntimeMessageToTab(tabId: Int, extId: String, payloadJson: String, onDone: (String?) -> Unit)
    fun emitEventToExtensionTabs(extId: String, eventName: String, dataJson: String)
    fun captureActiveTabPngBase64(callback: (String?) -> Unit)
    fun openExtensionOptionsPage(extension: InstalledExtension)
}

class ExtensionManager(private val context: Context, webViewEnabled: Boolean = true) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val installer = ExtensionInstaller(context)
    private val registryFile = File(context.filesDir, "extensions_registry.json")
    private val storageDir = File(context.filesDir, "extension_storage").apply { mkdirs() }
    private val lock = Any()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _extensions = MutableStateFlow<List<InstalledExtension>>(emptyList())
    val extensions: StateFlow<List<InstalledExtension>> = _extensions.asStateFlow()

    private val _badges = MutableStateFlow<Map<String, ExtensionBadgeState>>(emptyMap())
    val badges: StateFlow<Map<String, ExtensionBadgeState>> = _badges.asStateFlow()

    private val _contextMenus = MutableStateFlow<List<ExtensionContextMenuItem>>(emptyList())
    val contextMenus: StateFlow<List<ExtensionContextMenuItem>> = _contextMenus.asStateFlow()

    private val logsMap = ConcurrentHashMap<String, MutableList<ExtensionLogEntry>>()
    private val backgroundWebViews = ConcurrentHashMap<String, BackgroundHostEntry>()
    private val activePopupWebViews = ConcurrentHashMap<String, Pair<WebView, String>>()
    private val pendingReplies = ConcurrentHashMap<String, CompletableDeferred<String?>>()
    private val dynamicDnrRules = ConcurrentHashMap<String, List<DnrRule>>()
    private val staticDnrRules = ConcurrentHashMap<String, List<DnrRule>>()
    private val dynamicContentScripts = ConcurrentHashMap<String, MutableList<Pair<String, ContentScriptRule>>>()
    private val activeAlarms = ConcurrentHashMap<String, MutableMap<String, Long>>()
    private val portOrigins = ConcurrentHashMap<String, Triple<String, String, Int>>() // portId -> (extId, sourceContextType, tabId)

    // --- 扩展 webRequest 阻塞拦截（AdGuard 等广告拦截扩展依赖） ---
    // 扩展 background 注册 webRequest.onBeforeRequest 监听器后，原生层在页面资源请求前
    // 同步询问扩展是否拦截（经 port 通道 → bridge → background 监听器）
    private data class WrFilterSpec(
        val urls: List<String>,
        val types: List<String>,
        val regexFilter: String?
    )

    private data class WrListener(
        val filter: WrFilterSpec?, // null = 匹配所有请求
        val blocking: Boolean,
        val event: String? = null // 注册的事件名（如 webRequest.onBeforeRequest）
    )

    private val wrListeners = ConcurrentHashMap<String, MutableList<WrListener>>() // extId -> listeners
    private val wrBackgroundPortByExt = ConcurrentHashMap<String, String>() // extId -> background 侧 neo-webrequest portId
    private val wrPending = ConcurrentHashMap<Int, CompletableDeferred<Boolean?>>() // reqId -> 是否拦截/重定向
    private val wrReqIdSeq = java.util.concurrent.atomic.AtomicInteger(1)
    private val wrBlockedHostCount = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
    // URL → 拦截决策缓存（广告 URL 跨页面重复率高，避免每次请求都走跨进程调度）；
    // 拦截决策长期有效，放行决策 30s 后过期（避免过滤器加载完成前的误放行被永久缓存）
    private val wrDecisionCache = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, Pair<Long, Boolean>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Boolean>>?): Boolean {
            return size > 4000
        }
    })

    @Volatile
    var tabHost: BrowserTabHost? = null

    private val bridgeJsSource: String by lazy {
        context.assets.open("webext_bridge.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private data class BackgroundHostEntry(
        val webView: WebView,
        val secretToken: String
    )

    init {
        // Only the active engine should run extension background pages.
        if (webViewEnabled) {
            loadRegistry()
            startAllEnabledBackgrounds()
            installBundledStarterAsync()
        }
    }

    private fun loadRegistry() {
        synchronized(lock) {
            if (!registryFile.exists()) {
                _extensions.value = emptyList()
                return
            }
            val list: List<InstalledExtension> = try {
                gson.fromJson(
                    registryFile.readText(Charsets.UTF_8),
                    object : TypeToken<List<InstalledExtension>>() {}.type
                ) ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
            _extensions.value = list.filter { File(it.installDir).exists() }
            _extensions.value.forEach { loadStaticDnrRules(it) }
        }
    }

    private fun saveRegistryLocked(next: List<InstalledExtension>) {
        val tmp = File(registryFile.parentFile, "${registryFile.name}.tmp")
        tmp.writeText(gson.toJson(next), Charsets.UTF_8)
        check(tmp.renameTo(registryFile)) { "无法保存扩展列表" }
        _extensions.value = next
    }

    private fun installBundledStarterAsync() {
        scope.launch {
            try {
                val assetList = context.assets.list("extensions") ?: emptyArray()
                for (fileName in assetList) {
                    if (fileName.endsWith(".xpi") || fileName.endsWith(".zip")) {
                        val sourceTag = "asset://$fileName"
                        val alreadyInstalled = _extensions.value.any { it.sourceUrl == sourceTag }
                        val marker = File(context.filesDir, ".bundled_${sanitizeFileName(fileName)}")
                        if (!alreadyInstalled && !marker.exists()) {
                            try {
                                context.assets.open("extensions/$fileName").use { stream ->
                                    val ext = installer.installFromStream(stream, ExtensionSource.BUILTIN, sourceTag)
                                    upsertExtension(ext)
                                    appendLog(ext.id, "info", "installer", "预装扩展就绪: ${ext.name} v${ext.version}")
                                }
                                marker.writeText("1")
                            } catch (e: Exception) {
                                android.util.Log.e("NeoExt", "Failed bundled install $fileName", e)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun installXpiFile(
        file: File,
        source: ExtensionSource = ExtensionSource.LOCAL_XPI,
        sourceUrl: String? = null
    ): InstalledExtension {
        val ext = upsertExtension(installer.installFromFile(file, source, sourceUrl))
        appendLog(ext.id, "info", "installer", "成功安装扩展: ${ext.name} v${ext.version} (MV${ext.manifestVersion})")
        return ext
    }

    fun installXpiStream(
        stream: java.io.InputStream,
        source: ExtensionSource = ExtensionSource.LOCAL_XPI,
        sourceUrl: String? = null
    ): InstalledExtension {
        val ext = upsertExtension(installer.installFromStream(stream, source, sourceUrl))
        appendLog(ext.id, "info", "installer", "成功安装扩展: ${ext.name} v${ext.version} (MV${ext.manifestVersion})")
        return ext
    }

    private fun upsertExtension(candidate: InstalledExtension): InstalledExtension {
        val previous: InstalledExtension?
        val ext: InstalledExtension
        synchronized(lock) {
            previous = _extensions.value.firstOrNull { it.id == candidate.id }
            ext = if (previous == null) candidate else candidate.copy(
                uuid = previous.uuid, enabled = previous.enabled
            )
            try {
                saveRegistryLocked(listOf(ext) + _extensions.value.filterNot { it.id == ext.id })
            } catch (e: Exception) {
                File(candidate.installDir).deleteRecursively()
                throw e
            }
            stopBackground(ext.id)
            staticDnrRules.remove(ext.id)
            loadStaticDnrRules(ext)
            if (ext.enabled) {
                val details = JSONObject().put("reason", if (previous == null) "install" else "update")
                previous?.let { details.put("previousVersion", it.version) }
                startBackground(ext, "runtime.onInstalled", details.toString())
            }
        }
        previous?.let { File(it.installDir).deleteRecursively() }
        return ext
    }

    fun setExtensionEnabled(extId: String, enabled: Boolean) {
        var target: InstalledExtension? = null
        synchronized(lock) {
            val next = _extensions.value.map { ext ->
                if (ext.id == extId) {
                    ext.copy(enabled = enabled).also { target = it }
                } else ext
            }
            saveRegistryLocked(next)
        }
        target?.let { ext ->
            if (enabled) {
                startBackground(ext)
            } else {
                stopBackground(ext.id)
                _contextMenus.value = _contextMenus.value.filterNot { it.extensionId == ext.id }
            }
        }
    }

    fun uninstallExtension(extId: String) {
        stopBackground(extId)
        var removedDir: File? = null
        synchronized(lock) {
            val target = _extensions.value.firstOrNull { it.id == extId }
            if (target != null) {
                removedDir = File(target.installDir)
            }
            saveRegistryLocked(_extensions.value.filterNot { it.id == extId })
        }
        removedDir?.deleteRecursively()
        File(storageDir, "${sanitizeFileName(extId)}_local.json").delete()
        File(storageDir, "${sanitizeFileName(extId)}_sync.json").delete()
        staticDnrRules.remove(extId)
        dynamicDnrRules.remove(extId)
        _contextMenus.value = _contextMenus.value.filterNot { it.extensionId == extId }
        _badges.value = _badges.value - extId
        logsMap.remove(extId)
    }

    fun getExtensionById(extId: String): InstalledExtension? =
        _extensions.value.firstOrNull { it.id == extId }

    fun getExtensionByUuid(uuid: String): InstalledExtension? =
        _extensions.value.firstOrNull { it.uuid.equals(uuid, ignoreCase = true) }

    fun getExtensionIconFile(ext: InstalledExtension): File? {
        val rel = ext.iconRelativePath ?: return null
        val file = File(ext.installDir, rel)
        return if (file.exists() && file.isFile) file else null
    }

    fun getLogs(extId: String): List<ExtensionLogEntry> =
        logsMap[extId]?.toList().orEmpty()

    fun clearLogs(extId: String) {
        logsMap.remove(extId)
    }

    fun appendLog(extId: String, level: String, source: String, message: String) {
        android.util.Log.d("NeoExt", "[$extId][$level][$source] $message")
        val list = logsMap.getOrPut(extId) { mutableListOf() }
        synchronized(list) {
            list.add(ExtensionLogEntry(level = level, source = source, message = message))
            if (list.size > 200) {
                list.removeAt(0)
            }
        }
    }

    // --- Declarative Net Request (DNR) ---

    private fun loadStaticDnrRules(ext: InstalledExtension) {
        if (ext.staticDnrRuleFiles.isEmpty()) {
            staticDnrRules.remove(ext.id)
            return
        }
        val parsed = mutableListOf<DnrRule>()
        for (relPath in ext.staticDnrRuleFiles) {
            val f = File(ext.installDir, relPath)
            if (!f.exists()) continue
            try {
                val arr = JsonParser.parseString(f.readText(Charsets.UTF_8)).asJsonArray
                for (el in arr) {
                    if (el.isJsonObject) {
                        parseDnrRuleObject(el.asJsonObject)?.let { parsed.add(it) }
                    }
                }
            } catch (e: Exception) {
                appendLog(ext.id, "warn", "dnr", "解析规则文件失败 $relPath: ${e.message}")
            }
        }
        staticDnrRules[ext.id] = parsed
    }

    private fun parseDnrRuleObject(obj: JsonObject): DnrRule? {
        val id = obj.get("id")?.asInt ?: return null
        val priority = obj.get("priority")?.asInt ?: 1
        val action = obj.getAsJsonObject("action") ?: return null
        val actionType = action.get("type")?.asString ?: "block"
        val redirectUrl = action.getAsJsonObject("redirect")?.get("url")?.asString
        val cond = obj.getAsJsonObject("condition") ?: JsonObject()
        val urlFilter = cond.get("urlFilter")?.asString
        val regexFilter = cond.get("regexFilter")?.asString
        val domains = cond.getAsJsonArray("requestDomains")?.mapNotNull { it.asString } ?: emptyList()
        val excluded = cond.getAsJsonArray("excludedRequestDomains")?.mapNotNull { it.asString } ?: emptyList()
        val resTypes = cond.getAsJsonArray("resourceTypes")?.mapNotNull { it.asString } ?: emptyList()
        return DnrRule(
            id = id,
            priority = priority,
            actionType = actionType,
            redirectUrl = redirectUrl,
            urlFilter = urlFilter,
            regexFilter = regexFilter,
            requestDomains = domains,
            excludedRequestDomains = excluded,
            resourceTypes = resTypes
        )
    }

    fun evaluateNetworkRequest(url: String): DnrRule? {
        val enabledIds = _extensions.value.filter { it.enabled }.map { it.id }.toSet()
        val allRules = mutableListOf<DnrRule>()
        for (id in enabledIds) {
            staticDnrRules[id]?.let { allRules.addAll(it) }
            dynamicDnrRules[id]?.let { allRules.addAll(it) }
        }
        if (allRules.isEmpty()) return null
        val matched = allRules.filter { ExtensionUrlMatcher.matchesDnrRule(url, it) }
            .sortedByDescending { it.priority }
        val top = matched.firstOrNull() ?: return null
        return if (top.actionType == "allow") null else top
    }

    // --- 扩展 webRequest 阻塞拦截调度 ---

    /**
     * 页面资源请求前同步询问已注册 webRequest 监听的扩展是否拦截。
     * 返回 true 表示应阻断请求（返回空响应）。
     * 仅在存在活跃监听器时才产生跨进程调用，否则零开销。
     */
    fun queryWebRequestBlock(url: String, isMainFrame: Boolean, tabId: Int, method: String = "GET", referer: String? = null): Boolean {
        // 主框架导航不拦截（避免把用户困在广告页）；扩展内部资源不参与
        if (isMainFrame) return false
        if (url.contains(".neo-ext.local") || url.contains(".tswebextension.invalid") || url.startsWith("moz-extension://")) return false
        val cached = wrDecisionCache[url]
        if (cached != null) {
            val (ts, blocked) = cached
            if (blocked || System.currentTimeMillis() - ts < WR_NEGATIVE_CACHE_MS) {
                if (blocked) noteWrBlocked(url, "cache")
                return blocked
            }
            wrDecisionCache.remove(url)
        }
        val enabledIds = _extensions.value.filter { it.enabled }.map { it.id }
        if (enabledIds.isEmpty()) return false
        // 快速预筛：至少一个扩展有匹配该 URL 的监听器才发起调度
        var candidateExt: String? = null
        for (extId in enabledIds) {
            val listeners = wrListeners[extId] ?: continue
            if (listeners.isEmpty()) continue
            if (wrBackgroundPortByExt[extId] == null) continue
            for (l in listeners) {
                if (!l.blocking) continue
                // 只对有 onBeforeRequest 监听器的扩展发起调度（其它事件需要请求/响应上下文）
                if (l.event != null && l.event != "webRequest.onBeforeRequest") continue
                if (matchesWrFilterNative(url, isMainFrame, l.filter)) {
                    candidateExt = extId
                    break
                }
            }
            if (candidateExt != null) break
        }
        if (candidateExt == null) return false

        val reqId = wrReqIdSeq.getAndIncrement()
        val deferred = CompletableDeferred<Boolean?>()
        wrPending[reqId] = deferred
        val payload = JSONObject().apply {
            put("reqId", reqId)
            put("detail", JSONObject().apply {
                put("url", url)
                put("tabId", tabId)
                // AdGuard 的监听器会读 method/originUrl 等字段（缺失会抛异常或无法匹配）
                put("method", method)
                if (!referer.isNullOrEmpty()) {
                    put("originUrl", referer)
                    put("initiator", referer)
                }
                put("requestId", "$tabId-$reqId")
                put("timeStamp", System.currentTimeMillis())
                put("frameId", 0)
                put("parentFrameId", -1)
                if (isMainFrame) put("type", "main_frame")
            })
        }.toString()
        emitEventToExtension(candidateExt, "background", "webRequest.dispatch", payload)
        val dispatchStart = System.currentTimeMillis()
        val result = kotlinx.coroutines.runBlocking {
            withTimeoutOrNull(WR_DISPATCH_TIMEOUT_MS) { deferred.await() }
        }
        val dispatchMs = System.currentTimeMillis() - dispatchStart
        if (dispatchMs > 100) {
            debugLog("wr-dispatch slow ${dispatchMs}ms ext=$candidateExt :: ${url.take(100)}")
        }
        wrPending.remove(reqId)
        val blocked = result == true
        wrDecisionCache[url] = System.currentTimeMillis() to blocked
        if (blocked) {
            noteWrBlocked(url, candidateExt ?: "?")
        }
        return blocked
    }

    private fun noteWrBlocked(url: String, extId: String) {
        try {
            val host = java.net.URI(url).host?.lowercase() ?: url
            val c = wrBlockedHostCount.getOrPut(host) { java.util.concurrent.atomic.AtomicInteger(0) }
            val n = c.incrementAndGet()
            if (n <= 5 || n % 50 == 0) {
                debugLog("wr-blocked [$extId] $host x$n :: ${url.take(120)}")
            }
        } catch (_: Exception) {
        }
    }

    /** 是否有已启用的扩展注册了可用的 webRequest 监听器（决定页面是否注入拦截器）。 */
    fun hasActiveWebRequestListeners(): Boolean {
        val enabledIds = _extensions.value.filter { it.enabled }.map { it.id }
        if (enabledIds.isEmpty()) return false
        for (extId in enabledIds) {
            val listeners = wrListeners[extId] ?: continue
            if (listeners.isEmpty()) continue
            if (wrBackgroundPortByExt[extId] == null) continue
            val hasOnBeforeRequest = listeners.any { it.blocking && (it.event == null || it.event == "webRequest.onBeforeRequest") }
            if (hasOnBeforeRequest) return true
        }
        return false
    }

    private fun handleWrFiltersMessage(extId: String, filtersEl: com.google.gson.JsonArray?) {
        val parsed = mutableListOf<WrListener>()
        if (filtersEl != null) {
            for (el in filtersEl) {
                if (!el.isJsonObject) continue
                val fobj = el.asJsonObject
                val filterEl = fobj.get("filter")
                val filterObj = if (filterEl != null && filterEl.isJsonObject) filterEl.asJsonObject else null
                val opts = fobj.get("opts")?.let { o -> if (o.isJsonObject) o.asJsonObject else null }
                val spec = if (filterObj != null) parseWrFilter(filterObj) else null
                // 无 filter 或 filter 带 urls/regexFilter 时视为可阻塞；纯观察型（无 filter 且无 opts.types）也算
                val blocking = spec != null || opts?.has("types") == true
                val eventEl = fobj.get("event")
                val event = if (eventEl != null && eventEl.isJsonPrimitive) eventEl.asString else null
                parsed.add(WrListener(spec, blocking || spec == null, event))
            }
        }
        synchronized(lock) {
            wrListeners[extId] = parsed.toMutableList()
        }
        wrDecisionCache.clear() // 过滤器集变化，旧决策失效
        debugLog("wr-filters ext=$extId count=${parsed.size} blocking=${parsed.count { it.blocking }}")
    }

    private fun parseWrFilter(filterObj: JsonObject): WrFilterSpec? {
        val urlsEl = filterObj.get("urls")
        val urls = if (urlsEl != null && urlsEl.isJsonArray) urlsEl.asJsonArray.mapNotNull { it.asString } else emptyList()
        val typesEl = filterObj.get("types")
        val types = if (typesEl != null && typesEl.isJsonArray) typesEl.asJsonArray.mapNotNull { it.asString } else emptyList()
        val regex = filterObj.get("regexFilter")?.let { r -> if (r.isJsonNull) null else r.asString }
        if (urls.isEmpty() && types.isEmpty() && regex == null) return null
        return WrFilterSpec(urls, types, regex)
    }

    /** 原生侧 filter 预匹配（与 bridge 内 JS 版语义一致）；filter 为 null 时匹配所有请求。 */
    private fun matchesWrFilterNative(url: String, isMainFrame: Boolean, filter: WrFilterSpec?): Boolean {
        if (filter == null) return true
        if (filter.urls.isNotEmpty()) {
            var ok = false
            for (u in filter.urls) {
                if (matchesWrUrlSpec(url, u)) { ok = true; break }
            }
            if (!ok) return false
        }
        if (filter.regexFilter != null) {
            try {
                if (!Regex(filter.regexFilter, RegexOption.IGNORE_CASE).containsMatchIn(url)) return false
            } catch (_: Exception) {
                return false
            }
        }
        return true
    }

    private fun matchesWrUrlSpec(url: String, spec: String): Boolean {
        val s = spec.trim()
        if (s.isEmpty() || s == "<all_urls>") return true
        if (s.startsWith("||")) {
            val rest = s.removePrefix("||").trimEnd('^')
            val hostPart = rest.substringBefore('/').substringBefore('^').lowercase()
            val uri = try { java.net.URI(url) } catch (_: Exception) { return false }
            val host = uri.host?.lowercase() ?: return false
            if (hostPart.isNotEmpty() && host != hostPart && !host.endsWith(".$hostPart")) return false
            val pathPart = if (rest.contains('/')) "/" + rest.substringAfter('/') else ""
            if (pathPart.isNotEmpty()) {
                val cleaned = pathPart.replace("*", "").lowercase()
                if (cleaned.isNotEmpty() && !url.lowercase().contains(cleaned)) return false
            }
            return true
        }
        if (s.contains('*')) {
            return ExtensionUrlMatcher.matchesGlob(url.lowercase(), s.lowercase())
        }
        return url.lowercase().contains(s.lowercase())
    }

    /** 扩展系统调试日志：写入应用私有目录 + logcat（release 包可通过 adb root 读取）。 */
    fun debugLog(message: String) {
        android.util.Log.d("NeoExtWr", message)
        try {
            val f = java.io.File(context.filesDir, "neo_ext_wr_debug.log")
            f.appendText("${java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())} $message\n", Charsets.UTF_8)
            if (f.length() > 512 * 1024) {
                val lines = f.readLines()
                f.writeText(lines.takeLast(2000).joinToString("\n"))
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val WR_DISPATCH_TIMEOUT_MS = 400L
        private const val WR_NEGATIVE_CACHE_MS = 30_000L
    }

    // --- Background WebView Lifecycle ---

    private fun startAllEnabledBackgrounds() {
        _extensions.value.filter { it.enabled }.forEach { startBackground(it, "runtime.onStartup") }
    }

    fun startBackground(ext: InstalledExtension, event: String? = null, details: String = "{}") {
        if (!ext.enabled || ext.background == null) return
        mainHandler.post {
            if (backgroundWebViews.containsKey(ext.id) || getExtensionById(ext.id) != ext) return@post
            try {
                val token = UUID.randomUUID().toString()
                val wv = createExtensionWebView(ext, "background", -1, token, lifecycleEvent = event, lifecycleDetails = details)
                backgroundWebViews[ext.id] = BackgroundHostEntry(wv, token)
                val targetUrl = when {
                    !ext.background.page.isNullOrBlank() -> ext.resolveVirtualUrl(ext.background.page)
                    else -> ext.resolveVirtualUrl("__neo_generated_background.html")
                }
                wv.loadUrl(targetUrl)
                appendLog(ext.id, "info", "background", "后台运行环境已启动")
            } catch (e: Exception) {
                appendLog(ext.id, "error", "background", "后台启动失败: ${e.message}")
            }
        }
    }

    fun stopBackground(extId: String) {
        mainHandler.post {
            val entry = backgroundWebViews.remove(extId) ?: return@post
            try {
                entry.webView.stopLoading()
                entry.webView.destroy()
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    fun createExtensionWebView(
        ext: InstalledExtension,
        contextType: String,
        tabId: Int,
        secretToken: String,
        hostContext: Context = context,
        lifecycleEvent: String? = null,
        lifecycleDetails: String = "{}",
        onCloseRequested: (() -> Unit)? = null
    ): WebView {
        val wv = WebView(hostContext)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            javaScriptCanOpenWindowsAutomatically = true
            if (contextType == "popup") {
                setSupportMultipleWindows(true)
            }
        }
        val bridge = WebExtensionBridge(this, secretToken) { js ->
            mainHandler.post {
                wv.evaluateJavascript(js, null)
            }
        }
        wv.addJavascriptInterface(bridge, "__NeoExtNative__")

        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(cm: ConsoleMessage): Boolean {
                val lvl = when (cm.messageLevel()) {
                    ConsoleMessage.MessageLevel.ERROR -> "error"
                    ConsoleMessage.MessageLevel.WARNING -> "warn"
                    else -> "log"
                }
                appendLog(ext.id, lvl, contextType, cm.message())
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                onCloseRequested?.invoke()
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                val tempWv = WebView(hostContext)
                tempWv.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                        val target = req?.url?.toString()
                        if (!target.isNullOrBlank()) {
                            mainHandler.post {
                                tabHost?.createNewTab(target, true)
                                onCloseRequested?.invoke()
                            }
                        }
                        tempWv.destroy()
                        return true
                    }
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                transport.webView = tempWv
                resultMsg.sendToTarget()
                return true
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (url.startsWith("moz-extension://")) {
                    val uri = android.net.Uri.parse(url)
                    val uuid = uri.host.orEmpty()
                    val targetExt = getExtensionByUuid(uuid) ?: ext
                    val path = (uri.encodedPath?.trimStart('/') ?: "") +
                        (uri.encodedQuery?.let { "?$it" } ?: "")
                    view?.loadUrl(targetExt.resolveVirtualUrl(path))
                    return true
                }
                if (contextType == "popup" && (url.startsWith("http://") || url.startsWith("https://"))) {
                    val host = request.url.host.orEmpty()
                    if (!host.endsWith(".neo-ext.local")) {
                        tabHost?.createNewTab(url, true)
                        onCloseRequested?.invoke()
                        return true
                    }
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val url = request.url.toString()
                // Serve extension virtual origin or moz-extension://
                interceptExtensionResource(url, contextType, tabId, secretToken)?.let { return it }

                // For background/popup/options pages making external fetch/XHR, proxy via OkHttp with CORS headers
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    val host = request.url.host.orEmpty()
                    if (!host.endsWith(".neo-ext.local")) {
                        return proxyExternalRequestWithCors(request)
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            private var pendingEvent = lifecycleEvent

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val event = pendingEvent ?: return
                pendingEvent = null
                emitEventToWebView(wv, ext.id, "background", event, lifecycleDetails)
            }
        }
        return wv
    }

    fun registerPopupWebView(extId: String, webView: WebView, token: String) {
        activePopupWebViews[extId] = webView to token
    }

    fun unregisterPopupWebView(extId: String) {
        activePopupWebViews.remove(extId)
    }

    // --- Virtual Origin & File Serving ---

    fun interceptExtensionResource(
        url: String,
        contextType: String = "content",
        tabId: Int = -1,
        secretToken: String = ""
    ): WebResourceResponse? {
        val uri = try {
            android.net.Uri.parse(url)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null

        val ext: InstalledExtension? = when {
            scheme == "moz-extension" -> getExtensionByUuid(host)
            host.endsWith(".neo-ext.local") -> getExtensionByUuid(host.removeSuffix(".neo-ext.local"))
            else -> null
        }
        if (ext == null) return null

        val rawPath = uri.encodedPath?.trimStart('/') ?: ""
        if (rawPath == "__neo_webext_bridge__.js") {
            return responseWithText("application/javascript", bridgeJsSource)
        }

        if (rawPath == "__neo_generated_background.html") {
            val html = buildGeneratedBackgroundHtml(ext, secretToken, tabId)
            return responseWithText("text/html", html)
        }

        val targetFile = File(ext.installDir, rawPath)
        val rootCanonical = File(ext.installDir).canonicalPath + File.separator
        if (!targetFile.canonicalPath.startsWith(rootCanonical) || !targetFile.exists() || targetFile.isDirectory) {
            return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", corsHeaders(), ByteArrayInputStream(ByteArray(0)))
        }

        val mime = guessMimeType(rawPath)
        return if (mime == "text/html") {
            val rawHtml = targetFile.readText(Charsets.UTF_8)
            val injectedHtml = injectBridgeIntoHtml(rawHtml, ext, contextType, tabId, secretToken)
            responseWithText("text/html", injectedHtml)
        } else {
            WebResourceResponse(mime, "UTF-8", 200, "OK", corsHeaders(), targetFile.inputStream().buffered())
        }
    }

    private fun buildGeneratedBackgroundHtml(
        ext: InstalledExtension,
        secretToken: String,
        tabId: Int
    ): String {
        val bg = ext.background
        val scriptTags = buildString {
            bg?.scripts?.forEach { script ->
                val typeAttr = if (bg.isModule) """ type="module"""" else ""
                append("""<script src="/${script.trimStart('/')}"$typeAttr></script>""").append("\n")
            }
            bg?.serviceWorker?.let { sw ->
                val typeAttr = if (bg.isModule) """ type="module"""" else ""
                append("""<script src="/${sw.trimStart('/')}"$typeAttr></script>""").append("\n")
            }
        }
        val raw = """
            <!DOCTYPE html>
            <html><head><meta charset="utf-8"><title>${ext.name} Background</title></head>
            <body>
            $scriptTags
            </body></html>
        """.trimIndent()
        return injectBridgeIntoHtml(raw, ext, "background", tabId, secretToken)
    }

    private fun injectBridgeIntoHtml(
        html: String,
        ext: InstalledExtension,
        contextType: String,
        tabId: Int,
        secretToken: String
    ): String {
        val bootstrap = buildBootstrapScript(ext, contextType, tabId, secretToken)
        val tag = """<script src="/__neo_webext_bridge__.js"></script><script>$bootstrap</script>"""
        val headStart = html.indexOf("<head", ignoreCase = true)
        if (headStart >= 0) {
            val headClose = html.indexOf('>', headStart)
            if (headClose >= 0) {
                return html.substring(0, headClose + 1) + tag + html.substring(headClose + 1)
            }
        }
        val htmlStart = html.indexOf("<html", ignoreCase = true)
        if (htmlStart >= 0) {
            val htmlClose = html.indexOf('>', htmlStart)
            if (htmlClose >= 0) {
                return html.substring(0, htmlClose + 1) + "<head>$tag</head>" + html.substring(htmlClose + 1)
            }
        }
        return "$tag$html"
    }

    private fun buildBootstrapScript(
        ext: InstalledExtension,
        contextType: String,
        tabId: Int,
        secretToken: String
    ): String {
        val localesMap = installer.loadLocales(File(ext.installDir), ext.defaultLocale)
        val metaJson = JSONObject().apply {
            put("extId", ext.id)
            put("extUuid", ext.uuid)
            put("contextType", contextType)
            put("tabId", tabId)
            put("manifest", try { JSONObject(ext.rawManifestJson) } catch (_: Exception) { JSONObject() })
            put("locales", JSONObject(localesMap))
        }.toString()
        val tokenLiteral = JSONObject.quote(secretToken)
        return """
            (function(){
                if (typeof window.__neoCreateWebExtApi === 'function') {
                    var api = window.__neoCreateWebExtApi($metaJson, window.__NeoExtNative__, $tokenLiteral);
                    if (api) {
                        window.browser = api;
                        window.chrome = api;
                    }
                }
            })();
        """.trimIndent()
    }

    fun proxyExternalRequestWithCors(request: WebResourceRequest): WebResourceResponse? {
        if (request.method.equals("OPTIONS", ignoreCase = true)) {
            return WebResourceResponse("text/plain", "UTF-8", 204, "No Content", corsHeaders(), ByteArrayInputStream(ByteArray(0)))
        }
        if (!request.method.equals("GET", ignoreCase = true) && !request.method.equals("HEAD", ignoreCase = true)) {
            return null
        }
        return try {
            val reqBuilder = Request.Builder().url(request.url.toString())
            request.requestHeaders?.forEach { (k, v) ->
                if (!k.equals("Origin", ignoreCase = true)) {
                    reqBuilder.addHeader(k, v)
                }
            }
            val resp = httpClient.newCall(reqBuilder.build()).execute()
            val bodyBytes = resp.body?.bytes() ?: ByteArray(0)
            val contentType = resp.header("Content-Type") ?: "application/octet-stream"
            val mime = contentType.substringBefore(';').trim()
            val charset = contentType.substringAfter("charset=", "UTF-8").substringBefore(';').trim().ifEmpty { "UTF-8" }
            val headers = corsHeaders().toMutableMap()
            resp.headers.forEach { (k, v) ->
                if (!k.equals("Access-Control-Allow-Origin", ignoreCase = true) &&
                    !k.equals("Content-Encoding", ignoreCase = true) &&
                    !k.equals("Content-Length", ignoreCase = true)
                ) {
                    headers[k] = v
                }
            }
            WebResourceResponse(
                mime,
                charset,
                resp.code,
                resp.message.ifEmpty { "OK" },
                headers,
                ByteArrayInputStream(bodyBytes)
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun responseWithText(mime: String, text: String): WebResourceResponse {
        return WebResourceResponse(
            mime,
            "UTF-8",
            200,
            "OK",
            corsHeaders(),
            ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))
        )
    }

    private fun corsHeaders(): Map<String, String> = mapOf(
        "Access-Control-Allow-Origin" to "*",
        "Access-Control-Allow-Methods" to "GET, POST, PUT, DELETE, OPTIONS",
        "Access-Control-Allow-Headers" to "*"
    )

    // --- Content Script Injection into Browser Webpage WebViews ---

    fun injectContentScripts(
        webView: WebView,
        tabId: Int,
        url: String,
        runAt: String,
        pageSecret: String
    ) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        if (url.contains(".neo-ext.local") || url.startsWith("moz-extension://")) return
        val enabledExts = _extensions.value.filter { it.enabled }
        if (enabledExts.isEmpty()) return

        val matchedRules = mutableListOf<Triple<InstalledExtension, Int, ContentScriptRule>>()
        for (ext in enabledExts) {
            val allScripts = ext.contentScripts + dynamicContentScripts[ext.id].orEmpty().map { it.second }
            for ((index, rule) in allScripts.withIndex()) {
                val matchesPhase = when (runAt) {
                    "document_start" -> rule.runAt == "document_start"
                    "document_end" -> rule.runAt == "document_end" || rule.runAt == "document_idle"
                    else -> rule.runAt == runAt
                }
                if (matchesPhase && ExtensionUrlMatcher.matchesRule(url, rule)) {
                    matchedRules.add(Triple(ext, index, rule))
                }
            }
        }
        if (matchedRules.isEmpty()) return

        mainHandler.post {
            // Ensure bridge helper is loaded once per page
            val ensureBridgeJs = """
                if (typeof window.__neoCreateWebExtApi !== 'function') {
                    $bridgeJsSource
                }
            """.trimIndent()
            webView.evaluateJavascript(ensureBridgeJs, null)

            for ((ext, index, rule) in matchedRules) {
                if (getExtensionById(ext.id) != ext) continue
                val key = JSONObject.quote("${ext.uuid}:${ext.version}:$index")
                // Inject CSS
                for (cssRel in rule.css) {
                    val cssFile = File(ext.installDir, cssRel.trimStart('/'))
                    if (cssFile.exists()) {
                        val cssText = cssFile.readText(Charsets.UTF_8)
                        injectCssIntoWebView(webView, cssText, "${ext.uuid}:${ext.version}:$index:$cssRel")
                    }
                }
                // Inject JS in isolated closure with browser & chrome scoped!
                if (rule.js.isNotEmpty()) {
                    val localesMap = installer.loadLocales(File(ext.installDir), ext.defaultLocale)
                    val metaJson = JSONObject().apply {
                        put("extId", ext.id)
                        put("extUuid", ext.uuid)
                        put("contextType", "content")
                        put("tabId", tabId)
                        put("manifest", try { JSONObject(ext.rawManifestJson) } catch (_: Exception) { JSONObject() })
                        put("locales", JSONObject(localesMap))
                    }.toString()
                    val tokenLiteral = JSONObject.quote(pageSecret)

                    val combinedScripts = buildString {
                        for (jsRel in rule.js) {
                            val jsFile = File(ext.installDir, jsRel.trimStart('/'))
                            if (jsFile.exists()) {
                                append("\n// --- ${jsRel} ---\n")
                                append(jsFile.readText(Charsets.UTF_8))
                                append("\n")
                            }
                        }
                    }

                    val wrapped = """
                        (function() {
                            try {
                                if (!window.__neoBeginContentRule($key)) return;
                                var __api = window.__neoCreateWebExtApi($metaJson, window.__NeoExtNative__, $tokenLiteral);
                                if (!window.chrome) window.chrome = __api;
                                if (!window.browser) window.browser = __api;
                                (function(browser, chrome) {
                                    $combinedScripts
                                })(__api, __api);
                            } catch (e) {
                                try {
                                    window.__NeoExtNative__.log($tokenLiteral, ${JSONObject.quote(ext.id)}, "content", "error", String(e && e.stack ? e.stack : e));
                                } catch(_) {}
                            }
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(wrapped, null)
                }
            }
        }
    }

    fun injectCssIntoWebView(webView: WebView, css: String, ruleKey: String? = null) {
        val guard = ruleKey?.let { "if (!window.__neoBeginContentRule(${JSONObject.quote(it)})) return;" }.orEmpty()
        val quoted = JSONObject.quote(css)
        val js = """
            (function(){
                $guard
                var s = document.createElement('style');
                s.textContent = $quoted;
                (document.head || document.documentElement).appendChild(s);
            })();
        """.trimIndent()
        mainHandler.post { webView.evaluateJavascript(js, null) }
    }

    // --- Tab Event Notifications ---

    fun notifyTabUpdated(tabId: Int, url: String, title: String, status: String) {
        val tabObj = JSONObject().apply {
            put("id", tabId)
            put("url", url)
            put("title", title)
            put("active", tabHost?.getActiveTabId() == tabId)
            put("windowId", 1)
            put("status", status)
        }
        val data = JSONObject().apply {
            put("tabId", tabId)
            put("changeInfo", JSONObject().apply {
                put("status", status)
                put("url", url)
                put("title", title)
            })
            put("tab", tabObj)
        }.toString()
        broadcastEventToAllBackgrounds("tabs.onUpdated", data)

        val navData = JSONObject().apply {
            put("tabId", tabId)
            put("url", url)
            put("frameId", 0)
            put("parentFrameId", -1)
            put("timeStamp", System.currentTimeMillis())
        }.toString()
        if (status == "loading") {
            broadcastEventToAllBackgrounds("webNavigation.onBeforeNavigate", navData)
            broadcastEventToAllBackgrounds("webNavigation.onCommitted", navData)
        } else if (status == "complete") {
            broadcastEventToAllBackgrounds("webNavigation.onCompleted", navData)
        }
    }

    fun notifyTabActivated(tabId: Int) {
        val data = JSONObject().apply {
            put("tabId", tabId)
            put("windowId", 1)
        }.toString()
        broadcastEventToAllBackgrounds("tabs.onActivated", data)
    }

    fun triggerActionClicked(extId: String, tab: TabSnapshot?) {
        val tabJson = JSONObject().apply {
            put("id", tab?.id ?: -1)
            put("url", tab?.url ?: "")
            put("title", tab?.title ?: "")
            put("active", true)
        }
        val data = JSONObject().put("tab", tabJson).toString()
        emitEventToExtension(extId, "background", "action.onClicked", data)
    }

    fun triggerContextMenuClicked(item: ExtensionContextMenuItem, pageUrl: String, linkUrl: String?, tab: TabSnapshot?) {
        val info = JSONObject().apply {
            put("menuItemId", item.id)
            put("pageUrl", pageUrl)
            linkUrl?.let { put("linkUrl", it) }
        }
        val tabJson = JSONObject().apply {
            put("id", tab?.id ?: -1)
            put("url", tab?.url ?: pageUrl)
            put("title", tab?.title ?: "")
            put("active", true)
        }
        val data = JSONObject().apply {
            put("info", info)
            put("tab", tabJson)
        }.toString()
        emitEventToExtension(item.extensionId, "background", "contextMenus.onClicked", data)
    }

    private fun broadcastEventToAllBackgrounds(eventName: String, dataJson: String) {
        backgroundWebViews.keys.forEach { extId ->
            emitEventToExtension(extId, "background", eventName, dataJson)
        }
    }

    private fun emitEventToExtension(extId: String, contextType: String, eventName: String, dataJson: String) {
        if (contextType == "background") {
            backgroundWebViews[extId]?.let { entry ->
                emitEventToWebView(entry.webView, extId, "background", eventName, dataJson)
            }
        } else if (contextType == "popup") {
            activePopupWebViews[extId]?.let { (wv, _) ->
                emitEventToWebView(wv, extId, "popup", eventName, dataJson)
            }
        }
    }

    private fun emitEventToWebView(
        wv: WebView,
        extId: String,
        contextType: String,
        eventName: String,
        dataJson: String
    ) {
        val extKeyLit = JSONObject.quote("$extId:$contextType")
        val eventLit = JSONObject.quote(eventName)
        val dataLit = JSONObject.quote(dataJson)
        val js = "window.__neoExtEmit && window.__neoExtEmit($extKeyLit, $eventLit, $dataLit);"
        mainHandler.post {
            wv.evaluateJavascript(js, null)
        }
    }

    // --- Bridge Call Dispatcher ---

    fun completePendingMessage(msgId: String, payloadJson: String) {
        pendingReplies.remove(msgId)?.complete(payloadJson)
    }

    fun handleBridgeCall(
        extId: String,
        contextType: String,
        tabId: Int,
        method: String,
        args: JsonObject,
        callback: (resultJson: String?, errorMsg: String?) -> Unit
    ) {
        scope.launch {
            try {
                when (method) {
                    "storage.get" -> {
                        val area = args.get("area")?.asString ?: "local"
                        val data = readStorageMap(extId, area)
                        val keysEl = args.get("keys")
                        val result = when {
                            keysEl == null || keysEl.isJsonNull -> data
                            keysEl.isJsonPrimitive -> {
                                val k = keysEl.asString
                                JsonObject().apply { data.get(k)?.let { add(k, it) } }
                            }
                            keysEl.isJsonArray -> {
                                JsonObject().apply {
                                    keysEl.asJsonArray.forEach { item ->
                                        val k = item.asString
                                        data.get(k)?.let { add(k, it) }
                                    }
                                }
                            }
                            keysEl.isJsonObject -> {
                                JsonObject().apply {
                                    keysEl.asJsonObject.entrySet().forEach { (k, defVal) ->
                                        add(k, data.get(k) ?: defVal)
                                    }
                                }
                            }
                            else -> data
                        }
                        callback(gson.toJson(result), null)
                    }

                    "storage.set" -> {
                        val area = args.get("area")?.asString ?: "local"
                        val items = args.getAsJsonObject("items") ?: JsonObject()
                        val changes = updateStorageSet(extId, area, items)
                        callback("null", null)
                        if (changes.size() > 0) {
                            val eventData = JsonObject().apply {
                                add("changes", changes)
                                addProperty("areaName", area)
                            }
                            val json = gson.toJson(eventData)
                            emitEventToExtension(extId, "background", "storage.onChanged", json)
                            emitEventToExtension(extId, "popup", "storage.onChanged", json)
                            mainHandler.post {
                                tabHost?.emitEventToExtensionTabs(extId, "storage.onChanged", json)
                            }
                        }
                    }

                    "storage.remove" -> {
                        val area = args.get("area")?.asString ?: "local"
                        val keysEl = args.get("keys")
                        val keys = when {
                            keysEl == null || keysEl.isJsonNull -> emptyList()
                            keysEl.isJsonPrimitive -> listOf(keysEl.asString)
                            keysEl.isJsonArray -> keysEl.asJsonArray.map { it.asString }
                            else -> emptyList()
                        }
                        removeStorageKeys(extId, area, keys)
                        callback("null", null)
                    }

                    "storage.clear" -> {
                        val area = args.get("area")?.asString ?: "local"
                        clearStorage(extId, area)
                        callback("null", null)
                    }

                    "runtime.sendMessage" -> {
                        val targetExtId = args.get("targetExtId")?.asString ?: extId
                        val messageEl = args.get("message")
                        val msgId = UUID.randomUUID().toString()
                        val senderTab = tabHost?.getTabSnapshots()?.firstOrNull { it.id == tabId }
                        val senderObj = JsonObject().apply {
                            addProperty("id", extId)
                            if (senderTab != null) {
                                add("tab", gson.toJsonTree(senderTab))
                                addProperty("url", senderTab.url)
                            }
                        }
                        val payload = JsonObject().apply {
                            addProperty("msgId", msgId)
                            add("message", messageEl)
                            add("sender", senderObj)
                        }
                        val payloadJson = gson.toJson(payload)
                        val deferred = CompletableDeferred<String?>()
                        pendingReplies[msgId] = deferred
                        if (contextType == "background") {
                            emitEventToExtension(targetExtId, "popup", "runtime.onMessage", payloadJson)
                            mainHandler.post {
                                tabHost?.emitEventToExtensionTabs(targetExtId, "runtime.onMessage", payloadJson)
                            }
                        } else {
                            emitEventToExtension(targetExtId, "background", "runtime.onMessage", payloadJson)
                        }
                        val replyRaw = withTimeoutOrNull(2500) { deferred.await() }
                        pendingReplies.remove(msgId)
                        val respJson = if (replyRaw != null) {
                            try {
                                val obj = JsonParser.parseString(replyRaw).asJsonObject
                                if (obj.get("handled")?.asBoolean == true) {
                                    gson.toJson(obj.get("response"))
                                } else "null"
                            } catch (_: Exception) { "null" }
                        } else "null"
                        callback(respJson, null)
                    }

                    "port.connect" -> {
                        val portId = args.get("portId")?.asString ?: ""
                        val portName = args.get("name")?.asString ?: ""
                        if (portId.isNotEmpty()) {
                            portOrigins[portId] = Triple(extId, contextType, tabId)
                            if (portName == "neo-webrequest" && contextType == "background") {
                                // background 侧打开了 webRequest 调度通道：记录 portId 供原生层直接下发 dispatch
                                wrBackgroundPortByExt[extId] = portId
                                debugLog("wr-port connected ext=$extId portId=$portId")
                            }
                            val senderTab = tabHost?.getTabSnapshots()?.firstOrNull { it.id == tabId }
                            val senderObj = JsonObject().apply {
                                addProperty("id", extId)
                                if (senderTab != null) {
                                    add("tab", gson.toJsonTree(senderTab))
                                    addProperty("url", senderTab.url)
                                }
                            }
                            val payload = JsonObject().apply {
                                addProperty("portId", portId)
                                addProperty("name", portName)
                                add("sender", senderObj)
                            }
                            emitEventToExtension(extId, "background", "runtime.onConnect", gson.toJson(payload))
                        }
                        callback("null", null)
                    }

                    "port.postMessage" -> {
                        val portId = args.get("portId")?.asString ?: ""
                        val messageEl = args.get("message")
                        val origin = portOrigins[portId]
                        // 拦截 background → 页面的 webRequest 调度消息（wr-filters / wr-response）
                        if (contextType == "background" && messageEl != null && messageEl.isJsonObject) {
                            val mobj = messageEl.asJsonObject
                            when (mobj.get("type")?.asString) {
                                "wr-filters" -> {
                                    handleWrFiltersMessage(extId, mobj.getAsJsonArray("filters"))
                                    callback("null", null)
                                    return@launch
                                }
                                "wr-response" -> {
                                    val reqId = mobj.get("reqId")?.asInt ?: -1
                                    // result 可能是 JsonNull（监听器放行时回传 null），不能直接 asJsonObject
                                    val resEl = mobj.get("result")
                                    val resObj = if (resEl != null && resEl.isJsonObject) resEl.asJsonObject else null
                                    val cancel = resObj?.get("cancel")?.asBoolean ?: false
                                    val redirectUrl = resObj?.get("redirectUrl")?.let { r -> if (r.isJsonNull) null else r.asString }
                                    val blocked = cancel || redirectUrl != null
                                    wrPending.remove(reqId)?.complete(blocked)
                                    callback("null", null)
                                    return@launch
                                }
                            }
                        }
                        if (portId.isNotEmpty() && origin != null) {
                            val (targetExtId, openerCtx, _) = origin
                            val payload = JsonObject().apply {
                                addProperty("portId", portId)
                                add("message", messageEl)
                            }
                            val json = gson.toJson(payload)
                            if (contextType == "background") {
                                if (openerCtx == "popup") {
                                    emitEventToExtension(targetExtId, "popup", "port.message", json)
                                } else {
                                    mainHandler.post {
                                        tabHost?.emitEventToExtensionTabs(targetExtId, "port.message", json)
                                    }
                                }
                            } else {
                                emitEventToExtension(targetExtId, "background", "port.message", json)
                            }
                        }
                        callback("null", null)
                    }

                    "port.disconnect" -> {
                        val portId = args.get("portId")?.asString ?: ""
                        val origin = portOrigins.remove(portId)
                        if (portId.isNotEmpty() && origin != null) {
                            val (targetExtId, openerCtx, _) = origin
                            if (wrBackgroundPortByExt[targetExtId] == portId) {
                                wrBackgroundPortByExt.remove(targetExtId)
                                wrListeners.remove(targetExtId)
                                debugLog("wr-port disconnected ext=$targetExtId")
                            }
                            val json = JsonObject().apply { addProperty("portId", portId) }.toString()
                            if (contextType == "background") {
                                if (openerCtx == "popup") {
                                    emitEventToExtension(targetExtId, "popup", "port.disconnect", json)
                                } else {
                                    mainHandler.post {
                                        tabHost?.emitEventToExtensionTabs(targetExtId, "port.disconnect", json)
                                    }
                                }
                            } else {
                                emitEventToExtension(targetExtId, "background", "port.disconnect", json)
                            }
                        }
                        callback("null", null)
                    }

                    "runtime.reload" -> {
                        val ext = getExtensionById(extId)
                        if (ext != null) {
                            stopBackground(extId)
                            startBackground(ext)
                        }
                        callback("null", null)
                    }

                    "runtime.openOptionsPage" -> {
                        val ext = getExtensionById(extId)
                        if (ext != null) {
                            mainHandler.post { tabHost?.openExtensionOptionsPage(ext) }
                        }
                        callback("null", null)
                    }

                    "tabs.query" -> {
                        val host = tabHost
                        if (host == null) {
                            callback("[]", null)
                            return@launch
                        }
                        val all = host.getTabSnapshots()
                        val wantActive = args.get("active")?.takeIf { !it.isJsonNull }?.asBoolean
                        val wantIncognito = args.get("incognito")?.takeIf { !it.isJsonNull }?.asBoolean
                        val urlFilterEl = args.get("url")
                        val urlFilters: List<String>? = when {
                            urlFilterEl == null || urlFilterEl.isJsonNull -> null
                            urlFilterEl.isJsonPrimitive -> listOf(urlFilterEl.asString)
                            urlFilterEl.isJsonArray -> urlFilterEl.asJsonArray.mapNotNull {
                                if (it.isJsonPrimitive) it.asString else null
                            }
                            else -> null
                        }
                        val filtered = all.filter { t ->
                            val activeOk = wantActive == null || t.active == wantActive
                            val incogOk = wantIncognito == null || t.incognito == wantIncognito
                            val urlOk = if (urlFilters == null) {
                                true
                            } else {
                                val cleanTabUrl = t.url.substringBefore('#')
                                urlFilters.any { pat ->
                                    val cleanPat = pat.substringBefore('#')
                                    cleanTabUrl == cleanPat || ExtensionUrlMatcher.matchesPattern(cleanTabUrl, cleanPat)
                                }
                            }
                            activeOk && incogOk && urlOk
                        }
                        callback(gson.toJson(filtered), null)
                    }

                    "tabs.get" -> {
                        val targetId = args.get("tabId")?.asInt ?: tabId
                        val snap = tabHost?.getTabSnapshots()?.firstOrNull { it.id == targetId }
                        callback(if (snap != null) gson.toJson(snap) else "null", null)
                    }

                    "tabs.create" -> {
                        val url = args.get("url")?.asString ?: "neo://home"
                        val active = args.get("active")?.asBoolean ?: true
                        val resolvedUrl = if (url.startsWith("http") || url.startsWith("neo://") || url.startsWith("moz-extension://")) {
                            url
                        } else {
                            getExtensionById(extId)?.resolveVirtualUrl(url) ?: url
                        }
                        val created = CompletableDeferred<Int>()
                        mainHandler.post {
                            val newId = tabHost?.createNewTab(resolvedUrl, active) ?: -1
                            if (active) {
                                try {
                                    val intent = android.content.Intent(context, com.neo.browser.ui.MainActivity::class.java).apply {
                                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                    }
                                    context.startActivity(intent)
                                } catch (_: Exception) {}
                            }
                            created.complete(newId)
                        }
                        val newTabId = created.await()
                        val snap = TabSnapshot(newTabId, resolvedUrl, resolvedUrl, active)
                        callback(gson.toJson(snap), null)
                    }

                    "tabs.update" -> {
                        val targetId = args.get("tabId")?.asInt ?: (tabHost?.getActiveTabId() ?: -1)
                        val props = args.getAsJsonObject("props")
                        val newUrl = props?.get("url")?.asString
                        val wantActive = props?.get("active")?.takeIf { !it.isJsonNull }?.asBoolean == true
                        mainHandler.post {
                            if (wantActive) {
                                tabHost?.activateTab(targetId)
                                try {
                                    val intent = android.content.Intent(context, com.neo.browser.ui.MainActivity::class.java).apply {
                                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                                    }
                                    context.startActivity(intent)
                                } catch (_: Exception) {}
                            }
                            if (!newUrl.isNullOrBlank()) {
                                tabHost?.updateTabUrl(targetId, newUrl)
                            }
                        }
                        val snap = tabHost?.getTabSnapshots()?.firstOrNull { it.id == targetId }
                        callback(if (snap != null) gson.toJson(snap) else "{}", null)
                    }

                    "tabs.remove" -> {
                        val idsEl = args.get("tabIds")
                        val ids = when {
                            idsEl == null || idsEl.isJsonNull -> emptyList()
                            idsEl.isJsonPrimitive -> listOf(idsEl.asInt)
                            idsEl.isJsonArray -> idsEl.asJsonArray.map { it.asInt }
                            else -> emptyList()
                        }
                        mainHandler.post {
                            ids.forEach { tabHost?.closeTab(it) }
                        }
                        callback("null", null)
                    }

                    "tabs.reload" -> {
                        val targetId = args.get("tabId")?.asInt ?: (tabHost?.getActiveTabId() ?: -1)
                        mainHandler.post { tabHost?.reloadTab(targetId) }
                        callback("null", null)
                    }

                    "tabs.captureVisibleTab" -> {
                        val host = tabHost
                        if (host == null) {
                            callback("null", null)
                            return@launch
                        }
                        val def = CompletableDeferred<String?>()
                        mainHandler.post {
                            host.captureActiveTabPngBase64 { dataUrl -> def.complete(dataUrl) }
                        }
                        val dataUrl = def.await()
                        callback(if (dataUrl != null) JSONObject.quote(dataUrl) else "null", null)
                    }

                    "tabs.sendMessage" -> {
                        val targetTabId = args.get("tabId")?.asInt ?: -1
                        val messageEl = args.get("message")
                        val msgId = UUID.randomUUID().toString()
                        val payload = JsonObject().apply {
                            addProperty("msgId", msgId)
                            add("message", messageEl)
                            add("sender", JsonObject().apply { addProperty("id", extId) })
                        }
                        val deferred = CompletableDeferred<String?>()
                        pendingReplies[msgId] = deferred
                        mainHandler.post {
                            tabHost?.sendRuntimeMessageToTab(targetTabId, extId, gson.toJson(payload)) {
                                // reply handled via replyMessage
                            }
                        }
                        val replyRaw = withTimeoutOrNull(2500) { deferred.await() }
                        pendingReplies.remove(msgId)
                        val respJson = if (replyRaw != null) {
                            try {
                                val obj = JsonParser.parseString(replyRaw).asJsonObject
                                if (obj.get("handled")?.asBoolean == true) gson.toJson(obj.get("response")) else "null"
                            } catch (_: Exception) { "null" }
                        } else "null"
                        callback(respJson, null)
                    }

                    "tabs.executeScript", "scripting.executeScript" -> {
                        val ext = requireNotNull(getExtensionById(extId)) { "扩展未安装" }
                        val modern = method == "scripting.executeScript"
                        val target = args.getAsJsonObject("target")
                        val targetTabId = args.get("tabId")?.asInt
                            ?: target?.get("tabId")?.asInt
                            ?: (tabHost?.getActiveTabId() ?: -1)
                        require(target?.get("allFrames")?.asBoolean != true &&
                            target?.getAsJsonArray("frameIds")?.any { it.asInt != 0 } != true
                        ) { "WebView 仅支持在主框架中运行脚本" }
                        val details = args.getAsJsonObject("details") ?: args
                        val files = buildList {
                            details.get("file")?.asString?.let { add(it) }
                            details.getAsJsonArray("files")?.forEach { add(it.asString) }
                        }
                        val jsToRun = buildString {
                            details.get("code")?.asString?.let { appendLine(it) }
                            val root = File(ext.installDir).canonicalFile
                            files.forEach { rel ->
                                val f = File(root, rel.trimStart('/')).canonicalFile
                                require(f.startsWith(root) && f.isFile) { "未找到扩展脚本 $rel" }
                                appendLine(f.readText(Charsets.UTF_8))
                            }
                        }
                        require(jsToRun.isNotBlank()) { "缺少可执行的脚本" }
                        val resDef = CompletableDeferred<String?>()
                        mainHandler.post {
                            val host = tabHost
                            if (host == null) resDef.complete(null)
                            else host.evaluateScriptInTab(targetTabId, jsToRun) { resDef.complete(it) }
                        }
                        val res = withTimeoutOrNull(10_000L) { resDef.await() }
                            ?: error("目标标签页不可用或脚本执行超时")
                        callback(if (modern) """[{"frameId":0,"result":$res}]""" else "[$res]", null)
                    }

                    "tabs.insertCSS", "scripting.insertCSS" -> {
                        val ext = getExtensionById(extId)
                        val targetTabId = args.get("tabId")?.asInt
                            ?: args.getAsJsonObject("target")?.get("tabId")?.asInt
                            ?: (tabHost?.getActiveTabId() ?: -1)
                        val details = args.getAsJsonObject("details") ?: args
                        val css = details.get("code")?.asString ?: details.get("css")?.asString ?: ""
                        val files = buildList {
                            details.get("file")?.asString?.let { add(it) }
                            details.getAsJsonArray("files")?.forEach { add(it.asString) }
                        }
                        val fullCss = buildString {
                            if (css.isNotBlank()) append(css).append("\n")
                            if (ext != null) {
                                files.forEach { rel ->
                                    val f = File(ext.installDir, rel.trimStart('/'))
                                    if (f.exists()) append(f.readText(Charsets.UTF_8)).append("\n")
                                }
                            }
                        }
                        if (fullCss.isNotBlank()) {
                            mainHandler.post { tabHost?.insertCssInTab(targetTabId, fullCss) }
                        }
                        callback("null", null)
                    }

                    "action.setBadgeText" -> {
                        val text = args.get("text")?.asString ?: ""
                        val cur = _badges.value[extId] ?: ExtensionBadgeState()
                        _badges.value = _badges.value + (extId to cur.copy(text = text))
                        callback("null", null)
                    }

                    "action.getBadgeText" -> {
                        val text = _badges.value[extId]?.text ?: ""
                        callback(JSONObject.quote(text), null)
                    }

                    "action.setBadgeBackgroundColor" -> {
                        val color = args.get("color")?.asString ?: "#2563EB"
                        val cur = _badges.value[extId] ?: ExtensionBadgeState()
                        _badges.value = _badges.value + (extId to cur.copy(color = color))
                        callback("null", null)
                    }

                    "action.setTitle" -> {
                        val title = args.get("title")?.asString ?: ""
                        val cur = _badges.value[extId] ?: ExtensionBadgeState()
                        _badges.value = _badges.value + (extId to cur.copy(title = title))
                        callback("null", null)
                    }

                    "contextMenus.create" -> {
                        val id = args.get("id")?.asString ?: UUID.randomUUID().toString()
                        val title = args.get("title")?.asString ?: id
                        val contexts = args.getAsJsonArray("contexts")?.map { it.asString } ?: listOf("all")
                        val updated = _contextMenus.value.filterNot { it.extensionId == extId && it.id == id } +
                            ExtensionContextMenuItem(extId, id, title, contexts)
                        _contextMenus.value = updated
                        callback("null", null)
                    }

                    "contextMenus.remove" -> {
                        val id = args.get("id")?.asString
                        _contextMenus.value = _contextMenus.value.filterNot { it.extensionId == extId && it.id == id }
                        callback("null", null)
                    }

                    "contextMenus.removeAll" -> {
                        _contextMenus.value = _contextMenus.value.filterNot { it.extensionId == extId }
                        callback("null", null)
                    }

                    "dnr.updateDynamicRules" -> {
                        val removeIds = args.getAsJsonArray("removeRuleIds")?.map { it.asInt }?.toSet() ?: emptySet()
                        val addRules = args.getAsJsonArray("addRules")?.mapNotNull {
                            if (it.isJsonObject) parseDnrRuleObject(it.asJsonObject) else null
                        } ?: emptyList()
                        val cur = dynamicDnrRules[extId].orEmpty().filterNot { it.id in removeIds }
                        dynamicDnrRules[extId] = cur + addRules
                        callback("null", null)
                    }

                    "dnr.getDynamicRules" -> {
                        callback(gson.toJson(dynamicDnrRules[extId].orEmpty()), null)
                    }

                    "cookies.get", "cookies.getAll" -> {
                        val url = args.get("url")?.asString ?: ""
                        val nameFilter = args.get("name")?.asString
                        val cookieStr = CookieManager.getInstance().getCookie(url).orEmpty()
                        val list = cookieStr.split(";").mapNotNull { pair ->
                            val idx = pair.indexOf('=')
                            if (idx <= 0) return@mapNotNull null
                            val k = pair.substring(0, idx).trim()
                            val v = pair.substring(idx + 1).trim()
                            if (nameFilter != null && k != nameFilter) return@mapNotNull null
                            mapOf("name" to k, "value" to v, "domain" to (android.net.Uri.parse(url).host ?: ""), "path" to "/")
                        }
                        if (method == "cookies.get") {
                            callback(if (list.isNotEmpty()) gson.toJson(list.first()) else "null", null)
                        } else {
                            callback(gson.toJson(list), null)
                        }
                    }

                    "cookies.set" -> {
                        val url = args.get("url")?.asString ?: ""
                        val name = args.get("name")?.asString ?: ""
                        val value = args.get("value")?.asString ?: ""
                        if (url.isNotBlank() && name.isNotBlank()) {
                            CookieManager.getInstance().setCookie(url, "$name=$value; Path=/")
                        }
                        callback("{}", null)
                    }

                    "alarms.create" -> {
                        val name = args.get("name")?.asString ?: ""
                        val info = args.getAsJsonObject("alarmInfo") ?: JsonObject()
                        val delayMs = ((info.get("delayInMinutes")?.asDouble ?: info.get("periodInMinutes")?.asDouble ?: 0.1) * 60_000L).toLong().coerceAtLeast(1000L)
                        val map = activeAlarms.getOrPut(extId) { ConcurrentHashMap() }
                        val fireAt = System.currentTimeMillis() + delayMs
                        map[name] = fireAt
                        mainHandler.postDelayed({
                            if (activeAlarms[extId]?.containsKey(name) == true) {
                                val alarmJson = JsonObject().apply {
                                    addProperty("name", name)
                                    addProperty("scheduledTime", fireAt)
                                }
                                emitEventToExtension(extId, "background", "alarms.onAlarm", gson.toJson(alarmJson))
                            }
                        }, delayMs)
                        callback("null", null)
                    }

                    "alarms.clear" -> {
                        val name = args.get("name")?.asString ?: ""
                        activeAlarms[extId]?.remove(name)
                        callback("true", null)
                    }

                    "alarms.clearAll" -> {
                        activeAlarms.remove(extId)
                        callback("true", null)
                    }

                    "scripting.registerContentScripts" -> {
                        val arr = args.getAsJsonArray("scripts") ?: JsonArray()
                        val list = dynamicContentScripts.getOrPut(extId) { mutableListOf() }
                        synchronized(list) {
                            for (el in arr) {
                                if (!el.isJsonObject) continue
                                val obj = el.asJsonObject
                                val id = obj.get("id")?.asString ?: UUID.randomUUID().toString()
                                val matches = obj.getAsJsonArray("matches")?.mapNotNull { it.asString } ?: emptyList()
                                val excludeMatches = obj.getAsJsonArray("excludeMatches")?.mapNotNull { it.asString } ?: emptyList()
                                val js = obj.getAsJsonArray("js")?.mapNotNull { it.asString } ?: emptyList()
                                val css = obj.getAsJsonArray("css")?.mapNotNull { it.asString } ?: emptyList()
                                val runAt = obj.get("runAt")?.asString ?: "document_idle"
                                val allFrames = obj.get("allFrames")?.asBoolean ?: false
                                list.removeAll { it.first == id }
                                list.add(
                                    id to ContentScriptRule(
                                        matches = matches,
                                        excludeMatches = excludeMatches,
                                        js = js,
                                        css = css,
                                        runAt = runAt,
                                        allFrames = allFrames
                                    )
                                )
                            }
                        }
                        callback("null", null)
                    }

                    "scripting.unregisterContentScripts" -> {
                        val ids = args.getAsJsonArray("ids")?.mapNotNull { it.asString }?.toSet()
                        val list = dynamicContentScripts[extId]
                        if (list != null) {
                            synchronized(list) {
                                if (ids == null) list.clear() else list.removeAll { it.first in ids }
                            }
                        }
                        callback("null", null)
                    }

                    "scripting.getRegisteredContentScripts" -> {
                        val ids = dynamicContentScripts[extId]?.map { mapOf("id" to it.first) }.orEmpty()
                        callback(gson.toJson(ids), null)
                    }

                    "cookies.getAllCookieStores" -> {
                        val tabIds = tabHost?.getTabSnapshots()?.map { it.id }.orEmpty()
                        val stores = listOf(mapOf("id" to "firefox-default", "tabIds" to tabIds))
                        callback(gson.toJson(stores), null)
                    }

                    "alarms.get" -> {
                        val name = args.get("name")?.asString ?: ""
                        val fireAt = activeAlarms[extId]?.get(name)
                        if (fireAt != null) {
                            callback(gson.toJson(mapOf("name" to name, "scheduledTime" to fireAt)), null)
                        } else {
                            callback("null", null)
                        }
                    }

                    "alarms.getAll" -> {
                        val list = activeAlarms[extId]?.entries?.map { (k, v) ->
                            mapOf("name" to k, "scheduledTime" to v)
                        }.orEmpty()
                        callback(gson.toJson(list), null)
                    }

                    "browsingData.remove" -> {
                        callback("null", null)
                    }

                    "notifications.create" -> {
                        val opts = args.getAsJsonObject("options")
                        val title = opts?.get("title")?.asString ?: "扩展通知"
                        val msg = opts?.get("message")?.asString ?: ""
                        mainHandler.post {
                            Toast.makeText(context, "$title: $msg", Toast.LENGTH_SHORT).show()
                        }
                        callback(JSONObject.quote(args.get("id")?.asString ?: "notif"), null)
                    }

                    else -> {
                        callback("null", null)
                    }
                }
            } catch (e: Exception) {
                appendLog(extId, "error", "bridge", "$method failed: ${e.message}")
                callback(null, e.message ?: "Bridge error")
            }
        }
    }

    // --- Per-Extension Persistent JSON Storage ---

    private fun storageFile(extId: String, area: String): File =
        File(storageDir, "${sanitizeFileName(extId)}_${sanitizeFileName(area)}.json")

    private fun readStorageMap(extId: String, area: String): JsonObject {
        synchronized(lock) {
            val f = storageFile(extId, area)
            if (!f.exists()) return JsonObject()
            return try {
                JsonParser.parseString(f.readText(Charsets.UTF_8)).asJsonObject
            } catch (_: Exception) {
                JsonObject()
            }
        }
    }

    private fun updateStorageSet(extId: String, area: String, items: JsonObject): JsonObject {
        synchronized(lock) {
            val current = readStorageMap(extId, area)
            val changes = JsonObject()
            for ((k, newVal) in items.entrySet()) {
                val oldVal = current.get(k)
                if (oldVal != newVal) {
                    val ch = JsonObject().apply {
                        oldVal?.let { add("oldValue", it) }
                        add("newValue", newVal)
                    }
                    changes.add(k, ch)
                    current.add(k, newVal)
                }
            }
            storageFile(extId, area).writeText(gson.toJson(current), Charsets.UTF_8)
            return changes
        }
    }

    private fun removeStorageKeys(extId: String, area: String, keys: List<String>) {
        synchronized(lock) {
            val current = readStorageMap(extId, area)
            keys.forEach { current.remove(it) }
            storageFile(extId, area).writeText(gson.toJson(current), Charsets.UTF_8)
        }
    }

    private fun clearStorage(extId: String, area: String) {
        synchronized(lock) {
            storageFile(extId, area).delete()
        }
    }

    private fun sanitizeFileName(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun guessMimeType(path: String): String {
        val lower = path.lowercase()
        return when {
            lower.endsWith(".html") || lower.endsWith(".htm") -> "text/html"
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "application/javascript"
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".woff2") -> "font/woff2"
            lower.endsWith(".woff") -> "font/woff"
            else -> "application/octet-stream"
        }
    }
}
