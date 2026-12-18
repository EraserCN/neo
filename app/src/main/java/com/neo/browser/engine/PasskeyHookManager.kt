package com.neo.browser.engine

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Manages the optional GMS FIDO hook module (LSPosed) that enables web passkeys.
 *
 * The hook is NOT bundled in the main APK: it is a separate LSPosed module
 * (com.neo.tools.gmsfidohook) downloaded on demand from a GitHub Release
 * permalink and installed via the system package installer. After installation
 * the user must still enable the module and scope it to Google Play Services
 * in LSPosed; the in-app toggle records the user's intent so the WebAuthn flow
 * can fail gracefully (toast / install dialog) instead of silently doing nothing
 * or crashing.
 */
object PasskeyHookManager {

    const val HOOK_PACKAGE = "com.neo.tools.gmsfidohook"

    private const val PREFS_NAME = "neo_passkey_prefs"
    private const val KEY_INSTALL_PROMPTED = "install_prompted"
    private const val KEY_HOOK_URL = "hook_download_url"

    /**
     * Permalink to the standalone hook release. The release uses a fixed
     * prerelease tag (so it never becomes the "latest" release that the Gecko
     * plugin download relies on); the asset is replaced in place on updates.
     */
    const val DEFAULT_HOOK_DOWNLOAD_URL =
        "https://github.com/EraserCN/neo/releases/download/gms-fido-hook/neo-gms-fido-hook.apk"

    fun isHookInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(HOOK_PACKAGE, 0)
            true
        } catch (t: Throwable) {
            false
        }
    }

    fun getHookDownloadUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_HOOK_URL, DEFAULT_HOOK_DOWNLOAD_URL)
            ?: DEFAULT_HOOK_DOWNLOAD_URL
    }

    fun setHookDownloadUrl(context: Context, url: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_HOOK_URL, url.trim()).apply()
    }

    /** Whether the one-time "install passkey support" dialog has already been shown. */
    fun wasInstallPrompted(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_INSTALL_PROMPTED, false)
    }

    fun markInstallPrompted(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_INSTALL_PROMPTED, true).apply()
    }

    /** Launches the system uninstaller for the hook module. Returns false if no handler. */
    fun uninstallHook(context: Context): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$HOOK_PACKAGE"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            false
        }
    }
}
