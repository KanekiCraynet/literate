package com.literate.novel.core.network

import java.net.HttpURLConnection
import java.net.URL

/**
 * Shared HTTPS boundary for providers, sync, downloads, and image loading.
 *
 * Keeping this policy in core/network prevents the data layer from depending
 * on UI components and gives every caller the same redirect and private-host
 * checks.
 */
object SafeHttps {
    fun isSafeExternalHttpsUrl(rawUrl: String): Boolean {
        return try {
            val u = URL(rawUrl)
            if (!u.protocol.equals("https", ignoreCase = true)) return false
            val rawHost = u.host?.takeIf { it.isNotBlank() } ?: return false
            // URL.getHost() returns IPv6 literals wrapped in brackets ("[::1]");
            // InetAddress.getByName expects the bare literal.
            val host = rawHost.removePrefix("[").removeSuffix("]")
            // Canonicalize before deciding: getByName resolves non-canonical
            // IPv4 forms (0x7f.0.0.1, 2130706433, 0177.0.0.1, 127.1, 10.1,
            // "0") and IPv6-mapped forms ([::ffff:127.0.0.1]) to their real
            // address, so string comparisons can no longer be bypassed.
            val addr = java.net.InetAddress.getByName(host)
            !addr.isLoopbackAddress &&
                !addr.isLinkLocalAddress &&
                !addr.isSiteLocalAddress &&
                !addr.isAnyLocalAddress &&
                !addr.isMulticastAddress
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Opens an HTTPS connection, following redirects manually (max 5 hops) and
     * re-validating every hop with [isSafeExternalHttpsUrl]. Returns null when
     * any hop is unsafe, the redirect chain is too long, or a hop has no Location.
     * The returned connection is already connected; the caller must disconnect it.
     *
     * [writeBody], when given, is invoked on the first hop only, before
     * connect() reads the status line — this is how POST/PUT bodies are sent.
     * Redirect hops are followed without a body, matching the standard
     * 301/302/303 behaviour. A body failure fails the whole fetch (null).
     *
     * A failed connect / status read (ConnectException, SocketTimeoutException,
     * UnknownHostException, ...) also fails the fetch (null) — it must never
     * escape to the caller as a fatal exception.
     *
     * [allowedHosts], when given, additionally pins every hop (start URL and
     * each redirect) to that host allowlist (exact host, or "*.domain" for a
     * domain and its subdomains), so a provider cannot redirect the fetch to
     * a host outside its registered source. Null keeps the shared policy only
     * (image loading, where CDNs vary per provider).
     */
    fun openSafeHttpsConnection(
        startUrl: String,
        allowedHosts: Set<String>? = null,
        configure: (HttpURLConnection) -> Unit = {},
        writeBody: ((HttpURLConnection) -> Unit)? = null
    ): HttpURLConnection? {
        var current = startUrl
        var firstHop = true
        repeat(6) {
            if (allowedHosts != null && !isAllowedHost(current, allowedHosts)) return null
            if (!isSafeExternalHttpsUrl(current)) return null
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 9000
                readTimeout = 14000
                configure(this)
            }
            if (firstHop) {
                firstHop = false
                try {
                    writeBody?.invoke(conn)
                } catch (_: Exception) {
                    conn.disconnect()
                    return null
                }
            }
            // connect() / responseCode are I/O: a failed connect (e.g. host
            // unreachable) must fail this fetch (null), never throw to the
            // caller. IOException covers ConnectException,
            // SocketTimeoutException, UnknownHostException, SSLException.
            // CancellationException is not an IOException, so coroutine
            // cancellation still propagates.
            val code = try {
                conn.connect()
                conn.responseCode
            } catch (_: java.io.IOException) {
                conn.disconnect()
                return null
            }
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")?.takeIf { it.isNotBlank() }
                conn.disconnect()
                if (location == null) return null
                current = try {
                    URL(URL(current), location).toString()
                } catch (_: Exception) {
                    return null
                }
            } else {
                return conn
            }
        }
        return null
    }

    private fun isAllowedHost(rawUrl: String, allowedHosts: Set<String>): Boolean {
        val host = try {
            URL(rawUrl).host?.lowercase()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        } ?: return false
        return allowedHosts.any { allowed ->
            if (allowed.startsWith("*.")) {
                val domain = allowed.substring(2)
                host == domain || host.endsWith(".$domain")
            } else {
                host == allowed
            }
        }
    }
}
