package com.neo.browser.extensions

import android.net.Uri
import com.neo.browser.NeoApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/** Every entry point, including completed downloads, must use the active engine. */
object XpiInstaller {
    private val installLock = Mutex()

    suspend fun install(app: NeoApp, uri: Uri): String = install(
        app, app.activeEngineType.id, ExtensionSource.LOCAL_XPI, uri.toString()
    ) {
        require(uri.scheme == "content" || uri.scheme == "file") { "请选择本地扩展文件" }
        app.contentResolver.openInputStream(uri) ?: error("无法打开扩展文件")
    }

    suspend fun installDownload(app: NeoApp, file: File, url: String, engineId: String): String =
        install(app, engineId, ExtensionSource.AMO, url) { file.inputStream() }

    private suspend fun install(
        app: NeoApp,
        engineId: String,
        source: ExtensionSource,
        url: String,
        open: () -> InputStream
    ): String = withContext(Dispatchers.IO) {
        installLock.withLock {
            check(app.activeEngineType.id == engineId) { "内核已切换，请切回原内核后重试" }
            val runtime = app.geckoRuntime
            if (runtime == null) {
                open().use { app.extensionManager.installXpiStream(it, source, url).name }
            } else {
                // The native installer reads its file asynchronously and requires a .xpi suffix.
                val tmp = File.createTempFile("install-", ".xpi", app.cacheDir)
                try {
                    open().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                    withContext(Dispatchers.Main.immediate) {
                        suspendCoroutine<String> { result ->
                            runtime.installXpiFile(tmp) { ok, name ->
                                if (ok) result.resume(name ?: "Firefox 扩展")
                                else result.resumeWithException(IllegalStateException(name ?: "安装失败"))
                            }
                        }
                    }
                } finally {
                    tmp.delete()
                }
            }
        }
    }
}
