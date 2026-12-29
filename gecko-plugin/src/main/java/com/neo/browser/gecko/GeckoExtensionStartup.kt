package com.neo.browser.gecko

import android.os.Handler
import android.util.Log
import org.mozilla.gecko.EventDispatcher
import org.mozilla.gecko.util.BundleEventListener
import org.mozilla.gecko.util.GeckoBundle
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/**
 * GeckoView 140 can return list() before runManifest has primed blocking webRequest
 * listeners. onReady follows runManifest and can arrive on either side of list().
 * Open the session immediately so Gecko can run extensions-late-startup, deferring
 * only the initial HTTP(S) loads. All entry points run on the UI thread.
 */
internal class GeckoExtensionStartup(
    private val controller: WebExtensionController,
    private val handler: Handler
) : WebExtensionController.AddonManagerDelegate {
    private companion object {
        const val UBLOCK_ID = "uBlock0@raymondhill.net"
        const val ACTION_UPDATE = "GeckoView:BrowserAction:Update"
    }

    private val ready = mutableSetOf<String>()
    private var waiting: MutableSet<String>? = null
    private val pending = linkedMapOf<GeckoSession, String>()
    private var complete = false
    private val timeout = Runnable { release("timeout") }
    private var uBlockLoading = false
    private var adGuardLoadingTitle: String? = null

    private fun isBundledAdGuard(extension: WebExtension): Boolean =
        extension.id == GeckoEngineRuntimeImpl.ADGUARD_ID && extension.metaData.version == "5.6.3.12"

    // Bundled AdGuard starts its filter engine after onReady. It first publishes
    // "name\nloading" to all tabs and replaces that status after engine.start().
    // Compare the two states without depending on a locale. A missed update is
    // covered by the existing bounded startup timeout.
    fun onTabAction(extension: WebExtension, title: String?) {
        if (complete || !isBundledAdGuard(extension) || title == null || '\n' !in title) return
        if (adGuardLoadingTitle == null) adGuardLoadingTitle = title
        else if (title != adGuardLoadingTitle) resolved(extension.id)
    }

    // Gecko's onReady only means the manifest ran. uBO 1.78.x switches its
    // global action to *-loading.png before loading lists and restores the
    // regular icon after webRequest.start(). Ignore the initial manifest icon.
    // Observe GeckoView's global updates without replacing the popup delegate.
    private val actionUpdates = BundleEventListener { _, message, _ ->
        if (complete || message?.getString("extensionId") != UBLOCK_ID) return@BundleEventListener
        val icons = message.getBundle("action")?.get("icon") as? GeckoBundle ?: return@BundleEventListener
        val icon = icons.keys().firstNotNullOfOrNull { icons[it] as? String } ?: return@BundleEventListener
        if (icon.endsWith("-loading.png")) {
            if (!uBlockLoading) Log.d("GeckoExt", "Startup uBlock loading rules")
            uBlockLoading = true
        } else if (uBlockLoading && icon.endsWith(".png")) {
            Log.d("GeckoExt", "Startup uBlock rules initialized")
            uBlockLoading = false
            resolved(UBLOCK_ID)
        }
    }

    init {
        controller.setAddonManagerDelegate(this)
        EventDispatcher.getInstance().registerUiThreadListener(actionUpdates, ACTION_UPDATE)
        handler.postDelayed(timeout, 5_000L)
    }

    fun onListed(installed: List<WebExtension>) {
        if (complete) return
        val blockers = installed.filter { ext ->
            val meta = ext.metaData
            val blocking = "webRequestBlocking" in meta.requiredPermissions.orEmpty() ||
                "webRequestBlocking" in meta.grantedOptionalPermissions.orEmpty()
            meta.enabled && (blocking || ext.id == UBLOCK_ID)
        }.mapTo(mutableSetOf()) { it.id }
        blockers.removeAll(ready)
        waiting = blockers
        if (blockers.isEmpty()) return release("listed")
        Log.d("GeckoExt", "Startup waiting for ${blockers.size} blocking extension(s)")
        // Gecko may have emitted ready before its add-on delegate was attached.
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, if (UBLOCK_ID in blockers) 4_000L else 1_500L)
    }

    override fun onReady(extension: WebExtension) {
        if (extension.id != UBLOCK_ID && !isBundledAdGuard(extension)) resolved(extension.id)
    }
    override fun onDisabled(extension: WebExtension) = resolved(extension.id)
    override fun onUninstalled(extension: WebExtension) = resolved(extension.id)

    private fun resolved(id: String) {
        if (complete) return
        ready.add(id)
        val blockers = waiting ?: return
        if (blockers.remove(id) && blockers.isEmpty()) release("ready")
    }

    fun load(session: GeckoSession, url: String) {
        if (!complete && (url.startsWith("https://", true) || url.startsWith("http://", true))) {
            pending[session] = url
            return
        }
        pending.remove(session)
        session.loadUri(url)
    }

    fun cancel(session: GeckoSession) {
        pending.remove(session)
    }

    private fun release(reason: String) {
        if (complete) return
        Log.d("GeckoExt", "Startup $reason, releasing ${pending.size} navigation(s)")
        val loads = pending.toMap()
        close()
        loads.forEach { (session, url) -> if (session.isOpen) session.loadUri(url) }
    }

    fun close() {
        if (complete) return
        complete = true
        handler.removeCallbacks(timeout)
        EventDispatcher.getInstance().unregisterUiThreadListener(actionUpdates, ACTION_UPDATE)
        controller.setAddonManagerDelegate(null)
        ready.clear()
        adGuardLoadingTitle = null
        waiting = null
        pending.clear()
    }
}
