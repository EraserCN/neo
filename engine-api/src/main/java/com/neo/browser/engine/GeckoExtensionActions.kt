package com.neo.browser.engine

import android.app.Activity

/** Optional capabilities, separate from the ABI used by already installed engine APKs. */
interface GeckoExtensionActions {
    /** Dispatch an enabled action against the selected tab, using the foreground host for any popup. */
    fun showExtensionAction(activity: Activity, extId: String): Boolean

    /** The native action can become available after installation has completed. Returns an unsubscribe callback. */
    fun observeExtensionChanges(observer: () -> Unit): () -> Unit
}

interface GeckoExtensionTab {
    /** Selection in the browser's tab strip is independent of Activity pause/resume. */
    fun setExtensionTabActive(active: Boolean)
}
