package com.literate.novel.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeHttpsTest {
    @Test
    fun `accepts public https address`() {
        assertTrue(SafeHttps.isSafeExternalHttpsUrl("https://8.8.8.8/image.jpg"))
    }

    @Test
    fun `rejects non-https and malformed urls`() {
        assertFalse(SafeHttps.isSafeExternalHttpsUrl("http://8.8.8.8/image.jpg"))
        assertFalse(SafeHttps.isSafeExternalHttpsUrl("not a url"))
        assertFalse(SafeHttps.isSafeExternalHttpsUrl(""))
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
    fun `unsafe connection is rejected before network access`() {
        assertNull(SafeHttps.openSafeHttpsConnection("https://127.0.0.1/image.jpg"))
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
}
