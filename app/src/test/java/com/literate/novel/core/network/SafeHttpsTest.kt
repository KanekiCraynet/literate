package com.literate.novel.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

class SafeHttpsTest {
    @Test
    fun `accepts public https address`() {
        assertTrue(SafeHttps.isSafeExternalHttpsUrl("https://8.8.8.8/image.jpg"))
        assertTrue(
            SafeHttps.isSafeExternalHttpsUrl(
                "https://[2606:4700:4700::1111]/image.jpg"
            )
        )
        // DNS64-synthesized NAT64 for a public IPv4 host stays usable.
        assertTrue(
            SafeHttps.isSafeExternalHttpsUrl(
                "https://[64:ff9b::808:808]/image.jpg"
            )
        )
    }

    @Test
    fun `rejects non-https and malformed urls`() {
        assertFalse(SafeHttps.isSafeExternalHttpsUrl("http://8.8.8.8/image.jpg"))
        assertFalse(SafeHttps.isSafeExternalHttpsUrl("not a url"))
        assertFalse(SafeHttps.isSafeExternalHttpsUrl(""))
        assertFalse(
            SafeHttps.isSafeExternalHttpsUrl("https://user:pass@8.8.8.8/image.jpg")
        )
    }

    @Test
    fun `rejects local and private addresses`() {
        assertFalse(SafeHttps.isSafeExternalHttpsUrl("https://localhost/image.jpg"))
        assertFalse(SafeHttps.isSafeExternalHttpsUrl("https://127.0.0.1/image.jpg"))
        assertFalse(SafeHttps.isSafeExternalHttpsUrl("https://10.0.0.1/image.jpg"))
        assertFalse(SafeHttps.isSafeExternalHttpsUrl("https://192.168.1.1/image.jpg"))
        assertFalse(SafeHttps.isSafeExternalHttpsUrl("https://[::1]/image.jpg"))
    }

    @Test
    fun `rejects special-purpose ranges java flags miss`() {
        // Regression: ULA/CGNAT/reserved used to pass SafeHttps while
        // ResilientHttp rejected them.
        val rejected = listOf(
            "https://100.64.1.1/image.jpg", // CGNAT 100.64/10
            "https://100.127.255.254/image.jpg",
            "https://169.254.169.254/latest/meta-data", // link-local
            "https://172.16.0.9/image.jpg",
            "https://192.0.2.1/image.jpg", // documentation
            "https://198.18.0.1/image.jpg", // benchmarking
            "https://198.51.100.1/image.jpg",
            "https://203.0.113.1/image.jpg",
            "https://224.0.0.1/image.jpg", // multicast
            "https://240.0.0.1/image.jpg", // reserved
            "https://255.255.255.255/image.jpg",
            "https://0.0.0.0/image.jpg",
            "https://[fd00::1]/image.jpg", // ULA fc00::/7
            "https://[fc00::1]/image.jpg",
            "https://[fe80::1]/image.jpg", // link-local
            "https://[fec0::1]/image.jpg", // deprecated site-local
            "https://[ff02::1]/image.jpg", // multicast
            "https://[::]/image.jpg", // unspecified
            "https://[::ffff:127.0.0.1]/image.jpg", // v4-mapped loopback
            "https://[::ffff:100.64.0.1]/image.jpg", // v4-mapped CGNAT
            "https://[64:ff9b::a9fe:a9fe]/image.jpg", // NAT64 -> 169.254.*
            "https://[100::1]/image.jpg", // discard-only
            "https://[2001::1]/image.jpg", // Teredo
            "https://[2001:db8::1]/image.jpg", // documentation
            "https://[2002:7f00:1::1]/image.jpg", // 6to4 -> 127.0.0.1
            "https://[3fff::1]/image.jpg" // documentation
        )
        rejected.forEach { url ->
            assertFalse("must reject $url", SafeHttps.isSafeExternalHttpsUrl(url))
        }
    }

    @Test
    fun `rejects obfuscated ip literals`() {
        val rejected = listOf(
            "https://2130706433/image.jpg",
            "https://0x7f000001/image.jpg",
            "https://0177.0.0.1/image.jpg",
            "https://127.1/image.jpg",
            "https://0/image.jpg",
            "https://nas.local/image.jpg",
            "https://intranet/image.jpg"
        )
        rejected.forEach { url ->
            assertFalse("must reject $url", SafeHttps.isSafeExternalHttpsUrl(url))
        }
    }

    @Test
    fun `address policy matches resilient http`() {
        listOf(
            "8.8.8.8", "100.64.0.1", "fd00::1", "240.0.0.1",
            "2606:4700:4700::1111", "169.254.169.254"
        ).forEach { ip ->
            val addr = InetAddress.getByName(ip)
            assertEquals(
                ip,
                ResilientHttp.isPublicAddress(addr),
                SafeHttps.isPublicAddress(addr)
            )
        }
    }

    @Test
    fun `unsafe connection is rejected before network access`() {
        assertNull(SafeHttps.openSafeHttpsConnection("https://127.0.0.1/image.jpg"))
        assertNull(SafeHttps.openSafeHttpsConnection("https://100.64.0.1/image.jpg"))
    }

    @Test
    fun `host outside allowlist is rejected before network access`() {
        assertNull(
            SafeHttps.openSafeHttpsConnection(
                "https://8.8.8.8/image.jpg",
                allowedHosts = setOf("v1.ikiru.ws")
            )
        )
    }

    private class FakeConnection(
        url: String,
        private val code: Int,
        private val location: String? = null
    ) : HttpURLConnection(URL(url)) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun getResponseCode(): Int = code
        override fun getHeaderField(name: String?): String? =
            if (name.equals("Location", ignoreCase = true)) location else null
        override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
    }

    private fun fakeFactory(
        script: Map<String, Pair<Int, String?>>,
        created: MutableList<FakeConnection>
    ): (String) -> HttpURLConnection = { url ->
        val (code, location) = script[url] ?: (200 to null)
        FakeConnection(url, code, location).also { created += it }
    }

    private fun credentialedConfigure(c: HttpURLConnection) {
        c.requestMethod = "POST"
        c.setRequestProperty("Authorization", "Bearer secret-token")
        c.setRequestProperty("apikey", "anon-key")
        c.setRequestProperty("Cookie", "session=abc")
        c.setRequestProperty("X-Custom-Token", "abc")
        c.setRequestProperty("Referer", "https://8.8.8.8/private")
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("User-Agent", "LiterateTest")
        c.doOutput = true
    }

    @Test
    fun `cross-host redirect strips credentials and downgrades post`() {
        val created = mutableListOf<FakeConnection>()
        val conn = SafeHttps.openSafeHttpsConnectionWithFactory(
            "https://8.8.8.8/rest/v1/profiles",
            configure = ::credentialedConfigure,
            writeBody = { it.outputStream.use { out -> out.write(1) } },
            connectionFactory = fakeFactory(
                mapOf(
                    "https://8.8.8.8/rest/v1/profiles" to
                        (302 to "https://1.1.1.1/elsewhere")
                ),
                created
            )
        )
        assertNotNull(conn)
        assertEquals(2, created.size)
        val hop = created[1]
        assertEquals("GET", hop.requestMethod)
        assertNull(hop.getRequestProperty("Authorization"))
        assertNull(hop.getRequestProperty("apikey"))
        assertNull(hop.getRequestProperty("Cookie"))
        assertNull(hop.getRequestProperty("X-Custom-Token"))
        assertNull(hop.getRequestProperty("Referer"))
        assertNull(hop.getRequestProperty("Content-Type"))
        assertEquals("LiterateTest", hop.getRequestProperty("User-Agent"))
    }

    @Test
    fun `cross-port redirect strips credentials`() {
        val created = mutableListOf<FakeConnection>()
        val conn = SafeHttps.openSafeHttpsConnectionWithFactory(
            "https://8.8.8.8/a",
            configure = ::credentialedConfigure,
            connectionFactory = fakeFactory(
                mapOf("https://8.8.8.8/a" to (303 to "https://8.8.8.8:8443/b")),
                created
            )
        )
        assertNotNull(conn)
        assertNull(created[1].getRequestProperty("Authorization"))
        assertNull(created[1].getRequestProperty("apikey"))
    }

    @Test
    fun `same-origin redirect keeps credentials`() {
        val created = mutableListOf<FakeConnection>()
        val conn = SafeHttps.openSafeHttpsConnectionWithFactory(
            "https://8.8.8.8/a",
            configure = ::credentialedConfigure,
            writeBody = { it.outputStream.use { out -> out.write(1) } },
            connectionFactory = fakeFactory(
                mapOf("https://8.8.8.8/a" to (302 to "/b")),
                created
            )
        )
        assertNotNull(conn)
        assertEquals(
            "Bearer secret-token",
            created[1].getRequestProperty("Authorization")
        )
        assertEquals("anon-key", created[1].getRequestProperty("apikey"))
        assertEquals("GET", created[1].requestMethod)
    }

    @Test
    fun `credentials stay stripped when chain returns to origin`() {
        val created = mutableListOf<FakeConnection>()
        val conn = SafeHttps.openSafeHttpsConnectionWithFactory(
            "https://8.8.8.8/a",
            configure = { c ->
                c.setRequestProperty("Authorization", "Bearer secret-token")
            },
            connectionFactory = fakeFactory(
                mapOf(
                    "https://8.8.8.8/a" to (302 to "https://1.1.1.1/b"),
                    "https://1.1.1.1/b" to (302 to "https://8.8.8.8/c")
                ),
                created
            )
        )
        assertNotNull(conn)
        assertEquals(3, created.size)
        assertNull(created[2].getRequestProperty("Authorization"))
    }

    @Test
    fun `redirect to private or http target is rejected`() {
        listOf(
            "https://100.64.0.1/internal",
            "https://[fd00::1]/internal",
            "http://1.1.1.1/plain",
            "https://2130706433/internal"
        ).forEach { target ->
            val created = mutableListOf<FakeConnection>()
            val conn = SafeHttps.openSafeHttpsConnectionWithFactory(
                "https://8.8.8.8/a",
                configure = ::credentialedConfigure,
                connectionFactory = fakeFactory(
                    mapOf("https://8.8.8.8/a" to (302 to target)),
                    created
                )
            )
            assertNull("must reject redirect to $target", conn)
            assertEquals("no connection to $target", 1, created.size)
        }
    }

    @Test
    fun `307 with body fails instead of resending bodyless`() {
        val created = mutableListOf<FakeConnection>()
        val conn = SafeHttps.openSafeHttpsConnectionWithFactory(
            "https://8.8.8.8/a",
            configure = ::credentialedConfigure,
            writeBody = { it.outputStream.use { out -> out.write(1) } },
            connectionFactory = fakeFactory(
                mapOf("https://8.8.8.8/a" to (307 to "https://8.8.8.8/b")),
                created
            )
        )
        assertNull(conn)
        assertEquals(1, created.size)
    }

    @Test
    fun `redirect loop is capped`() {
        val created = mutableListOf<FakeConnection>()
        val conn = SafeHttps.openSafeHttpsConnectionWithFactory(
            "https://8.8.8.8/a",
            connectionFactory = fakeFactory(
                mapOf("https://8.8.8.8/a" to (302 to "https://8.8.8.8/a")),
                created
            )
        )
        assertNull(conn)
        assertEquals(6, created.size)
    }
}
