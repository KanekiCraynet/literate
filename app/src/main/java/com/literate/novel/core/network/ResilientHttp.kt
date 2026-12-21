package com.literate.novel.core.network

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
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
    val finalUrl: String = ""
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

    internal val fallbackDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = try {
            Dns.SYSTEM.lookup(hostname)
        } catch (e: UnknownHostException) {
            doh.lookup(hostname)
        }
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

    fun getText(url: String, allowedHosts: Set<String>): FetchResult = withRetry { _ ->
        var current = url
        var hops = 0
        while (true) {
            val host = try {
                java.net.URL(current).host?.lowercase()
            } catch (_: Exception) { null }
            if (host == null || allowedHosts.none { a ->
                    if (a.startsWith("*.")) host == a.drop(2) || host.endsWith(".${a.drop(2)}")
                    else host == a
                } || !SafeHttps.isSafeExternalHttpsUrl(current)
            ) {
                return@withRetry FetchResult(null, failure = FetchFailure.NETWORK, finalUrl = current)
            }
            val response = try {
                client.newCall(
                    Request.Builder().url(current)
                        .header("Accept", "application/json, text/html")
                        .header("User-Agent", "Literate/1.3 (github.com/KanekiCraynet/literate)")
                        .build()
                ).execute()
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
                return@withRetry FetchResult(body, resp.code, null, current)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        FetchResult(null, failure = FetchFailure.NETWORK)
    }
}
