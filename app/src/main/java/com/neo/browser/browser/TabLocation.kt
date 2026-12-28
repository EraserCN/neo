package com.neo.browser.browser

/** The address bar can show a request before there is a document safe to restore. */
internal class TabLocation {
    var currentUrl = BrowserTab.HOME_URL
        private set
    var sessionUrl = BrowserTab.HOME_URL
        private set
    val isHome get() = currentUrl == BrowserTab.HOME_URL
    var awaitingFirstDocument = false
        private set

    fun request(url: String, restoring: Boolean, keepVisibleDocument: Boolean) {
        if (restoring) sessionUrl = url
        // A new tab (or the native home screen) has no visible document to keep.
        if (isHome) awaitingFirstDocument = true
        if (awaitingFirstDocument || !keepVisibleDocument) currentUrl = url
    }

    fun started(url: String) {
        currentUrl = url
    }

    fun commit(url: String) {
        currentUrl = url
        sessionUrl = url
        awaitingFirstDocument = false
    }

    fun home(keepSavedPage: Boolean = false) {
        currentUrl = BrowserTab.HOME_URL
        if (!keepSavedPage) sessionUrl = BrowserTab.HOME_URL
        awaitingFirstDocument = false
    }
}
