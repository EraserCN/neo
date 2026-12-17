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

    fun isPluginInstalled(context: Context): Boolean {
        return try {
            val pm = context.packageManager
            pm.getPackageInfo(PLUGIN_PACKAGE, 0)
            @Suppress("DEPRECATION")
            pm.checkSignatures(context.packageName, PLUGIN_PACKAGE) == PackageManager.SIGNATURE_MATCH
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

    fun injectPluginIfNeeded(baseContext: Context) {
        if (getPreferredEngine(baseContext) != EngineType.GECKO) return
        if (!isPluginInstalled(baseContext)) {
            setPreferredEngine(baseContext, EngineType.WEBVIEW)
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
