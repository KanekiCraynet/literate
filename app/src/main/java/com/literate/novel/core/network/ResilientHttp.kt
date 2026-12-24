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
import com.literate.novel.core.AppLog

enum class FetchFailure { DNS, PRIVATE_DNS, CAPTIVE_PORTAL, TLS, TIMEOUT, HTTP, BLOCK_PAGE, NETWORK, EMPTY, TOO_LARGE }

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
        FetchFailure.TLS -> "Tahap TLS ke $source gagal. Jaringan mungkin memblokir koneksi aman ini. Coba aktifkan Private DNS mode ketat dengan hostname 1dot1dot1dot1.cloudflare-dns.com di Pengaturan Android > Jaringan > Private DNS, atau ganti jaringan. Panduan satu ketuk ada di Bantuan."
        FetchFailure.TIMEOUT -> "Tahap koneksi ke $source melewati batas waktu. Coba lagi."
        FetchFailure.HTTP -> "Tahap HTTP: $source mengembalikan error $httpCode. Coba lagi nanti."
        FetchFailure.BLOCK_PAGE -> "Tahap HTTP: $source mengembalikan halaman blokir, bukan data. Jaringan mungkin memblokir sumber ini."
        FetchFailure.EMPTY -> "Tahap data: $source menjawab tanpa data chapter."
        FetchFailure.TOO_LARGE -> "Tahap data: respons $source melebihi batas ukuran, jadi tidak diulang."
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
        } catch (e: Exception) {
            AppLog.swallowed("ResilientHttp", e)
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

    private fun dohResolver(host: String, vararg bootstrapIps: String, path: String = "dns-query"): Dns {
        return DnsOverHttps.Builder()
            .client(bootstrapClient())
            .url(okhttp3.HttpUrl.Builder().scheme("https").host(host)
                .addPathSegment(path).build())
            .bootstrapDnsHosts(*bootstrapIps.map { InetAddress.getByName(it) }.toTypedArray())
            .build()
    }

    // Three independent operators so one blocked DoH endpoint is not
    // a single point of failure. Bootstrap IPs avoid resolving the
    // DoH hostname through the possibly hijacked system resolver.
    internal val dohResolvers: List<Dns> by lazy {
        listOf(
            dohResolver("cloudflare-dns.com", "1.1.1.1", "1.0.0.1"),
            dohResolver("dns.google", "8.8.8.8", "8.8.4.4"),
            dohResolver("dns.quad9.net", "9.9.9.9", "149.112.112.112"),
            // Backup operators (Mihon/Yokai-style longer list) so
            // blocking the first three endpoints is not fatal.
            dohResolver("unfiltered.adguard-dns.com", "94.140.14.140", "94.140.14.141"),
            dohResolver("freedns.controld.com", "76.76.2.0", "76.76.10.0", path = "p0")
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
        val host = try { java.net.URL(url).host.orEmpty() } catch (e: Exception) {
            AppLog.swallowed("ResilientHttp", e)
            ""
        }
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
            val host = try { java.net.URL(url).host.orEmpty() } catch (e: Exception) {
                AppLog.swallowed("ResilientHttp", e)
                ""
            }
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

    // Canonical policy lives in SafeHttps so both fetch paths judge
    // addresses identically; see SafeHttps.isPublicAddress.
    internal fun isPublicAddress(addr: InetAddress): Boolean =
        SafeHttps.isPublicAddress(addr)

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
        deadlineMs: Long = 12_000,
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
        } catch (e: UnknownHostException) {
            AppLog.swallowed("ResilientHttp", e)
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
            } catch (e: Exception) {
                AppLog.swallowed("ResilientHttp", e)
                emptyList()
                }.filter { isPublicAddress(it) }
                if (dohResult.isNotEmpty()) return dohResult
            }
        throw UnknownHostException(hostname)
    }

    /** DoH-only resolver: alternative IPs when system answers
     *  connect but TLS is cut (SNI/DPI on the system-chosen IP). */
    internal val dohOnlyDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            lookupPublic(
                hostname,
                { throw UnknownHostException(it) },
                dohResolvers.map { resolver -> { h: String -> resolver.lookup(h) } },
                allowPublicDoh = currentEnvironment().usePublicDoh
            )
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
        val u = try { java.net.URL(url) } catch (e: Exception) {
            AppLog.swallowed("ResilientHttp", e)
            return false
        }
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
            val addr = try { InetAddress.getByName(bare) } catch (e: Exception) {
                AppLog.swallowed("ResilientHttp", e)
                return false
            }
            return isPublicAddress(addr)
        }
        return true
    }

    // Canonical policy lives in SafeHttps so both fetch paths judge
    // URLs identically; see SafeHttps.isPublicHttpsUrl.
    internal fun isPublicHttpsUrl(url: String): Boolean =
        SafeHttps.isPublicHttpsUrl(url)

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

    /** Same client resolving only via DoH (alternative IPs). */
    internal val dohOnlyClient: OkHttpClient by lazy {
        client.newBuilder().dns(dohOnlyDns).build()
    }

    /**
     * ECH (Encrypted Client Hello) hides SNI, but needs Android 17
     * (API 37) platform TLS plus OkHttp fetching HTTPS records via
     * DnsOverHttps directly. Below API 37, or under strict Private
     * DNS (user choice respected), the normal client is used.
     * Internal predicate so tests can lock the gate.
     */
    // ECH stays gated OFF: echClient would need a Dns wrapper that
    // filters private answers and falls back across operators like
    // fallbackDns; raw DnsOverHttps would drop anti-rebinding.
    internal fun echEligible(sdkInt: Int, env: NetworkEnvironment): Boolean = false

    internal val echClient: OkHttpClient by lazy {
        client.newBuilder().dns(dohResolvers.first()).build()
    }

    internal fun activeClient(): OkHttpClient =
        if (echEligible(Build.VERSION.SDK_INT, currentEnvironment())) echClient
        else client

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

    /** Body past the size cap: retrying only re-downloads it. */
    internal class BodyTooLargeException : IOException("body too large")

    internal const val MAX_BODY_BYTES = 10L * 1024 * 1024

    /** Longest Retry-After honoured inline; beyond it, no retry. */
    internal const val MAX_RETRY_AFTER_MS = 30_000L

    /**
     * Read a response body under the cap. A declared
     * Content-Length past the cap fails before downloading;
     * a lying/absent one is cut while streaming.
     */
    internal fun readBodyCapped(
        body: okhttp3.ResponseBody?,
        maxBytes: Long = MAX_BODY_BYTES
    ): ByteArray {
        if (body == null) return ByteArray(0)
        if (body.contentLength() > maxBytes) throw BodyTooLargeException()
        return body.byteStream().use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = stream.read(buf)
                if (n == -1) break
                total += n
                if (total > maxBytes) throw BodyTooLargeException()
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    /**
     * Retry-After as delay millis: delta-seconds or HTTP-date.
     * Null when absent/unparseable.
     */
    internal fun retryAfterMs(
        header: String?,
        nowMs: Long = System.currentTimeMillis()
    ): Long? {
        val value = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        value.toLongOrNull()?.let { seconds ->
            return if (seconds < 0) null else seconds * 1000
        }
        val dateMs = runCatching {
            java.text.SimpleDateFormat(
                "EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US
            ).parse(value)?.time
        }.getOrNull() ?: return null
        return (dateMs - nowMs).coerceAtLeast(0)
    }

    private fun headersMap(resp: okhttp3.Response): Map<String, String> =
        resp.headers.toMultimap()
            .mapKeys { it.key.lowercase() }
            .mapValues { it.value.firstOrNull().orEmpty() }

    /**
     * Retry only transient failures: timeout, network, HTTP
     * 5xx/429. TOO_LARGE never retries (each attempt would
     * re-download the cap). A 429 waits at least its
     * Retry-After; past [MAX_RETRY_AFTER_MS] it does not retry
     * at all instead of hammering sooner than the server asked
     * or blocking the thread longer.
     */
    internal fun withRetry(
        attempts: Int = 3,
        sleeper: (Long) -> Unit = { Thread.sleep(it) },
        block: (Int) -> FetchResult
    ): FetchResult {
        var last: FetchResult = FetchResult(null, failure = FetchFailure.NETWORK)
        for (i in 0 until attempts) {
            last = block(i)
            if (last.ok) return last
            val retryable = last.failure == FetchFailure.TIMEOUT ||
                last.failure == FetchFailure.TLS ||
                last.failure == FetchFailure.NETWORK ||
                (last.failure == FetchFailure.HTTP && (last.httpCode >= 500 || last.httpCode == 429))
            if (!retryable || i == attempts - 1) return last
            var delayMs = 400L shl i
            if (last.httpCode == 429) {
                val retryAfter = retryAfterMs(last.headers["retry-after"])
                if (retryAfter != null) {
                    if (retryAfter > MAX_RETRY_AFTER_MS) return last
                    delayMs = maxOf(delayMs, retryAfter)
                }
            }
            sleeper(delayMs)
        }
        return last
    }

    fun getText(
        url: String,
        allowedHosts: Set<String>,
        headers: Map<String, String> = emptyMap(),
        liveCall: java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>? = null,
        // Callers fetching one very large page (IndoWebNovel
        // detail, ~1.1 MB) cap this below the default so a
        // failing source is not re-downloaded three times
        // before the user sees an error and a retry button.
        attempts: Int = 3
    ): FetchResult {
        if (currentEnvironment().needsCaptiveSignIn) {
            recordFailure(FetchFailure.CAPTIVE_PORTAL, url)
            return FetchResult(null, failure = FetchFailure.CAPTIVE_PORTAL, finalUrl = url)
        }
        var previousFailure: FetchFailure? = null
        return withRetry(attempts = attempts.coerceAtLeast(1)) { attempt ->
        var current = url
        var hops = 0
        while (true) {
            if (!isAllowedUrl(current, allowedHosts)) {
                return@withRetry FetchResult(null, failure = FetchFailure.NETWORK, finalUrl = current)
            }
            val response = try {
                val call = (if (attempt == 1 && previousFailure == FetchFailure.TLS && currentEnvironment().usePublicDoh) dohOnlyClient else activeClient()).newCall(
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
                previousFailure = failure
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
                if (resp.code !in 200..299) {
                    // Error body is never read (a huge 429/5xx
                    // body must not be downloaded to be discarded);
                    // headers ride along for Retry-After.
                    recordFailure(FetchFailure.HTTP, current, resp.code)
                    return@withRetry FetchResult(
                        null, resp.code, FetchFailure.HTTP, current,
                        headersMap(resp)
                    )
                }
                val body = try {
                    readBodyCapped(resp.body)
                        .toString(Charsets.UTF_8)
                        .takeIf { it.isNotEmpty() }
                } catch (e: BodyTooLargeException) {
                    recordFailure(FetchFailure.TOO_LARGE, current, resp.code)
                    return@withRetry FetchResult(
                        null, resp.code, FetchFailure.TOO_LARGE, current
                    )
                } catch (e: IOException) {
                    return@withRetry FetchResult(null, resp.code, classify(e), current)
                }
                if (body.isNullOrBlank()) {
                    recordFailure(FetchFailure.EMPTY, current)
                    return@withRetry FetchResult(null, resp.code, FetchFailure.EMPTY, current)
                }
                if (looksLikeBlockPage(body)) {
                    recordFailure(FetchFailure.BLOCK_PAGE, current)
                    return@withRetry FetchResult(null, resp.code, FetchFailure.BLOCK_PAGE, current)
                }
                return@withRetry FetchResult(body, resp.code, null, current, headersMap(resp))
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
            activeClient().newCall(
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
            if (resp.code !in 200..299) {
                return@use FetchResult(
                    null, resp.code, FetchFailure.HTTP, url,
                    headersMap(resp)
                )
            }
            val body = try {
                readBodyCapped(resp.body).toString(Charsets.UTF_8)
                    .takeIf { it.isNotEmpty() }
            } catch (e: BodyTooLargeException) {
                return@use FetchResult(
                    null, resp.code, FetchFailure.TOO_LARGE, url
                )
            } catch (e: IOException) {
                return@use FetchResult(null, resp.code, classify(e), url)
            }
            if (body.isNullOrBlank()) FetchResult(null, resp.code, FetchFailure.EMPTY, url)
            else FetchResult(body, resp.code, null, url, headersMap(resp))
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
        getBytesInternal(url, referer, activeClient(), isCancelled, registerCall) {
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
            // Only transient failures earn the second attempt:
            // a 4xx or an over-cap body would just re-download.
            var retryable = false
            var retryDelayMs = 350L
            if (isCancelled()) return BytesResult(null, failure)
            var current = url
            var hops = 0
            while (true) {
                if (isCancelled()) return BytesResult(null, failure)
                if (!isUrlAllowed(current)) {
                    return BytesResult(null, failure ?: "URL_NOT_ALLOWED")
                }
                val call = (if (attempt > 0 && currentEnvironment().usePublicDoh &&
                    (fetchClient === client || fetchClient === echClient))
                    dohOnlyClient else fetchClient).newCall(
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
                    retryable = kind == FetchFailure.TIMEOUT ||
                        kind == FetchFailure.TLS ||
                        kind == FetchFailure.NETWORK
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
                        retryable = resp.code >= 500 || resp.code == 429
                        if (resp.code == 429) {
                            val retryAfter =
                                retryAfterMs(resp.header("Retry-After"))
                            if (retryAfter != null) {
                                if (retryAfter > MAX_RETRY_AFTER_MS) {
                                    // Do not retry sooner than the
                                    // server asked, nor block longer.
                                    retryable = false
                                } else {
                                    retryDelayMs =
                                        maxOf(retryDelayMs, retryAfter)
                                }
                            }
                        }
                        return@use null
                    }
                    try {
                        readBodyCapped(resp.body)
                    } catch (e: BodyTooLargeException) {
                        failure = "BODY_TOO_LARGE"
                        lastBytesFailure = failure
                        recordFailure(FetchFailure.TOO_LARGE, current, resp.code)
                        retryable = false
                        null
                    } catch (e: IOException) {
                        failure = "NETWORK ${e.javaClass.simpleName}"
                        lastBytesFailure = failure
                        retryable = true
                        null
                    }
                }
                if (bytes != null) return BytesResult(bytes, null)
                if (!redirected) break
            }
            if (attempt == 0) {
                if (!retryable || isCancelled()) {
                    return BytesResult(null, failure)
                }
                Thread.sleep(retryDelayMs)
            }
        }
        return BytesResult(null, failure)
    }
}
