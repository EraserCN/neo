package com.neo.browser.engine

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Older Neo builds wrote a random loopback port into Gecko's startup preferences.
 * A plugin already on the device will reuse that file, even after an APK upgrade.
 * Migrate Neo-generated settings before starting the runtime, keeping custom prefs.
 */
internal fun migrateLegacyGeckoConfig(filesDir: File) {
    val file = File(filesDir, "gecko_debug_config.yml")
    if (!file.isFile) return
    val lines = file.readLines()
    // Early plugins used nested values. Later builds left HTTP/3 disabled even
    // when the proxy failed to bind. Let the plugin recreate these exact templates.
    if (lines == listOf("prefs:", "  xpinstall.signatures.required:", "    value: false") ||
        lines == listOf(
            "prefs:", "  xpinstall.signatures.required: false",
            "  extensions.webextensions.remote: false", "  network.http.http3.enable: false"
        )
    ) {
        Files.delete(file.toPath())
        return
    }

    val prefs = lines.associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
    val port = prefs["network.proxy.http_port"]?.toIntOrNull() ?: return
    if (port !in 1..65535 ||
        prefs["network.proxy.type"] != "1" ||
        prefs["network.proxy.http"] != "\"127.0.0.1\"" ||
        prefs["network.proxy.ssl"] != "\"127.0.0.1\"" ||
        prefs["network.proxy.ssl_port"]?.toIntOrNull() != port ||
        prefs["network.proxy.no_proxies_on"] != "\"\"" ||
        prefs["network.http.http3.enable"] != "false"
    ) return

    val obsolete = setOf(
        "network.proxy.type", "network.proxy.http", "network.proxy.http_port",
        "network.proxy.ssl", "network.proxy.ssl_port", "network.proxy.no_proxies_on",
        "network.http.http3.enable"
    )
    val remaining = lines.filterNot { it.substringBefore(':').trim() in obsolete }
    val temp = File.createTempFile("gecko-config", ".tmp", filesDir)
    try {
        temp.writeText(remaining.joinToString("\n", postfix = "\n"))
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } finally {
        temp.delete()
    }
}
