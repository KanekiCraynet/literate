package com.literate.novel.data

/**
 * Rust HTML-to-text core (`native/htmltext`), built by Gradle and
 * packaged as `libliterate_html.so`. This is the only
 * implementation of [htmlText]/[htmlParagraphs]: chapter parsing
 * calls them once per paragraph, and the previous Kotlin version
 * compiled about ten regexes and rescanned the fragment on every
 * call. The Rust version walks the input once.
 *
 * There is no Kotlin fallback. A build without cargo fails in
 * Gradle, and a library that cannot load fails here, loudly,
 * instead of silently shipping the slow path.
 */
internal class RustHtml {
    init {
        loadNativeLibrary()
    }

    companion object {
        @Volatile
        private var loaded = false

        // One .so for both cores. JVM tests load it from two
        // classloaders (plain + Robolectric sandbox); the second
        // loadLibrary throws "already loaded" although the
        // native symbols are present. Any other failure throws.
        @Synchronized
        fun loadNativeLibrary() {
            if (loaded) return
            try {
                System.loadLibrary("literate_html")
            } catch (e: UnsatisfiedLinkError) {
                if (e.message?.contains("already loaded") != true) throw e
            }
            loaded = true
        }
    }

    fun htmlText(fragment: String): String = convert(fragment, ::htmlTextNative)

    fun decodeEntities(raw: String): String = convert(raw, ::decodeEntitiesNative)

    fun htmlParagraphs(fragment: String): String =
        convert(fragment, ::htmlParagraphsNative)

    // UTF-8 byte arrays across JNI: no modified-UTF-8 surprises
    // from GetStringUTFChars. A null return is a native failure.
    private fun convert(fragment: String, native: (ByteArray) -> ByteArray?): String {
        val out = native(fragment.toByteArray(Charsets.UTF_8))
        return checkNotNull(out) { "Rust HTML core returned null" }
            .toString(Charsets.UTF_8)
    }

    private external fun htmlTextNative(fragment: ByteArray): ByteArray?

    private external fun decodeEntitiesNative(raw: ByteArray): ByteArray?

    private external fun htmlParagraphsNative(fragment: ByteArray): ByteArray?
}
