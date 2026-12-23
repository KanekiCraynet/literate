package com.literate.novel.data

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cover-resolver dedupe (review 23 Dec 2026): concurrent rows for
 * the same title must share one provider-chain walk.
 */
class InFlightDedupeTest {

    @Test
    fun `concurrent same key runs block once`() = runBlocking {
        val dedupe = InFlightDedupe<String>()
        val runs = AtomicInteger(0)
        val results = (1..8).map {
            async {
                dedupe.run("title") {
                    runs.incrementAndGet()
                    delay(50)
                    "cover-url"
                }
            }
        }.awaitAll()
        assertEquals(1, runs.get())
        assertEquals(List(8) { "cover-url" }, results)
        assertEquals(0, dedupe.inFlightCount())
    }

    @Test
    fun `different keys run independently and entry clears after`() =
        runBlocking {
            val dedupe = InFlightDedupe<Int>()
            val runs = AtomicInteger(0)
            val block: suspend () -> Int = { runs.incrementAndGet() }
            assertEquals(1, dedupe.run("a", block))
            assertEquals(2, dedupe.run("b", block))
            // Not a cache: a later call for the same key re-runs.
            assertEquals(3, dedupe.run("a", block))
            assertEquals(0, dedupe.inFlightCount())
        }
}
