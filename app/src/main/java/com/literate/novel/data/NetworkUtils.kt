package com.literate.novel.data

import java.net.URL

/**
 * Shared network guards for the scraper / API layer (QA Ronde 2 HIGH 1).
 *
 * SSRF rule: no HTTP fetch may target a host that is not on the calling
 * source's allowlist. Hosts are matched exactly (lowercase, one trailing dot
 * ignored); an entry written as "*.example.com" additionally matches any
 * subdomain of example.com. Matching is done on the parsed host only — never
 * on a substring of the raw URL — so "evil.com/?x=novelfire.net" can no
 * longer pass as "novelfire.net" the way String.contains() allowed.
 *
 * All fetches must additionally go through
 * [com.literate.novel.ui.components.ImageCache.openSafeHttpsConnection],
 * which enforces HTTPS, blocks private / link-local hosts and re-validates
 * every redirect hop.
 */
fun hostOf(rawUrl: String): String? {
    return try {
        URL(rawUrl).host?.lowercase()?.trimEnd('.')?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }
}

fun isAllowedHost(rawUrl: String, allowedHosts: Set<String>): Boolean {
    val host = hostOf(rawUrl) ?: return false
    for (allowed in allowedHosts) {
        if (allowed.startsWith("*.")) {
            val domain = allowed.substring(2)
            if (host == domain || host.endsWith(".$domain")) return true
        } else if (host == allowed) {
            return true
        }
    }
    return false
}

/**
 * True when [value] is safe to interpolate as a single path segment / id in a
 * fixed-host URL: letters, digits, '-' and '_' only — no '/', '.', ':' or
 * whitespace, so it cannot escape the intended path.
 */
fun isPathSafeToken(value: String): Boolean {
    if (value.isBlank()) return false
    return value.all { it.isLetterOrDigit() || it == '-' || it == '_' }
}
