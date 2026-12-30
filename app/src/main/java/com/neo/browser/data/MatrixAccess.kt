package com.neo.browser.data

import android.content.Context
import java.io.File
import java.io.IOException

/** Opening the hidden section alone never enables the theme. */
internal class MatrixAccess(private val optIn: File) {
    var unlocked = false
        private set

    fun unlock() {
        unlocked = true
    }

    fun restore(settings: BrowserSettings): BrowserSettings {
        if (!settings.matrixThemeEnabled) return settings
        if (!optIn.isFile) return settings.copy(matrixThemeEnabled = false)
        unlocked = true
        return settings
    }

    fun setEnabled(enabled: Boolean): Boolean {
        if (enabled && !unlocked) return false
        return try {
            if (enabled) optIn.isFile || optIn.createNewFile()
            else !optIn.exists() || optIn.delete()
        } catch (_: IOException) {
            false
        }
    }

    companion object {
        fun open(context: Context): MatrixAccess {
            // Backups may contain both settings.json and the old unlock preference.
            val access = MatrixAccess(File(context.noBackupFilesDir, "matrix_enabled"))
            val legacy = context.getSharedPreferences("neo_easter_egg", Context.MODE_PRIVATE)
            val key = "matrix_theme_unlocked"
            if (legacy.getBoolean(key, false)) {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                if (isUpgrade(info.firstInstallTime, info.lastUpdateTime)) {
                    try {
                        access.optIn.createNewFile()
                    } catch (_: IOException) {
                        return access // Keep the old preference to retry migration on the next launch.
                    }
                }
                legacy.edit().remove(key).apply()
            }
            return access
        }

        internal fun isUpgrade(installed: Long, updated: Long): Boolean =
            installed > 0L && updated > installed
    }
}
