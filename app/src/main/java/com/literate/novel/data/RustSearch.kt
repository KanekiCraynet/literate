package com.literate.novel.data

/**
 * Rust search ranking/dedupe core (`native/htmltext/src/search.rs`),
 * packaged in the same `libliterate_html.so` as [RustHtml]. This is
 * the only implementation of normalize / canonical keys / curated
 * aliases / acronym / title and genre scoring: the Kotlin version
 * compiled several regexes per call and re-normalized all 36
 * curated alias groups per title.
 *
 * There is no Kotlin fallback. A library that cannot load, or a
 * native call that returns null/empty, fails loudly.
 *
 * Wire format: length-prefixed UTF-8 fields
 * (`<byte-len>:<bytes>` concatenated), first field is the
 * operation. Titles may contain any separator, so delimiters
 * are not safe.
 */
internal class RustSearch {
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

    data class Ranked(val score: Int, val genreScore: Int, val groupKey: String)

    fun normalize(raw: String): String = call(listOf("normalize", raw)).single()

    fun canonicalKey(title: String): String = call(listOf("canonicalKey", title)).single()

    fun canonicalGroupKey(title: String): String =
        call(listOf("canonicalGroupKey", title)).single()

    fun curatedAliases(query: String): List<String> = call(listOf("curatedAliases", query))

    fun matchesAcronym(title: String, query: String): Boolean =
        call(listOf("matchesAcronym", title, query)).single().toBooleanStrict()

    fun scoreTitleMatch(title: String, variants: List<String>): Int =
        call(listOf("scoreTitleMatch", title) + variants).single().toInt()

    fun genreScore(genres: List<String>, variants: List<String>): Int =
        call(listOf("genreScore", genres.size.toString()) + genres + variants)
            .single().toInt()

    /** One JNI crossing for a whole rankResults pass. */
    fun rankBatch(
        titles: List<String>,
        genres: List<List<String>>,
        variants: List<String>
    ): List<Ranked> {
        require(titles.size == genres.size)
        val fields = ArrayList<String>()
        fields += "rankBatch"
        fields += variants.size.toString()
        fields += variants
        fields += titles.size.toString()
        titles.forEachIndexed { i, title ->
            fields += title
            fields += genres[i].size.toString()
            fields += genres[i]
        }
        val out = call(fields)
        check(out.size == titles.size * 3) { "Rust search core returned ${out.size} fields" }
        return titles.indices.map { i ->
            Ranked(out[i * 3].toInt(), out[i * 3 + 1].toInt(), out[i * 3 + 2])
        }
    }

    private fun call(fields: List<String>): List<String> {
        val encoded = buildString {
            for (field in fields) {
                append(field.toByteArray(Charsets.UTF_8).size)
                append(':')
                append(field)
            }
        }
        val out = searchCallNative(encoded.toByteArray(Charsets.UTF_8))
        val text = checkNotNull(out) { "Rust search core returned null" }
            .toString(Charsets.UTF_8)
        check(text.isNotEmpty()) { "Rust search core rejected the call" }
        val framed = decode(text)
        check(framed.isNotEmpty() && framed[0].toInt() == framed.size - 1) {
            "Rust search core sent a malformed result"
        }
        return framed.drop(1)
    }

    private fun decode(text: String): List<String> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val fields = ArrayList<String>()
        var at = 0
        while (at < bytes.size) {
            var colon = at
            while (colon < bytes.size && bytes[colon] != ':'.code.toByte()) colon++
            check(colon < bytes.size) { "Rust search core sent a malformed field" }
            val len = String(bytes, at, colon - at, Charsets.UTF_8).toInt()
            val start = colon + 1
            check(start + len <= bytes.size) { "Rust search core sent a truncated field" }
            fields += String(bytes, start, len, Charsets.UTF_8)
            at = start + len
        }
        return fields
    }

    private external fun searchCallNative(input: ByteArray): ByteArray?
}
