package com.neo.browser.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class FaviconManager(context: Context) {

    private val cacheDir = File(context.filesDir, "favicons").apply { mkdirs() }
    private val memoryCache = LruCache<String, Bitmap>(48)
    private val failedHosts = ConcurrentHashMap.newKeySet<String>()

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun trimMemory(evictAll: Boolean) {
        if (evictAll) {
            memoryCache.evictAll()
        } else {
            memoryCache.trimToSize(16)
        }
    }

    fun getCachedFavicon(url: String): Bitmap? {
        val host = extractHost(url) ?: return null
        memoryCache.get(host)?.let { return it }
        val file = File(cacheDir, "${sanitize(host)}.png")
        if (file.exists()) {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            if (bmp != null) {
                memoryCache.put(host, bmp)
                return bmp
            }
        }
        return null
    }

    fun saveFavicon(url: String, bitmap: Bitmap) {
        val host = extractHost(url) ?: return
        memoryCache.put(host, bitmap)
        failedHosts.remove(host)
        try {
            val file = File(cacheDir, "${sanitize(host)}.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
        } catch (_: Exception) {
        }
    }

    suspend fun fetchFavicon(url: String): Bitmap? = withContext(Dispatchers.IO) {
        getCachedFavicon(url)?.let { return@withContext it }
        val host = extractHost(url) ?: return@withContext null
        if (host in failedHosts) return@withContext null

        val uri = try { Uri.parse(url) } catch (_: Exception) { null }
        val scheme = uri?.scheme?.takeIf { it == "http" || it == "https" } ?: "https"
        val baseOrigin = "$scheme://$host"

        // 1. Try parsing <link rel="icon"> / <link rel="apple-touch-icon"> from HTML
        val iconUrlFromHtml = discoverIconFromHtml(url, baseOrigin)
        if (iconUrlFromHtml != null) {
            downloadBitmap(iconUrlFromHtml)?.let { bmp ->
                saveFavicon(url, bmp)
                return@withContext bmp
            }
        }

        // 2. Fallback to /favicon.ico
        downloadBitmap("$baseOrigin/favicon.ico")?.let { bmp ->
            saveFavicon(url, bmp)
            return@withContext bmp
        }

        failedHosts.add(host)
        null
    }

    private fun discoverIconFromHtml(pageUrl: String, baseOrigin: String): String? {
        return try {
            val req = Request.Builder()
                .url(pageUrl)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                )
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val contentType = resp.header("Content-Type").orEmpty()
                if (!contentType.contains("html", ignoreCase = true) && contentType.isNotEmpty()) {
                    return null
                }
                val stream = resp.body?.byteStream() ?: return null
                val buf = ByteArray(24 * 1024)
                var total = 0
                while (total < buf.size) {
                    val read = stream.read(buf, total, buf.size - total)
                    if (read <= 0) break
                    total += read
                }
                val head = String(buf, 0, total, Charsets.UTF_8)
                val linkRegex = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
                var bestHref: String? = null
                var bestPriority = 0
                for (match in linkRegex.findAll(head)) {
                    val tag = match.value
                    val rel = Regex("rel\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                        .find(tag)?.groupValues?.get(1)?.lowercase() ?: continue
                    val href = Regex("href\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                        .find(tag)?.groupValues?.get(1)?.trim() ?: continue
                    val priority = when {
                        rel.contains("apple-touch-icon") -> 3
                        rel == "icon" || rel == "shortcut icon" -> 2
                        rel.contains("icon") -> 1
                        else -> 0
                    }
                    if (priority > bestPriority && !href.startsWith("data:")) {
                        bestPriority = priority
                        bestHref = href
                    }
                }
                bestHref?.let { resolveHref(it, baseOrigin) }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveHref(href: String, baseOrigin: String): String {
        return when {
            href.startsWith("http://") || href.startsWith("https://") -> href
            href.startsWith("//") -> "https:$href"
            href.startsWith("/") -> "$baseOrigin$href"
            else -> "$baseOrigin/$href"
        }
    }

    private fun downloadBitmap(iconUrl: String): Bitmap? {
        return try {
            val req = Request.Builder()
                .url(iconUrl)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                )
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                if (bytes.isEmpty() || bytes.size > 2 * 1024 * 1024) return null
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractHost(url: String): String? =
        try { Uri.parse(url).host?.lowercase()?.takeIf { it.isNotBlank() } } catch (_: Exception) { null }

    private fun sanitize(host: String): String =
        host.replace(Regex("[^a-zA-Z0-9._-]"), "_")
}
