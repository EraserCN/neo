package com.neo.browser.gecko

import android.content.Context
import android.net.Uri
import com.neo.browser.engine.EngineTabCallbacks
import com.neo.browser.engine.EngineTabSurface
import com.neo.browser.engine.GeckoEngineRuntime
import com.neo.browser.engine.GeckoExtensionInfo
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import java.io.File

class GeckoEngineRuntimeImpl : GeckoEngineRuntime {

    private var runtime: GeckoRuntime? = null
    private val activeExtensions = LinkedHashMap<String, WebExtension>()

    override fun initialize(appContext: Context) {
        if (runtime != null) return
        val settings = GeckoRuntimeSettings.Builder()
            .javaScriptEnabled(true)
            .consoleOutput(false)
            .build()
        val rt = GeckoRuntime.create(appContext, settings)
        runtime = rt

        // Refresh installed WebExtensions list
        rt.webExtensionController.list().accept({ exts ->
            activeExtensions.clear()
            exts?.forEach { ext ->
                activeExtensions[ext.id] = ext
            }
        }, { })
    }

    override fun createTabSurface(
        activityContext: Context,
        isIncognito: Boolean,
        callbacks: EngineTabCallbacks
    ): EngineTabSurface {
        val rt = runtime ?: throw IllegalStateException("GeckoRuntime not initialized")
        return GeckoTabSurface(activityContext, rt, isIncognito, callbacks)
    }

    override fun clearCache(context: Context) {
        runtime?.storageController?.clearData(StorageController.ClearFlags.ALL_CACHES)
    }

    override fun clearCookies(context: Context) {
        runtime?.storageController?.clearData(StorageController.ClearFlags.SITE_DATA)
    }

    override fun installXpiFile(xpiFile: File, callback: (Boolean, String?) -> Unit) {
        val rt = runtime ?: run {
            callback(false, "GeckoRuntime 未初始化")
            return
        }
        val uri = Uri.fromFile(xpiFile).toString()
        rt.webExtensionController.install(uri).accept({ ext ->
            if (ext != null) {
                activeExtensions[ext.id] = ext
                callback(true, ext.metaData.name ?: ext.id)
            } else {
                callback(false, "扩展安装返回空")
            }
        }, { err ->
            callback(false, err?.message ?: "安装失败")
        })
    }

    override fun uninstallExtension(extId: String, callback: (Boolean) -> Unit) {
        val rt = runtime ?: run {
            callback(false)
            return
        }
        val ext = activeExtensions[extId]
        if (ext == null) {
            callback(false)
            return
        }
        rt.webExtensionController.uninstall(ext).accept({
            activeExtensions.remove(extId)
            callback(true)
        }, {
            callback(false)
        })
    }

    override fun setExtensionEnabled(extId: String, enabled: Boolean, callback: (Boolean) -> Unit) {
        val rt = runtime ?: run {
            callback(false)
            return
        }
        val ext = activeExtensions[extId]
        if (ext == null) {
            callback(false)
            return
        }
        val op = if (enabled) {
            rt.webExtensionController.enable(ext, org.mozilla.geckoview.WebExtensionController.EnableSource.USER)
        } else {
            rt.webExtensionController.disable(ext, org.mozilla.geckoview.WebExtensionController.EnableSource.USER)
        }
        op.accept({ updated ->
            if (updated != null) {
                activeExtensions[updated.id] = updated
            }
            callback(true)
        }, {
            callback(false)
        })
    }

    override fun listExtensions(callback: (List<GeckoExtensionInfo>) -> Unit) {
        val rt = runtime ?: run {
            callback(emptyList())
            return
        }
        rt.webExtensionController.list().accept({ exts ->
            activeExtensions.clear()
            val result = exts?.map { ext ->
                activeExtensions[ext.id] = ext
                GeckoExtensionInfo(
                    id = ext.id,
                    name = ext.metaData.name ?: ext.id,
                    version = ext.metaData.version ?: "",
                    enabled = ext.metaData.enabled,
                    hasAction = true,
                    optionsUrl = ext.metaData.optionsPageUrl
                )
            } ?: emptyList()
            callback(result)
        }, {
            callback(emptyList())
        })
    }

    override fun triggerExtensionAction(extId: String) {
        activeExtensions[extId]?.let { ext ->
            // Open extension options page or action if supported
        }
    }

    override fun getEngineVersion(): String {
        return org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION
    }

    override fun shutdown() {
        runtime?.shutdown()
        runtime = null
    }
}
