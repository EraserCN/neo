package com.neo.browser.gecko

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension

/** One UI-thread bridge per session. Only the bundled top-level content script can respond. */
internal class GeckoArticleReader(
    private val session: GeckoSession,
    installed: GeckoResult<WebExtension>,
    private val currentUrl: () -> String?
) : WebExtension.MessageDelegate, WebExtension.PortDelegate {
    companion object {
        const val ID = "reader@neo.local"
        private const val CHANNEL = "neoReader"
    }

    private class Request(val url: String, val extract: Boolean, val callback: (String?) -> Unit)

    private val handler = Handler(Looper.getMainLooper())
    private val pending = mutableMapOf<Int, Request>()
    private var nextId = 0
    private var extension: WebExtension? = null
    private var active: WebExtension.Port? = null
    private var closed = false

    init {
        installed.accept({ ext ->
            if (!closed && ext != null && ext.isBuiltIn && ext.id == ID) {
                extension = ext
                session.webExtensionController.setMessageDelegate(ext, this, CHANNEL)
            } else {
                close()
            }
        }, { close() })
    }

    fun read(extract: Boolean, callback: (String?) -> Unit) {
        val url = currentUrl()
        if (closed || url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
            callback(null)
            return
        }
        val request = Request(url, extract, callback)
        val id = ++nextId
        pending[id] = request
        val timeout = if (extract) 6_000L else 1_500L
        handler.postAtTime({ finish(id, null) }, request, SystemClock.uptimeMillis() + timeout)
        // A probe can precede document_end. In that case onConnect sends it.
        active?.let { send(it, id, request) }
    }

    override fun onConnect(port: WebExtension.Port) {
        val sender = port.sender
        if (closed || sender.session !== session || !sender.isTopLevel || sender.webExtension.id != ID) {
            port.disconnect()
            return
        }
        val previous = active
        active = port
        previous?.disconnect()
        port.setDelegate(this)
        pending.toMap().forEach { (id, request) -> send(port, id, request) }
    }

    private fun send(port: WebExtension.Port, id: Int, request: Request) {
        try {
            port.postMessage(JSONObject().put("id", id).put("url", request.url).put("extract", request.extract))
        } catch (_: RuntimeException) {
            finish(id, null)
        }
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        if (port !== active || message !is JSONObject) return
        val id = message.optInt("id", -1)
        val request = pending[id] ?: return
        finish(id, if (request.url == currentUrl()) message.opt("result") as? String else null)
    }

    override fun onDisconnect(port: WebExtension.Port) {
        if (port !== active) return
        active = null
        cancelPending()
    }

    private fun finish(id: Int, result: String?) {
        val request = pending.remove(id) ?: return
        handler.removeCallbacksAndMessages(request)
        request.callback(result)
    }

    fun cancelPending() {
        pending.keys.toList().forEach { finish(it, null) }
    }

    fun close() {
        closed = true
        extension?.let { session.webExtensionController.setMessageDelegate(it, null, CHANNEL) }
        extension = null
        active?.disconnect()
        active = null
        cancelPending()
    }
}
