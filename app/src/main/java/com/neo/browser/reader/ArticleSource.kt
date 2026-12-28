package com.neo.browser.reader

import android.content.Context
import com.neo.browser.browser.BrowserTab
import com.neo.browser.engine.EngineArticleReader
import com.neo.browser.engine.EngineType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Reads only the active document. Never refetch the URL or send its contents to a service. */
internal class ArticleSource(context: Context) {
    private val assets = context.applicationContext.assets
    private fun script(name: String) = assets.open("reader/$name.js").bufferedReader().use { it.readText() }
    private val reader by lazy { script("reader") }
    private val readability by lazy { script("Readability") }

    suspend fun metrics(tab: BrowserTab): ArticleMetrics? =
        ArticleDecoder.metrics(request(tab, extract = false))

    suspend fun article(tab: BrowserTab): ReaderArticle? {
        val url = tab.currentUrl
        val raw = request(tab, extract = true) ?: return null
        val title = tab.title
        return withContext(Dispatchers.Default) { ArticleDecoder.article(raw, url, title) }
    }

    private suspend fun request(tab: BrowserTab, extract: Boolean): String? {
        val surface = tab.surface
        val url = tab.currentUrl
        val engine = surface as? EngineArticleReader
        if (engine == null && tab.engineType != EngineType.WEBVIEW) return null
        val js = if (engine != null) null else withContext(Dispatchers.IO) {
            // A function scope prevents name clashes and leaves the original DOM intact.
            val library = if (extract) readability else ""
            "(function(){\nconst module = undefined;\n$library\n$reader\nreturn neoReadArticle($extract);\n})()"
        }
        if (tab.isHibernated || !tab.isActiveTab || tab.surface !== surface || tab.currentUrl != url) return null
        return withTimeoutOrNull(if (extract) 7500L else 2500L) {
            suspendCancellableCoroutine { continuation ->
                val accept: (String?) -> Unit = { raw ->
                    if (continuation.isActive) continuation.resume(raw)
                }
                if (engine != null) engine.readArticle(extract, accept)
                else surface.evaluateJavascript(checkNotNull(js), accept)
            }
        }
    }
}
