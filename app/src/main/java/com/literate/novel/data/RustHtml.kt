package com.literate.novel.data

/**
 * Rust HTML-to-text core (`native/htmltext`), built by Gradle when
 * cargo is available and packaged as `libliterate_html.so`.
 *
 * Chapter parsing calls [htmlText]/[htmlParagraphs] once per
 * paragraph; the Kotlin implementation compiles about ten regexes
 * and rescans the fragment on every call. The Rust version walks
 * the input once. When the library is absent (a build machine
 * without cargo, or an ABI we do not ship), every call falls back
 * to the Kotlin implementation, which stays the parity oracle.
 */
internal class RustHtml {
    private val loaded: Boolean = loadLibrary()

    fun htmlText(fragment: String): String? = convert(fragment, ::htmlTextNative)

    fun htmlParagraphs(fragment: String): String? =
        convert(fragment, ::htmlParagraphsNative)

    // UTF-8 byte arrays across JNI: no modified-UTF-8 surprises
    // from GetStringUTFChars, and a null return means "fall back".
    private fun convert(fragment: String, native: (ByteArray) -> ByteArray?): String? {
        if (!loaded) return null
        return runCatching {
            native(fragment.toByteArray(Charsets.UTF_8))
                ?.toString(Charsets.UTF_8)
        }.getOrNull()
    }

    private external fun htmlTextNative(fragment: ByteArray): ByteArray?

    private external fun htmlParagraphsNative(fragment: ByteArray): ByteArray?

    private companion object {
        // loadLibrary is idempotent; every instance shares the
        // same loaded library and native method table.
        fun loadLibrary(): Boolean = runCatching {
            System.loadLibrary("literate_html")
        }.isSuccess
    }
}
