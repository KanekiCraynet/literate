package com.literate.novel.core.network

import okhttp3.Call
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

enum class FetchFailure { DNS, TLS, TIMEOUT, HTTP, BLOCK_PAGE, NETWORK, EMPTY }

data class FetchResult(
    val body: String?,
    val httpCode: Int = 0,
    val failure: FetchFailure? = null,
    val finalUrl: String = "",
    val headers: Map<String, String> = emptyMap()
) {
    val ok: Boolean get() = body != null && failure == null
    fun describe(source: String): String = when (failure) {
        FetchFailure.DNS -> "DNS gagal menyelesaikan host $source. Periksa koneksi atau DNS, lalu coba lagi."
        FetchFailure.TLS -> "Koneksi aman ke $source gagal (TLS). Coba lagi nanti."
        FetchFailure.TIMEOUT -> "$source tidak menjawab tepat waktu. Coba lagi."
        FetchFailure.HTTP -> "$source mengembalikan error HTTP $httpCode. Coba lagi nanti."
        FetchFailure.BLOCK_PAGE -> "$source mengembalikan halaman blokir, bukan data. Jaringan mungkin memblokir sumber ini."
        FetchFailure.EMPTY -> "$source menjawab tanpa data chapter."
        else -> "Chapter gagal dimuat dari $source. Periksa koneksi, lalu coba lagi."
    }
}

/**
 * Provider GET with system DNS first and DNS-over-HTTPS fallback when
 * system resolution fails (ISP DNS blocking), plus bounded retry with
 * backoff on transient failures. Hosts stay pinned to the caller's
 * allowlist on every redirect hop; private hosts stay blocked.
 */
object ResilientHttp {
    private val doh: Dns by lazy {
        val bootstrap = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        DnsOverHttps.Builder()
            .client(bootstrap)
            .url(okhttp3.HttpUrl.Builder().scheme("https").host("cloudflare-dns.com")
                .addPathSegment("dns-query").build())
            .bootstrapDnsHosts(
                InetAddress.getByName("1.1.1.1"),
                InetAddress.getByName("1.0.0.1")
            )
            .build()
    }

    internal fun isPublicAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isAnyLocalAddress ||
            addr.isMulticastAddress
        ) return false
        val b = addr.address
        return when (b.size) {
            4 -> {
                val a = b[0].toInt() and 0xFF
                val c = b[1].toInt() and 0xFF
                val d = b[2].toInt() and 0xFF
                // 0/8 software, 100.64/10 CGNAT, 192.0.0/24 special,
                // 192.0.2/24 + 198.51.100/24 + 203.0.113/24 documentation,
                // 198.18/15 benchmarking, 240/4 reserved: none is a public
                // image/provider host, and Java's isSiteLocalAddress
                // misses several of them.
                !(a == 0 || (a == 100 && c in 64..127) ||
                    (a == 192 && c == 0 && d in setOf(0, 2)) ||
                    (a == 198 && c == 51 && d == 100) ||
                    (a == 203 && c == 0 && d == 113) ||
                    (a == 198 && c in 18..19) || a >= 240)
            }
            16 -> {
                val a = b[0].toInt() and 0xFF
                val c = b[1].toInt() and 0xFF
                // fc00::/7 unique-local (Java isSiteLocalAddress only
                // covers the deprecated fec0::/10), 2001:db8::/32 docs.
                !(a in 0xFC..0xFD || (a == 0x20 && c == 0x01 &&
                    (b[2].toInt() and 0xFF) == 0x0D && (b[3].toInt() and 0xFF) == 0xB8))
            }
            else -> false
        }
    }

    /** System DNS first, DoH when it fails; private answers are dropped
     *  either way so a blocked/rebinding resolver cannot steer the
     *  allowlisted host to a local address. */
    internal fun lookupPublic(
        hostname: String,
        system: (String) -> List<InetAddress>,
        dohLookup: (String) -> List<InetAddress>
    ): List<InetAddress> {
        val systemResult = try { system(hostname) } catch (e: UnknownHostException) { emptyList() }
        val public = systemResult.filter { isPublicAddress(it) }
        if (public.isNotEmpty()) return public
        val dohResult = dohLookup(hostname).filter { isPublicAddress(it) }
        if (dohResult.isEmpty()) throw UnknownHostException(hostname)
        return dohResult
    }

    internal val fallbackDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            lookupPublic(hostname, { Dns.SYSTEM.lookup(it) }, { doh.lookup(it) })
    }

    /** Allowlist + https + literal-IP check only. Hostnames are NOT
     *  resolved here: system DNS may be the blocked part, and resolving
     *  up front would fail before the DoH fallback in [fallbackDns]. */
    internal fun isAllowedUrl(url: String, allowedHosts: Set<String>): Boolean {
        val u = try { java.net.URL(url) } catch (_: Exception) { return false }
        if (!u.protocol.equals("https", ignoreCase = true)) return false
        val host = u.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
        val allowed = allowedHosts.any { a ->
            if (a.startsWith("*.")) host == a.drop(2) || host.endsWith(".${a.drop(2)}")
            else host == a
        }
        if (!allowed) return false
        val bare = host.removePrefix("[").removeSuffix("]")
        val isIpLiteral = bare.all { it.isDigit() || it == '.' } || bare.contains(':')
        if (isIpLiteral) {
            val addr = try { InetAddress.getByName(bare) } catch (_: Exception) { return false }
            return isPublicAddress(addr)
        }
        return true
    }

    /**
     * Anti-SSRF check for URLs whose host cannot be allowlisted (image
     * CDNs vary per provider and cover). https only, no credentials in
     * the URL, no localhost/intranet names, and IP literals only in
     * canonical form pointing at a public address — non-canonical
     * forms (2130706433, 0x7f000001, 0177.0.0.1, 127.1) are rejected
     * outright instead of canonicalized. Hostnames are NOT resolved
     * here: system DNS may be the ISP-blocked part, and [fallbackDns]
     * drops private answers from both system DNS and DoH, so a
     * rebinding resolver still cannot steer the fetch to a local
     * address. Applied to the start URL and every redirect hop.
     */
    internal fun isPublicHttpsUrl(url: String): Boolean {
        val u = try { java.net.URL(url) } catch (_: Exception) { return false }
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
            val addr = try { InetAddress.getByName(bare) } catch (_: Exception) {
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

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(fallbackDns)
            .connectTimeout(9, TimeUnit.SECONDS)
            .readTimeout(14, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }

    internal fun classify(e: IOException): FetchFailure = when (e) {
        is UnknownHostException -> FetchFailure.DNS
        is SSLException -> FetchFailure.TLS
        is SocketTimeoutException -> FetchFailure.TIMEOUT
        else -> FetchFailure.NETWORK
    }

    internal fun looksLikeBlockPage(body: String): Boolean {
        val head = body.take(4000).lowercase()
        return head.contains("internetpositif") || head.contains("internet positif") ||
            head.contains("situs ini diblokir") || head.contains("this site is blocked") ||
            head.contains("access denied") && head.contains("<html")
    }

    /** Retry only transient failures: timeout, network, HTTP 5xx/429. */
    internal fun withRetry(attempts: Int = 3, block: (Int) -> FetchResult): FetchResult {
        var last: FetchResult = FetchResult(null, failure = FetchFailure.NETWORK)
        for (i in 0 until attempts) {
            last = block(i)
            if (last.ok) return last
            val retryable = last.failure == FetchFailure.TIMEOUT ||
                last.failure == FetchFailure.NETWORK ||
                (last.failure == FetchFailure.HTTP && (last.httpCode >= 500 || last.httpCode == 429))
            if (!retryable || i == attempts - 1) return last
            Thread.sleep(400L shl i)
        }
        return last
    }

    fun getText(
        url: String,
        allowedHosts: Set<String>,
        headers: Map<String, String> = emptyMap(),
        liveCall: java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>? = null
    ): FetchResult = withRetry { _ ->
        var current = url
        var hops = 0
        while (true) {
            if (!isAllowedUrl(current, allowedHosts)) {
                return@withRetry FetchResult(null, failure = FetchFailure.NETWORK, finalUrl = current)
            }
            val response = try {
                val call = client.newCall(
                    Request.Builder().url(current)
                        .header("Accept", headers["Accept"] ?: "application/json, text/html")
                        .header("User-Agent", headers["User-Agent"] ?: "Literate/1.3 (github.com/KanekiCraynet/literate)")
                        .apply { headers.forEach { (k, v) -> if (k != "Accept" && k != "User-Agent") header(k, v) } }
                        .build()
                )
                liveCall?.set(call)
                call.execute()
            } catch (e: IOException) {
                return@withRetry FetchResult(null, failure = classify(e), finalUrl = current)
            }
            response.use { resp ->
                if (resp.code in 300..399) {
                    val location = resp.header("Location")
                    if (location.isNullOrBlank() || hops >= 5) {
                        return@withRetry FetchResult(null, resp.code, FetchFailure.HTTP, current)
                    }
                    hops++
                    current = try {
                        java.net.URL(java.net.URL(current), location).toString()
                    } catch (_: Exception) {
                        return@withRetry FetchResult(null, resp.code, FetchFailure.HTTP, current)
                    }
                    return@use
                }
                val body = try {
                    resp.body?.byteStream()?.use { stream ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0L
                        while (true) {
                            val n = stream.read(buf)
                            if (n == -1) break
                            total += n
                            if (total > 10L * 1024 * 1024) throw IOException("body too large")
                            out.write(buf, 0, n)
                        }
                        out.toString(Charsets.UTF_8.name())
                    }
                } catch (e: IOException) {
                    return@withRetry FetchResult(null, resp.code, classify(e), current)
                }
                if (resp.code !in 200..299) {
                    return@withRetry FetchResult(null, resp.code, FetchFailure.HTTP, current)
                }
                if (body.isNullOrBlank()) {
                    return@withRetry FetchResult(null, resp.code, FetchFailure.EMPTY, current)
                }
                if (looksLikeBlockPage(body)) {
                    return@withRetry FetchResult(null, resp.code, FetchFailure.BLOCK_PAGE, current)
                }
                return@withRetry FetchResult(body, resp.code, null, current, resp.headers.toMultimap().mapKeys { it.key.lowercase() }.mapValues { it.value.firstOrNull().orEmpty() })
            }
        }
        @Suppress("UNREACHABLE_CODE")
        FetchResult(null, failure = FetchFailure.NETWORK)
    }

    /** Binary variant for image CDNs on an allowlisted host: same DoH
     *  fallback and retry, body capped at 10 MB. Returns null on any
     *  failure so callers keep their existing fallback path. */
    /** POST variant (JSON body) with the same DoH fallback; no retry,
     *  the caller decides whether repeating the POST is safe. */
    fun postText(url: String, allowedHosts: Set<String>, jsonBody: String, headers: Map<String, String> = emptyMap()): FetchResult {
        if (!isAllowedUrl(url, allowedHosts)) return FetchResult(null, failure = FetchFailure.NETWORK, finalUrl = url)
        val response = try {
            client.newCall(
                Request.Builder().url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .header("Accept", headers["Accept"] ?: "application/json, text/html")
                    .header("User-Agent", headers["User-Agent"] ?: "Literate/1.3 (github.com/KanekiCraynet/literate)")
                    .apply { headers.forEach { (k, v) -> if (k != "Accept" && k != "User-Agent") header(k, v) } }
                    .build()
            ).execute()
        } catch (e: IOException) {
            return FetchResult(null, failure = classify(e), finalUrl = url)
        }
        return response.use { resp ->
            val body = try {
                resp.body?.byteStream()?.use { stream ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = stream.read(buf)
                        if (n == -1) break
                        total += n
                        if (total > 10L * 1024 * 1024) throw IOException("body too large")
                        out.write(buf, 0, n)
                    }
                    out.toString(Charsets.UTF_8.name())
                }
            } catch (e: IOException) {
                return@use FetchResult(null, resp.code, classify(e), url)
            }
            if (resp.code !in 200..299) FetchResult(null, resp.code, FetchFailure.HTTP, url)
            else if (body.isNullOrBlank()) FetchResult(null, resp.code, FetchFailure.EMPTY, url)
            else FetchResult(body, resp.code, null, url, resp.headers.toMultimap().mapKeys { it.key.lowercase() }.mapValues { it.value.firstOrNull().orEmpty() })
        }
    }

    @Volatile var lastBytesFailure: String? = null
        private set

    fun getBytes(url: String, allowedHosts: Set<String>, referer: String? = null): ByteArray? =
        getBytesInternal(url, referer) { isAllowedUrl(it, allowedHosts) }

    /**
     * Binary GET for hosts that cannot be allowlisted (provider image
     * CDNs): same DoH fallback, retry, and 10 MB cap as [getBytes],
     * guarded by [isPublicHttpsUrl] on the start URL and every
     * redirect hop instead of an allowlist.
     *
     * [isCancelled] is checked before every attempt and redirect
     * hop; [registerCall] receives each in-flight OkHttp [Call] so
     * the caller can cancel the current socket read instead of
     * waiting for the page to finish (chapter download cancel).
     */
    fun getBytesPublic(
        url: String,
        referer: String? = null,
        isCancelled: () -> Boolean = { false },
        registerCall: ((Call) -> Unit)? = null
    ): ByteArray? =
        getBytesInternal(url, referer, client, isCancelled, registerCall) {
            isPublicHttpsUrl(it)
        }

    /** Test seam: same fetch loop on a caller-built client. */
    internal fun getBytesPublic(
        url: String,
        referer: String?,
        fetchClient: OkHttpClient,
        isCancelled: () -> Boolean = { false },
        registerCall: ((Call) -> Unit)? = null
    ): ByteArray? = getBytesInternal(
        url, referer, fetchClient, isCancelled, registerCall
    ) { isPublicHttpsUrl(it) }

    private fun getBytesInternal(
        url: String,
        referer: String?,
        isUrlAllowed: (String) -> Boolean
    ): ByteArray? = getBytesInternal(
        url, referer, client, { false }, null, isUrlAllowed
    )

    private fun getBytesInternal(
        url: String,
        referer: String?,
        fetchClient: OkHttpClient,
        isUrlAllowed: (String) -> Boolean
    ): ByteArray? = getBytesInternal(
        url, referer, fetchClient, { false }, null, isUrlAllowed
    )

    private fun getBytesInternal(
        url: String,
        referer: String?,
        fetchClient: OkHttpClient,
        isCancelled: () -> Boolean,
        registerCall: ((Call) -> Unit)?,
        isUrlAllowed: (String) -> Boolean
    ): ByteArray? {
        repeat(2) { attempt ->
            if (isCancelled()) return null
            var current = url
            var hops = 0
            while (true) {
                if (isCancelled()) return null
                if (!isUrlAllowed(current)) return null
                val call = fetchClient.newCall(
                    Request.Builder().url(current)
                        .header("Accept", "image/webp,image/apng,image/*,*/*;q=0.8")
                        .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                        .apply { if (referer != null) header("Referer", referer) }
                        .build()
                )
                registerCall?.invoke(call)
                val response = try {
                    call.execute()
                } catch (e: IOException) {
                    lastBytesFailure = "${classify(e)} ${e.javaClass.simpleName}"
                    break
                }
                var redirected = false
                val bytes = response.use { resp ->
                    if (resp.code in 300..399) {
                        val location = resp.header("Location")
                        if (location.isNullOrBlank() || hops >= 5) return null
                        hops++
                        redirected = true
                        current = try {
                            java.net.URL(java.net.URL(current), location).toString()
                        } catch (_: Exception) { return null }
                        return@use null
                    }
                    if (resp.code !in 200..299) {
                        lastBytesFailure = "HTTP ${resp.code}"
                        return@use null
                    }
                    try {
                        resp.body?.byteStream()?.use { stream ->
                            val out = java.io.ByteArrayOutputStream()
                            val buf = ByteArray(16 * 1024)
                            var total = 0L
                            while (true) {
                                val n = stream.read(buf)
                                if (n == -1) break
                                total += n
                                if (total > 10L * 1024 * 1024) throw IOException("body too large")
                                out.write(buf, 0, n)
                            }
                            out.toByteArray()
                        }
                    } catch (_: IOException) { null }
                }
                if (bytes != null) return bytes
                if (!redirected) break
            }
            if (attempt == 0) Thread.sleep(350)
        }
        return null
    }
}
