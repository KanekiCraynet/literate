package com.literate.novel.core.network

import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import com.literate.novel.core.AppLog

/**
 * Shared HTTPS boundary for providers, sync, downloads, and image loading.
 *
 * Keeping this policy in core/network prevents the data layer from depending
 * on UI components and gives every caller the same redirect and private-host
 * checks. The address policy is the single canonical one: [ResilientHttp]
 * delegates to [isPublicAddress] so the two fetch paths cannot drift apart
 * again (SafeHttps previously let ULA/CGNAT/reserved addresses through and
 * re-sent Authorization to cross-host redirect targets).
 */
object SafeHttps {

    /**
     * True only for a globally routable unicast address. Java's
     * isSiteLocalAddress/isLinkLocalAddress miss several special-purpose
     * ranges (CGNAT 100.64/10, ULA fc00::/7, reserved 240/4, ...), so the
     * bytes are checked explicitly against the IANA special-purpose
     * registries. Tunnelling prefixes that embed an IPv4 address
     * (Teredo, 6to4, ORCHID) are rejected outright. The NAT64
     * well-known prefix is judged by its embedded address instead:
     * DNS64 on IPv6-only networks synthesizes 64:ff9b::/96 answers for
     * public hosts, and rejecting those would break every fetch there,
     * while an embedded private address stays blocked.
     */
    internal fun isPublicAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isAnyLocalAddress ||
            addr.isMulticastAddress
        ) return false
        val b = addr.address
        return when (b.size) {
            4 -> isPublicIpv4(b, 0)
            16 -> {
                // IPv4-mapped ::ffff:a.b.c.d — judge the embedded address.
                // (InetAddress usually collapses this to 4 bytes already,
                // but a 16-byte form must not slip past.)
                val mapped = (0..9).all { b[it].toInt() == 0 } &&
                    (b[10].toInt() and 0xFF) == 0xFF &&
                    (b[11].toInt() and 0xFF) == 0xFF
                if (mapped) return isPublicIpv4(b, 12)
                // NAT64 well-known prefix 64:ff9b::/96 (DNS64): judge
                // the embedded IPv4 address.
                val nat64 = (b[0].toInt() and 0xFF) == 0x00 &&
                    (b[1].toInt() and 0xFF) == 0x64 &&
                    (b[2].toInt() and 0xFF) == 0xFF &&
                    (b[3].toInt() and 0xFF) == 0x9B &&
                    (4..11).all { b[it].toInt() == 0 }
                if (nat64) return isPublicIpv4(b, 12)
                val a = b[0].toInt() and 0xFF
                val c = b[1].toInt() and 0xFF
                // Only 2000::/3 is global unicast. This rejects ULA
                // fc00::/7, link-local fe80::/10, site-local fec0::/10,
                // multicast ff00::/8, discard 100::/64, local-use
                // NAT64 64:ff9b:1::/48, unspecified/loopback, reserved
                // block outside the global range in one test.
                if (a !in 0x20..0x3F) return false
                val d = b[2].toInt() and 0xFF
                val e = b[3].toInt() and 0xFF
                // Inside 2000::/3, still reject special-purpose blocks:
                // the whole IETF Protocol Assignments allocation
                // 2001::/23 (second group < 0x0200: Teredo, benchmarking,
                // ORCHID, AMT/AS112 anycast exceptions included — a
                // provider host is never one of those, and the rest of
                // the allocation is non-global), 2001:db8::/32
                // documentation, 2002::/16 6to4 (embeds an IPv4
                // address), 3fff::/20 documentation.
                val ietfAnycastException = a == 0x20 && c == 0x01 &&
                    (d == 0 && e == 3 || // 2001:3::/32 AMT
                        d == 0 && e == 4 && (b[4].toInt() and 0xFF) == 1 &&
                        (b[5].toInt() and 0xFF) == 0x12 || // AS112
                        d == 0 && e == 1 && (4..14).all { b[it].toInt() == 0 } &&
                        (b[15].toInt() and 0xFF) in 1..3) // PCP/TRUNK/DNS-SD
                !(a == 0x20 && c == 0x01 && d < 2 && !ietfAnycastException ||
                    a == 0x20 && c == 0x01 && d == 0x0D && e == 0xB8 ||
                    a == 0x20 && c == 0x02 ||
                    a == 0x3F && c == 0xFF && (d and 0xF0) == 0)
            }
            else -> false
        }
    }

    private fun isPublicIpv4(b: ByteArray, offset: Int): Boolean {
        val a = b[offset].toInt() and 0xFF
        val c = b[offset + 1].toInt() and 0xFF
        val d = b[offset + 2].toInt() and 0xFF
        // 0/8 software, 10/8 + 172.16/12 + 192.168/16 private,
        // 100.64/10 CGNAT, 127/8 loopback, 169.254/16 link-local,
        // 192.0.0/24 + 192.0.2/24 special/documentation,
        // 192.88.99/24 deprecated 6to4 relay, 198.18/15 benchmarking,
        // 198.51.100/24 + 203.0.113/24 documentation, 224/4 multicast,
        // 240/4 reserved (incl. 255.255.255.255 broadcast).
        return !(a == 0 || a == 10 || a == 127 ||
            (a == 100 && c in 64..127) ||
            (a == 169 && c == 254) ||
            (a == 172 && c in 16..31) ||
            (a == 192 && c == 0 && d in setOf(0, 2)) ||
            (a == 192 && c == 88 && d == 99) ||
            (a == 192 && c == 168) ||
            (a == 198 && c in 18..19) ||
            (a == 198 && c == 51 && d == 100) ||
            (a == 203 && c == 0 && d == 113) ||
            a >= 224)
    }

    /**
     * https only, no credentials in the URL, no localhost/intranet names,
     * and IP literals only in canonical form pointing at a public address
     * (the exact [isPublicHttpsUrl] policy [ResilientHttp] uses, so obfuscated
     * literals like 2130706433, 0x7f000001, 0177.0.0.1, 127.1 are rejected
     * outright instead of canonicalized). Hostnames are additionally
     * resolved and every answer must be public, so a rebinding resolver
     * cannot steer the fetch to a local address. (This is a pre-connect
     * check, not pinning: HttpURLConnection resolves again on connect.)
     */
    fun isSafeExternalHttpsUrl(rawUrl: String): Boolean {
        if (!isPublicHttpsUrl(rawUrl)) return false
        return try {
            val host = URL(rawUrl).host?.lowercase()?.removeSuffix(".")
                ?.takeIf { it.isNotBlank() } ?: return false
            val bare = host.removePrefix("[").removeSuffix("]")
            // Canonical IP literals were already judged public above;
            // resolving them again adds nothing.
            val isIpLiteral = bare.contains(':') ||
                bare.all { it.isDigit() || it == '.' }
            if (isIpLiteral) return true
            val addresses = InetAddress.getAllByName(bare)
            addresses.isNotEmpty() && addresses.all { isPublicAddress(it) }
        } catch (e: Exception) {
            AppLog.swallowed("SafeHttps", e)
            false
        }
    }

    /**
     * Anti-SSRF check for URLs whose host cannot be allowlisted (image
     * CDNs vary per provider and cover). https only, no credentials in
     * the URL, no localhost/intranet names, and IP literals only in
     * canonical form pointing at a public address — non-canonical
     * forms (2130706433, 0x7f000001, 0177.0.0.1, 127.1) are rejected
     * outright instead of canonicalized. Hostnames are NOT resolved
     * here: system DNS may be the ISP-blocked part, and ResilientHttp's fallback DNS
     * drops private answers from both system DNS and DoH, so a
     * rebinding resolver still cannot steer the fetch to a local
     * address. Applied to the start URL and every redirect hop.
     */
    internal fun isPublicHttpsUrl(url: String): Boolean {
        val u = try { java.net.URL(url) } catch (e: Exception) {
            AppLog.swallowed("SafeHttps", e)
            return false
        }
        if (!u.protocol.equals("https", ignoreCase = true)) return false
        if (!u.userInfo.isNullOrBlank()) return false
        val host = u.host?.lowercase()?.removeSuffix(".")
            ?.takeIf { it.isNotBlank() } ?: return false
        if (host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".internal")
        ) return false
        val bare = host.removePrefix("[").removeSuffix("]")
        if (bare.contains(':')) {
            // IPv6 literal (zone ids are link-local by definition).
            if (bare.contains('%')) return false
            val addr = try { InetAddress.getByName(bare) } catch (e: Exception) {
                AppLog.swallowed("SafeHttps", e)
                return false
            }
            return isPublicAddress(addr)
        }
        val labels = bare.split('.')
        val numericLabel = Regex("0[xX][0-9a-fA-F]+|[0-9]+")
        if (labels.all { numericLabel.matches(it) }) {
            // IP-literal attempt: only a canonical dotted quad to a
            // public address passes.
            if (labels.size != 4) return false
            val octets = labels.map { label ->
                if (label.length > 1 && label.startsWith("0")) return false
                label.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
            }
            val addr = InetAddress.getByAddress(
                ByteArray(4) { octets[it].toByte() }
            )
            return isPublicAddress(addr)
        }
        // Hostname: must be a dotted FQDN of DNS labels. Single-label
        // names are intranet hosts, never public CDNs.
        if (labels.size < 2) return false
        val dnsLabel = Regex("[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?")
        return labels.all { it.length in 1..63 && dnsLabel.matches(it) }
    }

    /** Headers that must never follow a redirect to a different origin. */
    internal fun isSensitiveHeader(name: String): Boolean {
        val n = name.lowercase()
        return n in setOf(
            "authorization", "proxy-authorization", "cookie", "cookie2",
            "apikey", "x-api-key", "referer", "referrer"
        ) || listOf(
            "token", "secret", "password", "passwd", "api-key", "apikey",
            "authorization", "cookie", "credential"
        ).any { it in n }
    }

    private fun originOf(rawUrl: String): String? {
        return try {
            val u = URL(rawUrl)
            val host = u.host?.lowercase()?.removeSuffix(".")
                ?.removePrefix("[")?.removeSuffix("]")
                ?.takeIf { it.isNotBlank() } ?: return null
            val port = if (u.port == -1) u.defaultPort else u.port
            "${u.protocol.lowercase()}://$host:$port"
        } catch (e: Exception) {
            AppLog.swallowed("SafeHttps", e)
            null
        }
    }

    /**
     * Opens an HTTPS connection, following redirects manually (max 5 hops)
     * and re-validating every hop with [isSafeExternalHttpsUrl] (and
     * [allowedHosts] when given). Returns null when any hop is unsafe, the
     * redirect chain is too long, or a hop has no Location. The returned
     * connection is already connected; the caller must disconnect it.
     *
     * [configure] runs on the first hop only. Its request headers, method
     * and timeouts are snapshotted and replayed on redirect hops, except:
     * sensitive headers (Authorization, apikey, Cookie, tokens, Referer)
     * are stripped once a hop leaves the original origin and never
     * re-added, entity headers are dropped when the method downgrades to
     * GET (301/302 from POST, 303), and a 307/308 redirect of a request
     * with a body fails instead of silently re-sending it bodyless or to
     * another host — [writeBody] is invoked on the first hop only.
     *
     * A failed connect / status read also fails the fetch (null); it must
     * never escape to the caller as a fatal exception.
     */
    fun openSafeHttpsConnection(
        startUrl: String,
        allowedHosts: Set<String>? = null,
        configure: (HttpURLConnection) -> Unit = {},
        writeBody: ((HttpURLConnection) -> Unit)? = null
    ): HttpURLConnection? = openSafeHttpsConnectionWithFactory(
        startUrl, allowedHosts, configure, writeBody
    ) { url -> URL(url).openConnection() as HttpURLConnection }

    /** Test seam: same redirect loop on caller-built connections. */
    internal fun openSafeHttpsConnectionWithFactory(
        startUrl: String,
        allowedHosts: Set<String>? = null,
        configure: (HttpURLConnection) -> Unit = {},
        writeBody: ((HttpURLConnection) -> Unit)? = null,
        connectionFactory: (String) -> HttpURLConnection
    ): HttpURLConnection? {
        val startOrigin = originOf(startUrl) ?: return null
        var current = startUrl
        var method = "GET"
        var headers: Map<String, List<String>> = emptyMap()
        var connectTimeoutMs = 9000
        var readTimeoutMs = 14000
        var useCaches = true
        var doInput = true
        // Credentials are bound to the original origin: once a hop leaves
        // it they are stripped for that hop and every later one, even if
        // the chain returns to the original host.
        var credentialsAllowed = true
        var bodyDropped = false

        repeat(6) { hop ->
            if (allowedHosts != null && !isAllowedHost(current, allowedHosts)) return null
            if (!isSafeExternalHttpsUrl(current)) return null
            val conn = try {
                connectionFactory(current)
            } catch (e: Exception) {
                AppLog.swallowed("SafeHttps", e)
                return null
            }
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 9000
            conn.readTimeout = 14000
            if (hop == 0) {
                configure(conn)
                method = conn.requestMethod ?: "GET"
                headers = conn.requestProperties
                    .mapValues { it.value.toList() }
                connectTimeoutMs = conn.connectTimeout
                readTimeoutMs = conn.readTimeout
                useCaches = conn.useCaches
                doInput = conn.doInput
                if (writeBody != null) {
                    try {
                        writeBody(conn)
                    } catch (_: Exception) {
                        conn.disconnect()
                        return null
                    }
                }
            } else {
                conn.connectTimeout = connectTimeoutMs
                conn.readTimeout = readTimeoutMs
                conn.useCaches = useCaches
                conn.doInput = doInput
                conn.requestMethod = method
                for ((name, values) in headers) {
                    val n = name.lowercase()
                    // Host/Content-Length are per-connection; the stack
                    // recomputes them. Entity headers describe a body
                    // that redirect hops do not carry.
                    if (n == "host" || n == "content-length") continue
                    if (!credentialsAllowed && isSensitiveHeader(name)) continue
                    if (bodyDropped && (n == "content-type" ||
                            n == "transfer-encoding")
                    ) continue
                    values.forEach { conn.addRequestProperty(name, it) }
                }
            }
            // connect() / responseCode are I/O: a failed connect must fail
            // this fetch (null), never throw to the caller. IOException
            // covers ConnectException, SocketTimeoutException,
            // UnknownHostException, SSLException. CancellationException is
            // not an IOException, so coroutine cancellation still
            // propagates.
            val code = try {
                conn.connect()
                conn.responseCode
            } catch (_: java.io.IOException) {
                conn.disconnect()
                return null
            }
            if (code !in 300..399) return conn
            val location = conn.getHeaderField("Location")
                ?.takeIf { it.isNotBlank() }
            conn.disconnect()
            if (location == null) return null
            val next = try {
                URL(URL(current), location).toString()
            } catch (e: Exception) {
                AppLog.swallowed("SafeHttps", e)
                return null
            }
            // 307/308 promise the same method and body; the body cannot
            // be replayed, so fail rather than send a bodyless mutation
            // (possibly to another host).
            if ((code == 307 || code == 308) && writeBody != null &&
                method !in setOf("GET", "HEAD")
            ) return null
            if (code == 303 && method != "HEAD" ||
                (code == 301 || code == 302) && method == "POST"
            ) {
                method = "GET"
                bodyDropped = true
            }
            if (originOf(next) != startOrigin) credentialsAllowed = false
            current = next
        }
        return null
    }

    private fun isAllowedHost(rawUrl: String, allowedHosts: Set<String>): Boolean {
        val host = try {
            URL(rawUrl).host?.lowercase()?.removeSuffix(".")
                ?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            AppLog.swallowed("SafeHttps", e)
            null
        } ?: return false
        return allowedHosts.any { rawAllowed ->
            val allowed = rawAllowed.lowercase().removeSuffix(".")
            if (allowed.startsWith("*.")) {
                val domain = allowed.substring(2)
                host == domain || host.endsWith(".$domain")
            } else {
                host == allowed
            }
        }
    }
}
