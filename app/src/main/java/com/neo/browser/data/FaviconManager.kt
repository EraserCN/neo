package com.neo.browser.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class FaviconManager(context: Context) {

    private val cacheDir = File(context.filesDir, "favicons").apply { mkdirs() }
    private val memoryCache = LruCache<String, Bitmap>(48)
    private val retryAfter = LruCache<String, Long>(48)
    // Limit scrolling bursts and coalesce concurrent binds for the same site.
    private val requests = Semaphore(5)
    private val locks = Array(32) { Mutex() }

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
        val key = url.toHttpUrlOrNull()?.let(SiteIcons::key) ?: return null
        return cached(key)
    }

    private fun cached(key: String): Bitmap? {
        memoryCache.get(key)?.let { return it }
        val file = File(cacheDir, "$key.png")
        if (!file.isFile) return null
        val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        memoryCache.put(key, bitmap)
        return bitmap
    }

    fun saveFavicon(url: String, bitmap: Bitmap) {
        val key = url.toHttpUrlOrNull()?.let(SiteIcons::key) ?: return
        memoryCache.put(key, bitmap)
        retryAfter.remove(key)
        try {
            FileOutputStream(File(cacheDir, "$key.png")).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } catch (_: IOException) {
            // The in-memory icon remains usable when disk storage is unavailable.
        }
    }

    suspend fun fetchFavicon(url: String): Bitmap? {
        val page = url.toHttpUrlOrNull() ?: return null
        val key = SiteIcons.key(page)
        memoryCache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            val lock = locks[(key.hashCode() and Int.MAX_VALUE) % locks.size]
            lock.withLock {
                cached(key)?.let { return@withLock it }
                if ((retryAfter.get(key) ?: 0L) > SystemClock.elapsedRealtime()) return@withLock null
                requests.withPermit {
                    val bitmap = discoverIcons(page).firstNotNullOfOrNull { candidate ->
                        currentCoroutineContext().ensureActive()
                        downloadBitmap(candidate)
                    }
                    if (bitmap != null) saveFavicon(url, bitmap)
                    else retryAfter.put(key, SystemClock.elapsedRealtime() + 30_000L)
                    bitmap
                }
            }
        }
    }

    private fun request(url: HttpUrl) = Request.Builder()
        .url(url)
        .header(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        )
        .build()

    private fun discoverIcons(page: HttpUrl): List<HttpUrl> {
        return try {
            client.newCall(request(page)).execute().use { response ->
                val type = response.header("Content-Type").orEmpty()
                val head = if (response.isSuccessful && (type.isEmpty() || type.contains("html", ignoreCase = true))) {
                    response.peekBody(64 * 1024L).string()
                } else ""
                SiteIcons.candidates(response.request.url, head, page)
            }
        } catch (_: IOException) {
            SiteIcons.candidates(page, "")
        }
    }

    private fun downloadBitmap(url: HttpUrl): Bitmap? {
        return try {
            client.newCall(request(url)).execute().use { response ->
                if (!response.isSuccessful) return null
                val limit = 2 * 1024 * 1024
                val bytes = response.peekBody(limit + 1L).bytes()
                if (bytes.isEmpty() || bytes.size > limit) return null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth !in 1..2048 || bounds.outHeight !in 1..2048) return null
                bounds.inJustDecodeBounds = false
                bounds.inSampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / bounds.inSampleSize > 256) {
                    bounds.inSampleSize *= 2
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            }
        } catch (_: IOException) {
            null
        }
    }
}
