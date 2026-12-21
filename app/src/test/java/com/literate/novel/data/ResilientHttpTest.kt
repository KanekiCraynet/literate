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

    @Test
    fun `real slug parsed from redirect final url`() {
        assertEquals(
            "affair-agency",
            MangaSusukuApi.slugFromFinalUrl("https://mangasusuku.com/komik/affair-agency/")
        )
        assertEquals(null, MangaSusukuApi.slugFromFinalUrl("https://mangasusuku.com/"))
    }

    @Test
    fun `private dns active blocks public doh fallback`() {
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
        // Strict (named server) and opportunistic (unnamed) both gate.
        assertTrue(!ResilientHttp.NetworkEnvironment(true, "dns.example").usePublicDoh)
        assertTrue(ResilientHttp.NetworkEnvironment(true, "dns.example").privateDnsStrict)
        assertTrue(!ResilientHttp.NetworkEnvironment(true, null).usePublicDoh)
        assertTrue(ResilientHttp.NetworkEnvironment(false, null).usePublicDoh)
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
}
