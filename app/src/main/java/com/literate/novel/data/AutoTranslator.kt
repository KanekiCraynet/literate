package com.literate.novel.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicLong

object AutoTranslator {
    private const val GTX_URL =
        "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=id&dt=t&q="
    private const val CLIENTS5_T_URL =
        "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=id"
    private const val MYMEMORY_URL =
        "https://api.mymemory.translated.net/get"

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
            // Hiragana / Katakana -> Japanese
            if (code in 0x3040..0x30FF) return "ja"
        }
        for (ch in text) {
            val code = ch.code
            // CJK Unified Ideographs without Kana -> Chinese
            if (code in 0x4E00..0x9FFF) return "zh-CN"
            // Hangul -> Korean
            if (code in 0xAC00..0xD7AF) return "ko"
        }
        return "en"
    }

    /**
     * Ultra-fast EN -> ID translation for comic speech bubbles:
     * uses on-device ML Kit (~20ms, zero network) once ready, otherwise
     * warms up the model in background and races GTX with a tight 2.2s timeout.
     */
    suspend fun translateEnToIdFast(text: String): String = withContext(Dispatchers.IO) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return@withContext text
        val src = mlKitLang("en")
        if (mlKitReady[src] == true) {
            translateViaMlKit(trimmed, "en")?.let { return@withContext it }
        }
        val gtx = kotlinx.coroutines.withTimeoutOrNull(1800L) {
            translateGtxProgressive(trimmed, null)
        }
        if (!gtx.isNullOrBlank()) return@withContext gtx
        translateViaMlKit(trimmed, "en") ?: trimmed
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
    ): String =
        withContext(Dispatchers.IO) {
            val trimmed = text.trim()
            if (trimmed.isBlank()) return@withContext text

            if (!cacheKey.isNullOrBlank()) {
                LiterateCache.getCachedApiResponse("tr_id_v5_$cacheKey", allowExpired = true)?.let {
                    if (it.isNotBlank()) return@withContext it
                }
            }

            val srcLang = detectSourceLang(trimmed)

            // Engine 1 (Fastest when online): Progressive Google Translate (GTX + Clients5 POST fallback)
            val gtxOut = translateGtxProgressive(trimmed, onPartial)
            if (gtxOut != null) {
                if (!cacheKey.isNullOrBlank() && gtxOut != text) {
                    LiterateCache.putCachedApiResponse("tr_id_v5_$cacheKey", gtxOut)
                }
                return@withContext gtxOut
            }

            // Engine 2 (Zero-quota fallback): Google ML Kit on-device NMT (preserves per-paragraph breaks)
            val mlKitOut = translateViaMlKit(trimmed, srcLang, onPartial)
            if (mlKitOut != null) {
                if (!cacheKey.isNullOrBlank() && mlKitOut != text) {
                    LiterateCache.putCachedApiResponse("tr_id_v5_$cacheKey", mlKitOut)
                }
                return@withContext mlKitOut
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

            val result = translatedBatches.joinToString("\n\n").ifBlank { text }
            if (!cacheKey.isNullOrBlank() && result != text) {
                LiterateCache.putCachedApiResponse("tr_id_v4_$cacheKey", result)
            }
            result
        }

    private suspend fun translateGtxProgressive(
        text: String,
        onPartial: ((String) -> Unit)?
    ): String? {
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

        // Launch ALL non-image batches concurrently right away so remaining batches don't wait behind batch[0]
        return coroutineScope {
            val jobs = batches.mapIndexed { idx, b ->
                async {
                    if (idx in imgIndices) b
                    else chunkSemaphore.withPermit {
                        val res = translateFastOnline(b, isCjk)
                        if (idx == 0) res else (res ?: b)
                    }
                }
            }
            val first = jobs[0].await() ?: return@coroutineScope null
            if (onPartial != null && jobs.size > 1) {
                withContext(Dispatchers.Main) {
                    onPartial(first)
                }
            }
            val out = ArrayList<String>(jobs.size)
            out.add(first)
            if (jobs.size > 1) {
                out.addAll(jobs.drop(1).map { it.await() ?: "" })
            }
            out.joinToString("\n\n").takeIf { it.isNotBlank() }
        }
    }

    private fun translateFastOnline(chunk: String, isCjk: Boolean): String? {
        val gtxSafe = if (isCjk) chunk.length <= 1000 else chunk.length <= 2000
        if (gtxSafe && System.currentTimeMillis() >= gtxCooldownUntil.get()) {
            translateViaGtx(chunk)?.let { return it }
        }
        if (System.currentTimeMillis() >= clients5CooldownUntil.get()) {
            translateViaClients5Post(chunk)?.let { return it }
        }
        return null
    }

    private fun translateViaClients5Post(chunk: String): String? {
        val body = ("q=" + URLEncoder.encode(chunk, "UTF-8")).toByteArray(Charsets.UTF_8)
        val conn = (URL(CLIENTS5_T_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 6000
            readTimeout = 10000
            setRequestProperty("User-Agent", "Mozilla/5.0")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
        }
        return try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code in 200..299) {
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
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
        } catch (_: Exception) {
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
    ): String? {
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

            // Batch short paragraphs (~450 chars) so ML Kit runs ~10x faster on long chapters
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

            val out = ArrayList<String>(mlBatches.size)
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
                                    translator.translate(batchText).awaitTask()
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                    batchText
                                }
                            }
                        }
                    }.awaitAll()
                }
                out.addAll(translatedSlice)
                if (onPartial != null && end < mlBatches.size) {
                    val partial = out.joinToString("\n\n")
                    withContext(Dispatchers.Main) {
                        onPartial(partial)
                    }
                }
                start = end
            }
            val joined = out.joinToString("\n\n")
            if (joined.isBlank() || joined == paragraphs.joinToString("\n\n")) null else joined
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            android.util.Log.e("LITERATE_NET", "MLKit translate failed: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun translateBatchWithFallback(chunk: String, srcLang: String): String {
        if (System.currentTimeMillis() >= gtxCooldownUntil.get() && chunk.length <= 1050) {
            translateViaGtx(chunk)?.let { return it }
        }
        if (chunk.length <= 450) {
            translateViaMyMemory(chunk, srcLang)?.let { return it }
        } else {
            // Split oversized chunk into <=420 char sub-chunks for MyMemory
            val subOut = ArrayList<String>()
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
                    subOut.add(translateViaMyMemory(sub, srcLang) ?: sub)
                }
                s = cut
            }
            if (subOut.isNotEmpty()) return subOut.joinToString(" ")
        }
        return chunk
    }

    private fun translateViaGtx(chunk: String): String? {
        val enc = URLEncoder.encode(chunk, "UTF-8")
        val conn = (URL("$GTX_URL$enc").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 6000
            readTimeout = 8000
            setRequestProperty("User-Agent", "Mozilla/5.0")
        }
        return try {
            val code = conn.responseCode
            if (code in 200..299) {
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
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
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun translateViaMyMemory(chunk: String, srcLang: String): String? {
        val encQ = URLEncoder.encode(chunk, "UTF-8")
        val encPair = URLEncoder.encode("$srcLang|id", "UTF-8")
        val conn = (URL("$MYMEMORY_URL?q=$encQ&langpair=$encPair").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 7000
            readTimeout = 10000
            setRequestProperty("User-Agent", "LiterateReader/1.0")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Connection", "close")
        }
        return try {
            if (conn.responseCode in 200..299) {
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val obj = JSONObject(raw)
                if (obj.optInt("responseStatus", 200) != 200) return null
                val tr = obj.optJSONObject("responseData")?.optString("translatedText", "").orEmpty().trim()
                if (tr.isBlank() || tr.startsWith("MYMEMORY WARNING", ignoreCase = true)) null else tr
            } else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }
}
