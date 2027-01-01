package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The Rust core in `native/htmltext` is the only HTML-to-text
 * implementation; its behavior cases live in the cargo tests.
 * On the JVM the native library is absent, so constructing
 * [RustHtml] must fail loudly instead of falling back to a
 * Kotlin implementation. Entity decoding for URLs stays Kotlin
 * and keeps its own cases here.
 */
class HtmlTextParityTest {
    @Test
    fun rustCoreIsTheOnlyPath() {
        assertThrows(UnsatisfiedLinkError::class.java) { RustHtml() }
    }

    @Test
    fun entitiesDecodeOnce() {
        assertEquals("&lt;", decodeEntities("&amp;lt;"))
        assertEquals("a b \"c\" 'd'", decodeEntities("a&nbsp;b &quot;c&quot; &#39;d&#39;"))
        assertEquals("AB&#X43;", decodeEntities("&#65;&#x42;&#X43;"))
    }
}
