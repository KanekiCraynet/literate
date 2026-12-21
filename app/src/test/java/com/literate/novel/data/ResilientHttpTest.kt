package com.literate.novel.data

import com.literate.novel.core.network.FetchFailure
import com.literate.novel.core.network.FetchResult
import com.literate.novel.core.network.ResilientHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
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
    fun `real slug parsed from redirect final url`() {
        assertEquals(
            "affair-agency",
            MangaSusukuApi.slugFromFinalUrl("https://mangasusuku.com/komik/affair-agency/")
        )
        assertEquals(null, MangaSusukuApi.slugFromFinalUrl("https://mangasusuku.com/"))
    }
}
