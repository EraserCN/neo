package com.neo.browser.extensions

import java.net.URI

object ExtensionUrlMatcher {

    fun matchesRule(url: String, rule: ContentScriptRule): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return false
        }
        val matched = rule.matches.any { matchesPattern(url, it) }
        if (!matched) return false

        if (rule.excludeMatches.any { matchesPattern(url, it) }) {
            return false
        }
        if (rule.includeGlobs.isNotEmpty() && rule.includeGlobs.none { matchesGlob(url, it) }) {
            return false
        }
        if (rule.excludeGlobs.any { matchesGlob(url, it) }) {
            return false
        }
        return true
    }

    fun matchesPattern(url: String, pattern: String): Boolean {
        val p = pattern.trim()
        if (p == "<all_urls>") {
            return url.startsWith("http://") || url.startsWith("https://")
        }
        val schemeSep = p.indexOf("://")
        if (schemeSep <= 0) return false

        val patternScheme = p.substring(0, schemeSep)
        val rest = p.substring(schemeSep + 3)
        val pathSep = rest.indexOf('/')
        val patternHost = if (pathSep >= 0) rest.substring(0, pathSep) else rest
        val patternPath = if (pathSep >= 0) rest.substring(pathSep) else "/*"

        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return false
        }
        val urlScheme = uri.scheme?.lowercase() ?: return false
        val urlHost = uri.host?.lowercase() ?: return false
        val urlPath = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            uri.rawQuery?.let { append("?").append(it) }
        }

        // Scheme check
        val schemeOk = when (patternScheme.lowercase()) {
            "*" -> urlScheme == "http" || urlScheme == "https"
            else -> urlScheme == patternScheme.lowercase()
        }
        if (!schemeOk) return false

        // Host check
        val hostLower = patternHost.lowercase()
        val hostOk = when {
            hostLower == "*" || hostLower.isEmpty() -> true
            hostLower.startsWith("*.") -> {
                val base = hostLower.removePrefix("*.")
                urlHost == base || urlHost.endsWith(".$base")
            }
            else -> urlHost == hostLower
        }
        if (!hostOk) return false

        // Path check
        if (patternPath == "/*" || patternPath == "*") return true
        return matchesGlob(urlPath, patternPath)
    }

    fun matchesGlob(input: String, glob: String): Boolean {
        val regexStr = buildString {
            append("^")
            for (c in glob) {
                when (c) {
                    '*' -> append(".*")
                    '?' -> append(".")
                    '.', '+', '(', ')', '|', '^', '$', '[', ']', '{', '}', '\\' -> {
                        append('\\').append(c)
                    }
                    else -> append(c)
                }
            }
            append("$")
        }
        return try {
            Regex(regexStr).matches(input)
        } catch (_: Exception) {
            false
        }
    }

    fun matchesDnrRule(url: String, rule: DnrRule): Boolean {
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return false
        }
        val host = uri.host?.lowercase().orEmpty()

        if (rule.requestDomains.isNotEmpty()) {
            val domainOk = rule.requestDomains.any { d ->
                val dl = d.lowercase()
                host == dl || host.endsWith(".$dl")
            }
            if (!domainOk) return false
        }
        if (rule.excludedRequestDomains.any { d ->
                val dl = d.lowercase()
                host == dl || host.endsWith(".$dl")
            }) {
            return false
        }

        rule.regexFilter?.let { regex ->
            return try {
                Regex(regex, RegexOption.IGNORE_CASE).containsMatchIn(url)
            } catch (_: Exception) {
                false
            }
        }

        val filter = rule.urlFilter ?: return rule.requestDomains.isNotEmpty()
        return matchesAdblockUrlFilter(url, host, filter)
    }

    private fun matchesAdblockUrlFilter(url: String, host: String, rawFilter: String): Boolean {
        var f = rawFilter.trim()
        if (f.isEmpty() || f == "*") return true
        if (f.startsWith("||")) {
            val remainder = f.removePrefix("||").trimEnd('^')
            val hostPart = remainder.substringBefore('/').substringBefore('^')
            val pathPart = if (remainder.contains('/')) "/" + remainder.substringAfter('/') else ""
            val hostMatch = host == hostPart || host.endsWith(".$hostPart")
            if (!hostMatch) return false
            return pathPart.isEmpty() || url.contains(pathPart, ignoreCase = true)
        }
        if (f.startsWith("|")) {
            f = f.removePrefix("|")
            return url.startsWith(f.replace("^", ""), ignoreCase = true)
        }
        val cleaned = f.replace("^", "")
        return if (cleaned.contains('*')) {
            matchesGlob(url.lowercase(), "*${cleaned.lowercase()}*")
        } else {
            url.contains(cleaned, ignoreCase = true)
        }
    }
}
