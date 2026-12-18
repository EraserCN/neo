package com.neo.browser.ui

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.neo.browser.NeoApp
import com.neo.browser.R
import com.neo.browser.engine.PasskeyHookManager
import com.neo.browser.engine.WebAuthnActivityResult

/**
 * Transparent helper activity that launches a GMS credential PendingIntent
 * for result (GeckoView WebAuthn / passkey flows) and hands the returned
 * intent back to the GeckoRuntime activity delegate via
 * [WebAuthnActivityResult]. Shows no UI of its own.
 */
class GeckoWebAuthnActivity : Activity() {

    private var requestCode = -1
    private var resolved = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestCode = intent.getIntExtra(EXTRA_REQUEST_CODE, -1)
        @Suppress("DEPRECATION")
        val pending = if (android.os.Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_PENDING, PendingIntent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_PENDING)
        }
        if (requestCode == -1 || pending == null) {
            resolved = true
            finish()
            return
        }
        // Passkey support gate: GeckoView routes every web credential request
        // through here. When the user hasn't enabled passkey support or the GMS
        // hook module isn't installed, GMS would silently reject (no dialog), so
        // cancel the promise and inform the user instead of failing silently.
        val enabled = (applicationContext as? NeoApp)
            ?.browserRepository?.settings?.value?.passkeySupportEnabled ?: false
        if (!enabled || !PasskeyHookManager.isHookInstalled(this)) {
            resolved = true
            // Resolve with an empty (non-null) Intent: GeckoView's
            // WebAuthnTokenManager calls intent.hasExtra() without a null check,
            // so resolving with null crashes with an uncaught NPE. An intent
            // without credential extras takes the graceful "no credential data"
            // path (web promise rejected, same as a user cancel).
            WebAuthnActivityResult.resolve(requestCode, Intent())
            if (!PasskeyHookManager.wasInstallPrompted(this)) {
                PasskeyHookManager.markInstallPrompted(this)
                showInstallDialog()
            } else {
                Toast.makeText(this, R.string.passkey_not_enabled_toast, Toast.LENGTH_LONG).show()
                finish()
            }
            return
        }
        runOnUiThread {
            try {
                Log.i("neo-webauthn", "launching intentSender code=" + requestCode)
                startIntentSenderForResult(
                    pending.intentSender, requestCode, null, 0, 0, 0, null
                )
            } catch (t: Throwable) {
                Log.w("neo-webauthn", "startIntentSender failed", t)
                resolved = true
                WebAuthnActivityResult.resolve(requestCode, Intent())
                finish()
            }
        }
    }

    private fun showInstallDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.passkey_install_dialog_title)
            .setMessage(R.string.passkey_install_dialog_message)
            .setPositiveButton(R.string.passkey_install_dialog_go) { _, _ ->
                startActivity(Intent(this, SettingsActivity::class.java))
                finish()
            }
            .setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == this.requestCode && !resolved) {
            resolved = true
            Log.i(
                "neo-webauthn",
                "onActivityResult code=" + requestCode + " result=" + resultCode + " data=" + (data != null)
            )
            WebAuthnActivityResult.resolve(this.requestCode, data ?: Intent())
            finish()
        }
    }

    override fun onDestroy() {
        if (!resolved && requestCode != -1) {
            resolved = true
            WebAuthnActivityResult.resolve(requestCode, Intent())
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_REQUEST_CODE = "neo_webauthn_request_code"
        const val EXTRA_PENDING = "neo_webauthn_pending_intent"
    }
}
