package com.neo.browser.extensions

import android.content.Context
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream

class ExtensionInstaller(private val context: Context) {

    private val extensionsRoot = File(context.filesDir, "extensions").apply { mkdirs() }

    fun installFromFile(
        xpiFile: File,
        source: ExtensionSource = ExtensionSource.LOCAL_XPI,
        sourceUrl: String? = null
    ): InstalledExtension {
        FileInputStream(xpiFile).use { input ->
            return installFromStream(input, source, sourceUrl)
        }
    }

    fun installFromStream(
        inputStream: InputStream,
        source: ExtensionSource = ExtensionSource.LOCAL_XPI,
        sourceUrl: String? = null
    ): InstalledExtension {
        val tempDir = File(context.cacheDir, "xpi_unpack_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val destCanonical = tempDir.canonicalPath + File.separator
            ZipInputStream(inputStream.buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name.replace('\\', '/')
                    if (name.isNotBlank() && !name.startsWith("__MACOSX")) {
                        val outFile = File(tempDir, name)
                        if (!outFile.canonicalPath.startsWith(destCanonical)) {
                            throw SecurityException("不安全的压缩包路径: $name")
                        }
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { out ->
                                zip.copyTo(out)
                            }
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }

            // Support .xpi where files might be nested in a single top folder or at root
            val packageRoot = resolveManifestRoot(tempDir)
                ?: throw IllegalArgumentException("扩展包中未找到 manifest.json，不是有效的 Firefox 扩展 (.xpi)")

            val manifestFile = File(packageRoot, "manifest.json")
            val rawManifest = manifestFile.readText(Charsets.UTF_8)
            val manifestObj = JsonParser.parseString(rawManifest).asJsonObject

            val defaultLocale = manifestObj.get("default_locale")?.asString
            val locales = loadLocales(packageRoot, defaultLocale)

            val rawName = manifestObj.get("name")?.asString ?: "未命名扩展"
            val name = resolveI18n(rawName, locales)
            val rawDesc = manifestObj.get("description")?.asString ?: ""
            val description = resolveI18n(rawDesc, locales)
            val version = manifestObj.get("version")?.asString ?: "1.0.0"
            val author = parseAuthor(manifestObj.get("author"))
            val manifestVersion = manifestObj.get("manifest_version")?.asInt ?: 2

            val geckoId = manifestObj
                .getAsJsonObject("browser_specific_settings")
                ?.getAsJsonObject("gecko")
                ?.get("id")?.asString
                ?: manifestObj.getAsJsonObject("applications")
                    ?.getAsJsonObject("gecko")
                    ?.get("id")?.asString

            val extId = sanitizeId(geckoId ?: "${name}_$version")
            val permissions = manifestObj.getAsJsonArray("permissions")?.mapNotNull {
                if (it.isJsonPrimitive) it.asString else null
            } ?: emptyList()

            val hostPermissions = manifestObj.getAsJsonArray("host_permissions")?.mapNotNull {
                if (it.isJsonPrimitive) it.asString else null
            } ?: emptyList()

            val contentScripts = parseContentScripts(manifestObj)
            val background = parseBackground(manifestObj)
            val action = parseAction(manifestObj, locales, name)
            val iconPath = findBestIcon(manifestObj, action)
            val optionsPage = parseOptionsPage(manifestObj)
            val dnrFiles = parseStaticDnrFiles(manifestObj)

            // Publish a fully parsed package to a new directory. The registry owns the
            // previous directory until the replacement has been committed.
            val targetDir = File(extensionsRoot, UUID.randomUUID().toString())
            check(packageRoot.renameTo(targetDir)) { "无法保存扩展文件" }
            return InstalledExtension(
                id = extId,
                uuid = UUID.randomUUID().toString(),
                name = name,
                version = version,
                description = description,
                author = author,
                manifestVersion = manifestVersion,
                installDir = targetDir.absolutePath,
                iconRelativePath = iconPath,
                enabled = true,
                source = source,
                sourceUrl = sourceUrl,
                permissions = permissions,
                hostPermissions = hostPermissions,
                contentScripts = contentScripts,
                background = background,
                action = action,
                optionsPage = optionsPage,
                defaultLocale = defaultLocale,
                staticDnrRuleFiles = dnrFiles,
                rawManifestJson = rawManifest
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun resolveManifestRoot(dir: File): File? {
        if (File(dir, "manifest.json").exists()) return dir
        val children = dir.listFiles()?.filter { it.isDirectory } ?: return null
        if (children.size == 1 && File(children[0], "manifest.json").exists()) {
            return children[0]
        }
        return null
    }

    private fun parseAuthor(el: JsonElement?): String {
        if (el == null || el.isJsonNull) return ""
        return when {
            el.isJsonPrimitive -> el.asString
            el.isJsonObject -> el.asJsonObject.get("name")?.asString ?: ""
            else -> ""
        }
    }

    private fun parseContentScripts(manifest: JsonObject): List<ContentScriptRule> {
        val arr = manifest.getAsJsonArray("content_scripts") ?: return emptyList()
        return arr.mapNotNull { item ->
            if (!item.isJsonObject) return@mapNotNull null
            val obj = item.asJsonObject
            ContentScriptRule(
                matches = obj.stringList("matches"),
                excludeMatches = obj.stringList("exclude_matches"),
                includeGlobs = obj.stringList("include_globs"),
                excludeGlobs = obj.stringList("exclude_globs"),
                js = obj.stringList("js"),
                css = obj.stringList("css"),
                runAt = obj.get("run_at")?.asString ?: "document_idle",
                allFrames = obj.get("all_frames")?.asBoolean ?: false
            )
        }
    }

    private fun parseBackground(manifest: JsonObject): BackgroundConfig? {
        val bg = manifest.getAsJsonObject("background") ?: return null
        val scripts = bg.stringList("scripts")
        val page = bg.get("page")?.asString
        val serviceWorker = bg.get("service_worker")?.asString
        val isModule = bg.get("type")?.asString == "module"
        if (scripts.isEmpty() && page.isNullOrBlank() && serviceWorker.isNullOrBlank()) {
            return null
        }
        return BackgroundConfig(
            scripts = scripts,
            page = page,
            serviceWorker = serviceWorker,
            isModule = isModule
        )
    }

    private fun parseAction(
        manifest: JsonObject,
        locales: Map<String, String>,
        fallbackName: String
    ): ActionConfig? {
        val obj = manifest.getAsJsonObject("action")
            ?: manifest.getAsJsonObject("browser_action")
            ?: manifest.getAsJsonObject("page_action")
            ?: return null
        val rawTitle = obj.get("default_title")?.asString ?: fallbackName
        val popup = obj.get("default_popup")?.asString
        val icon = extractIconPath(obj.get("default_icon"))
        return ActionConfig(
            defaultTitle = resolveI18n(rawTitle, locales),
            defaultPopup = popup?.trimStart('/'),
            defaultIcon = icon?.trimStart('/')
        )
    }

    private fun findBestIcon(manifest: JsonObject, action: ActionConfig?): String? {
        return extractIconPath(manifest.get("icons"))?.trimStart('/') ?: action?.defaultIcon
    }

    private fun extractIconPath(el: JsonElement?): String? {
        if (el == null || el.isJsonNull) return null
        if (el.isJsonPrimitive) return el.asString
        if (el.isJsonObject) {
            val obj = el.asJsonObject
            val preferredSizes = listOf("128", "96", "64", "48", "32", "16")
            for (size in preferredSizes) {
                obj.get(size)?.asString?.let { return it }
            }
            return obj.entrySet().firstOrNull()?.value?.asString
        }
        return null
    }

    private fun parseOptionsPage(manifest: JsonObject): String? {
        manifest.get("options_page")?.asString?.let { return it.trimStart('/') }
        manifest.getAsJsonObject("options_ui")?.get("page")?.asString?.let {
            return it.trimStart('/')
        }
        return null
    }

    private fun parseStaticDnrFiles(manifest: JsonObject): List<String> {
        val dnr = manifest.getAsJsonObject("declarative_net_request") ?: return emptyList()
        val resources = dnr.getAsJsonArray("rule_resources") ?: return emptyList()
        return resources.mapNotNull { item ->
            if (!item.isJsonObject) return@mapNotNull null
            val obj = item.asJsonObject
            val enabled = obj.get("enabled")?.asBoolean ?: true
            if (enabled) obj.get("path")?.asString?.trimStart('/') else null
        }
    }

    fun loadLocales(packageRoot: File, defaultLocale: String?): Map<String, String> {
        val localesDir = File(packageRoot, "_locales")
        if (!localesDir.exists()) return emptyMap()
        val candidates = listOfNotNull("zh_CN", "zh-CN", "zh", defaultLocale, "en", "en_US")
        val merged = mutableMapOf<String, String>()
        // Load fallback first, then preferred Chinese on top
        for (lang in candidates.reversed()) {
            val msgFile = File(localesDir, "$lang/messages.json")
            if (msgFile.exists()) {
                try {
                    val obj = JsonParser.parseString(msgFile.readText(Charsets.UTF_8)).asJsonObject
                    for ((key, value) in obj.entrySet()) {
                        if (value.isJsonObject) {
                            val entryObj = value.asJsonObject
                            var msg = entryObj.get("message")?.asString ?: continue
                            val placeholders = entryObj.getAsJsonObject("placeholders")
                            if (placeholders != null) {
                                for ((phName, phVal) in placeholders.entrySet()) {
                                    if (phVal.isJsonObject) {
                                        val content = phVal.asJsonObject.get("content")?.asString ?: continue
                                        msg = msg.replace("\$$phName\$", content, ignoreCase = true)
                                    }
                                }
                            }
                            merged[key] = msg
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
        return merged
    }

    private fun resolveI18n(text: String, locales: Map<String, String>): String {
        return Regex("__MSG_([A-Za-z0-9_@]+)__").replace(text) { match ->
            locales[match.groupValues[1]] ?: match.value
        }
    }

    private fun sanitizeId(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
            .take(64)
        return cleaned.ifBlank { "ext_${UUID.randomUUID().toString().take(8)}" }
    }

    private fun JsonObject.stringList(key: String): List<String> {
        val arr = getAsJsonArray(key) ?: return emptyList()
        return arr.mapNotNull { if (it.isJsonPrimitive) it.asString else null }
    }
}
