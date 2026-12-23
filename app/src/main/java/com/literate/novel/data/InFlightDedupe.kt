package com.literate.novel.data

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * Shares one in-flight computation per key across concurrent
 * callers: the first caller starts the work, later callers with
 * the same key await the same result instead of repeating it.
 *
 * The shared work runs in its own supervisor scope, so one caller
 * being cancelled (a list row leaving composition) does not cancel
 * the result for the others. The entry is removed when the work
 * completes; this is deduplication, not a cache.
 */
class InFlightDedupe<T>(
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO
    )
) {
    private val inFlight = ConcurrentHashMap<String, Deferred<T>>()

    suspend fun run(key: String, block: suspend () -> T): T {
        val deferred = inFlight.computeIfAbsent(key) {
            scope.async {
                try {
                    block()
                } finally {
                    // Only this computation removes its entry, and
                    // a successor can only be inserted after that
                    // removal, so an unconditional remove cannot
                    // evict a newer computation.
                    inFlight.remove(key)
                }
            }
        }
        return deferred.await()
    }

    /** Visible for tests and diagnostics. */
    fun inFlightCount(): Int = inFlight.size
}
