package com.neo.browser.engine

import android.content.Intent

/**
 * In-process registry bridging the GeckoView WebAuthn activity delegate
 * (plugin process side) and the transparent result-capturing activity
 * (app side). The plugin registers a promise per request code; the activity
 * resolves it with the intent returned by the credential UI, or null on
 * cancel.
 */
object WebAuthnActivityResult {

    private val pending = mutableMapOf<Int, (Intent?) -> Unit>()

    fun register(requestCode: Int, onResult: (Intent?) -> Unit) {
        pending[requestCode] = onResult
    }

    fun resolve(requestCode: Int, intent: Intent?) {
        pending.remove(requestCode)?.invoke(intent)
    }
}
