package com.literate.novel.data

import java.io.File

/**
 * Loads the shared Rust `.so` (HTML + search cores) once per
 * classloader. On Android this is a plain loadLibrary. JVM unit
 * tests load it from two classloaders (plain + Robolectric
 * sandbox) and the second loadLibrary throws "already loaded";
 * there, load a private copy of the host library instead so the
 * native symbols bind to this classloader. Any other failure
 * throws: there is no Kotlin fallback for either core.
 */
internal class RustNativeLibrary private constructor() {
    companion object {
        @Volatile
        private var loaded = false

        @Synchronized
        fun load() {
            if (loaded) return
            try {
                System.loadLibrary("literate_html")
            } catch (e: UnsatisfiedLinkError) {
                if (e.message?.contains("already loaded") != true) throw e
                loadPrivateCopy(e)
            }
            loaded = true
        }

        private fun loadPrivateCopy(cause: UnsatisfiedLinkError) {
            val names = listOf(
                "libliterate_html.so", "libliterate_html.dylib", "literate_html.dll"
            )
            val dirs = System.getProperty("java.library.path").orEmpty()
                .split(File.pathSeparator)
            val source = dirs.asSequence()
                .flatMap { dir -> names.asSequence().map { File(dir, it) } }
                .firstOrNull { it.isFile }
                ?: throw cause
            val copy = File.createTempFile("literate_html-", ".${source.extension}")
            source.copyTo(copy, overwrite = true)
            System.load(copy.absolutePath)
        }
    }
}
