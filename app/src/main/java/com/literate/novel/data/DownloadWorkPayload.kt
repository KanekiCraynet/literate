package com.literate.novel.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Chapter download parameters that must NOT ride in WorkManager
 * input Data: Data is capped at 10 KB serialized and building it
 * with a long title/path/URL throws, crashing the enqueue. The
 * work input carries only the small work key; the payload lives
 * in a file under filesDir and survives process death/reboot
 * like the work request itself. Each request gets its own
 * payload file (id in the input Data): a re-enqueue must never
 * share a file with a finishing worker that is about to delete
 * it. Deleted by the worker on terminal outcome; [pruneStale]
 * bounds orphans from cancelled work without touching payloads
 * unfinished work still needs.
 */
internal data class DownloadWorkPayload(
    val kind: String,
    val id: String,
    val title: String,
    val number: Int,
    val postId: Int?,
    val externalUrl: String?,
    val path: String
)

internal object DownloadWorkPayloadStore {
    private const val DIR_NAME = "download_work_payloads"
    private const val STALE_MS = 7L * 24 * 60 * 60 * 1000

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME)

    /** Payload ids are generated UUIDs; anything else is rejected
     *  so a crafted id cannot traverse out of the payload dir. */
    internal fun isValidPayloadId(payloadId: String): Boolean =
        Regex(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-" +
                "[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
        ).matches(payloadId)

    private fun fileFor(context: Context, payloadId: String): File? =
        if (isValidPayloadId(payloadId)) {
            File(dir(context), "$payloadId.json")
        } else {
            null
        }

    fun write(
        context: Context,
        payloadId: String,
        payload: DownloadWorkPayload
    ): Boolean {
        val file = fileFor(context, payloadId) ?: return false
        val json = JSONObject()
            .put("kind", payload.kind)
            .put("id", payload.id)
            .put("title", payload.title)
            .put("number", payload.number)
            .put("postId", payload.postId ?: JSONObject.NULL)
            .put("externalUrl", payload.externalUrl ?: JSONObject.NULL)
            .put("path", payload.path)
        return LiterateCache.writeTextAtomically(file, json.toString())
    }

    fun read(context: Context, payloadId: String): DownloadWorkPayload? {
        val file = fileFor(context, payloadId) ?: return null
        if (!file.isFile) return null
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            DownloadWorkPayload(
                kind = json.optString("kind"),
                id = json.optString("id"),
                title = json.optString("title"),
                number = json.optInt("number", 0),
                postId = if (json.isNull("postId")) null
                else json.optInt("postId", -1).takeIf { it >= 0 },
                externalUrl = if (json.isNull("externalUrl")) null
                else json.optString("externalUrl").takeIf { it.isNotBlank() },
                path = json.optString("path")
            )
        }.getOrNull()
    }

    fun delete(context: Context, payloadId: String) {
        runCatching { fileFor(context, payloadId)?.delete() }
    }

    /**
     * Orphans from cancelled work must not accumulate forever,
     * but a payload unfinished work still needs is never pruned
     * by age alone: a chapter queued offline past the stale
     * window must still download when the network returns.
     */
    fun pruneStale(
        context: Context,
        keepPayloadIds: Set<String>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        runCatching {
            dir(context).listFiles()?.forEach { file ->
                val payloadId = file.name.removeSuffix(".json")
                if (file.isFile &&
                    payloadId !in keepPayloadIds &&
                    nowMs - file.lastModified() > STALE_MS
                ) {
                    file.delete()
                }
            }
        }
    }
}
