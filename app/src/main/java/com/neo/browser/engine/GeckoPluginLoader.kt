package com.neo.browser.engine

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.os.Build
import android.os.Process
import dalvik.system.BaseDexClassLoader
import java.io.File
import kotlin.system.exitProcess

object GeckoPluginLoader {

    const val PLUGIN_PACKAGE = "com.neo.browser.gecko"
    private const val PREFS_NAME = "neo_engine_prefs"
    private const val KEY_PREFERRED_ENGINE = "preferred_engine"
    private const val KEY_PLUGIN_URL = "gecko_plugin_download_url"
    private const val KEY_PLUGIN_UPDATE_PROMPTED = "gecko_plugin_update_prompted_code"
    const val DEFAULT_PLUGIN_DOWNLOAD_URL =
        "https://github.com/EraserCN/neo/releases/latest/download/neo-gecko-engine.apk"

    private const val GECKO_RUNTIME_IMPL_CLASS = "com.neo.browser.gecko.GeckoEngineRuntimeImpl"

    @Volatile
    var isGeckoInjected: Boolean = false
        private set

    @Volatile
    var pluginApkPath: String? = null
        private set

    @Volatile
    var injectionError: String? = null
        private set

    fun getPreferredEngine(context: Context): EngineType {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return EngineType.fromId(prefs.getString(KEY_PREFERRED_ENGINE, EngineType.WEBVIEW.id))
    }

    fun setPreferredEngine(context: Context, engineType: EngineType) {
        android.util.Log.i(
            "NeoDiag",
            "setPreferredEngine -> $engineType (trace: ${
                Thread.currentThread().stackTrace.take(6).joinToString(" | ") { it.methodName }
            })"
        )
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFERRED_ENGINE, engineType.id)
            .commit()
    }

    fun getPluginDownloadUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_PLUGIN_URL, DEFAULT_PLUGIN_DOWNLOAD_URL)
            ?: DEFAULT_PLUGIN_DOWNLOAD_URL
    }

    fun setPluginDownloadUrl(context: Context, url: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PLUGIN_URL, url.trim())
            .apply()
    }

    /**
     * 插件是否与主应用同签名。
     * Android 15+（targetSdk 35）上 PackageManager.checkSignatures 已废弃且行为不可靠
     * （实测同签名也返回 SIGNATURE_NO_MATCH=-3），改用 PackageInfoSignatures API；
     * 旧版本回退 checkSignatures。
     */
    fun isPluginSignedLikeApp(context: Context): Boolean {
        val pm = context.packageManager
        // 1) Android 15+ 推荐 API（运行时反射，本地 SDK 可能没有编译期存根）
        try {
            val m = pm.javaClass.getMethod(
                "getPackageInfoSignatures", String::class.java, Int::class.javaPrimitiveType
            )

            @Suppress("UNCHECKED_CAST")
            val appSigs = m.invoke(pm, context.packageName, 0) as Array<String?>?

            @Suppress("UNCHECKED_CAST")
            val plugSigs = m.invoke(pm, PLUGIN_PACKAGE, 0) as Array<String?>?
            val a = appSigs?.firstOrNull()
            val b = plugSigs?.firstOrNull()
            android.util.Log.i("NeoDiag", "getPackageInfoSignatures: a=${a?.hashCode()} b=${b?.hashCode()}")
            if (a != null && b != null) return a == b
        } catch (t: Throwable) {
            android.util.Log.w("NeoDiag", "getPackageInfoSignatures path failed: ${t.javaClass.simpleName}")
        }
        // 2) 回退：GET_SIGNATURES 逐证书比对
        return try {
            @Suppress("DEPRECATION")
            val appInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)

            @Suppress("DEPRECATION")
            val plugInfo = pm.getPackageInfo(PLUGIN_PACKAGE, PackageManager.GET_SIGNATURES)
            val a = appInfo.signatures?.firstOrNull() ?: return false
            val b = plugInfo.signatures?.firstOrNull() ?: return false
            android.util.Log.i("NeoDiag", "GET_SIGNATURES fallback: a=${a.hashCode()} b=${b.hashCode()} eq=${a == b}")
            a == b
        } catch (t: Throwable) {
            android.util.Log.w("NeoDiag", "isPluginSignedLikeApp failed", t)
            false
        }
    }

    fun isPluginInstalled(context: Context): Boolean {
        return try {
            context.packageManager.getPackageInfo(PLUGIN_PACKAGE, 0)
            isPluginSignedLikeApp(context)
        } catch (_: Exception) {
            false
        }
    }

    fun getPluginVersion(context: Context): String? {
        return try {
            context.packageManager.getPackageInfo(PLUGIN_PACKAGE, 0).versionName
        } catch (_: Exception) {
            null
        }
    }

    /** 已安装 Gecko 插件的 versionCode（未安装返回 0）。 */
    fun getPluginVersionCode(context: Context): Int {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(PLUGIN_PACKAGE, 0).versionCode
        } catch (_: Exception) {
            0
        }
    }

    private fun currentAppVersionCode(context: Context): Int {
        return try {
            val pi = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode.toInt() else {
                @Suppress("DEPRECATION")
                pi.versionCode
            }
        } catch (_: Exception) {
            0
        }
    }

    /**
     * Gecko 插件是否已安装但落后于当前应用版本。
     * 约定：插件与主应用同版本发布（plugin versionCode == app versionCode），
     * 因此插件 versionCode 低于应用 versionCode 即说明插件来自旧版本、缺少新内核特性。
     */
    fun isPluginOutdated(context: Context): Boolean {
        if (getPreferredEngine(context) != EngineType.GECKO) return false
        if (!isPluginInstalled(context)) return false
        val appCode = currentAppVersionCode(context)
        if (appCode <= 0) return false
        return getPluginVersionCode(context) < appCode
    }

    /** 是否已就当前应用版本提示过插件更新（避免重复弹窗）。 */
    fun wasPluginUpdatePrompted(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val appCode = currentAppVersionCode(context)
        return appCode > 0 && prefs.getInt(KEY_PLUGIN_UPDATE_PROMPTED, 0) >= appCode
    }

    fun markPluginUpdatePrompted(context: Context) {
        val appCode = currentAppVersionCode(context)
        if (appCode <= 0) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PLUGIN_UPDATE_PROMPTED, appCode)
            .apply()
    }

    fun injectPluginIfNeeded(baseContext: Context) {
        var pref = getPreferredEngine(baseContext)
        // 一次性迁移：旧版本因 checkSignatures 误判把偏好静默重置为 WEBVIEW，
        // 但插件其实已安装且签名匹配 —— 恢复用户原本的 Gecko 偏好。
        if (pref != EngineType.GECKO && isPluginInstalled(baseContext)) {
            android.util.Log.i("NeoDiag", "migrating preferred engine WEBVIEW -> GECKO (plugin installed & signed)")
            setPreferredEngine(baseContext, EngineType.GECKO)
            pref = EngineType.GECKO
        }
        if (pref != EngineType.GECKO) return
        if (!isPluginInstalled(baseContext)) {
            // 插件缺失/签名不符：本次会话回退 WebView，但保留用户偏好，
            // 插件修复后无需用户手动重新切换。
            android.util.Log.w(
                "NeoDiag",
                "gecko plugin unavailable (missing or signature mismatch), falling back to WebView for this session"
            )
            return
        }
        try {
            val appInfo = baseContext.packageManager.getApplicationInfo(PLUGIN_PACKAGE, 0)
            val apkPath = appInfo.sourceDir
            val nativeDir = appInfo.nativeLibraryDir

            injectIntoClassLoader(baseContext.classLoader, apkPath, nativeDir)
            injectAssetPath(baseContext.assets, apkPath)
            preloadGeckoNativeLibs(nativeDir)
            pluginApkPath = apkPath
            isGeckoInjected = true
            injectionError = null
        } catch (t: Throwable) {
            isGeckoInjected = false
            injectionError = t.message ?: t.javaClass.simpleName
            setPreferredEngine(baseContext, EngineType.WEBVIEW)
        }
    }

    @SuppressLint("DiscouragedPrivateApi")
    private fun injectIntoClassLoader(
        classLoader: ClassLoader,
        apkPath: String,
        nativeDir: String?
    ) {
        val baseDexLoader = classLoader as? BaseDexClassLoader
            ?: throw IllegalStateException("Unsupported ClassLoader: ${classLoader.javaClass.name}")
        val pathListField = BaseDexClassLoader::class.java.getDeclaredField("pathList").apply {
            isAccessible = true
        }
        val pathList = pathListField.get(baseDexLoader)
            ?: throw IllegalStateException("DexPathList is null")
        val pathListClass = pathList.javaClass

        // 1. Inject DEX elements from plugin APK
        val dexElementsField = pathListClass.getDeclaredField("dexElements").apply {
            isAccessible = true
        }
        val existingDexElements = dexElementsField.get(pathList) as Array<*>

        val pluginFiles = listOf(File(apkPath))
        val suppressedExceptions = ArrayList<java.io.IOException>()
        val makeDexElements = pathListClass.getDeclaredMethod(
            "makeDexElements",
            List::class.java,
            File::class.java,
            List::class.java,
            ClassLoader::class.java
        ).apply { isAccessible = true }

        val newDexElements = makeDexElements.invoke(
            null,
            pluginFiles,
            null,
            suppressedExceptions,
            baseDexLoader
        ) as Array<*>

        val mergedDex = java.lang.reflect.Array.newInstance(
            existingDexElements.javaClass.componentType!!,
            existingDexElements.size + newDexElements.size
        ) as Array<Any?>
        System.arraycopy(existingDexElements, 0, mergedDex, 0, existingDexElements.size)
        System.arraycopy(newDexElements, 0, mergedDex, existingDexElements.size, newDexElements.size)
        dexElementsField.set(pathList, mergedDex)

        // 2. Inject native library directory from plugin APK
        if (!nativeDir.isNullOrBlank()) {
            val nativeFile = File(nativeDir)
            val nativeDirsField = pathListClass.getDeclaredField("nativeLibraryDirectories").apply {
                isAccessible = true
            }

            @Suppress("UNCHECKED_CAST")
            val existingDirs = nativeDirsField.get(pathList) as MutableList<File>
            if (!existingDirs.contains(nativeFile)) {
                existingDirs.add(nativeFile)
            }

            val nativeElementsField = pathListClass.getDeclaredField("nativeLibraryPathElements").apply {
                isAccessible = true
            }
            val existingNativeElements = nativeElementsField.get(pathList) as Array<*>
            val makePathElements = try {
                pathListClass.getDeclaredMethod("makePathElements", List::class.java).apply {
                    isAccessible = true
                }
            } catch (_: NoSuchMethodException) {
                null
            }
            if (makePathElements != null) {
                val newNativeElements = makePathElements.invoke(null, listOf(nativeFile)) as Array<*>
                val mergedNative = java.lang.reflect.Array.newInstance(
                    existingNativeElements.javaClass.componentType!!,
                    existingNativeElements.size + newNativeElements.size
                ) as Array<Any?>
                System.arraycopy(
                    existingNativeElements,
                    0,
                    mergedNative,
                    0,
                    existingNativeElements.size
                )
                System.arraycopy(
                    newNativeElements,
                    0,
                    mergedNative,
                    existingNativeElements.size,
                    newNativeElements.size
                )
                nativeElementsField.set(pathList, mergedNative)
            }
        }
    }

    @SuppressLint("DiscouragedPrivateApi")
    fun injectAssetPath(assets: AssetManager, apkPath: String) {
        try {
            val addAssetPath = AssetManager::class.java.getDeclaredMethod(
                "addAssetPath",
                String::class.java
            ).apply { isAccessible = true }
            addAssetPath.invoke(assets, apkPath)
        } catch (_: Throwable) {
        }
    }

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    private fun preloadGeckoNativeLibs(nativeDir: String?) {
        if (nativeDir.isNullOrBlank()) return
        val dir = File(nativeDir)
        if (!dir.exists()) return
        val orderedLibs = listOf(
            "libmozglue.so",
            "libfreebl3.so",
            "libsoftokn3.so",
            "libnss3.so",
            "liblgpllibs.so",
            "libmozavutil.so",
            "libmozavcodec.so",
            "libgkcodecs.so"
        )
        for (libName in orderedLibs) {
            val f = File(dir, libName)
            if (f.exists()) {
                try {
                    System.load(f.absolutePath)
                } catch (_: Throwable) {
                }
            }
        }
    }

    fun loadGeckoRuntime(): GeckoEngineRuntime? {
        if (!isGeckoInjected) return null
        return try {
            val clazz = Class.forName(GECKO_RUNTIME_IMPL_CLASS)
            clazz.getDeclaredConstructor().newInstance() as GeckoEngineRuntime
        } catch (t: Throwable) {
            injectionError = t.message ?: t.javaClass.simpleName
            null
        }
    }

    fun restartApp(context: Context) {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
        if (launchIntent != null) {
            context.startActivity(launchIntent)
        }
        Process.killProcess(Process.myPid())
        exitProcess(0)
    }
}
