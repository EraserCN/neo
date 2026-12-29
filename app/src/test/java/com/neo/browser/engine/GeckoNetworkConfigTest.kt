package com.neo.browser.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GeckoNetworkConfigTest {
    @get:Rule val files = TemporaryFolder()

    private val config get() = File(files.root, "gecko_debug_config.yml")
    private val base = "prefs:\n  extensions.webextensions.remote: false\n"
    private val legacy = base + """
          network.http.http3.enable: false
          network.proxy.type: 1
          network.proxy.http: "127.0.0.1"
          network.proxy.http_port: 39131
          network.proxy.ssl: "127.0.0.1"
          network.proxy.ssl_port: 39131
          network.proxy.no_proxies_on: ""
    """.trimIndent().prependIndent("  ") + "\n"

    @Test fun upgradeRemovesTheOldProxyBeforeGeckoReusesTheConfig() {
        val custom = "  network.dns.disableIPv6: false\n"
        config.writeText(legacy + custom)
        migrateLegacyGeckoConfig(files.root)
        assertEquals(base + custom, config.readText())
        migrateLegacyGeckoConfig(files.root)
        assertEquals(base + custom, config.readText())
        assertEquals(listOf(config.name), files.root.list()!!.toList())
    }

    @Test fun freshInstallLeavesConfigurationToThePlugin() {
        migrateLegacyGeckoConfig(files.root)
        assertFalse(config.exists())
    }

    @Test fun onlyExactLegacyTemplatesWithoutPortsAreRegenerated() {
        for (template in listOf(
            "prefs:\n  xpinstall.signatures.required:\n    value: false\n",
            "prefs:\n  xpinstall.signatures.required: false\n" +
                "  extensions.webextensions.remote: false\n  network.http.http3.enable: false\n"
        )) {
            config.writeText(template)
            migrateLegacyGeckoConfig(files.root)
            assertFalse(config.exists())

            val custom = template + "  network.dns.disableIPv6: false\n"
            config.writeText(custom)
            migrateLegacyGeckoConfig(files.root)
            assertEquals(custom, config.readText())
        }
    }

    @Test fun unrelatedNetworkSettingsRemainUntouched() {
        for (original in listOf(
            base,
            legacy.replace("127.0.0.1", "proxy.example.test"),
            legacy.replace("39131", "0"),
            legacy.replace("ssl_port: 39131", "ssl_port: 39132"),
            legacy.replace("proxy.type: 1", "proxy.type: 5"),
            legacy.replace("no_proxies_on: \"\"", "no_proxies_on: \"localhost\"")
        )) {
            config.writeText(original)
            migrateLegacyGeckoConfig(files.root)
            assertEquals(original, config.readText())
        }
    }
}
