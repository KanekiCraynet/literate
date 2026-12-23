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
        "__cf_chl",
        "ddos-guard"
    )

    // Cloudflare injects its JSD/precursor bot-management script
    // (/cdn-cgi/challenge-platform/scripts/jsd|precursor/main.js)
    // into genuine pages for datacenter-ish IPs (verified live
    // 23 Dec 2026 on IndoWebNovel, RanahNovel, LightNovelsAI from
    // InstaBox). That script alone is not an interstitial; a real
    // challenge page references challenge-platform paths outside
    // scripts/jsd and scripts/precursor.
    private val BENIGN_CHALLENGE_SCRIPT = Regex(
        """/cdn-cgi/challenge-platform/scripts/(jsd|precursor)/[^"'\s]*"""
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
        "504 gateway timeout",
        // Error pages that carry the site chrome (and therefore
        // the parser marker) but no content: a 404/403/rate-limit
        // page used to pass isHtml on its footer marker alone and
        // cache as an empty catalog for the full TTL.
        "404 not found",
        "page not found",
        "403 forbidden",
        "access denied",
        "too many requests",
        "rate limit exceeded",
        "under maintenance"
    )

    fun isErrorPage(raw: String): Boolean {
        val lower = raw.lowercase()
        if (ERROR_STRUCTURE_MARKERS.any { lower.contains(it) }) return true
        if (lower.contains("challenge-platform") &&
            BENIGN_CHALLENGE_SCRIPT.replace(lower, "")
                .contains("challenge-platform")
        ) return true
        val headEnd = lower.indexOf("</head>")
        val head = if (headEnd >= 0) lower.substring(0, headEnd)
            else lower.take(8192)
        return ERROR_HEAD_MARKERS.any { head.contains(it) }
    }

    /**
     * Error envelope riding along with (or instead of) the payload
     * key: success=false, a non-empty error field, or a WordPress
     * REST error (code + message + data.status >= 400). An error
     * response that still carries a data key used to validate and
     * cache as a genuine empty result (21 Dec 2026 re-check:
     * validation was shape-only). error=null / error="" is how
     * several providers spell success and stays valid.
     */
    internal fun hasErrorEnvelope(obj: JSONObject): Boolean {
        if (obj.has("success") && !obj.optBoolean("success", true)) {
            return true
        }
        if (obj.has("error") && !obj.isNull("error")) {
            val error = obj.opt("error")
            val nonEmpty = when (error) {
                is String -> error.isNotBlank()
                is JSONObject -> error.length() > 0
                is JSONArray -> error.length() > 0
                is Boolean -> error
                else -> true
            }
            if (nonEmpty) return true
        }
        val status = obj.optJSONObject("data")?.optInt("status", 0) ?: 0
        return status >= 400 && obj.has("code") && obj.has("message")
    }

    /** JSON object carrying at least one of [anyKeys] (any value). */
    fun isJsonObject(raw: String, vararg anyKeys: String): Boolean {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (hasErrorEnvelope(obj)) return false
        if (anyKeys.isEmpty()) return true
        return anyKeys.any { obj.has(it) && !obj.isNull(it) }
    }

    /** JSON array payload (empty array is a genuine no-results). */
    fun isJsonArray(raw: String): Boolean =
        runCatching { JSONArray(raw) }.isSuccess

    /** JSON object where at least one of [anyKeys] holds an array. */
    fun isJsonArrayField(raw: String, vararg anyKeys: String): Boolean {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (hasErrorEnvelope(obj)) return false
        return anyKeys.any { key ->
            val arr = obj.optJSONArray(key)
            // An array of nothing but nulls is a broken payload,
            // not a genuine result list; [] stays valid.
            arr != null &&
                (arr.length() == 0 ||
                    (0 until arr.length()).any { !arr.isNull(it) })
        }
    }

    /** JSON object where at least one of [anyKeys] holds an object. */
    fun isJsonObjectField(raw: String, vararg anyKeys: String): Boolean {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (hasErrorEnvelope(obj)) return false
        // An empty payload object carries no detail/episodes;
        // caching it locks the empty state in for the TTL.
        return anyKeys.any {
            val field = obj.optJSONObject(it)
            field != null && field.length() > 0
        }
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
        if (lower.startsWith("<!doctype") || lower.startsWith("<html")) {
            return false
        }
        // A JSON error envelope is not chapter/translation text,
        // however long its message is.
        if (trimmed.startsWith("{")) {
            val obj = runCatching { JSONObject(trimmed) }.getOrNull()
            if (obj != null && hasErrorEnvelope(obj)) return false
        }
        return true
    }
}
