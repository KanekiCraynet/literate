package com.literate.novel.data

import com.literate.novel.core.network.FetchFailure
import com.literate.novel.core.network.FetchResult
import com.literate.novel.core.network.ResilientHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class ResilientHttpTest {
    @Test
    fun `okhttp5 fast fallback off on both clients, custom dns kept`() {
        // OkHttp 5 defaults fastFallback (Happy Eyeballs) on; 4.12
        // connected sequentially. Both builders must keep it off for
        // behaviour parity / A10s load, and the main client must keep
        // the custom fallbackDns that filters private answers.
        assertFalse(ResilientHttp.bootstrapClient().fastFallback)
        assertFalse(ResilientHttp.client.fastFallback)
        assertSame(ResilientHttp.fallbackDns, ResilientHttp.client.dns)
    }

    @Test
    fun `failures classified distinctly`() {
        assertEquals(FetchFailure.DNS, ResilientHttp.classify(UnknownHostException("x")))
        assertEquals(FetchFailure.TLS, ResilientHttp.classify(SSLException("x")))
        assertEquals(FetchFailure.TIMEOUT, ResilientHttp.classify(SocketTimeoutException("x")))
    }

    @Test
    fun `block page detected, json is not`() {
        assertTrue(ResilientHttp.looksLikeBlockPage("<html>Internet Positif - situs ini diblokir</html>"))
        assertTrue(!ResilientHttp.looksLikeBlockPage("{\"success\":true}"))
    }

    @Test
    fun `retry succeeds after transient timeout`() {
        var calls = 0
        val result = ResilientHttp.withRetry {
            calls++
            if (calls < 3) FetchResult(null, failure = FetchFailure.TIMEOUT)
            else FetchResult("ok", 200)
        }
        assertTrue(result.ok)
        assertEquals(3, calls)
    }

    @Test
    fun `bounded attempts stop at the cap`() {
        // IndoWebNovel detail caps at 2 attempts so one huge
        // page is not re-downloaded three times on failure.
        var calls = 0
        val result = ResilientHttp.withRetry(
            attempts = 2, sleeper = { }
        ) {
            calls++
            FetchResult(null, failure = FetchFailure.TIMEOUT)
        }
        assertFalse(result.ok)
        assertEquals(2, calls)
    }

    @Test
    fun `dns failure is not retried blindly`() {
        var calls = 0
        val result = ResilientHttp.withRetry {
            calls++
            FetchResult(null, failure = FetchFailure.DNS)
        }
        assertEquals(FetchFailure.DNS, result.failure)
        assertEquals(1, calls)
    }

    @Test
    fun `too large body is not retried`() {
        var calls = 0
        val sleeps = mutableListOf<Long>()
        val result = ResilientHttp.withRetry(sleeper = { sleeps.add(it) }) {
            calls++
            FetchResult(null, 200, FetchFailure.TOO_LARGE)
        }
        assertEquals(FetchFailure.TOO_LARGE, result.failure)
        assertEquals(1, calls)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun `429 waits at least retry-after`() {
        var calls = 0
        val sleeps = mutableListOf<Long>()
        val result = ResilientHttp.withRetry(sleeper = { sleeps.add(it) }) {
            calls++
            if (calls < 2) {
                FetchResult(
                    null, 429, FetchFailure.HTTP,
                    headers = mapOf("retry-after" to "2")
                )
            } else FetchResult("ok", 200)
        }
        assertTrue(result.ok)
        assertEquals(listOf(2000L), sleeps)
    }

    @Test
    fun `429 with retry-after past cap is not retried early`() {
        var calls = 0
        val result = ResilientHttp.withRetry(sleeper = { }) {
            calls++
            FetchResult(
                null, 429, FetchFailure.HTTP,
                headers = mapOf("retry-after" to "3600")
            )
        }
        assertEquals(429, result.httpCode)
        assertEquals(1, calls)
    }

    @Test
    fun `retry-after parses delta seconds and http date`() {
        assertEquals(5000L, ResilientHttp.retryAfterMs("5"))
        assertEquals(null, ResilientHttp.retryAfterMs(null))
        assertEquals(null, ResilientHttp.retryAfterMs("nonsense"))
        val now = java.text.SimpleDateFormat(
            "EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US
        ).parse("Wed, 21 Oct 2015 07:28:00 GMT")!!.time
        assertEquals(
            60_000L,
            ResilientHttp.retryAfterMs(
                "Wed, 21 Oct 2015 07:29:00 GMT", nowMs = now
            )
        )
    }

    @Test
    fun `allowlisted hostname allowed without system resolution`() {
        // ISP-blocked DNS: validation must not resolve the hostname,
        // or the DoH fallback never runs.
        assertTrue(
            ResilientHttp.isAllowedUrl(
                "https://mangasusuku.com/komik/x/", setOf("mangasusuku.com")
            )
        )
        assertTrue(
            !ResilientHttp.isAllowedUrl(
                "https://evil.example/komik/x/", setOf("mangasusuku.com")
            )
        )
        assertTrue(
            !ResilientHttp.isAllowedUrl(
                "https://127.0.0.1/x", setOf("127.0.0.1")
            )
        )
    }

    @Test
    fun `doh fallback used when system dns fails, private dropped`() {
        val public = InetAddress.getByName("93.184.216.34")
        val result = ResilientHttp.lookupPublic(
            "mangasusuku.com",
            system = { throw UnknownHostException(it) },
            dohLookup = { listOf(InetAddress.getByName("127.0.0.1"), public) }
        )
        assertEquals(listOf(public), result)
    }

    @Test
    fun `public image url allowed without allowlist or resolution`() {
        // Provider CDNs vary; any public https host passes, and the
        // check must not resolve (ISP-blocked system DNS).
        assertTrue(ResilientHttp.isPublicHttpsUrl("https://cdn.example-cdn.net/cover/1.jpg"))
        assertTrue(ResilientHttp.isPublicHttpsUrl("https://i3.nhentai.net/galleries/1/1.jpg"))
        assertTrue(ResilientHttp.isPublicHttpsUrl("https://93.184.216.34/cover.jpg"))
        assertTrue(ResilientHttp.isPublicHttpsUrl("https://[2606:4700:4700::1111]/cover.jpg"))
    }

    @Test
    fun `private and non-canonical image urls rejected`() {
        val rejected = listOf(
            "http://cdn.example.net/cover.jpg",
            "https://127.0.0.1/cover.jpg",
            "https://10.0.0.5/cover.jpg",
            "https://192.168.1.1/cover.jpg",
            "https://172.16.0.9/cover.jpg",
            "https://169.254.169.254/latest/meta-data",
            "https://100.64.1.1/cover.jpg",
            "https://0.0.0.0/cover.jpg",
            "https://2130706433/cover.jpg",
            "https://0x7f000001/cover.jpg",
            "https://0177.0.0.1/cover.jpg",
            "https://127.1/cover.jpg",
            "https://[::1]/cover.jpg",
            "https://[::ffff:127.0.0.1]/cover.jpg",
            "https://[fd00::1]/cover.jpg",
            "https://[fe80::1]/cover.jpg",
            "https://localhost/cover.jpg",
            "https://nas.local/cover.jpg",
            "https://intranet/cover.jpg",
            "https://user:pass@cdn.example.net/cover.jpg",
            "https://cdn.example.net@127.0.0.1/cover.jpg",
            "not a url",
            ""
        )
        rejected.forEach { url ->
            assertTrue("must reject $url", !ResilientHttp.isPublicHttpsUrl(url))
        }
    }

    @Test
    fun `private dns answers dropped, public kept`() {
        val public = InetAddress.getByName("93.184.216.34")
        val result = ResilientHttp.lookupPublic(
            "cdn.example.net",
            system = {
                listOf(
                    InetAddress.getByName("10.0.0.5"),
                    InetAddress.getByName("100.64.1.1"),
                    public
                )
            },
            dohLookup = { throw AssertionError("DoH must not run") }
        )
        assertEquals(listOf(public), result)
        // System DNS rebinding to only-private answers falls to DoH.
        val viaDoh = ResilientHttp.lookupPublic(
            "cdn.example.net",
            system = { listOf(InetAddress.getByName("192.168.1.1")) },
            dohLookup = { listOf(public) }
        )
        assertEquals(listOf(public), viaDoh)
    }

    /** Fake transport: answers from a script, records requested URLs. */
    private fun scriptedClient(
        requested: MutableList<String>,
        script: (String) -> Pair<Int, Map<String, String>>
    ): okhttp3.OkHttpClient = okhttp3.OkHttpClient.Builder()
        .followRedirects(false)
        .addInterceptor { chain ->
            val url = chain.request().url.toString()
            requested.add(url)
            val (code, headers) = script(url)
            val builder = okhttp3.Response.Builder()
                .request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(code)
                .message("scripted")
                .body((if (code in 200..299) "img-bytes" else "").toResponseBody(null))
            headers.forEach { (k, v) -> builder.header(k, v) }
            builder.build()
        }
        .build()

    @Test
    fun `image fetch follows public redirect`() {
        val requested = mutableListOf<String>()
        val client = scriptedClient(requested) { url ->
            if (url.contains("cdn-a.example")) {
                302 to mapOf("Location" to "https://cdn-b.example/cover.jpg")
            } else {
                200 to emptyMap()
            }
        }
        val bytes = ResilientHttp.getBytesPublic(
            "https://cdn-a.example/cover.jpg", null, client
        )
        assertEquals("img-bytes", bytes?.toString(Charsets.UTF_8))
        assertEquals(2, requested.size)
    }

    @Test
    fun `image fetch rejects redirect to private address before connecting`() {
        val requested = mutableListOf<String>()
        val client = scriptedClient(requested) {
            302 to mapOf("Location" to "https://127.0.0.1/admin")
        }
        val bytes = ResilientHttp.getBytesPublic(
            "https://cdn-a.example/cover.jpg", null, client
        )
        assertEquals(null, bytes)
        // The private hop is revalidated and never requested.
        assertEquals(listOf("https://cdn-a.example/cover.jpg"), requested)
    }

    @Test
    fun `image fetch cancelled before start never connects`() {
        val requested = mutableListOf<String>()
        val client = scriptedClient(requested) { 200 to emptyMap() }
        val bytes = ResilientHttp.getBytesPublic(
            "https://cdn-a.example/cover.jpg", null, client,
            isCancelled = { true }
        )
        assertEquals(null, bytes)
        assertEquals(emptyList<String>(), requested)
    }

    @Test
    fun `image fetch registers in-flight call for cancellation`() {
        val requested = mutableListOf<String>()
        val client = scriptedClient(requested) { 200 to emptyMap() }
        var registered: okhttp3.Call? = null
        val bytes = ResilientHttp.getBytesPublic(
            "https://cdn-a.example/cover.jpg", null, client,
            registerCall = { registered = it }
        )
        assertEquals("img-bytes", bytes?.toString(Charsets.UTF_8))
        // The exact call that ran was handed to the caller, which
        // is what lets a download cancel abort the socket read.
        assertEquals(true, registered?.isExecuted())
    }

    /** Scripted transport with caller-chosen body per request. */
    private fun scriptedBodyClient(
        requested: MutableList<String>,
        script: (Int) -> Triple<Int, Map<String, String>, String>
    ): okhttp3.OkHttpClient = okhttp3.OkHttpClient.Builder()
        .followRedirects(false)
        .addInterceptor { chain ->
            requested.add(chain.request().url.toString())
            val (code, headers, body) = script(requested.size)
            val builder = okhttp3.Response.Builder()
                .request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(code)
                .message("scripted")
                .body(body.toResponseBody(null))
            headers.forEach { (k, v) -> builder.header(k, v) }
            builder.build()
        }
        .build()

    @Test
    fun `image fetch 404 is not retried`() {
        val requested = mutableListOf<String>()
        val client = scriptedBodyClient(requested) {
            Triple(404, emptyMap(), "")
        }
        val bytes = ResilientHttp.getBytesPublic(
            "https://cdn-a.example/gone.jpg", null, client
        )
        assertEquals(null, bytes)
        assertEquals(1, requested.size)
    }

    @Test
    fun `image fetch 429 honours retry-after then succeeds`() {
        val requested = mutableListOf<String>()
        val client = scriptedBodyClient(requested) { attempt ->
            if (attempt == 1) {
                Triple(429, mapOf("Retry-After" to "0"), "")
            } else {
                Triple(200, emptyMap(), "img-bytes")
            }
        }
        val bytes = ResilientHttp.getBytesPublic(
            "https://cdn-a.example/cover.jpg", null, client
        )
        assertEquals("img-bytes", bytes?.toString(Charsets.UTF_8))
        assertEquals(2, requested.size)
    }

    @Test
    fun `image fetch over cap body fails once as too large`() {
        val requested = mutableListOf<String>()
        val huge = "x".repeat(10 * 1024 * 1024 + 1)
        val client = scriptedBodyClient(requested) {
            Triple(200, emptyMap(), huge)
        }
        val bytes = ResilientHttp.getBytesPublic(
            "https://cdn-a.example/huge.jpg", null, client
        )
        assertEquals(null, bytes)
        assertEquals(1, requested.size)
        assertEquals("BODY_TOO_LARGE", ResilientHttp.lastBytesFailure)
    }

    @Test
    fun `real slug parsed from redirect final url`() {
        assertEquals(
            "affair-agency",
            MangaSusukuApi.slugFromFinalUrl("https://mangasusuku.com/komik/affair-agency/")
        )
        assertEquals(null, MangaSusukuApi.slugFromFinalUrl("https://mangasusuku.com/"))
    }

    @Test
    fun `strict private dns blocks public doh fallback`() {
        var dohCalls = 0
        try {
            ResilientHttp.lookupPublic(
                "mangasusuku.com",
                system = { throw UnknownHostException(it) },
                dohLookups = listOf({ dohCalls++; listOf(InetAddress.getByName("93.184.216.34")) }),
                allowPublicDoh = false
            )
            fail("must throw when Private DNS is honoured and system DNS fails")
        } catch (_: UnknownHostException) {
        }
        assertEquals(0, dohCalls)
        // Only strict (explicit hostname) gates public DoH, and it
        // gates even while the strict server is unreachable
        // (active=false, name still configured).
        assertTrue(!ResilientHttp.NetworkEnvironment(true, "dns.example").usePublicDoh)
        assertTrue(ResilientHttp.NetworkEnvironment(true, "dns.example").privateDnsStrict)
        assertTrue(!ResilientHttp.NetworkEnvironment(false, "dns.example").usePublicDoh)
        assertTrue(ResilientHttp.NetworkEnvironment(false, "dns.example").privateDnsStrict)
        // Automatic (opportunistic, no hostname) is the platform
        // default: it must still fall back to public DoH, as must
        // Private DNS off.
        assertTrue(ResilientHttp.NetworkEnvironment(true, null).usePublicDoh)
        assertTrue(!ResilientHttp.NetworkEnvironment(true, null).privateDnsStrict)
        assertTrue(ResilientHttp.NetworkEnvironment(false, null).usePublicDoh)
        // The strict error names the hostname/mode; it is never
        // shown for Automatic, where no hostname exists to check.
        val strictMsg = FetchResult(null, failure = FetchFailure.PRIVATE_DNS)
            .describe("sumber")
        assertTrue(strictMsg.contains("mode ketat"))
        assertTrue(strictMsg.contains("hostname Private DNS"))
    }

    @Test
    fun `doh operators tried in order until one answers`() {
        val public = InetAddress.getByName("93.184.216.34")
        val tried = mutableListOf<Int>()
        val result = ResilientHttp.lookupPublic(
            "mangasusuku.com",
            system = { throw UnknownHostException(it) },
            dohLookups = listOf(
                { tried.add(1); throw UnknownHostException(it) },
                { tried.add(2); listOf(InetAddress.getByName("127.0.0.1")) },
                { tried.add(3); listOf(public) }
            ),
            allowPublicDoh = true
        )
        assertEquals(listOf(1, 2, 3), tried)
        assertEquals(listOf(public), result)
    }

    @Test
    fun `dns deadline bounds slow system lookup`() {
        val started = System.currentTimeMillis()
        try {
            ResilientHttp.lookupPublic(
                "slow.example",
                system = { Thread.sleep(5_000); listOf(InetAddress.getByName("93.184.216.34")) },
                dohLookups = listOf({ listOf(InetAddress.getByName("93.184.216.34")) }),
                allowPublicDoh = true,
                deadlineMs = 300
            )
            fail("must throw after deadline")
        } catch (_: UnknownHostException) {
        }
        assertTrue(System.currentTimeMillis() - started < 2_000)
    }

    @Test
    fun `captive portal and private dns errors name their stage`() {
        assertTrue(
            FetchResult(null, failure = FetchFailure.CAPTIVE_PORTAL)
                .describe("sumber").contains("captive portal")
        )
        assertTrue(
            FetchResult(null, failure = FetchFailure.PRIVATE_DNS)
                .describe("sumber").contains("Private DNS")
        )
        assertTrue(
            ResilientHttp.NetworkEnvironment(captivePortal = true, validated = false)
                .needsCaptiveSignIn
        )
        assertTrue(
            !ResilientHttp.NetworkEnvironment(captivePortal = true, validated = true)
                .needsCaptiveSignIn
        )
    }

    @Test
    fun `tls error guides to private dns strict hostname`() {
        val text = FetchResult(null, failure = FetchFailure.TLS).describe("sumber")
        assertTrue(text.contains("1dot1dot1dot1.cloudflare-dns.com"))
        assertTrue(text.contains("Private DNS"))
    }

    @Test
    fun `ech gated off until filtered wrapper exists`() {
        val open = ResilientHttp.NetworkEnvironment()
        val strict = ResilientHttp.NetworkEnvironment(
            privateDnsServerName = "dns.example"
        )
        assertTrue(!ResilientHttp.echEligible(37, open))
        assertTrue(!ResilientHttp.echEligible(36, open))
        assertTrue(!ResilientHttp.echEligible(37, strict))
    }

    @Test
    fun `five doh operators including backups`() {
        assertEquals(5, ResilientHttp.dohResolvers.size)
    }

    @Test
    fun `hung system dns is cut at its budget and doh still answers`() {
        // Regression: one shared 8 s deadline let a hung system
        // lookup consume everything, so DoH was never attempted.
        val public = InetAddress.getByName("93.184.216.34")
        var dohCalls = 0
        val started = System.currentTimeMillis()
        val result = ResilientHttp.lookupPublic(
            "slow.example",
            system = { Thread.sleep(10_000); listOf(public) },
            dohLookups = listOf({ dohCalls++; listOf(public) }),
            allowPublicDoh = true,
            deadlineMs = 2_000,
            systemBudgetMs = 300
        )
        assertEquals(listOf(public), result)
        assertEquals(1, dohCalls)
        // Cut near the 300 ms system budget, not the 2 s deadline.
        assertTrue(System.currentTimeMillis() - started < 1_500)
    }

    @Test
    fun `every doh operator is attempted even when earlier ones hang`() {
        val public = InetAddress.getByName("93.184.216.34")
        val tried = mutableListOf<Int>()
        val started = System.currentTimeMillis()
        val result = ResilientHttp.lookupPublic(
            "blocked.example",
            system = { throw UnknownHostException(it) },
            dohLookups = listOf(
                { tried.add(1); Thread.sleep(10_000); listOf(public) },
                { tried.add(2); Thread.sleep(10_000); listOf(public) },
                { tried.add(3); listOf(public) }
            ),
            allowPublicDoh = true,
            deadlineMs = 1_800,
            systemBudgetMs = 300
        )
        assertEquals(listOf(1, 2, 3), tried)
        assertEquals(listOf(public), result)
        assertTrue(System.currentTimeMillis() - started < 3_000)
    }

    @Test
    fun `saturated system executor does not kill doh fallback`() {
        // Regression: one fixed 4-thread pool shared by system+DoH;
        // uninterruptible native lookups poisoned it and all DNS
        // (DoH included) died as "saturated".
        val public = InetAddress.getByName("93.184.216.34")
        val release = java.util.concurrent.CountDownLatch(1)
        val startedLatch = java.util.concurrent.CountDownLatch(1)
        val systemExec = ResilientHttp.newDnsExecutor("test-system", 1)
        val dohExec = ResilientHttp.newDnsExecutor("test-doh", 2)
        try {
            // Occupy the only system thread with a lookup that
            // ignores interrupts, like a stuck native getaddrinfo.
            systemExec.submit {
                startedLatch.countDown()
                while (release.count > 0L) {
                    try { Thread.sleep(50) } catch (_: InterruptedException) { }
                }
            }
            assertTrue(startedLatch.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val result = ResilientHttp.lookupPublic(
                "blocked.example",
                system = { listOf(public) },
                dohLookups = listOf({ listOf(public) }),
                allowPublicDoh = true,
                deadlineMs = 2_000,
                systemBudgetMs = 300,
                systemExecutor = systemExec,
                dohExecutor = dohExec
            )
            assertEquals(listOf(public), result)
        } finally {
            release.countDown()
            systemExec.shutdownNow()
            dohExec.shutdownNow()
        }
    }

    @Test
    fun `dns executor grows past four concurrent lookups up to its cap`() {
        // Cached, not fixed: >4 simultaneous hung lookups must not
        // queue behind / reject each other while under the cap.
        val exec = ResilientHttp.newDnsExecutor("test-grow", 8)
        val release = java.util.concurrent.CountDownLatch(1)
        val running = java.util.concurrent.CountDownLatch(6)
        try {
            repeat(6) {
                exec.submit {
                    running.countDown()
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
            assertTrue(running.await(2, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            release.countDown()
            exec.shutdownNow()
        }
    }

    @Test
    fun `busy doh pool queues burst instead of dropping it`() {
        // Greptile P1 on PR #90: SynchronousQueue rejected DoH work
        // the moment all threads were busy, failing requests with
        // deadline left. The queueing DoH pool waits for capacity.
        val public = InetAddress.getByName("93.184.216.34")
        val release = java.util.concurrent.CountDownLatch(1)
        val startedLatch = java.util.concurrent.CountDownLatch(1)
        val systemExec = ResilientHttp.newDnsExecutor("test-system-q", 2)
        val dohExec = ResilientHttp.newDnsExecutor("test-doh-q", 1, queueCapacity = 4)
        try {
            dohExec.submit {
                startedLatch.countDown()
                release.await(5, java.util.concurrent.TimeUnit.SECONDS)
            }
            assertTrue(startedLatch.await(2, java.util.concurrent.TimeUnit.SECONDS))
            Thread { Thread.sleep(300); release.countDown() }.start()
            val result = ResilientHttp.lookupPublic(
                "blocked.example",
                system = { throw UnknownHostException(it) },
                dohLookups = listOf({ listOf(public) }),
                allowPublicDoh = true,
                deadlineMs = 3_000,
                systemBudgetMs = 300,
                systemExecutor = systemExec,
                dohExecutor = dohExec
            )
            assertEquals(listOf(public), result)
        } finally {
            release.countDown()
            systemExec.shutdownNow()
            dohExec.shutdownNow()
        }
    }
}
