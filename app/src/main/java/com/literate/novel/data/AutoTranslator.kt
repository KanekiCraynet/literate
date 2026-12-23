package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import com.literate.novel.data.translate.VoxNexusTranslator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicLong
import com.literate.novel.core.AppLog

object AutoTranslator {
    private const val GTX_URL =
        "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=id&dt=t&q="
    private const val CLIENTS5_T_URL =
        "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=id"
    private const val MYMEMORY_URL =
        "https://api.mymemory.translated.net/get"

    /** A translation plus whether every chunk actually translated. */
    internal data class Translated(val text: String, val complete: Boolean)

    /**
     * Per-endpoint token bucket: free unofficial endpoints ban IPs
     * that burst. Denied requests fall through to the next engine
     * instead of hammering the endpoint into a long cooldown.
     */
    internal class TokenBucket(
        private val capacity: Double,
        private val refillPerSecond: Double
    ) {
        private var tokens = capacity
        private var lastRefillMs = System.currentTimeMillis()

        @Synchronized
        fun tryAcquire(nowMs: Long = System.currentTimeMillis()): Boolean {
            refill(nowMs)
            if (tokens < 1.0) return false
            tokens -= 1.0
            return true
        }

        /** Milliseconds until one token is available (0 = now). */
        @Synchronized
        fun millisUntilAvailable(nowMs: Long = System.currentTimeMillis()): Long {
            refill(nowMs)
            if (tokens >= 1.0) return 0L
            if (refillPerSecond <= 0.0) return Long.MAX_VALUE
            return kotlin.math.ceil((1.0 - tokens) / refillPerSecond * 1000.0).toLong()
        }

        private fun refill(nowMs: Long) {
            val elapsed = (nowMs - lastRefillMs).coerceAtLeast(0L)
            tokens = (tokens + elapsed / 1000.0 * refillPerSecond).coerceAtMost(capacity)
            lastRefillMs = nowMs
        }

        /**
         * Wait for capacity instead of dropping the batch. Large
         * chapter batches only fit clients5 (2 starting tokens), so
         * deny-and-drop silently left later batches untranslated.
         * Bounded so a caller timeout/fallback still applies.
         */
        suspend fun acquire(maxWaitMs: Long = 30_000L): Boolean {
            val deadline = System.currentTimeMillis() + maxWaitMs
            while (true) {
                if (tryAcquire()) return true
                val wait = millisUntilAvailable()
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0 || wait > remaining) return false
                delay(wait.coerceAtLeast(10L))
            }
        }
    }

    private val gtxBucket = TokenBucket(capacity = 4.0, refillPerSecond = 2.0)
    private val clients5Bucket = TokenBucket(capacity = 2.0, refillPerSecond = 1.0)
    private val myMemoryBucket = TokenBucket(capacity = 2.0, refillPerSecond = 1.0)

    private val chunkSemaphore = Semaphore(4)
    private val mlKitSemaphore = Semaphore(3)
    private val gtxCooldownUntil = AtomicLong(0L)
    private val clients5CooldownUntil = AtomicLong(0L)

    fun preserveInlineImages(html: String, baseUrl: String = ""): String {
        return Regex("""<img[^>]+>""", RegexOption.IGNORE_CASE).replace(html) { m ->
            val tag = m.value
            val srcMatch = Regex("""(?:data-src|data-original|src)=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(tag)
            val rawUrl = srcMatch?.groupValues?.get(1)?.trim().orEmpty()
            val absUrl = when {
                rawUrl.isBlank() || rawUrl.startsWith("data:", ignoreCase = true) -> ""
                rawUrl.startsWith("//") -> "https:$rawUrl"
                rawUrl.startsWith("/") && baseUrl.isNotBlank() -> "${baseUrl.trimEnd('/')}$rawUrl"
                rawUrl.startsWith("http", ignoreCase = true) -> rawUrl
                else -> ""
            }
            if (absUrl.isNotBlank()) "\n\n[[IMG:$absUrl]]\n\n" else ""
        }
    }

    private fun detectSourceLang(text: String): String {
        for (ch in text) {
            val code = ch.code

            if (code in 0x3040..0x30FF) return "ja"
        }
        for (ch in text) {
            val code = ch.code

            if (code in 0x4E00..0x9FFF) return "zh-CN"

            if (code in 0xAC00..0xD7AF) return "ko"
        }
        return "en"
    }

    suspend fun translateEnToIdFast(text: String): String = withContext(Dispatchers.IO) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return@withContext text
        val src = mlKitLang("en")
        if (mlKitReady[src] == true) {
            translateViaMlKit(trimmed, "en")?.let { return@withContext it.text }
        }
        val gtx = kotlinx.coroutines.withTimeoutOrNull(1800L) {
            translateGtxProgressive(trimmed, null)
        }
        if (gtx != null && gtx.text.isNotBlank()) return@withContext gtx.text
        translateViaMlKit(trimmed, "en")?.text ?: trimmed
    }

    suspend fun warmupEnToIdModel() = withContext(Dispatchers.IO) {
        val src = mlKitLang("en")
        if (mlKitReady[src] == true) return@withContext
        runCatching {
            val translator = mlKitTranslators.getOrPut(src) {
                com.google.mlkit.nl.translate.Translation.getClient(
                    com.google.mlkit.nl.translate.TranslatorOptions.Builder()
                        .setSourceLanguage(src)
                        .setTargetLanguage(com.google.mlkit.nl.translate.TranslateLanguage.INDONESIAN)
                        .build()
                )
            }
            translator.downloadModelIfNeeded(
                com.google.mlkit.common.model.DownloadConditions.Builder().build()
            ).awaitTask()
            mlKitReady[src] = true
        }
    }

    suspend fun translateEnToId(
        text: String,
        cacheKey: String? = null,
        onPartial: ((String) -> Unit)? = null
    ): String = translateEnToIdResult(text, cacheKey, onPartial).text

    /**
     * Same as [translateEnToId] but completeness is visible: callers
     * that cache under their own key (Syosetsu title pages) must not
     * store a partial result as finished.
     */
    internal suspend fun translateEnToIdResult(
        text: String,
        cacheKey: String? = null,
        onPartial: ((String) -> Unit)? = null
    ): Translated =
        withContext(Dispatchers.IO) {
            val trimmed = text.trim()
            if (trimmed.isBlank()) return@withContext Translated(text, complete = true)

            // The cache key is bound to the exact source text: a
            // caller key alone (novel+chapter) served the old
            // translation forever after the source chapter changed.
            // Engine-bound cache: a chapter translated by the old
            // online engine must not shadow VoxNexus once its model
            // is installed, and vice versa after model deletion.
            val engineTag = if (VoxNexusTranslator.isAvailable()) "vox" else "std"
            val fullCacheKey = cacheKey?.takeIf { it.isNotBlank() }?.let {
                "tr_id_v7_${engineTag}_${it}_${LiterateCache.sha256Hex(trimmed)}"
            }
            if (fullCacheKey != null) {
                LiterateCache.getValidatedApiResponse(fullCacheKey, allowExpired = true) {
                    ProviderPayload.isText(it)
                }?.let {
                    return@withContext Translated(it, complete = true)
                }
            }
            // Only a fully translated result may be cached. A partial
            // result (some chunks fell back to the source language)
            // is shown once, never stored as if complete.
            // Fallback results cache under "std" even when the model
            // is installed, so a transient VoxNexus failure never
            // poisons the vox key with an online translation.
            fun cacheIfComplete(out: Translated, tag: String = "std") {
                val key = cacheKey?.takeIf { it.isNotBlank() }?.let {
                    "tr_id_v7_${tag}_${it}_${LiterateCache.sha256Hex(trimmed)}"
                }
                if (key != null && out.complete && out.text != trimmed) {
                    LiterateCache.putValidatedApiResponse(key, out.text) {
                        ProviderPayload.isText(it)
                    }
                }
            }

            val srcLang = detectSourceLang(trimmed)

            // On-device VoxNexus first when its model is installed:
            // private, offline, no unofficial-endpoint bans. Any
            // failure falls through to the existing engines below.
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            val voxOut = VoxNexusTranslator.translate(
                trimmed,
                srcLang,
                onPartial?.let { callback ->
                    { partial: String -> mainHandler.post { callback(partial) } }
                },
            )
            if (!voxOut.isNullOrBlank() && voxOut != trimmed) {
                ensureActive()
                val out = Translated(voxOut, complete = true)
                cacheIfComplete(out, tag = "vox")
                return@withContext out
            }
            // VoxNexus unavailable/failed: a complete fallback cached
            // under "std" on an earlier call is still valid offline.
            if (engineTag == "vox" && cacheKey != null) {
                val stdKey = "tr_id_v7_std_${cacheKey}_" +
                    LiterateCache.sha256Hex(trimmed)
                LiterateCache.getValidatedApiResponse(
                    stdKey, allowExpired = true
                ) { ProviderPayload.isText(it) }?.let {
                    return@withContext Translated(it, complete = true)
                }
            }

            val gtxOut = translateGtxProgressive(trimmed, onPartial)
            if (gtxOut != null && gtxOut.complete) {
                ensureActive()
                cacheIfComplete(gtxOut)
                return@withContext gtxOut
            }

            // A partial online result must not short-circuit the
            // on-device engine: try ML Kit for the whole text and
            // keep whichever is complete (else the better partial).
            val mlKitOut = translateViaMlKit(trimmed, srcLang, onPartial)
            if (mlKitOut != null) {
                ensureActive()
                cacheIfComplete(mlKitOut)
                if (mlKitOut.complete || gtxOut == null) {
                    return@withContext mlKitOut
                }
            }
            if (gtxOut != null) {
                ensureActive()
                return@withContext gtxOut
            }

            val useGtx = System.currentTimeMillis() >= gtxCooldownUntil.get()
            val maxBatchChars = if (useGtx) 950 else 420

            val paragraphs = trimmed.split(Regex("""\n{2,}"""))
            val batches = ArrayList<String>()
            val batch = StringBuilder()

            for (p in paragraphs) {
                val cleanP = p.trim()
                if (cleanP.isBlank()) continue
                if (cleanP.length > maxBatchChars) {
                    if (batch.isNotEmpty()) {
                        batches.add(batch.toString())
                        batch.clear()
                    }
                    var start = 0
                    while (start < cleanP.length) {
                        val end = (start + maxBatchChars).coerceAtMost(cleanP.length)
                        val splitAt = if (end < cleanP.length) {
                            cleanP.lastIndexOf(". ", end).takeIf { it > start + 100 }?.plus(1)
                                ?: cleanP.lastIndexOf(' ', end).takeIf { it > start + 100 }
                                ?: end
                        } else end
                        batches.add(cleanP.substring(start, splitAt).trim())
                        start = splitAt
                    }
                    continue
                }
                if (batch.isNotEmpty() && batch.length + cleanP.length + 2 > maxBatchChars) {
                    batches.add(batch.toString())
                    batch.clear()
                }
                if (batch.isNotEmpty()) batch.append("\n\n")
                batch.append(cleanP)
            }
            if (batch.isNotEmpty()) {
                batches.add(batch.toString())
            }

            val translatedBatches = coroutineScope {
                batches.map { b ->
                    async {
                        chunkSemaphore.withPermit {
                            translateBatchWithFallback(b, srcLang)
                        }
                    }
                }.awaitAll()
            }

            val joined = translatedBatches.joinToString("\n\n") { it.text }
            val result = joined.ifBlank { text }
            ensureActive()
            val out = Translated(
                result,
                translatedBatches.all { it.complete } && joined.isNotBlank()
            )
            cacheIfComplete(out)
            out
        }

    private suspend fun translateGtxProgressive(
        text: String,
        onPartial: ((String) -> Unit)?
    ): Translated? {
        val paragraphs = text.split(Regex("""\n{2,}""")).map { it.trim() }.filter { it.isNotBlank() }
        if (paragraphs.isEmpty()) return null

        val isCjk = detectSourceLang(text) != "en"
        val useClients5Large = System.currentTimeMillis() >= clients5CooldownUntil.get()
        val firstBatchMax = if (isCjk) 380 else 750
        val restBatchMax = when {
            useClients5Large -> 3800
            isCjk -> 950
            else -> 1800
        }

        val batches = ArrayList<String>()
        val imgIndices = HashSet<Int>()
        val cur = StringBuilder()
        for (p in paragraphs) {
            if (p.startsWith("[[IMG:") && p.endsWith("]]")) {
                if (cur.isNotEmpty()) {
                    batches.add(cur.toString())
                    cur.clear()
                }
                imgIndices.add(batches.size)
                batches.add(p)
                continue
            }
            val limit = if (batches.isEmpty()) firstBatchMax else restBatchMax
            if (cur.isNotEmpty() && cur.length + p.length + 2 > limit) {
                batches.add(cur.toString())
                cur.clear()
            }
            if (cur.isNotEmpty()) cur.append("\n\n")
            cur.append(p)
        }
        if (cur.isNotEmpty()) batches.add(cur.toString())

        return coroutineScope {
            val jobs = batches.mapIndexed { idx, b ->
                async {
                    if (idx in imgIndices) Translated(b, complete = true)
                    else chunkSemaphore.withPermit {
                        val res = translateFastOnline(b, isCjk)
                        when {
                            res != null && res != b -> Translated(res, complete = true)
                            // First chunk failing aborts to the next
                            // engine; later chunks fall back to the
                            // source text but mark the result partial
                            // so it is never cached as complete.
                            idx == 0 -> null
                            else -> Translated(b, complete = false)
                        }
                    }
                }
            }
            val first = jobs[0].await() ?: return@coroutineScope null
            if (onPartial != null && jobs.size > 1) {
                withContext(Dispatchers.Main) {
                    onPartial(first.text)
                }
            }
            val out = ArrayList<Translated>(jobs.size)
            out.add(first)
            if (jobs.size > 1) {
                out.addAll(jobs.drop(1).map { it.await() ?: Translated("", complete = false) })
            }
            val joined = out.joinToString("\n\n") { it.text }
            if (joined.isBlank()) null
            else Translated(joined, out.all { it.complete })
        }
    }

    private suspend fun translateFastOnline(chunk: String, isCjk: Boolean): String? {
        val gtxSafe = if (isCjk) chunk.length <= 1000 else chunk.length <= 2000
        if (gtxSafe && System.currentTimeMillis() >= gtxCooldownUntil.get()) {
            translateViaGtx(chunk)?.let { return it }
        }
        if (System.currentTimeMillis() >= clients5CooldownUntil.get()) {
            translateViaClients5Post(chunk)?.let { return it }
        }
        return null
    }

    private suspend fun translateViaClients5Post(chunk: String): String? {
        if (!clients5Bucket.acquire()) return null
        val body = ("q=" + URLEncoder.encode(chunk, "UTF-8")).toByteArray(Charsets.UTF_8)
        // Fixed host; the safe connection re-validates every redirect hop.
        val conn = SafeHttps.openSafeHttpsConnection(
            CLIENTS5_T_URL,
            configure = { c ->
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 6000
                c.readTimeout = 10000
                c.setRequestProperty("User-Agent", "Mozilla/5.0")
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            },
            writeBody = { c -> c.outputStream.use { it.write(body) } }
        ) ?: return null
        return try {
            val code = conn.responseCode
            if (code in 200..299) {
                val raw = conn.inputStream.use { it.readCappedText() }.trim()
                if (!raw.startsWith("[")) {
                    clients5CooldownUntil.set(System.currentTimeMillis() + 15_000L)
                    return null
                }
                val root = JSONArray(raw)
                val first = root.opt(0)
                val out = when (first) {
                    is JSONArray -> first.optString(0).orEmpty()
                    is String -> first
                    else -> ""
                }
                out.takeIf { it.isNotBlank() }
            } else {
                if (code == 429 || code == 403 || code == 503) {
                    clients5CooldownUntil.set(System.currentTimeMillis() + 15_000L)
                }
                null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLog.swallowed("AutoTranslator", e)
            null
        } finally {
            conn.disconnect()
        }
    }

    private val mlKitTranslators = java.util.concurrent.ConcurrentHashMap<String, com.google.mlkit.nl.translate.Translator>()
    private val mlKitReady = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private suspend fun <T> com.google.android.gms.tasks.Task<T>.awaitTask(): T =
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            addOnSuccessListener { cont.resume(it) {} }
            addOnFailureListener { cont.resumeWith(Result.failure(it)) }
        }

    private fun mlKitLang(code: String): String = when (code) {
        "ja" -> com.google.mlkit.nl.translate.TranslateLanguage.JAPANESE
        "zh-CN" -> com.google.mlkit.nl.translate.TranslateLanguage.CHINESE
        "ko" -> com.google.mlkit.nl.translate.TranslateLanguage.KOREAN
        else -> com.google.mlkit.nl.translate.TranslateLanguage.ENGLISH
    }

    private suspend fun translateViaMlKit(
        text: String,
        srcLang: String,
        onPartial: ((String) -> Unit)? = null
    ): Translated? {
        return try {
            val src = mlKitLang(srcLang)
            val translator = mlKitTranslators.getOrPut(src) {
                com.google.mlkit.nl.translate.Translation.getClient(
                    com.google.mlkit.nl.translate.TranslatorOptions.Builder()
                        .setSourceLanguage(src)
                        .setTargetLanguage(com.google.mlkit.nl.translate.TranslateLanguage.INDONESIAN)
                        .build()
                )
            }
            if (mlKitReady[src] != true) {
                kotlinx.coroutines.withTimeout(60_000L) {
                    translator.downloadModelIfNeeded(
                        com.google.mlkit.common.model.DownloadConditions.Builder().build()
                    ).awaitTask()
                }
                mlKitReady[src] = true
            }
            val paragraphs = text.split(Regex("""\n{2,}""")).map { it.trim() }.filter { it.isNotBlank() }
            if (paragraphs.isEmpty()) return null

            val mlBatches = ArrayList<String>()
            val mlCur = StringBuilder()
            for (p in paragraphs) {
                val limit = if (mlBatches.isEmpty()) 220 else 450
                if (mlCur.isNotEmpty() && mlCur.length + p.length + 2 > limit) {
                    mlBatches.add(mlCur.toString())
                    mlCur.clear()
                }
                if (mlCur.isNotEmpty()) mlCur.append("\n\n")
                mlCur.append(p)
            }
            if (mlCur.isNotEmpty()) mlBatches.add(mlCur.toString())

            val out = ArrayList<Translated>(mlBatches.size)
            // Incremental partial: append only the new window instead
            // of re-joining the whole chapter on every window
            // (quadratic copying on long chapters, ANR audit).
            val partialBuilder = StringBuilder()
            var start = 0
            while (start < mlBatches.size) {
                val windowSize = if (start == 0) 1 else 3
                val end = (start + windowSize).coerceAtMost(mlBatches.size)
                val slice = mlBatches.subList(start, end)
                val translatedSlice = coroutineScope {
                    slice.map { batchText ->
                        async {
                            mlKitSemaphore.withPermit {
                                try {
                                    val out = translator.translate(batchText).awaitTask()
                                    Translated(out, complete = out != batchText)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                    Translated(batchText, complete = false)
                                }
                            }
                        }
                    }.awaitAll()
                }
                out.addAll(translatedSlice)
                if (onPartial != null && end < mlBatches.size) {
                    for (piece in translatedSlice) {
                        if (partialBuilder.isNotEmpty()) {
                            partialBuilder.append("\n\n")
                        }
                        partialBuilder.append(piece.text)
                    }
                    val partial = partialBuilder.toString()
                    withContext(Dispatchers.Main) {
                        onPartial(partial)
                    }
                }
                start = end
            }
            val joined = out.joinToString("\n\n") { it.text }
            if (joined.isBlank() || joined == paragraphs.joinToString("\n\n")) null
            else Translated(joined, out.all { it.complete })
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            android.util.Log.e("LITERATE_NET", "MLKit translate failed: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private suspend fun translateBatchWithFallback(chunk: String, srcLang: String): Translated {
        if (System.currentTimeMillis() >= gtxCooldownUntil.get() && chunk.length <= 1050) {
            translateViaGtx(chunk)?.let { return Translated(it, complete = it != chunk) }
        }
        if (chunk.length <= 450) {
            translateViaMyMemory(chunk, srcLang)?.let { return Translated(it, complete = it != chunk) }
        } else {

            val subOut = ArrayList<String>()
            var subComplete = true
            var s = 0
            while (s < chunk.length) {
                val e = (s + 420).coerceAtMost(chunk.length)
                val cut = if (e < chunk.length) {
                    chunk.lastIndexOf("\n\n", e).takeIf { it > s + 60 }
                        ?: chunk.lastIndexOf(". ", e).takeIf { it > s + 60 }?.plus(1)
                        ?: chunk.lastIndexOf(' ', e).takeIf { it > s + 60 }
                        ?: e
                } else e
                val sub = chunk.substring(s, cut).trim()
                if (sub.isNotBlank()) {
                    val tr = translateViaMyMemory(sub, srcLang)
                    if (tr == null || tr == sub) subComplete = false
                    subOut.add(tr ?: sub)
                }
                s = cut
            }
            if (subOut.isNotEmpty()) {
                return Translated(subOut.joinToString(" "), complete = subComplete)
            }
        }
        return Translated(chunk, complete = false)
    }

    private suspend fun translateViaGtx(chunk: String): String? {
        if (!gtxBucket.acquire()) return null
        val enc = URLEncoder.encode(chunk, "UTF-8")
        // Fixed host; the safe connection re-validates every redirect hop.
        val conn = SafeHttps.openSafeHttpsConnection("$GTX_URL$enc") { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 6000
            c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
        } ?: return null
        return try {
            val code = conn.responseCode
            if (code in 200..299) {
                val raw = conn.inputStream.use { it.readCappedText() }
                if (!raw.trimStart().startsWith("[")) {
                    gtxCooldownUntil.set(System.currentTimeMillis() + 5 * 60_000L)
                    return null
                }
                val root = JSONArray(raw)
                val sentences = root.optJSONArray(0) ?: return null
                val sb = StringBuilder()
                for (i in 0 until sentences.length()) {
                    val seg = sentences.optJSONArray(i)?.optString(0).orEmpty()
                    sb.append(seg)
                }
                sb.toString().takeIf { it.isNotBlank() }
            } else {
                if (code == 429 || code == 403 || code == 503) {
                    gtxCooldownUntil.set(System.currentTimeMillis() + 15_000L)
                }
                null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLog.swallowed("AutoTranslator", e)
            null
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun translateViaMyMemory(chunk: String, srcLang: String): String? {
        if (!myMemoryBucket.acquire()) return null
        val encQ = URLEncoder.encode(chunk, "UTF-8")
        val encPair = URLEncoder.encode("$srcLang|id", "UTF-8")
        // Fixed host; the safe connection re-validates every redirect hop.
        val conn = SafeHttps.openSafeHttpsConnection("$MYMEMORY_URL?q=$encQ&langpair=$encPair") { c ->
            c.requestMethod = "GET"
            c.connectTimeout = 7000
            c.readTimeout = 10000
            c.setRequestProperty("User-Agent", "LiterateReader/1.0")
            c.setRequestProperty("Accept", "application/json")
        } ?: return null
        return try {
            if (conn.responseCode in 200..299) {
                val raw = conn.inputStream.use { it.readCappedText() }
                val obj = JSONObject(raw)
                if (obj.optInt("responseStatus", 200) != 200) return null
                val tr = obj.optJSONObject("responseData")?.optString("translatedText", "").orEmpty().trim()
                if (tr.isBlank() || tr.startsWith("MYMEMORY WARNING", ignoreCase = true)) null else tr
            } else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLog.swallowed("AutoTranslator", e)
            null
        } finally {
            conn.disconnect()
        }
    }
}
