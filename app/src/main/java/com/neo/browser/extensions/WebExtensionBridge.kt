package com.neo.browser.extensions

import android.webkit.JavascriptInterface
import com.google.gson.JsonParser

class WebExtensionBridge(
    private val manager: ExtensionManager,
    private val expectedToken: String,
    private val evaluateJs: (String) -> Unit
) {

    @JavascriptInterface
    fun log(token: String, extId: String, contextType: String, level: String, message: String) {
        if (token != expectedToken) return
        manager.appendLog(extId, level, contextType, message)
    }

    @JavascriptInterface
    fun replyMessage(token: String, msgId: String, payloadJson: String) {
        if (token != expectedToken) return
        manager.completePendingMessage(msgId, payloadJson)
    }

    @JavascriptInterface
    fun callAsync(
        reqId: Int,
        token: String,
        extId: String,
        contextType: String,
        tabId: Int,
        method: String,
        argsJson: String
    ) {
        if (token != expectedToken) return
        val argsObj = try {
            JsonParser.parseString(argsJson).asJsonObject
        } catch (_: Exception) {
            com.google.gson.JsonObject()
        }

        manager.handleBridgeCall(
            extId = extId,
            contextType = contextType,
            tabId = tabId,
            method = method,
            args = argsObj
        ) { resultJson, errorMsg ->
            val extKeyJson = org.json.JSONObject.quote("$extId:$contextType")
            val resLiteral = resultJson ?: "null"
            val errLiteral = if (errorMsg != null) org.json.JSONObject.quote(errorMsg) else "null"
            val js = "window.__neoExtCallback && window.__neoExtCallback($extKeyJson, $reqId, ${org.json.JSONObject.quote(resLiteral)}, $errLiteral);"
            evaluateJs(js)
        }
    }
}
