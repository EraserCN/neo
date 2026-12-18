package com.neo.browser.browser

import android.content.Context
import com.neo.browser.data.BrowserSettings
import com.neo.browser.engine.EngineAdFilter
import com.neo.browser.engine.GeckoEngineRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Gecko 内核请求级广告拦截：内置 WebExtension（declarativeNetRequest 静态规则）。
 *
 * GeckoView 的 NavigationDelegate.onLoadRequest 只覆盖直接导航、不含子资源请求，
 * 因此 Gecko 侧请求级拦截必须走 WebExtension DNR。规则名单与 WebView 共用
 * [EngineAdFilter]，随「广告拦截」开关安装/卸载，标记文件防重复安装。
 */
object BuiltinAdExtension {

    const val EXT_ID = "builtin-adfilter@neo.browser"
    private const val RULES_VER = 1

    private fun markerFile(ctx: Context) =
        File(ctx.filesDir, "browser_data/builtin_adfilter_v$RULES_VER")

    /** 按设置同步内置过滤扩展的安装/卸载（幂等，标记文件防重）。 */
    fun sync(ctx: Context, runtime: GeckoEngineRuntime?, settings: BrowserSettings) {
        // 应要求停用：请求级拦截交由 AdGuard（真实 WebExtension DNR）承担，
        // 内置过滤扩展不再自动安装，避免与 AdGuard 叠加。代码保留，
        // 删除下面一行 return 即可恢复。
        return
    }

    private fun buildXpi(file: File) {
        file.parentFile?.mkdirs()
        val rulesArray = JSONArray()
        EngineAdFilter.blockedHosts.sorted().forEachIndexed { i, host ->
            rulesArray.put(
                JSONObject()
                    .put("id", i + 1)
                    .put("priority", 1)
                    .put("action", JSONObject().put("type", "block"))
                    .put("condition", JSONObject().put("urlFilter", "||$host^"))
            )
        }
        val manifest = JSONObject()
            .put("manifest_version", 2)
            .put("name", "Neo Ad Filter")
            .put("version", "1.0.$RULES_VER")
            .put(
                "permissions",
                JSONArray().put("declarativeNetRequest").put("webRequest").put("webRequestBlocking")
            )
            .put(
                "declarative_net_request",
                JSONObject().put(
                    "rule_resources",
                    JSONArray().put(
                        JSONObject()
                            .put("id", "neo_ads")
                            .put("enabled", true)
                            .put("path", "rules.json")
                    )
                )
            )
            .put(
                "browser_specific_settings",
                JSONObject().put(
                    "gecko",
                    JSONObject().put("id", EXT_ID).put("strict_min_version", "128.0")
                )
            )
        ZipOutputStream(file.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("rules.json"))
            zos.write(rulesArray.toString().toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
    }
}
