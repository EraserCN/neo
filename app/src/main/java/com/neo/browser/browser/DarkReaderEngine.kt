package com.neo.browser.browser

import android.content.Context
import android.content.res.Configuration
import android.util.Base64
import androidx.appcompat.app.AppCompatDelegate
import com.neo.browser.data.BrowserSettings
import com.neo.browser.engine.EngineType
import java.net.URI

/**
 * Integrates MIT-licensed Dark Reader (darkreader.min.js) for both WebView and GeckoView,
 * supporting adaptive system dark mode, Matrix Mode black-green palette, and domain whitelist.
 */
object DarkReaderEngine {

    enum class DarkWebMode {
        OFF,
        STANDARD,
        MATRIX_GREEN
    }

    @Volatile
    private var cachedJs: String? = null

    @Volatile
    private var cachedChunks: List<String>? = null

    private fun ensureScript(context: Context): String {
        cachedJs?.let { return it }
        return synchronized(this) {
            cachedJs?.let { return@synchronized it }
            val loaded = context.assets.open("darkreader.min.js").bufferedReader(Charsets.UTF_8).use {
                it.readText()
            }
            cachedJs = loaded
            loaded
        }
    }

    private fun ensureBase64Chunks(context: Context): List<String> {
        cachedChunks?.let { return it }
        return synchronized(this) {
            cachedChunks?.let { return@synchronized it }
            val src = ensureScript(context).toByteArray(Charsets.UTF_8)
            val b64 = Base64.encodeToString(src, Base64.NO_WRAP)
            val chunks = b64.chunked(24 * 1024)
            cachedChunks = chunks
            chunks
        }
    }

    fun isSystemNightMode(context: Context): Boolean {
        val mask = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return mask == Configuration.UI_MODE_NIGHT_YES
    }

    internal fun nightMode(settings: BrowserSettings): Int = when {
        settings.forcePageDark -> AppCompatDelegate.MODE_NIGHT_YES
        settings.adaptiveDarkModeEnabled -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        else -> AppCompatDelegate.MODE_NIGHT_NO
    }

    fun applyAppNightMode(settings: BrowserSettings) {
        val targetMode = nightMode(settings)
        if (AppCompatDelegate.getDefaultNightMode() != targetMode) {
            AppCompatDelegate.setDefaultNightMode(targetMode)
        }
    }

    fun isWhitelisted(url: String?, whitelist: List<String>): Boolean {
        if (url.isNullOrBlank() || whitelist.isEmpty()) return false
        val host = extractHost(url)
        if (host.isEmpty()) return false
        return whitelist.any { raw ->
            val rule = raw.trim().lowercase().removePrefix("www.")
            rule.isNotEmpty() && (host == rule || host.endsWith(".$rule"))
        }
    }

    private fun extractHost(url: String): String {
        val trimmed = url.trim()
        val parsedHost = try {
            URI(if (trimmed.contains("://")) trimmed else "https://$trimmed").host.orEmpty()
        } catch (_: Exception) {
            ""
        }
        val fallback = parsedHost.ifBlank {
            trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':')
        }
        return fallback.lowercase().removePrefix("www.")
    }

    fun resolveWebMode(context: Context, settings: BrowserSettings, url: String?): DarkWebMode =
        resolveWebMode(settings, url, isSystemNightMode(context))

    internal fun resolveWebMode(settings: BrowserSettings, url: String?, systemNight: Boolean): DarkWebMode {
        if (url == null || !(url.startsWith("https://", true) || url.startsWith("http://", true))) {
            return DarkWebMode.OFF
        }
        if (isWhitelisted(url, settings.darkModeWhitelist)) return DarkWebMode.OFF
        return when {
            settings.forcePageDark && settings.matrixThemeEnabled -> DarkWebMode.MATRIX_GREEN
            settings.forcePageDark || (settings.adaptiveDarkModeEnabled && systemNight) -> DarkWebMode.STANDARD
            else -> DarkWebMode.OFF
        }
    }

    fun applyToTab(context: Context, tab: BrowserTab, settings: BrowserSettings) {
        if (tab.isHome || tab.isHibernated) return
        val mode = resolveWebMode(context, settings, tab.currentUrl)
        val activateSnippet = when (mode) {
            DarkWebMode.OFF -> """
                (function(){
                  if (window.DarkReader && typeof window.DarkReader.disable === 'function') {
                    window.DarkReader.disable();
                  }
                })();
            """.trimIndent()
            DarkWebMode.STANDARD -> buildEnableCall(
                bgHex = "#121418",
                textHex = "#E8EAED",
                selectionHex = "#2A4A7F",
                contrast = 96,
                sepia = 0
            )
            DarkWebMode.MATRIX_GREEN -> buildEnableCall(
                bgHex = "#031209",
                textHex = "#D6FFE3",
                selectionHex = "#0E4D2A",
                contrast = 104,
                sepia = 4
            )
        }

        if (mode == DarkWebMode.OFF) {
            tab.evaluateScript(activateSnippet, null)
            return
        }

        if (tab.engineType == EngineType.WEBVIEW) {
            val drSource = ensureScript(context)
            val combined = """
                (function(){
                  try {
                    if (!window.DarkReader) {
                      $drSource
                    }
                    $activateSnippet
                  } catch (e) {}
                })();
            """.trimIndent()
            tab.evaluateScript(combined, null)
        } else {
            // GeckoView loads javascript: URIs cleanly in small chunks when DarkReader isn't injected yet
            val chunks = ensureBase64Chunks(context)
            tab.evaluateScript("window.__neoDrChunks=[];")
            chunks.forEach { chunk ->
                tab.evaluateScript("window.__neoDrChunks.push('$chunk');")
            }
            val finalizeJs = """
                if(!window.DarkReader && window.__neoDrChunks){
                  try{
                    var code=atob(window.__neoDrChunks.join(''));
                    window.__neoDrChunks=null;
                    (0,eval)(code);
                  }catch(e){}
                }
                $activateSnippet
            """.trimIndent()
            tab.evaluateScript(finalizeJs, null)
        }
    }

    private fun buildEnableCall(
        bgHex: String,
        textHex: String,
        selectionHex: String,
        contrast: Int,
        sepia: Int
    ): String {
        return """
            (function(){
              if (!window.DarkReader) return;
              try {
                if (typeof window.DarkReader.setFetchMethod === 'function') {
                  window.DarkReader.setFetchMethod(function(url){
                    return window.fetch(url, { mode: 'cors', credentials: 'omit' }).catch(function(){
                      return new Response('', { status: 200, headers: { 'Content-Type': 'text/css' } });
                    });
                  });
                }
                window.DarkReader.enable({
                  brightness: 100,
                  contrast: $contrast,
                  sepia: $sepia,
                  darkSchemeBackgroundColor: '$bgHex',
                  darkSchemeTextColor: '$textHex',
                  selectionColor: '$selectionHex',
                  scrollbarColor: '#0C2D1B'
                });
              } catch (e) {}
            })();
        """.trimIndent()
    }
}
