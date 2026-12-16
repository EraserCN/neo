package com.neo.browser.extensions

import java.util.UUID

data class ContentScriptRule(
    val matches: List<String> = emptyList(),
    val excludeMatches: List<String> = emptyList(),
    val includeGlobs: List<String> = emptyList(),
    val excludeGlobs: List<String> = emptyList(),
    val js: List<String> = emptyList(),
    val css: List<String> = emptyList(),
    val runAt: String = "document_idle",
    val allFrames: Boolean = false
)

data class BackgroundConfig(
    val scripts: List<String> = emptyList(),
    val page: String? = null,
    val serviceWorker: String? = null,
    val isModule: Boolean = false
)

data class ActionConfig(
    val defaultTitle: String = "",
    val defaultPopup: String? = null,
    val defaultIcon: String? = null
)

data class DnrRule(
    val id: Int,
    val priority: Int = 1,
    val actionType: String = "block", // block | allow | redirect
    val redirectUrl: String? = null,
    val urlFilter: String? = null,
    val regexFilter: String? = null,
    val requestDomains: List<String> = emptyList(),
    val excludedRequestDomains: List<String> = emptyList(),
    val resourceTypes: List<String> = emptyList()
)

data class ExtensionContextMenuItem(
    val extensionId: String,
    val id: String,
    val title: String,
    val contexts: List<String> = listOf("all")
)

data class ExtensionLogEntry(
    val timestamp: Long = System.currentTimeMillis(),
    val level: String,
    val source: String,
    val message: String
)

enum class ExtensionSource {
    LOCAL_XPI,
    AMO,
    BUILTIN
}

data class InstalledExtension(
    val id: String,
    val uuid: String = UUID.randomUUID().toString(),
    val name: String,
    val version: String,
    val description: String = "",
    val author: String = "",
    val manifestVersion: Int = 2,
    val installDir: String,
    val iconRelativePath: String? = null,
    val enabled: Boolean = true,
    val source: ExtensionSource = ExtensionSource.LOCAL_XPI,
    val sourceUrl: String? = null,
    val installedAt: Long = System.currentTimeMillis(),
    val permissions: List<String> = emptyList(),
    val hostPermissions: List<String> = emptyList(),
    val contentScripts: List<ContentScriptRule> = emptyList(),
    val background: BackgroundConfig? = null,
    val action: ActionConfig? = null,
    val optionsPage: String? = null,
    val defaultLocale: String? = null,
    val staticDnrRuleFiles: List<String> = emptyList(),
    val rawManifestJson: String = "{}"
) {
    val virtualOrigin: String
        get() = "https://$uuid.neo-ext.local"

    fun resolveVirtualUrl(relativePath: String): String {
        val clean = relativePath.trimStart('/')
        return "$virtualOrigin/$clean"
    }
}

data class ExtensionBadgeState(
    val text: String = "",
    val color: String = "#2563EB",
    val title: String? = null
)
