package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Rust core in `native/htmltext` is the only HTML-to-text
 * implementation. Gradle builds the host library and puts it on
 * `java.library.path`, so these cases exercise the real Rust
 * path on the JVM, mirroring the cargo tests.
 */
// Robolectric runner like the provider parser tests: its sandbox
// classloader loads libliterate_html.so first, and a plain JUnit
// classloader cannot load the same library a second time.
@RunWith(RobolectricTestRunner::class)
class HtmlTextParityTest {
    @Test
    fun textStripsTagsScriptStyle() {
        assertEquals(
            "Hello world",
            htmlText("<p>Hello <b>world</b></p><script>var x=1;</script><style>.a{}</style>")
        )
        assertEquals("a\nb\nc\nd", htmlText("a<br>b<br/>c<br />d"))
        assertEquals("one\n\ntwo", htmlText("<p>one</p><p>two</p>"))
        assertEquals("<p>literal</p>", htmlText("&lt;p&gt;literal&lt;/p&gt;"))
    }

    @Test
    fun paragraphsKeepImagesInPlace() {
        assertEquals(
            "First.\n\n[[IMG:https://x/y.jpg]]\n\nSecond & last.",
            htmlParagraphs(
                "<p>First.</p><p><img src=\"https://x/y.jpg\"></p><p>Second &amp; last.</p>"
            )
        )
        assertEquals("no paragraphs\nhere", htmlParagraphs("no paragraphs<br>here"))
    }

    @Test
    fun entitiesDecodeOnce() {
        assertEquals("&lt;", decodeEntities("&amp;lt;"))
        assertEquals("AB&#X43;", decodeEntities("&#65;&#x42;&#X43;"))
    }
}
