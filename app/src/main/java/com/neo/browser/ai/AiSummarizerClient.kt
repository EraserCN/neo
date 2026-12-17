package com.neo.browser.ai

import android.content.Context
import android.webkit.CookieManager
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

    private const val PREFS_NAME = "neo_ai_prefs"
    private const val KEY_COOKIE = "mindpilot_cookie"
    private const val KEY_MODEL = "mindpilot_model"

    const val DEFAULT_MODEL = "ChatGPT"
    val AVAILABLE_MODELS = listOf("ChatGPT", "Mind Pilot", "Gemini", "Perplexity", "Claude")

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

    fun getSavedCookie(context: Context): String {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_COOKIE, "")
            .orEmpty()
            .trim()
        if (saved.isNotEmpty()) return saved
        return try {
            CookieManager.getInstance().getCookie(BASE_URL).orEmpty().trim()
        } catch (_: Exception) {
            ""
        }
    }

    fun saveCookie(context: Context, cookie: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_COOKIE, cookie.trim())
            .apply()
    }

    fun getSelectedModel(context: Context): String {
        val model = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_MODEL, DEFAULT_MODEL)
        return if (model != null && AVAILABLE_MODELS.contains(model)) model else DEFAULT_MODEL
    }

    fun setSelectedModel(context: Context, model: String) {
        if (!AVAILABLE_MODELS.contains(model)) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODEL, model)
            .apply()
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
        cookie: String,
        model: String,
        pageTitle: String,
        pageUrl: String,
        pageText: String,
        session: CancellableSession,
        onChunk: (String) -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit
    ) {
        val prompt = buildString {
            append("请用简洁清晰的中文总结以下网页的核心内容（先一句话概括主题，再用 3-5 条要点列出关键信息）：\n\n")
            if (pageTitle.isNotBlank()) append("标题：$pageTitle\n")
            if (pageUrl.isNotBlank()) append("链接：$pageUrl\n\n")
            append("正文内容：\n")
            append(pageText.take(10000))
        }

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
            addProperty("language", "zh")
            addProperty("timezone", "Asia/Shanghai")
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
                .apply { if (cookie.isNotBlank()) header("Cookie", cookie) }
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
                .apply { if (cookie.isNotBlank()) header("Cookie", cookie) }
                .post(bodyJson.toRequestBody(jsonMediaType))
                .build()

            val chatCall = client.newCall(chatReq)
            session.activeCall = chatCall
            chatCall.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errText = resp.body?.string()?.take(200).orEmpty()
                    val msg = if (resp.code == 401 || resp.code == 403) {
                        "鉴权失败 (${resp.code})，请点击右上角钥匙图标配置有效的 MindPilot Cookie"
                    } else {
                        "请求失败 (${resp.code}): $errText"
                    }
                    onError(msg)
                    return
                }

                val stream = resp.body?.byteStream() ?: run {
                    onError("响应体为空")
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
                onError("网络或解析异常: ${e.message ?: e.javaClass.simpleName}")
            }
        } finally {
            session.activeCall = null
        }
    }
}
