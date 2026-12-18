package com.neo.browser.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 标签页会话持久化（类 Firefox/Chrome 会话恢复）：
 * 保存所有未关闭的非无痕标签页 URL 与活动索引，冷启动时恢复。
 * 无痕标签页永不落盘。
 */
object TabSessionStore {

    data class Session(
        val urls: List<String>,
        val active: Int
    )

    private fun file(ctx: Context) =
        File(File(ctx.filesDir, "browser_data").apply { mkdirs() }, "tab_session.json")

    fun save(ctx: Context, urls: List<String>, active: Int) {
        try {
            val o = JSONObject()
                .put("urls", JSONArray(urls))
                .put("active", active)
            file(ctx).writeText(o.toString())
        } catch (_: Exception) {
        }
    }

    fun load(ctx: Context): Session {
        return try {
            val f = file(ctx)
            if (!f.exists()) return Session(emptyList(), 0)
            val o = JSONObject(f.readText())
            val arr = o.optJSONArray("urls") ?: JSONArray()
            val urls = (0 until arr.length()).map { arr.getString(it) }
            Session(urls, o.optInt("active", 0))
        } catch (_: Exception) {
            Session(emptyList(), 0)
        }
    }

    fun clear(ctx: Context) {
        runCatching { file(ctx).delete() }
    }
}
