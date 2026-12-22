package com.literate.novel.fuzz

import com.code_intelligence.jazzer.junit.FuzzTest
import com.literate.novel.core.network.SafeHttps
import java.net.InetAddress
import java.net.URL
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Coverage-guided fuzz targets for [SafeHttps], the anti-SSRF boundary
 * every provider fetch, redirect hop, download and image load passes.
 *
 * Regression mode (default, every PR) replays the seed corpus in
 * `SafeHttpsFuzzTestInputs` plus any saved crashing input. Fuzzing mode
 * (`JAZZER_FUZZ=1`, weekly in `.github/workflows/fuzz.yml`) mutates
 * inputs with coverage feedback. A finding is a violated invariant
 * below, not just a crash: an accepted URL must never point at a
 * private, loopback, link-local or otherwise non-public address.
 */
class SafeHttpsFuzzTest {

    @FuzzTest(maxDuration = "2m")
    fun fuzzPublicHttpsUrl(rawInput: String?) {
        // Jazzer passes null for the empty input; Kotlin non-null
        // parameters would NPE in the intrinsic check before the body.
        val input = rawInput ?: ""
        if (input.length > 8192) return
        // Must never throw, whatever bytes the catalogue/redirect gave us.
        val accepted = SafeHttps.isPublicHttpsUrl(input)
        if (!accepted) return

        val url = URL(input)
        assertTrue(url.protocol.equals("https", ignoreCase = true)) {
            "accepted non-https URL: $input"
        }
        assertTrue(url.userInfo.isNullOrBlank()) {
            "accepted URL with credentials: $input"
        }
        val host = url.host.lowercase().removeSuffix(".")
        assertTrue(host.isNotBlank()) { "accepted URL without host: $input" }
        assertFalse(
            host == "localhost" || host.endsWith(".localhost") ||
                host.endsWith(".local") || host.endsWith(".internal")
        ) { "accepted intranet host: $input" }

        val bare = host.removePrefix("[").removeSuffix("]")
        when {
            bare.contains(':') -> {
                assertFalse(bare.contains('%')) { "accepted zone id: $input" }
                assertTrue(SafeHttps.isPublicAddress(InetAddress.getByName(bare))) {
                    "accepted non-public IPv6 literal: $input"
                }
            }
            bare.all { it.isDigit() || it == '.' } -> {
                val labels = bare.split('.')
                assertTrue(labels.size == 4) { "accepted non-canonical IPv4: $input" }
                val octets = labels.map { it.toInt() }
                assertTrue(octets.all { it in 0..255 }) { "octet out of range: $input" }
                assertTrue(
                    SafeHttps.isPublicAddress(
                        InetAddress.getByAddress(ByteArray(4) { octets[it].toByte() })
                    )
                ) { "accepted non-public IPv4 literal: $input" }
            }
            else -> assertTrue(bare.contains('.')) {
                "accepted single-label intranet hostname: $input"
            }
        }
    }

    @FuzzTest(maxDuration = "2m")
    fun fuzzPublicAddress(bytes: ByteArray) {
        if (bytes.size != 4 && bytes.size != 16) return
        val addr = InetAddress.getByAddress(bytes)
        val accepted = SafeHttps.isPublicAddress(addr)
        if (!accepted) return
        assertFalse(addr.isLoopbackAddress) { "loopback accepted: $addr" }
        assertFalse(addr.isLinkLocalAddress) { "link-local accepted: $addr" }
        assertFalse(addr.isSiteLocalAddress) { "site-local accepted: $addr" }
        assertFalse(addr.isAnyLocalAddress) { "any-local accepted: $addr" }
        assertFalse(addr.isMulticastAddress) { "multicast accepted: $addr" }
    }

    @FuzzTest(maxDuration = "1m")
    fun fuzzSensitiveHeader(rawInput: String?) {
        val input = rawInput ?: ""
        if (input.length > 1024) return
        val lower = input.lowercase()
        val markers = listOf(
            "token", "secret", "password", "passwd", "api-key", "apikey",
            "authorization", "cookie", "credential"
        )
        if (markers.any { it in lower }) {
            assertTrue(SafeHttps.isSensitiveHeader(input)) {
                "credential-bearing header not flagged sensitive: $input"
            }
        }
    }
}
