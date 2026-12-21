package com.literate.novel.data

import com.literate.novel.core.network.FetchFailure
import com.literate.novel.core.network.FetchResult
import com.literate.novel.core.network.ResilientHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class ResilientHttpTest {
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
    fun `real slug parsed from redirect final url`() {
        assertEquals(
            "affair-agency",
            MangaSusukuApi.slugFromFinalUrl("https://mangasusuku.com/komik/affair-agency/")
        )
        assertEquals(null, MangaSusukuApi.slugFromFinalUrl("https://mangasusuku.com/"))
    }
}
