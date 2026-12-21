package com.literate.novel.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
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
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException

enum class FetchFailure { DNS, PRIVATE_DNS, CAPTIVE_PORTAL, TLS, TIMEOUT, HTTP, BLOCK_PAGE, NETWORK, EMPTY }

data class FetchResult(
    val body: String?,
    val httpCode: Int = 0,
    val failure: FetchFailure? = null,
    val finalUrl: String = "",
    val headers: Map<String, String> = emptyMap()
) {
    val ok: Boolean get() = body != null && failure == null
    fun describe(source: String): String = when (failure) {
        FetchFailure.DNS -> "Tahap DNS gagal untuk $source. Periksa koneksi atau DNS, lalu coba lagi."
        // Only strict Private DNS (explicit hostname) reaches this
        // failure, so naming the hostname here is always accurate.
        FetchFailure.PRIVATE_DNS -> "Tahap DNS gagal untuk $source. Private DNS mode ketat dihormati, jadi fallback publik tidak dipakai. Periksa hostname Private DNS atau coba jaringan lain."
        FetchFailure.CAPTIVE_PORTAL -> "Jaringan meminta masuk captive portal sebelum $source bisa diakses. Selesaikan login Wi-Fi, lalu coba lagi."
        FetchFailure.TLS -> "Tahap TLS ke $source gagal. Jaringan mungkin memblokir koneksi aman ini; coba lagi atau ganti jaringan."
        FetchFailure.TIMEOUT -> "Tahap koneksi ke $source melewati batas waktu. Coba lagi."
        FetchFailure.HTTP -> "Tahap HTTP: $source mengembalikan error $httpCode. Coba lagi nanti."
        FetchFailure.BLOCK_PAGE -> "Tahap HTTP: $source mengembalikan halaman blokir, bukan data. Jaringan mungkin memblokir sumber ini."
        FetchFailure.EMPTY -> "Tahap data: $source menjawab tanpa data chapter."
        else -> "Tahap jaringan ke $source gagal. Periksa koneksi, lalu coba lagi."
    }
}

/**
 * Provider GET with system DNS first and DNS-over-HTTPS fallback when
 * system resolution fails (ISP DNS blocking), plus bounded retry with
 * backoff on transient failures. Hosts stay pinned to the caller's
 * allowlist on every redirect hop; private hosts stay blocked.
 */
object ResilientHttp {
    internal data class NetworkEnvironment(
        val privateDnsActive: Boolean = false,
        val privateDnsServerName: String? = null,
        val captivePortal: Boolean = false,
        val validated: Boolean = true
    ) {
        // Android reports a server name only in strict Private DNS
        // mode (explicit hostname configured by the user); that
        // choice must not be bypassed by public DoH, even when the
        // strict server is currently unreachable (active=false).
        // Automatic/opportunistic mode is the platform default with
        // no explicit hostname: it may fall back to public DoH when
        // system resolution fails, like plain DNS does.
        val privateDnsStrict: Boolean get() = !privateDnsServerName.isNullOrBlank()
        val usePublicDoh: Boolean get() = !privateDnsStrict
        val needsCaptiveSignIn: Boolean get() = captivePortal && !validated
    }

    @Volatile private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext ?: context
    }

    internal fun currentEnvironment(): NetworkEnvironment {
        val ctx = appContext ?: return NetworkEnvironment()
        return try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
                ?: return NetworkEnvironment()
            val network = cm.activeNetwork ?: return NetworkEnvironment()
            val caps = cm.getNetworkCapabilities(network)
            val props = cm.getLinkProperties(network)
            val privateDnsActive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                props?.isPrivateDnsActive == true
            } else false
            val privateDnsName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                props?.privateDnsServerName
            } else null
            NetworkEnvironment(
                privateDnsActive = privateDnsActive,
                privateDnsServerName = privateDnsName,
                captivePortal = caps?.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL
                ) == true,
                validated = caps?.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_VALIDATED
                ) == true
            )
        } catch (_: Exception) {
            NetworkEnvironment()
        }
    }

    // OkHttp 5 enables fast fallback (Happy Eyeballs) by default;
    // 4.12 connected sequentially. Keep sequential connects on both
    // clients: parity with the proven behaviour and no parallel
    // sockets on the A10s. Internal so tests can lock this in.
    internal fun bootstrapClient(): OkHttpClient = OkHttpClient.Builder()
        .fastFallback(false)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()

    private fun dohResolver(host: String, vararg bootstrapIps: String): Dns {
        return DnsOverHttps.Builder()
            .client(bootstrapClient())
            .url(okhttp3.HttpUrl.Builder().scheme("https").host(host)
                .addPathSegment("dns-query").build())
            .bootstrapDnsHosts(*bootstrapIps.map { InetAddress.getByName(it) }.toTypedArray())
            .build()
    }

    // Three independent operators so one blocked DoH endpoint is not
    // a single point of failure. Bootstrap IPs avoid resolving the
    // DoH hostname through the possibly hijacked system resolver.
    private val dohResolvers: List<Dns> by lazy {
        listOf(
            dohResolver("cloudflare-dns.com", "1.1.1.1", "1.0.0.1"),
            dohResolver("dns.google", "8.8.8.8", "8.8.4.4"),
            dohResolver("dns.quad9.net", "9.9.9.9", "149.112.112.112")
        )
    }

    internal data class LastFailure(
        val failure: FetchFailure,
        val host: String,
        val atMs: Long,
        val httpCode: Int = 0
    )

    @Volatile internal var lastFailure: LastFailure? = null
        private set

    private val privateDnsBlockedHosts =
        java.util.concurrent.ConcurrentHashMap<String, Long>()

    internal fun recordFailure(failure: FetchFailure, url: String, httpCode: Int = 0) {
        val host = try { java.net.URL(url).host.orEmpty() } catch (_: Exception) { "" }
        lastFailure = LastFailure(failure, host, System.currentTimeMillis(), httpCode)
    }

    /** Stage description for a failure recorded during [sinceMs]..now.
     *  Scoped to the caller's load window and to network-stage
     *  failures, so an unrelated cover HTTP error cannot become a
     *  detail page's explanation. */
    internal fun recentFailureDescription(
        source: String,
        sinceMs: Long,
        maxAgeMs: Long = 60_000
    ): String? {
        val last = lastFailure ?: return null
        if (last.atMs < sinceMs) return null
        if (System.currentTimeMillis() - last.atMs > maxAgeMs) return null
        if (last.failure !in setOf(
                FetchFailure.DNS, FetchFailure.PRIVATE_DNS,
                FetchFailure.CAPTIVE_PORTAL, FetchFailure.TLS,
                FetchFailure.TIMEOUT, FetchFailure.BLOCK_PAGE
            )
        ) return null
        return FetchResult(null, last.httpCode, last.failure).describe(source)
    }

    internal fun failureFor(url: String, e: IOException): FetchFailure {
        if (e is UnknownHostException) {
            val host = try { java.net.URL(url).host.orEmpty() } catch (_: Exception) { "" }
            val blockedAt = privateDnsBlockedHosts[host]
            if (blockedAt != null && System.currentTimeMillis() - blockedAt < 30_000) {
                return FetchFailure.PRIVATE_DNS
            }
            if (currentEnvironment().needsCaptiveSignIn) {
                return FetchFailure.CAPTIVE_PORTAL
            }
        }
        return classify(e)
    }

    // Native system lookups cannot be interrupted: a thread stuck in
    // getaddrinfo stays stuck until the OS resolver gives up, and
    // Future.cancel(true) does not free it. A small fixed pool is
    // therefore poisoned by a few hung lookups and then every later
    // lookup (DoH included) fails as "saturated". Instead: cached
    // pools that grow on demand up to a cap (idle threads die after
    // 30 s), and system/DoH on separate pools so saturated system
    // lookups can never starve the DoH fallback that exists exactly
    // for when system DNS is broken.
    internal fun newDnsExecutor(
        name: String,
        maxThreads: Int,
        queueCapacity: Int = 0
    ): ThreadPoolExecutor {
        val factory = { r: Runnable -> Thread(r, name).apply { isDaemon = true } }
        if (queueCapacity <= 0) {
            // Reject-fast: a saturated system pool falls through to
            // DoH at once instead of queueing behind stuck lookups.
            return ThreadPoolExecutor(
                0, maxThreads, 30, TimeUnit.SECONDS, SynchronousQueue(),
                factory, ThreadPoolExecutor.AbortPolicy()
            )
        }
        // Queueing pool (DoH): bursts beyond the thread cap wait for
        // capacity inside their deadline instead of being dropped.
        // Core == max so tasks spawn threads before queueing;
        // allowCoreThreadTimeOut lets idle threads still die.
        return ThreadPoolExecutor(
            maxThreads, maxThreads, 30, TimeUnit.SECONDS,
            ArrayBlockingQueue(queueCapacity),
            factory, ThreadPoolExecutor.AbortPolicy()
        ).apply { allowCoreThreadTimeOut(true) }
    }

    private const val DOH_MIN_SLICE_MS = 1_000L

    private val systemDnsExecutor = newDnsExecutor("literate-dns-system", 32)
    // DoH is the last resort: queue bursts (cover + search can pass
    // 16 concurrent lookups) rather than reject them outright.
    private val dohDnsExecutor =
        newDnsExecutor("literate-dns-doh", 16, queueCapacity = 64)

    private fun <T> withDeadline(
        deadlineNanos: Long,
        executor: ExecutorService,
        block: () -> T
    ): T {
        val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())
        if (remainingMs <= 0) throw UnknownHostException("DNS deadline exceeded")
        val future: Future<T> = try {
            executor.submit(Callable { block() })
        } catch (_: Exception) {
            throw UnknownHostException("DNS executor saturated")
        }
        return try {
            future.get(remainingMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            throw UnknownHostException("DNS deadline exceeded")
        } catch (e: ExecutionException) {
            throw (e.cause as? Exception) ?: UnknownHostException("DNS lookup failed")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw UnknownHostException("DNS lookup interrupted")
        }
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

    /** System DNS first, then each public DoH operator in turn when
     *  system resolution fails. Private answers are dropped either
     *  way so a blocked/rebinding resolver cannot steer an
     *  allowlisted host to a local address. Public DoH is skipped
     *  only under strict Private DNS ([allowPublicDoh] false); the
     *  Automatic default still falls back.
     *
     *  Budget split: system DNS gets at most [systemBudgetMs] of the
     *  [deadlineMs] total, so a hung system lookup cannot consume
     *  the whole deadline and starve DoH. The remainder goes to the
     *  DoH operators; each operator's slice reserves at least
     *  [DOH_MIN_SLICE_MS] for every later operator, so all of them
     *  are attempted even if earlier ones hang. */
    internal fun lookupPublic(
        hostname: String,
        system: (String) -> List<InetAddress>,
        dohLookup: (String) -> List<InetAddress>
    ): List<InetAddress> = lookupPublic(
        hostname, system, listOf(dohLookup), allowPublicDoh = true
    )

    internal fun lookupPublic(
        hostname: String,
        system: (String) -> List<InetAddress>,
        dohLookups: List<(String) -> List<InetAddress>>,
        allowPublicDoh: Boolean,
        deadlineMs: Long = 8_000,
        systemBudgetMs: Long = 3_000,
        systemExecutor: ExecutorService = systemDnsExecutor,
        dohExecutor: ExecutorService = dohDnsExecutor
    ): List<InetAddress> {
        val start = System.nanoTime()
        val deadline = start + TimeUnit.MILLISECONDS.toNanos(deadlineMs)
        val systemDeadline = minOf(
            deadline, start + TimeUnit.MILLISECONDS.toNanos(systemBudgetMs)
        )
        val systemResult = try {
            withDeadline(systemDeadline, systemExecutor) { system(hostname) }
        } catch (_: UnknownHostException) {
            emptyList()
        }
        val public = systemResult.filter { isPublicAddress(it) }
        if (public.isNotEmpty()) return public
        if (!allowPublicDoh) {
            privateDnsBlockedHosts[hostname] = System.currentTimeMillis()
            throw UnknownHostException(hostname)
        }
        for ((index, dohLookup) in dohLookups.withIndex()) {
            val remainingMs =
                TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remainingMs <= 0) break
            val operatorsLeft = dohLookups.size - index
            // First operator may use everything except the reserve
            // that guarantees later operators an attempt; never less
            // than an equal share.
            val sliceMs = maxOf(
                remainingMs / operatorsLeft,
                remainingMs - DOH_MIN_SLICE_MS * (operatorsLeft - 1)
            ).coerceAtMost(remainingMs)
            val dohDeadline =
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(sliceMs)
            val dohResult = try {
                withDeadline(dohDeadline, dohExecutor) { dohLookup(hostname) }
            } catch (_: Exception) {
                emptyList()
            }.filter { isPublicAddress(it) }
            if (dohResult.isNotEmpty()) return dohResult
        }
        throw UnknownHostException(hostname)
    }

    internal val fallbackDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val env = currentEnvironment()
            return lookupPublic(
                hostname,
                { Dns.SYSTEM.lookup(it) },
                dohResolvers.map { resolver -> { h: String -> resolver.lookup(h) } },
                allowPublicDoh = env.usePublicDoh
            )
        }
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

    // Internal so tests can lock fastFallback/dns wiring (below).
    internal val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // See bootstrapClient: no Happy Eyeballs parallel connects.
            // fallbackDns stays the custom resolver, so private
            // answers are still filtered before any connect.
            .fastFallback(false)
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
    ): FetchResult {
        if (currentEnvironment().needsCaptiveSignIn) {
            recordFailure(FetchFailure.CAPTIVE_PORTAL, url)
            return FetchResult(null, failure = FetchFailure.CAPTIVE_PORTAL, finalUrl = url)
        }
        return withRetry { _ ->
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
                val failure = failureFor(current, e)
                recordFailure(failure, current)
                return@withRetry FetchResult(null, failure = failure, finalUrl = current)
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
                    recordFailure(FetchFailure.HTTP, current, resp.code)
                    return@withRetry FetchResult(null, resp.code, FetchFailure.HTTP, current)
                }
                if (body.isNullOrBlank()) {
                    recordFailure(FetchFailure.EMPTY, current)
                    return@withRetry FetchResult(null, resp.code, FetchFailure.EMPTY, current)
                }
                if (looksLikeBlockPage(body)) {
                    recordFailure(FetchFailure.BLOCK_PAGE, current)
                    return@withRetry FetchResult(null, resp.code, FetchFailure.BLOCK_PAGE, current)
                }
                return@withRetry FetchResult(body, resp.code, null, current, resp.headers.toMultimap().mapKeys { it.key.lowercase() }.mapValues { it.value.firstOrNull().orEmpty() })
            }
        }
        @Suppress("UNREACHABLE_CODE")
        FetchResult(null, failure = FetchFailure.NETWORK)
        }
    }

    /** Binary variant for image CDNs on an allowlisted host: same DoH
     *  fallback and retry, body capped at 10 MB. Returns null on any
     *  failure so callers keep their existing fallback path. */
    /** POST variant (JSON body) with the same DoH fallback; no retry,
     *  the caller decides whether repeating the POST is safe. */
    fun postText(url: String, allowedHosts: Set<String>, jsonBody: String, headers: Map<String, String> = emptyMap()): FetchResult {
        if (currentEnvironment().needsCaptiveSignIn) {
            recordFailure(FetchFailure.CAPTIVE_PORTAL, url)
            return FetchResult(null, failure = FetchFailure.CAPTIVE_PORTAL, finalUrl = url)
        }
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
            val failure = failureFor(url, e)
            recordFailure(failure, url)
            return FetchResult(null, failure = failure, finalUrl = url)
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

    /**
     * Bytes plus this request's own failure note. Callers that
     * classify failures must use this, not [lastBytesFailure]:
     * that field is shared by every image request and another
     * fetch can overwrite it before it is read.
     */
    data class BytesResult(val bytes: ByteArray?, val failure: String?)

    fun getBytes(url: String, allowedHosts: Set<String>, referer: String? = null): ByteArray? =
        getBytesInternal(url, referer) { isAllowedUrl(it, allowedHosts) }.bytes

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
    ): ByteArray? = getBytesPublicResult(
        url, referer, isCancelled, registerCall
    ).bytes

    /** [getBytesPublic] with this request's failure note attached. */
    fun getBytesPublicResult(
        url: String,
        referer: String? = null,
        isCancelled: () -> Boolean = { false },
        registerCall: ((Call) -> Unit)? = null
    ): BytesResult =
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
    ) { isPublicHttpsUrl(it) }.bytes

    private fun getBytesInternal(
        url: String,
        referer: String?,
        isUrlAllowed: (String) -> Boolean
    ): BytesResult = getBytesInternal(
        url, referer, client, { false }, null, isUrlAllowed
    )

    private fun getBytesInternal(
        url: String,
        referer: String?,
        fetchClient: OkHttpClient,
        isUrlAllowed: (String) -> Boolean
    ): BytesResult = getBytesInternal(
        url, referer, fetchClient, { false }, null, isUrlAllowed
    )

    private fun getBytesInternal(
        url: String,
        referer: String?,
        fetchClient: OkHttpClient,
        isCancelled: () -> Boolean,
        registerCall: ((Call) -> Unit)?,
        isUrlAllowed: (String) -> Boolean
    ): BytesResult {
        if (currentEnvironment().needsCaptiveSignIn) {
            lastBytesFailure = "CAPTIVE_PORTAL"
            recordFailure(FetchFailure.CAPTIVE_PORTAL, url)
            return BytesResult(null, "CAPTIVE_PORTAL")
        }
        var failure: String? = null
        repeat(2) { attempt ->
            if (isCancelled()) return BytesResult(null, failure)
            var current = url
            var hops = 0
            while (true) {
                if (isCancelled()) return BytesResult(null, failure)
                if (!isUrlAllowed(current)) {
                    return BytesResult(null, failure ?: "URL_NOT_ALLOWED")
                }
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
                    val kind = failureFor(current, e)
                    failure = "$kind ${e.javaClass.simpleName}"
                    lastBytesFailure = failure
                    recordFailure(kind, current)
                    break
                }
                var redirected = false
                val bytes = response.use { resp ->
                    if (resp.code in 300..399) {
                        val location = resp.header("Location")
                        if (location.isNullOrBlank() || hops >= 5) {
                            return BytesResult(null, "HTTP ${resp.code}")
                        }
                        hops++
                        redirected = true
                        current = try {
                            java.net.URL(java.net.URL(current), location).toString()
                        } catch (_: Exception) {
                            return BytesResult(null, "HTTP ${resp.code}")
                        }
                        return@use null
                    }
                    if (resp.code !in 200..299) {
                        failure = "HTTP ${resp.code}"
                        lastBytesFailure = failure
                        recordFailure(FetchFailure.HTTP, current, resp.code)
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
                    } catch (e: IOException) {
                        failure = "NETWORK ${e.javaClass.simpleName}"
                        lastBytesFailure = failure
                        null
                    }
                }
                if (bytes != null) return BytesResult(bytes, null)
                if (!redirected) break
            }
            if (attempt == 0) Thread.sleep(350)
        }
        return BytesResult(null, failure)
    }
}
