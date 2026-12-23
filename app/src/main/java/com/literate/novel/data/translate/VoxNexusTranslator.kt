package com.literate.novel.data.translate

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Process-wide VoxNexus engine owner. The model loads once, paragraphs
 * translate serially (one native context), partials stream to the
 * reader, and coroutine cancellation reaches native generation.
 * Returns null when unavailable or failed; AutoTranslator (the
 * only caller path) reports that honestly, there is no fallback
 * engine. Cancellation always propagates.
 */
object VoxNexusTranslator {
    private val mutex = Mutex()
    @Volatile private var engine: VoxNexusEngine? = null
    @Volatile private var engineModelPath: String? = null

    fun isAvailable(): Boolean =
        Build.VERSION.SDK_INT >= 28 && VoxNexusModelManager.installedModel() != null

    /**
     * Null when VoxNexus can run; otherwise why not, for the
     * user-facing status. Awaits the startup model probe first
     * so a just-launched app never reports a false missing model.
     */
    suspend fun availability():
        com.literate.novel.data.AutoTranslator.Status? {
        if (Build.VERSION.SDK_INT < 28) {
            return com.literate.novel.data.AutoTranslator
                .Status.UNSUPPORTED
        }
        VoxNexusModelManager.awaitProbe()
        return if (VoxNexusModelManager.installedModel() != null) {
            null
        } else {
            com.literate.novel.data.AutoTranslator
                .Status.MODEL_MISSING
        }
    }

    suspend fun translate(
        text: String,
        sourceLang: String,
        onPartial: ((String) -> Unit)? = null,
    ): String? {
        if (!isAvailable()) return null
        val model = VoxNexusModelManager.installedModel() ?: return null
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val active = engineFor(model) ?: return@withContext null
                val chunks = chunkParagraphs(text, sourceLang)
                if (chunks.isEmpty()) return@withContext null
                val completed = ArrayList<String>(chunks.size)
                var lastPartialAt = 0L
                val callerJob = currentCoroutineContext()[kotlinx.coroutines.Job]
                // onCancelling: plain invokeOnCompletion fires only
                // after the native block returns, too late to stop it.
                // Guard: dispose() does not wait for a handler
                // already running; without this a late handler
                // could cancel the next request on the same engine.
                val cancelGuard = Any()
                var cancelArmed = true
                @OptIn(InternalCoroutinesApi::class)
                val cancelHandle = callerJob?.invokeOnCompletion(
                    onCancelling = true
                ) { cause ->
                    if (cause is CancellationException) {
                        synchronized(cancelGuard) {
                            if (cancelArmed) active.cancel()
                        }
                    }
                }
                try {
                    for (chunk in chunks) {
                        ensureActive()
                        if (chunk.startsWith("[[IMG:") && chunk.endsWith("]]")) {
                            completed.add(chunk)
                            continue
                        }
                        val result = try {
                            active.translateStreaming(chunk, sourceLang, "id") { partial ->
                            if (callerJob?.isCancelled == true) {
                                false
                            } else {
                                val now = System.currentTimeMillis()
                                if (onPartial != null && now - lastPartialAt >= 150) {
                                    lastPartialAt = now
                                    onPartial((completed + partial).joinToString("\n\n"))
                                }
                                true
                            }
                            }
                        } catch (_: IllegalStateException) {
                            return@withContext null // engine closed mid-translate
                        }
                        val translated = result.getOrElse { error ->
                            if (callerJob?.isCancelled == true) {
                                throw CancellationException("VoxNexus translation cancelled")
                            }
                            android.util.Log.e(
                                "LITERATE_NET",
                                "VoxNexus translate failed: ${error.message}",
                            )
                            return@withContext null
                        }
                        if (translated.isBlank()) return@withContext null
                        completed.add(translated.trim())
                        if (onPartial != null && completed.size < chunks.size) {
                            onPartial(completed.joinToString("\n\n"))
                        }
                    }
                } finally {
                    synchronized(cancelGuard) { cancelArmed = false }
                    cancelHandle?.dispose()
                }
                completed.joinToString("\n\n").takeIf { it.isNotBlank() }
            }
        }
    }

    data class Benchmark(val elapsedMs: Long, val output: String)

    /** A10s gate: one fixed Japanese paragraph, load time included on first run. */
    suspend fun benchmark(): Benchmark? {
        val started = System.nanoTime()
        val output = translate(
            "彼女は静かに本を閉じ、窓の外に広がる夕焼けを見つめた。" +
                "明日はきっと、今日よりも良い一日になるだろう。",
            sourceLang = "ja",
        ) ?: return null
        return Benchmark((System.nanoTime() - started) / 1_000_000, output)
    }

    /** Coordinated with translate(): never closes under a live chunk. */
    suspend fun closeEngine() = mutex.withLock { closeEngineLocked() }

    /** Close and run [block] (model-file deletion) in the same
     * critical section translate() enters, so no translation can
     * reopen the file between close and delete. */
    suspend fun closeEngineAnd(block: () -> Unit) = mutex.withLock {
        closeEngineLocked()
        block()
    }

    private fun closeEngineLocked() {
        engine?.cancel()
        engine?.close()
        engine = null
        engineModelPath = null
    }

    private fun engineFor(model: File): VoxNexusEngine? {
        engine?.takeIf { engineModelPath == model.absolutePath }?.let { return it }
        closeEngineLocked()
        val opened = VoxNexusEngine.open(model).getOrElse { error ->
            android.util.Log.e("LITERATE_NET", "VoxNexus open failed: ${error.message}")
            return null
        }
        engine = opened
        engineModelPath = model.absolutePath
        return opened
    }

    /**
     * Paragraph-preserving chunks under the encoder limit (512 tokens
     * incl. control tokens). CJK text costs roughly a token per char,
     * Latin text far less; long paragraphs split at sentence ends.
     */
    internal fun chunkParagraphs(text: String, sourceLang: String): List<String> {
        val limit = if (sourceLang == "en") 900 else 380
        val chunks = ArrayList<String>()
        for (paragraph in text.split(Regex("""\n{2,}"""))) {
            val clean = paragraph.trim()
            if (clean.isBlank()) continue
            if (clean.length <= limit || (clean.startsWith("[[IMG:") && clean.endsWith("]]"))) {
                chunks.add(clean)
                continue
            }
            var start = 0
            while (start < clean.length) {
                val end = (start + limit).coerceAtMost(clean.length)
                val splitAt = if (end < clean.length) {
                    listOf("。", ". ", "! ", "? ", " ", "、")
                        .mapNotNull { mark ->
                            clean.lastIndexOf(mark, end)
                                .takeIf { it > start + limit / 3 }
                                ?.plus(mark.length)
                        }
                        .maxOrNull() ?: end
                } else {
                    end
                }
                // Never split a surrogate pair across chunks: the
                // JNI converter would replace each half with U+FFFD.
                val safeSplitAt = if (splitAt in (start + 1) until clean.length &&
                    clean[splitAt - 1].isHighSurrogate() &&
                    clean[splitAt].isLowSurrogate()
                ) splitAt - 1 else splitAt
                clean.substring(start, safeSplitAt).trim()
                    .takeIf { it.isNotBlank() }?.let(chunks::add)
                start = safeSplitAt
            }
        }
        return chunks
    }
}
