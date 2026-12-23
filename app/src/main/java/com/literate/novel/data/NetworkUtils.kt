package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.nio.charset.Charset
import com.literate.novel.core.AppLog

/**
 * Maximum response body accepted from any network fetch: 10 MB, matching the
 * streaming cap already used by SupabaseSync.downloadMediaToLocal (HIGH 2).
 * Anything larger is rejected instead of being buffered into memory, so a
 * malicious or broken server cannot OOM the app via an unbounded readText()
 * / readBytes(). (AppUpdater keeps its own 150 MB cap for APK downloads and
 * is intentionally untouched.)
 */
const val MAX_RESPONSE_BYTES: Long = 10L * 1024 * 1024

/**
 * Reads the stream fully, but throws [IOException] as soon as more than
 * [maxBytes] have arrived. Callers treat that like any other fetch failure
 * (their existing try/catch returns null / empty).
 */
@Throws(IOException::class)
fun InputStream.readCappedBytes(maxBytes: Long = MAX_RESPONSE_BYTES): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val n = read(buf)
        if (n == -1) break
        total += n
        if (total > maxBytes) {
            throw IOException("Response body exceeds $maxBytes bytes")
        }
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** [readCappedBytes] decoded as text. */
@Throws(IOException::class)
fun InputStream.readCappedText(
    maxBytes: Long = MAX_RESPONSE_BYTES,
    charset: Charset = Charsets.UTF_8
): String {
    return readCappedBytes(maxBytes).toString(charset)
}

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
 * [SafeHttps.openSafeHttpsConnection],
 * which enforces HTTPS, blocks private / link-local hosts and re-validates
 * every redirect hop.
 */
fun hostOf(rawUrl: String): String? {
    return try {
        URL(rawUrl).host?.lowercase()?.trimEnd('.')?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        AppLog.swallowed("NetworkUtils", e)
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

/**
 * URL safe to put in a log line: scheme + host + path only. Query strings
 * and fragments are dropped, so tokens / session ids in URLs never reach
 * logcat. Never throws; unparseable input falls back to the pre-'?' part.
 */
fun sanitizeUrlForLog(rawUrl: String): String {
    return try {
        val u = URL(rawUrl)
        val port = if (u.port != -1) ":${u.port}" else ""
        "${u.protocol}://${u.host}$port${u.path}"
    } catch (_: Exception) {
        rawUrl.substringBefore('?').substringBefore('#')
    }
}
