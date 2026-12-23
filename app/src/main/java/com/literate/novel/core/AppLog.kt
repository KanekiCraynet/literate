package com.literate.novel.core

import java.util.logging.Logger

/**
 * One place for "this failed but the caller can continue" logging.
 *
 * The whole-repo review (23 Dec 2026) counted ~77 silent catches:
 * failures vanished with no trace, so field bugs were undebuggable.
 * Call sites that intentionally swallow an exception now route it
 * here instead of an empty catch block.
 *
 * Only the exception class is logged, never the message: messages
 * routinely embed URLs, file paths, and response fragments that do
 * not belong in logcat. The tag names the owning component.
 */
object AppLog {
    // Parse-failure catches can fire per item in a loop; one line
    // per tag+class per window keeps the trace without flooding
    // logcat or turning logging into the bottleneck.
    private const val THROTTLE_MS = 10_000L
    private val lastLoggedAt =
        java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun swallowed(tag: String, error: Throwable) {
        val key = tag + ":" + error.javaClass.name
        val now = System.currentTimeMillis()
        val previous = lastLoggedAt.put(key, now)
        if (previous != null && now - previous < THROTTLE_MS) return
        // java.util.logging, not android.util.Log: SafeHttps in
        // core/network is compiled standalone by the fuzz module
        // on a plain JVM, and core must not depend on data or on
        // Android stubs. On Android JUL routes to logcat.
        Logger.getLogger(tag)
            .warning("swallowed ${error.javaClass.simpleName}")
    }
}
