package com.literate.novel.data

import com.literate.novel.core.AppLog
import com.literate.novel.data.translate.VoxNexusTranslator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * VoxNexus is the only translation engine (order 24 Dec 2026:
 * "hapus fallback model lain aja"). No Google gtx/clients5, no
 * ML Kit, no MyMemory: when the on-device model is missing, the
 * device is too old, or the engine fails, the caller gets the
 * original text plus an explicit [Status] to show the user.
 * A failed or untranslated result is never cached, and only
 * VoxNexus results are cached (key `tr_id_v7_vox_...`); legacy
 * `tr_id_v7_std_...` fallback entries are never read again.
 */
object AutoTranslator {

    enum class Status {
        /** VoxNexus produced the text (or it needed none). */
        TRANSLATED,

        /** Model not installed: user must download/import it. */
        MODEL_MISSING,

        /** Android < 9: VoxNexus cannot run on this device. */
        UNSUPPORTED,

        /** Model present but the engine failed or returned empty. */
        FAILED,
    }

    /** A translation plus whether it actually translated. */
    data class Translated(
        val text: String,
        val complete: Boolean,
        val status: Status = if (complete) {
            Status.TRANSLATED
        } else {
            Status.FAILED
        },
    ) {
        /** User-facing notice when [text] is not a translation. */
        val notice: String?
            get() = when (status) {
                Status.TRANSLATED -> null
                Status.MODEL_MISSING ->
                    "Model VoxNexus belum terpasang — teks asli " +
                        "ditampilkan. Unduh model di Informasi " +
                        "Akun > Terjemahan & Penyimpanan."
                Status.UNSUPPORTED ->
                    "Terjemahan VoxNexus butuh Android 9 atau " +
                        "lebih baru — teks asli ditampilkan."
                Status.FAILED ->
                    "Terjemahan VoxNexus gagal — teks asli " +
                        "ditampilkan."
            }
    }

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

    internal fun detectSourceLang(text: String): String {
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

    suspend fun translateEnToId(
        text: String,
        cacheKey: String? = null,
        onPartial: ((String) -> Unit)? = null
    ): String = translateEnToIdResult(text, cacheKey, onPartial).text

    /**
     * Same as [translateEnToId] but the outcome is visible:
     * callers that cache under their own key (Syosetsu title
     * pages) must not store an untranslated result as finished,
     * and the reader shows [Translated.notice] instead of
     * silently presenting the original as a translation.
     */
    suspend fun translateEnToIdResult(
        text: String,
        cacheKey: String? = null,
        onPartial: ((String) -> Unit)? = null
    ): Translated = translateCore(
        text = text,
        cacheKey = cacheKey,
        onPartial = onPartial,
        availability = { VoxNexusTranslator.availability() },
        engine = { trimmed, srcLang, partial ->
            // Partials arrive on the engine thread; the reader
            // expects them on Main, as before.
            val mainHandler =
                android.os.Handler(android.os.Looper.getMainLooper())
            VoxNexusTranslator.translate(
                trimmed,
                srcLang,
                partial?.let { callback ->
                    { p: String -> mainHandler.post { callback(p) } }
                },
            )
        },
        cacheGet = { key ->
            LiterateCache.getValidatedApiResponse(
                key, allowExpired = true
            ) { ProviderPayload.isText(it) }
        },
        cachePut = { key, value ->
            LiterateCache.putValidatedApiResponse(key, value) {
                ProviderPayload.isText(it)
            }
        },
    )

    /**
     * Testable core: [availability] returns null when VoxNexus
     * can run, else the status to report. There is no network
     * path here at all, so a missing model can never trigger a
     * fallback request.
     */
    internal suspend fun translateCore(
        text: String,
        cacheKey: String? = null,
        onPartial: ((String) -> Unit)? = null,
        availability: suspend () -> Status?,
        engine: suspend (
            String, String, ((String) -> Unit)?
        ) -> String?,
        cacheGet: (String) -> String?,
        cachePut: (String, String) -> Unit,
    ): Translated = withContext(Dispatchers.IO) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) {
            return@withContext Translated(text, complete = true)
        }
        // The cache key is bound to the exact source text: a
        // caller key alone (novel+chapter) served the old
        // translation forever after the source chapter changed.
        // Vox-only key: legacy "std" fallback entries are dead.
        val fullCacheKey = cacheKey?.takeIf { it.isNotBlank() }
            ?.let {
                "tr_id_v7_vox_${it}_" +
                    LiterateCache.sha256Hex(trimmed)
            }
        if (fullCacheKey != null) {
            cacheGet(fullCacheKey)?.let {
                return@withContext Translated(it, complete = true)
            }
        }
        // Wait out the startup model probe before judging the
        // model missing (availability() awaits it).
        availability()?.let { status ->
            return@withContext Translated(
                text, complete = false, status = status
            )
        }
        val voxOut = try {
            engine(trimmed, detectSourceLang(trimmed), onPartial)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            AppLog.swallowed("AutoTranslator", e)
            null
        }
        ensureActive()
        if (voxOut.isNullOrBlank() || voxOut == trimmed) {
            // Never cache the original as a translation.
            return@withContext Translated(
                text, complete = false, status = Status.FAILED
            )
        }
        if (fullCacheKey != null) cachePut(fullCacheKey, voxOut)
        Translated(voxOut, complete = true)
    }
}
