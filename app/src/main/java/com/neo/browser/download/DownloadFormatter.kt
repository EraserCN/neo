package com.neo.browser.download

import android.content.Context
import com.neo.browser.R
import java.util.Locale

object DownloadFormatter {
    fun formatBytes(bytes: Long, context: Context? = null): String {
        if (bytes < 0) return context?.getString(R.string.dl_unknown_size) ?: "未知大小"
        if (bytes < 1024) return "${bytes} B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.2f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0) return "0 KB/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatEta(seconds: Long): String {
        if (seconds < 0) return "--"
        if (seconds < 60) return "剩余 ${seconds}秒"
        val m = seconds / 60
        val s = seconds % 60
        if (m < 60) return "剩余 ${m}分${s}秒"
        val h = m / 60
        val rm = m % 60
        return "剩余 ${h}时${rm}分"
    }
}
