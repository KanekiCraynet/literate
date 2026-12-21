package com.literate.novel.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Shape validation for provider responses before they enter (or are
 * served from) the 24h API cache (21 Dec 2026 review: one error
 * response with HTTP 200 locked a provider for a day, because only
 * Syosetsu/Akashic validated payload shape via
 * [LiterateCache.cachedApiResponse]).
 *
 * Validators check the shape the parser actually needs — endpoint
 * keys for JSON, a genuine-page marker for HTML — not a non-empty
 * parse, so genuine no-results responses still cache. A payload
 * that fails is never written, and a poisoned entry is evicted on
 * read by the validated-cache helper instead of shadowing the
 * network for the full TTL.
 */
internal object ProviderPayload {

    /**
     * Interstitial/error pages served with HTTP 200. Matched
     * case-insensitively against HTML payloads only; chapter text
     * may legitimately contain these phrases as dialogue.
     */
    // Structural interstitial markers (script/class names) cannot
    // appear in chapter dialogue, so they match anywhere.
    private val ERROR_STRUCTURE_MARKERS = listOf(
        "cf-challenge",
        "challenge-platform",
        "__cf_chl",
        "ddos-guard"
    )

    // Prose phrases match only in the document head/title: a valid
    // chapter whose dialogue says "Just a moment" must not be
    // rejected (and its cached copy evicted) as an interstitial.
    private val ERROR_HEAD_MARKERS = listOf(
        "just a moment",
        "attention required",
        "checking your browser",
        "enable javascript and cookies",
        "502 bad gateway",
        "503 service unavailable",
        "504 gateway time-out",
        "504 gateway timeout"
    )

    fun isErrorPage(raw: String): Boolean {
        val lower = raw.lowercase()
        if (ERROR_STRUCTURE_MARKERS.any { lower.contains(it) }) return true
        val headEnd = lower.indexOf("</head>")
        val head = if (headEnd >= 0) lower.substring(0, headEnd)
            else lower.take(8192)
        return ERROR_HEAD_MARKERS.any { head.contains(it) }
    }

    /** JSON object carrying at least one of [anyKeys] (any value). */
    fun isJsonObject(raw: String, vararg anyKeys: String): Boolean {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (anyKeys.isEmpty()) return true
        return anyKeys.any { obj.has(it) && !obj.isNull(it) }
    }

    /** JSON array payload (empty array is a genuine no-results). */
    fun isJsonArray(raw: String): Boolean =
        runCatching { JSONArray(raw) }.isSuccess

    /** JSON object where at least one of [anyKeys] holds an array. */
    fun isJsonArrayField(raw: String, vararg anyKeys: String): Boolean {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        return anyKeys.any { obj.optJSONArray(it) != null }
    }

    /** JSON object where at least one of [anyKeys] holds an object. */
    fun isJsonObjectField(raw: String, vararg anyKeys: String): Boolean {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        return anyKeys.any { obj.optJSONObject(it) != null }
    }

    /**
     * Sanka Vollerei envelope: success=true plus at least one of
     * [anyKeys]. The fetch layer already rejects success=false, but
     * cache reads used to serve any stored object unchecked.
     */
    fun isSankaJson(raw: String, vararg anyKeys: String): Boolean {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (!obj.optBoolean("success")) return false
        if (anyKeys.isEmpty()) return true
        return anyKeys.any { obj.has(it) && !obj.isNull(it) }
    }

    /** Sanka envelope whose payload key holds an array. */
    fun isSankaArray(raw: String, vararg anyKeys: String): Boolean =
        isSankaJson(raw) && isJsonArrayField(raw, *anyKeys)

    /** Sanka envelope whose payload key holds an object. */
    fun isSankaObject(raw: String, vararg anyKeys: String): Boolean =
        isSankaJson(raw) && isJsonObjectField(raw, *anyKeys)

    /**
     * Genuine HTML page: document-shaped, not an interstitial, and
     * carrying at least one of [anyMarkers] when given (parser
     * anchor or site chrome present even on no-results pages).
     */
    fun isHtml(raw: String, vararg anyMarkers: String): Boolean {
        if (raw.length < 200) return false
        val lower = raw.lowercase()
        val documentShaped = lower.contains("<html") ||
            lower.contains("<!doctype") || lower.contains("<body")
        if (!documentShaped || isErrorPage(raw)) return false
        if (anyMarkers.isEmpty()) return true
        return anyMarkers.any { raw.contains(it) }
    }

    /** Cleaned chapter/translation text: non-blank, not an HTML page. */
    fun isText(raw: String, minLength: Int = 1): Boolean {
        val trimmed = raw.trim()
        if (trimmed.length < minLength) return false
        val lower = trimmed.lowercase()
        return !lower.startsWith("<!doctype") && !lower.startsWith("<html")
    }
}
