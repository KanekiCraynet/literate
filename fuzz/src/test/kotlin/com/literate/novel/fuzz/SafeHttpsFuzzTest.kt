package com.literate.novel.fuzz

import com.code_intelligence.jazzer.api.FuzzedDataProvider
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
    fun fuzzPublicHttpsUrl(rawInput: ByteArray) {
        // ByteArray + explicit UTF-8 decode: Jazzer's structured
        // deserializer would not deliver the plain-text seed corpus to
        // a String parameter as the intended strings.
        val input = String(rawInput, Charsets.UTF_8)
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
                assertTrue(oracleIsPublic(InetAddress.getByName(bare).address)) {
                    "accepted non-public IPv6 literal: $input"
                }
            }
            bare.all { it.isDigit() || it == '.' } -> {
                val labels = bare.split('.')
                assertTrue(labels.size == 4) { "accepted non-canonical IPv4: $input" }
                val octets = labels.map { it.toInt() }
                assertTrue(octets.all { it in 0..255 }) { "octet out of range: $input" }
                assertTrue(
                    oracleIsPublic(ByteArray(4) { octets[it].toByte() })
                ) { "accepted non-public IPv4 literal: $input" }
            }
            else -> assertTrue(bare.contains('.')) {
                "accepted single-label intranet hostname: $input"
            }
        }
    }

    @FuzzTest(maxDuration = "2m")
    fun fuzzPublicAddress(data: FuzzedDataProvider) {
        // Fixed-size consumption: every input reaches the policy, no
        // size filter discarding nearly all mutations.
        val bytes = if (data.consumeBoolean()) {
            data.consumeBytes(4).copyOf(4)
        } else {
            data.consumeBytes(16).copyOf(16)
        }
        val addr = InetAddress.getByAddress(bytes)
        val accepted = SafeHttps.isPublicAddress(addr)
        // Independent IANA oracle on the raw bytes (mapped/NAT64 forms
        // InetAddress may collapse are judged as written).
        assertTrue(accepted == oracleIsPublic(bytes)) {
            "policy disagrees with IANA oracle: accepted=$accepted"
        }
        if (!accepted) return
        assertFalse(addr.isLoopbackAddress) { "loopback accepted: $addr" }
        assertFalse(addr.isLinkLocalAddress) { "link-local accepted: $addr" }
        assertFalse(addr.isSiteLocalAddress) { "site-local accepted: $addr" }
        assertFalse(addr.isAnyLocalAddress) { "any-local accepted: $addr" }
        assertFalse(addr.isMulticastAddress) { "multicast accepted: $addr" }
    }

    @FuzzTest(maxDuration = "1m")
    fun fuzzSensitiveHeader(rawInput: ByteArray) {
        val input = String(rawInput, Charsets.UTF_8)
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
        // referer/referrer are exact-match only in the policy (a custom
        // x-referer header is not stripped), so they are asserted as
        // exact names, not substring markers.
        if (lower in setOf("referer", "referrer", "proxy-authorization", "cookie2")) {
            assertTrue(SafeHttps.isSensitiveHeader(input)) {
                "exact sensitive header not flagged: $input"
            }
        }
    }

    /**
     * Independent IANA special-purpose oracle, written from the
     * registries rather than delegating to SafeHttps: a range deleted
     * from the implementation still fails this invariant.
     */
    private fun oracleIsPublic(b: ByteArray): Boolean = when (b.size) {
        4 -> oracleIpv4(b, 0)
        16 -> {
            val mapped = (0..9).all { b[it].toInt() == 0 } &&
                (b[10].toInt() and 0xFF) == 0xFF &&
                (b[11].toInt() and 0xFF) == 0xFF
            val nat64 = (b[0].toInt() and 0xFF) == 0x00 &&
                (b[1].toInt() and 0xFF) == 0x64 &&
                (b[2].toInt() and 0xFF) == 0xFF &&
                (b[3].toInt() and 0xFF) == 0x9B &&
                (4..11).all { b[it].toInt() == 0 }
            when {
                mapped || nat64 -> oracleIpv4(b, 12)
                else -> {
                    val a = b[0].toInt() and 0xFF
                    val c = b[1].toInt() and 0xFF
                    val d = b[2].toInt() and 0xFF
                    val e = b[3].toInt() and 0xFF
                    // 2001::/23 IETF Protocol Assignments is
                    // non-global apart from a few anycast exceptions
                    // (AMT/AS112/PCP); policy excludes the whole
                    // allocation, exceptions included.
                    a in 0x20..0x3F && !(
                        a == 0x20 && c == 0x01 && d < 2 &&
                            !(d == 0 && e == 3 ||
                                d == 0 && e == 4 &&
                                (b[4].toInt() and 0xFF) == 1 &&
                                (b[5].toInt() and 0xFF) == 0x12 ||
                                d == 0 && e == 1 &&
                                (4..14).all { b[it].toInt() == 0 } &&
                                (b[15].toInt() and 0xFF) in 1..3) ||
                            a == 0x20 && c == 0x01 && d == 0x0D && e == 0xB8 ||
                            a == 0x20 && c == 0x02 ||
                            a == 0x3F && c == 0xFF && (d and 0xF0) == 0
                        )
                }
            }
        }
        else -> false
    }

    private fun oracleIpv4(b: ByteArray, offset: Int): Boolean {
        val a = b[offset].toInt() and 0xFF
        val c = b[offset + 1].toInt() and 0xFF
        val d = b[offset + 2].toInt() and 0xFF
        return !(a == 0 || a == 10 || a == 127 ||
            (a == 100 && c in 64..127) ||
            (a == 169 && c == 254) ||
            (a == 172 && c in 16..31) ||
            (a == 192 && c == 0 && d in setOf(0, 2)) ||
            (a == 192 && c == 88 && d == 99) ||
            (a == 192 && c == 168) ||
            (a == 198 && c in 18..19) ||
            (a == 198 && c == 51 && d == 100) ||
            (a == 203 && c == 0 && d == 113) ||
            a >= 224)
    }
}
