package com.neo.browser.gecko

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import java.lang.ref.WeakReference

/** Gecko sends defaults to the extension delegate and per-tab overrides to a separate delegate. */
internal class GeckoExtensionHost(
    private val runtime: GeckoRuntime,
    private val application: Application,
    private val startup: GeckoExtensionStartup
) : WebExtension.ActionDelegate, Application.ActivityLifecycleCallbacks {
    private class Actions {
        var browser: WebExtension.Action? = null
        var page: WebExtension.Action? = null
    }

    private val extensions = mutableMapOf<String, WebExtension>()
    private val defaults = mutableMapOf<String, Actions>()
    private val tabs = mutableMapOf<GeckoSession, MutableMap<String, Actions>>()
    private val observers = mutableSetOf<() -> Unit>()
    private var selected: GeckoSession? = null
    private var foreground: WeakReference<Activity>? = null
    private var browserActivity: WeakReference<Activity>? = null
    private var clickOwner: WeakReference<Activity>? = null
    private var popup: Dialog? = null
    private var popupExtensionId: String? = null

    init {
        application.registerActivityLifecycleCallbacks(this)
    }

    fun observe(observer: () -> Unit): () -> Unit {
        observers.add(observer)
        return { observers.remove(observer) }
    }

    private fun changed() = observers.toList().forEach { it() }

    operator fun get(id: String): WebExtension? = extensions[id]

    fun reconcile(installed: List<WebExtension>) {
        val ids = installed.mapTo(mutableSetOf()) { it.id }
        (extensions.keys - ids).forEach(::remove)
        installed.forEach { bind(it) }
    }

    fun bind(ext: WebExtension, replace: Boolean = false) {
        val prior = extensions.put(ext.id, ext)
        if (!replace && prior?.metaData?.version == ext.metaData.version &&
            prior?.metaData?.enabled == ext.metaData.enabled
        ) return
        defaults.remove(ext.id)
        tabs.forEach { (session, actions) ->
            actions.remove(ext.id)
            session.webExtensionController.setActionDelegate(ext, if (ext.metaData.enabled) this else null)
        }
        if (popupExtensionId == ext.id) popup?.dismiss()
        // Attaching requests a replay of the current default action from Gecko.
        ext.setActionDelegate(if (ext.metaData.enabled) this else null)
        changed()
    }

    fun remove(id: String) {
        val ext = extensions.remove(id) ?: return
        if (popupExtensionId == id) popup?.dismiss()
        defaults.remove(id)
        ext.setActionDelegate(null)
        tabs.forEach { (session, actions) ->
            actions.remove(id)
            session.webExtensionController.setActionDelegate(ext, null)
        }
        changed()
    }

    fun attach(session: GeckoSession, owner: Activity?) {
        if (owner != null) browserActivity = WeakReference(owner)
        tabs[session] = mutableMapOf()
        extensions.values.filter { it.metaData.enabled }.forEach {
            session.webExtensionController.setActionDelegate(it, this)
        }
    }

    fun detach(session: GeckoSession) {
        if (!tabs.containsKey(session)) return
        if (selected === session) select(session, false)
        tabs.remove(session)
        extensions.values.forEach { session.webExtensionController.setActionDelegate(it, null) }
    }

    fun select(session: GeckoSession, active: Boolean) {
        if (!tabs.containsKey(session)) return
        if (active) {
            if (selected === session) return
            selected?.let { runtime.webExtensionController.setTabActive(it, false) }
            selected = session
        } else {
            if (selected !== session) return
            selected = null
        }
        popup?.dismiss()
        clickOwner = null
        runtime.webExtensionController.setTabActive(session, active)
    }

    private fun action(id: String): WebExtension.Action? {
        val ext = extensions[id] ?: return null
        val tab = selected ?: return null
        if (!ext.metaData.enabled || (tab.settings.usePrivateMode && !ext.metaData.allowedInPrivateBrowsing)) {
            return null
        }
        val local = tabs[tab]?.get(id)
        val global = defaults[id]
        fun effective(value: WebExtension.Action?, base: WebExtension.Action?): WebExtension.Action? {
            val result = if (value != null && base != null) value.withDefault(base) else value ?: base
            return result?.takeUnless { it.enabled == false }
        }
        return effective(local?.browser, global?.browser) ?: effective(local?.page, global?.page)
    }

    fun hasAction(id: String) = action(id) != null

    private fun update(id: String, session: GeckoSession?, change: Actions.() -> Unit) {
        if (extensions[id]?.metaData?.enabled != true) return
        val target = if (session == null) defaults else tabs[session] ?: return
        val wasAvailable = hasAction(id)
        target.getOrPut(id) { Actions() }.change()
        if (hasAction(id) != wasAvailable) changed()
    }

    override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
        update(extension.id, session) { browser = action }
        if (session != null) startup.onTabAction(extension, action.title)
    }

    override fun onPageAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
        update(extension.id, session) { page = action }
    }

    fun click(activity: Activity?, id: String): Boolean {
        val owner = foreground.getUsable() ?: return false
        if (activity != null && owner !== activity) return false
        val action = action(id) ?: return false
        clickOwner = WeakReference(owner)
        return try {
            action.click()
            true
        } catch (e: Exception) {
            clickOwner = null
            Log.w("GeckoExt", "Action unavailable for $id", e)
            false
        }
    }

    private fun WeakReference<Activity>?.getUsable(): Activity? =
        this?.get()?.takeUnless { it.isFinishing || it.isDestroyed || !it.window.decorView.isAttachedToWindow }

    override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? {
        // click() resolves asynchronously. Do not show its popup on a different Activity.
        if (clickOwner.getUsable() !== foreground.getUsable()) return null
        if (popupExtensionId == extension.id && popup?.isShowing == true) {
            popup?.dismiss()
            return null
        }
        return onOpenPopup(extension, action)
    }

    override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? {
        val owner = foreground.getUsable() ?: return null
        if (owner !== clickOwner.getUsable() && owner !== browserActivity.getUsable()) return null
        val tab = selected ?: return null
        if (!hasAction(extension.id)) return null
        popup?.dismiss()
        val dialog = Dialog(owner)
        val view = GeckoView(owner)
        val session = GeckoSession(
            GeckoSessionSettings.Builder().usePrivateMode(tab.settings.usePrivateMode).build()
        )
        dialog.setOwnerActivity(owner)
        dialog.setContentView(LinearLayout(owner).apply {
            orientation = LinearLayout.VERTICAL
            addView(Button(owner).apply {
                setText(android.R.string.cancel)
                setOnClickListener { dialog.dismiss() }
            })
            addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        })
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) = dialog.dismiss()
            override fun onCrash(session: GeckoSession) = dialog.dismiss()
            override fun onKill(session: GeckoSession) = dialog.dismiss()
        }
        fun release() {
            if (popup === dialog) {
                popup = null
                popupExtensionId = null
            }
            view.releaseSession()
            if (session.isOpen) session.close()
        }
        dialog.setOnDismissListener { release() }
        try {
            session.open(runtime)
            view.setSession(session)
            dialog.show()
            val metrics = owner.resources.displayMetrics
            dialog.window?.setLayout((metrics.widthPixels * 0.94).toInt(), (metrics.heightPixels * 0.78).toInt())
            popup = dialog
            popupExtensionId = extension.id
            // Gecko marks this session as a popup and loads the URL from the clicked action.
            return GeckoResult.fromValue(session)
        } catch (e: Exception) {
            Log.w("GeckoExt", "Cannot open extension popup", e)
            if (dialog.isShowing) dialog.dismiss() else release()
            return null
        }
    }

    override fun onActivityResumed(activity: Activity) {
        foreground = WeakReference(activity)
    }

    override fun onActivityPaused(activity: Activity) {
        if (foreground?.get() === activity) foreground = null
        if (clickOwner?.get() === activity) clickOwner = null
    }

    override fun onActivityStopped(activity: Activity) {
        if (popup?.ownerActivity === activity) popup?.dismiss()
    }

    override fun onActivityDestroyed(activity: Activity) = onActivityStopped(activity)
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit

    fun shutdown() {
        application.unregisterActivityLifecycleCallbacks(this)
        observers.clear()
        popup?.dismiss()
        tabs.keys.toList().forEach(::detach)
        extensions.keys.toList().forEach(::remove)
    }
}
