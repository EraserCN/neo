package com.neo.browser.gecko

import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * GeckoView 扩展兼容补丁：安装任何 .xpi 前，向扩展的 background 页面注入
 * neo_shim.js（webRequest 事件注册包装 + tabs.create 兜底），
 * 确保 AdGuard 等扩展在 GeckoView 下拦截管线稳定工作。
 * 重打包会破坏 Mozilla 签名，因此安装侧需要 xpinstall.signatures.required=false
 * （见 GeckoEngineRuntimeImpl 的 DebugConfig / prefs.js 写入）。
 */
object XpiPatcher {
    private const val TAG = "GeckoExt"
    private const val SHIM_NAME = "neo_shim.js"

    fun patchIfNeeded(src: File, cacheDir: File): File {
        try {
            ZipFile(src).use { zin ->
                val manifestEntry = zin.getEntry("manifest.json") ?: return src
                val manifest = JSONObject(zin.getInputStream(manifestEntry).bufferedReader().use { it.readText() })
                val background = manifest.optJSONObject("background") ?: return src
                val page = background.optString("page", "")
                if (page.isEmpty()) return src
                val pageDir = page.substringBeforeLast('/', "")
                val shimPath = if (pageDir.isEmpty()) SHIM_NAME else "$pageDir/$SHIM_NAME"
                if (zin.getEntry(shimPath) != null) return src
                val pageEntry = zin.getEntry(page) ?: return src
                var html = zin.getInputStream(pageEntry).bufferedReader().use { it.readText() }
                if (html.contains(SHIM_NAME)) return src
                val tag = "<script src=\"$SHIM_NAME\"></script>"
                val headIdx = html.indexOf("<head>", ignoreCase = true)
                html = if (headIdx >= 0) {
                    val at = headIdx + 6
                    html.substring(0, at) + tag + html.substring(at)
                } else {
                    tag + html
                }

                val outName = "neo_patched_" + Integer.toHexString(src.name.hashCode()) +
                        "_" + src.length() + "_" + src.lastModified() + ".xpi"
                val out = File(cacheDir, outName)
                if (out.exists() && out.length() > 0) return out

                val tmp = File(cacheDir, outName + ".tmp")
                val shimBytes = SHIM_JS.toByteArray(Charsets.UTF_8)
                ZipOutputStream(tmp.outputStream().buffered()).use { zout ->
                    for (item in Collections.list(zin.entries())) {
                        val name = item.name
                        if (name.endsWith("/")) {
                            zout.putNextEntry(ZipEntry(name))
                            zout.closeEntry()
                            continue
                        }
                        zout.putNextEntry(ZipEntry(name))
                        if (name == page) {
                            zout.write(html.toByteArray(Charsets.UTF_8))
                        } else {
                            zin.getInputStream(item).use { it.copyTo(zout) }
                        }
                        zout.closeEntry()
                    }
                    zout.putNextEntry(ZipEntry(shimPath))
                    zout.write(shimBytes)
                    zout.closeEntry()
                }
                if (!tmp.renameTo(out)) {
                    tmp.delete()
                    Log.w(TAG, "patch: rename failed, using original xpi")
                    return src
                }
                Log.i(TAG, "patch: injected $shimPath -> ${out.name}")
                return out
            }
        } catch (e: Exception) {
            Log.w(TAG, "patch failed, using original xpi", e)
            return src
        }
    }

    private val SHIM_JS = """(function () {
  var EVNAMES = ["onBeforeRequest", "onBeforeSendHeaders", "onSendHeaders", "onHeadersReceived", "onResponseStarted", "onErrorOccurred", "onCompleted", "onAuthRequired", "onBeforeRedirect"];
  function wrapNs(ns) {
    if (!ns) return;
    var keys = [];
    try { keys = Object.keys(ns); } catch (e) {}
    EVNAMES.forEach(function (k) { if (keys.indexOf(k) < 0) keys.push(k); });
    keys.forEach(function (k) {
      var ev;
      try { ev = ns[k]; } catch (e) { return; }
      if (!ev || typeof ev !== "object" || typeof ev.addListener !== "function") return;
      var origAdd = ev.addListener;
      ev.addListener = function () {
        try {
          return origAdd.apply(ev, arguments);
        } catch (e) {
          if (k === "onBeforeRequest") throw e;
          return undefined;
        }
      };
    });
  }
  try {
    wrapNs((typeof chrome !== "undefined" && chrome) ? chrome.webRequest : null);
    wrapNs((typeof browser !== "undefined" && browser) ? browser.webRequest : null);
  } catch (e) {}
  try {
    var b = (typeof browser !== "undefined") ? browser : null;
    if (b && b.tabs && typeof b.tabs.create === "function") {
      var origCreate = b.tabs.create;
      b.tabs.create = function (props) {
        var result;
        try { result = origCreate.call(b.tabs, props); }
        catch (e) { return Promise.resolve({ id: -1, url: (props && props.url) || "" }); }
        if (result && typeof result.then === "function") {
          return result.then(null, function () { return { id: -1, url: (props && props.url) || "" }; });
        }
        return result;
      };
    }
  } catch (e) {}
})();
"""
}
