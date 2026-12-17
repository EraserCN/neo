package com.neo.browser.ai

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object AiSummarizerClient {

    private const val BASE_URL = "https://mindpilot-server-sg.allawnos.com"
    private const val APP_VERSION_ID = "20260306"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    const val DEFAULT_MODEL = "ChatGPT"

    private val NEWS_PORTAL_HOSTS = listOf(
        // Domestic news, tech & info portals
        "ithome.com", "36kr.com", "sspai.com", "huxiu.com", "tmtpost.com",
        "ifanr.com", "infoq.cn", "juejin.cn", "csdn.net", "cnblogs.com",
        "zhihu.com", "mp.weixin.qq.com", "qq.com", "163.com", "sina.com.cn",
        "sohu.com", "thepaper.cn", "caixin.com", "yicai.com", "wallstreetcn.com",
        "cls.cn", "jiemian.com", "guancha.cn", "cnbeta.com.sc", "chiphell.com",
        "mydrivers.com", "zol.com.cn", "toutiao.com", "ifeng.com", "xinhuanet.com",
        "people.com.cn", "cctv.com", "chinanews.com.cn", "pingwest.com", "geekpark.net",
        "solidot.org", "v2ex.com", "oschina.net", "cnblogs.com", "segmentfault.com",
        // International news, tech & info portals
        "bbc.com", "bbc.co.uk", "cnn.com", "nytimes.com", "reuters.com",
        "apnews.com", "theguardian.com", "washingtonpost.com", "wsj.com", "bloomberg.com",
        "ft.com", "economist.com", "forbes.com", "businessinsider.com", "cnbc.com",
        "theverge.com", "techcrunch.com", "arstechnica.com", "wired.com", "engadget.com",
        "9to5google.com", "9to5mac.com", "macrumors.com", "xda-developers.com", "androidauthority.com",
        "news.ycombinator.com", "medium.com", "substack.com", "wikipedia.org", "reddit.com",
        "nhk.or.jp", "asahi.com", "nikkei.com", "dw.com", "france24.com", "aljazeera.com"
    )

    private val NON_ARTICLE_PATHS = setOf(
        "", "/", "index", "index.html", "index.htm", "index.shtml", "default.html",
        "home", "news", "m", "cn", "en", "zh", "zh-cn", "mobile"
    )

    fun isWhitelistedNewsArticle(url: String?): Boolean {
        if (url.isNullOrBlank() || !url.startsWith("http")) return false
        return try {
            val uri = android.net.Uri.parse(url)
            val host = uri.host?.lowercase()?.removePrefix("www.") ?: return false
            val matched = NEWS_PORTAL_HOSTS.any { domain ->
                host == domain || host.endsWith(".$domain")
            }
            if (!matched) return false

            val trimmedPath = uri.encodedPath?.trim('/')?.lowercase().orEmpty()
            val query = uri.encodedQuery.orEmpty()
            // Homepage/channel root has empty or generic index path with no article query
            val isGenericHomePath = NON_ARTICLE_PATHS.contains(trimmedPath)
            !isGenericHomePath || query.contains("id=", true) || query.contains("article", true)
        } catch (_: Exception) {
            false
        }
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val gson = Gson()

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    class CancellableSession {
        private val cancelled = AtomicBoolean(false)
        @Volatile
        internal var activeCall: Call? = null

        val isCancelled: Boolean
            get() = cancelled.get()

        fun cancel() {
            if (cancelled.compareAndSet(false, true)) {
                try {
                    activeCall?.cancel()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun fetchReadableMetaFallback(url: String): Pair<Int, Int> {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return 0 to 0
                val html = resp.body?.string().orEmpty()
                val imgCount = Regex("<img\\b", RegexOption.IGNORE_CASE).findAll(html).count()
                val cleaned = html.replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), "")
                    .trim()
                cleaned.length to imgCount
            }
        } catch (_: Exception) {
            0 to 0
        }
    }

    fun fetchReadableTextFallback(url: String): String {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return ""
                val html = resp.body?.string().orEmpty()
                html.replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                    .replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(10000)
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun summarizePage(
        pageTitle: String,
        pageUrl: String,
        pageText: String,
        session: CancellableSession,
        isEnglish: Boolean = false,
        onChunk: (String) -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit
    ) {
        val prompt = buildString {
            if (isEnglish) {
                append("Please summarize the core content of the following webpage in clear, concise English (start with a one-sentence overview, followed by 3-5 bullet points of key takeaways):\n\n")
                if (pageTitle.isNotBlank()) append("Title: $pageTitle\n")
                if (pageUrl.isNotBlank()) append("URL: $pageUrl\n\n")
                append("Content:\n")
            } else {
                append("请用简洁清晰的中文总结以下网页的核心内容（先一句话概括主题，再用 3-5 条要点列出关键信息）：\n\n")
                if (pageTitle.isNotBlank()) append("标题：$pageTitle\n")
                if (pageUrl.isNotBlank()) append("链接：$pageUrl\n\n")
                append("正文内容：\n")
            }
            append(pageText.take(10000))
        }
        streamChat(prompt, session, isEnglish, onChunk, onComplete, onError)
    }

    /**
     * 通用“问 AI”：直接回答用户问题，不依赖网页正文。
     */
    fun askAi(
        question: String,
        session: CancellableSession,
        isEnglish: Boolean = false,
        onChunk: (String) -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit
    ) {
        val prompt = if (isEnglish) {
            "Please answer the following question clearly and concisely:\n\n${question.take(4000)}"
        } else {
            "请简洁清晰地回答以下问题：\n\n${question.take(4000)}"
        }
        streamChat(prompt, session, isEnglish, onChunk, onComplete, onError)
    }

    private fun streamChat(
        prompt: String,
        session: CancellableSession,
        isEnglish: Boolean,
        onChunk: (String) -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit
    ) {
        val model = DEFAULT_MODEL

        val sessionId = UUID.randomUUID().toString()
        val messageId = UUID.randomUUID().toString()

        val contents = JsonArray().apply {
            add(JsonObject().apply {
                addProperty("type", "text")
                addProperty("data", prompt)
                addProperty("mime_type", "text/plain")
            })
        }
        val recommended = JsonArray().apply { add(model) }
        val route = JsonObject().apply {
            addProperty("model", model)
            addProperty("strategy", "default")
            addProperty("session_id", sessionId)
            add("recommended_models", recommended)
            addProperty("user_specified", true)
        }
        val meta = JsonObject().apply {
            addProperty("language", if (isEnglish) "en" else "zh")
            addProperty("timezone", java.util.TimeZone.getDefault().id)
        }
        val payload = JsonObject().apply {
            add("contents", contents)
            addProperty("message", prompt)
            addProperty("model", model)
            addProperty("session_id", sessionId)
            addProperty("message_id", messageId)
            add("history", JsonArray())
            addProperty("stream", true)
            add("route", route)
            add("meta", meta)
        }

        val bodyJson = gson.toJson(payload)

        try {
            if (session.isCancelled) return

            // 1. Preprocess (matching AssPilot.py)
            val preReq = Request.Builder()
                .url("$BASE_URL/assistant/api/v1/preprocess")
                .header("app-version-id", APP_VERSION_ID)
                .header("Content-Type", "application/json")
                .header("User-Agent", USER_AGENT)
                .post(bodyJson.toRequestBody(jsonMediaType))
                .build()
            val preCall = client.newCall(preReq)
            session.activeCall = preCall
            try {
                preCall.execute().close()
            } catch (_: Exception) {
                if (session.isCancelled) return
            }

            if (session.isCancelled) return

            // 2. Chat SSE Stream (matching AssPilot.py)
            val chatReq = Request.Builder()
                .url("$BASE_URL/assistant/api/v1/chat")
                .header("app-version-id", APP_VERSION_ID)
                .header("Content-Type", "application/json")
                .header("User-Agent", USER_AGENT)
                .post(bodyJson.toRequestBody(jsonMediaType))
                .build()

            val chatCall = client.newCall(chatReq)
            session.activeCall = chatCall
            chatCall.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body?.string()?.take(200).orEmpty()
                    onError(if (isEnglish) "Request failed (${resp.code}): $errText" else "请求失败 (${resp.code}): $errText")
                    return
                }

                val stream = resp.body?.byteStream() ?: run {
                    onError(if (isEnglish) "Empty response body" else "响应体为空")
                    return
                }

                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    while (!session.isCancelled) {
                        val line = reader.readLine() ?: break
                        if (line.startsWith("data: ")) {
                            val raw = line.substring(6).trim()
                            if (raw == "[DONE]") break
                            try {
                                val obj = JsonParser.parseString(raw).asJsonObject
                                val choices = obj.getAsJsonArray("choices")
                                if (choices != null && choices.size() > 0) {
                                    val delta = choices[0].asJsonObject.getAsJsonObject("delta")
                                    val content = delta?.get("content")?.takeIf { !it.isJsonNull }?.asString
                                    if (!content.isNullOrEmpty()) {
                                        onChunk(content)
                                    }
                                }
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
                if (!session.isCancelled) {
                    onComplete()
                }
            }
        } catch (e: Exception) {
            if (!session.isCancelled) {
                val msg = e.message ?: e.javaClass.simpleName
                onError(if (isEnglish) "Network or parse error: $msg" else "网络或解析异常: $msg")
            }
        } finally {
            session.activeCall = null
        }
    }
}
