package com.literate.novel.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Parity oracle for the Rust HTML core in `native/htmltext`: these
 * cases mirror its cargo tests, so the Kotlin fallback and the
 * Rust implementation cannot drift apart unnoticed. On the JVM the
 * native library is absent, so [htmlText]/[htmlParagraphs] here
 * exercise the fallback path.
 */
class HtmlTextParityTest {
    @Test
    fun entitiesDecodeOnce() {
        assertEquals("&lt;", decodeEntities("&amp;lt;"))
        assertEquals("a b \"c\" 'd'", decodeEntities("a&nbsp;b &quot;c&quot; &#39;d&#39;"))
        assertEquals("AB&#X43;", decodeEntities("&#65;&#x42;&#X43;"))
        assertEquals(
            "&#99999999; &#xZZ; &unknown;",
            decodeEntities("&#99999999; &#xZZ; &unknown;")
        )
    }

    @Test
    fun textStripsTagsScriptStyle() {
        assertEquals(
            "Hello world",
            htmlText("<p>Hello <b>world</b></p><script>var x=1;</script><style>.a{}</style>")
        )
        assertEquals("a\nb\nc\nd", htmlText("a<br>b<br/>c<br />d"))
        assertEquals("one\n\ntwo", htmlText("<p>one</p><p>two</p>"))
        assertEquals("spaced out", htmlText("  spaced \t out  "))
        assertEquals("<p>literal</p>", htmlText("&lt;p&gt;literal&lt;/p&gt;"))
        assertEquals("unclosed kept text", htmlText("unclosed <script>kept text"))
    }

    @Test
    fun paragraphsKeepImagesInPlace() {
        assertEquals(
            "First.\n\n[[IMG:https://x/y.jpg]]\n\nSecond & last.",
            htmlParagraphs(
                "<p>First.</p><p><img src=\"https://x/y.jpg\"></p><p>Second &amp; last.</p>"
            )
        )
        assertEquals(
            "Text tail\n\n[[IMG:a.png]]",
            htmlParagraphs("<p>Text <img src=\"a.png\"> tail</p>")
        )
        assertEquals("no paragraphs\nhere", htmlParagraphs("no paragraphs<br>here"))
        assertEquals("", htmlParagraphs("<p>  </p>"))
    }
}
