package com.neo.browser.browser

import android.net.Uri
import com.neo.browser.data.BrowserSettings
import com.neo.browser.data.FilterRuleItem
import org.json.JSONObject

/**
 * 深度广告过滤引擎（自研，非 AdGuard）：
 * - 内置站点包：YouTube 信息流/贴片广告、Google 搜索广告、Pornhub 等同类站点广告；
 * - 用户自定义规则：元素拾取器点击采集 CSS 选择器，按 host 后缀匹配注入；
 * - 双内核通用：通过 evaluateJavascript 注入 <style> 与行为脚本。
 */
object DeepAdFilter {

    private val ADULT_HOSTS = listOf(
        "pornhub.com", "xvideos.com", "xhamster.com", "redtube.com",
        "youjizz.com", "spankbang.com", "eporner.com", "sunporno.com",
        "tanporn.com", "pornhub.org", "xnxx.com", "txxx.com"
    )

    fun hostOf(url: String): String {
        return try {
            Uri.parse(url).host?.lowercase()?.removePrefix("www.").orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun hostMatches(host: String, pattern: String): Boolean {
        val h = host.lowercase().removePrefix("www.")
        val p = pattern.lowercase().removePrefix("www.")
        if (p.isEmpty() || h.isEmpty()) return false
        return h == p || h.endsWith(".$p")
    }

    /** 选择器安全校验：只允许 CSS 选择器常见字符，防止注入破坏样式表。 */
    private fun isSafeSelector(sel: String): Boolean {
        if (sel.isBlank() || sel.length > 300) return false
        if (sel.contains('{') || sel.contains('}') || sel.contains(';') || sel.contains('@')) return false
        return sel.all { it.isLetterOrDigit() || it in "#.-_:>*[]()='\"/ " }
    }

    private fun isYoutube(host: String): Boolean =
        hostMatches(host, "youtube.com") || hostMatches(host, "youtu.be")

    private fun isGoogle(host: String): Boolean =
        host.endsWith(".google.com") || host == "google.com" ||
                host.endsWith(".google.ad") || host.endsWith(".google.co.uk")

    /** 内置站点 CSS 选择器包。 */
    private fun builtinSelectors(host: String): List<String> {
        val list = mutableListOf<String>()
        if (isYoutube(host)) {
            list += listOf(
                "ytd-ad-slot-renderer",
                "ytd-display-ad-renderer",
                "ytd-promoted-sparkles-web-renderer",
                "ytd-promoted-video-title",
                "ytd-in-feed-ad-layout-renderer",
                "ytd-search-promo-renderer",
                "#player-ads"
            )
        }
        if (isGoogle(host)) {
            list += listOf(
                "#tads", "#tadsb", "#ads", ".AdStd", ".AdIcon",
                "#taw", ".GKkgTc", "#ads-middle"
            )
        }
        if (ADULT_HOSTS.any { hostMatches(host, it) }) {
            list += listOf(
                ".ad-container", ".dashboard-element_ad", ".premium-pp",
                "#highlander", ".adsbyexoclick", ".amp-ad",
                "[id^=ad-slot]", ".house-ads", ".top-ad", ".video-overlays .ad",
                "[class*=ad-container]", "[id*=script_ad]", ".premiumAdTop"
            )
        }
        return list
    }

    /** YouTube 贴片广告行为脚本：检测到 .ad-showing 时静音并快进结束，自动点跳过按钮。 */
    private const val YT_SKIP_JS = """
(function(){
  if (window.__neoYtSkip) return;
  window.__neoYtSkip = true;
  function tick(){
    try {
      var v = document.querySelector('video.html5-main-video') || document.querySelector('video');
      if (v && document.querySelector('.ad-showing')) {
        v.muted = true;
        if (isFinite(v.duration) && v.duration > 0) { v.currentTime = v.duration; }
        else { v.currentTime += 15; }
      }
      var sk = document.querySelector('.ytp-ad-skip-button, .ytp-ad-skip-button-modern');
      if (sk) sk.click();
    } catch(e) {}
    setTimeout(tick, 700);
  }
  tick();
})();
"""

    /** 元素拾取器：捕获点击，高亮元素，经 prompt('NEO_PICKER::…') 把选择器回传原生。一次性。 */
    private const val PICKER_JS = """
(function(){
  if (window.__neoPickerActive) return;
  window.__neoPickerActive = true;
  var box = document.createElement('div');
  box.id = '__neoPickerBox';
  box.style.cssText = 'position:fixed;z-index:2147483647;pointer-events:none;border:2px solid #FF3B30;background:rgba(255,59,48,0.15);display:none;';
  (document.body || document.documentElement).appendChild(box);
  function buildSelector(el){
    try {
      if (el.id && /^[A-Za-z][\w-]*$/.test(el.id)) return '#' + el.id;
      var parts = []; var node = el; var depth = 0;
      while (node && node.nodeType === 1 && depth < 5) {
        var s = node.tagName.toLowerCase();
        var cn = (node.className && typeof node.className === 'string') ? node.className.trim().split(/\s+/) : [];
        var cls = cn.filter(function(c){ return /^[A-Za-z_][\w-]*$/.test(c); }).slice(0, 2);
        if (cls.length) s += '.' + cls.join('.');
        var parent = node.parentNode;
        if (parent && parent.children) {
          var same = []; var idx = -1;
          for (var i = 0; i < parent.children.length; i++) {
            if (parent.children[i].tagName === node.tagName) {
              same.push(parent.children[i]);
              if (parent.children[i] === node) idx = same.length - 1;
            }
          }
          if (idx > 0) s += ':nth-of-type(' + (idx + 1) + ')';
        }
        parts.unshift(s);
        node = node.parentElement; depth++;
        if (node && node.id && /^[A-Za-z][\w-]*$/.test(node.id)) { parts.unshift('#' + node.id); break; }
      }
      return parts.join('>');
    } catch(e) { return ''; }
  }
  function onPick(ev){
    if (!window.__neoPickerActive) return;
    var el = ev.target;
    if (!el || el.nodeType !== 1) return;
    ev.preventDefault();
    ev.stopPropagation();
    var r = el.getBoundingClientRect();
    box.style.left = r.left + 'px';
    box.style.top = r.top + 'px';
    box.style.width = r.width + 'px';
    box.style.height = r.height + 'px';
    box.style.display = 'block';
    var sel = buildSelector(el);
    var payload = encodeURIComponent(JSON.stringify({ h: location.hostname, s: sel }));
    window.__neoPickerActive = false;
    try { prompt('NEO_PICKER::' + payload, ''); } catch(e) {}
  }
  document.addEventListener('click', onPick, true);
  window.__neoPickerExit = function(){
    window.__neoPickerActive = false;
    var b = document.getElementById('__neoPickerBox');
    if (b) b.remove();
  };
})();
"""

    private const val PICKER_EXIT_JS = """
(function(){ if (window.__neoPickerExit) window.__neoPickerExit(); })();
"""

    /** 注入/替换带 id 的样式表（幂等，SPA 不重复累积）。 */
    private fun injectStylesheet(tab: BrowserTab, css: String) {
        val quoted = JSONObject.quote(css)
        tab.evaluateScript(
            "(function(){var old=document.getElementById('__neoFilterCss');if(old&&old.parentNode)old.parentNode.removeChild(old);" +
                    "var s=document.createElement('style');s.id='__neoFilterCss';s.textContent=$quoted;" +
                    "(document.head||document.documentElement).appendChild(s);})();",
            null
        )
    }

    /**
     * 页面加载完成后应用过滤：内置站点包 + 用户自定义规则（host 后缀匹配）。
     * 仅请求级拦截之外的 DOM 级过滤；受 adBlockEnabled 总开关控制。
     */
    fun applyToTab(tab: BrowserTab, url: String, settings: BrowserSettings) {
        if (!settings.adBlockEnabled) return
        val host = hostOf(url)
        if (host.isEmpty()) return

        val selectors = builtinSelectors(host).toMutableList()
        for (rule in settings.customFilterRules) {
            if (rule.selector.isNotBlank() && hostMatches(host, rule.host)) {
                selectors += rule.selector.trim()
            }
        }
        val valid = selectors.filter { isSafeSelector(it) }.distinct()
        if (valid.isNotEmpty()) {
            val css = valid.joinToString("\n") { "$it { display: none !important; }" }
            injectStylesheet(tab, css)
        }
        if (isYoutube(host)) {
            tab.evaluateScript(YT_SKIP_JS, null)
        }
    }

    fun enterPicker(tab: BrowserTab) {
        tab.evaluateScript(PICKER_JS, null)
    }

    fun exitPicker(tab: BrowserTab) {
        tab.evaluateScript(PICKER_EXIT_JS, null)
    }

    /** 解析拾取器回传的 prompt 消息；非拾取器消息返回 null。 */
    fun parsePickerMessage(message: String): FilterRuleItem? {
        if (!message.startsWith("NEO_PICKER::")) return null
        return try {
            val decoded = java.net.URLDecoder.decode(message.removePrefix("NEO_PICKER::"), "UTF-8")
            val o = JSONObject(decoded)
            val host = o.optString("h").lowercase().removePrefix("www.")
            val sel = o.optString("s")
            if (host.isBlank() || !isSafeSelector(sel)) null else FilterRuleItem(host, sel)
        } catch (_: Exception) {
            null
        }
    }
}
