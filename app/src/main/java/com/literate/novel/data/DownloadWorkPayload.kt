package com.literate.novel.data

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Chapter download parameters that must NOT ride in WorkManager
 * input Data: Data is capped at 10 KB serialized and building it
 * with a long title/path/URL throws, crashing the enqueue. The
 * work input carries only the small work key; the payload lives
 * in a file under filesDir, keyed by the hash of that key, and
 * survives process death/reboot like the work request itself.
 * Deleted by the worker on terminal outcome; a cancelled work
 * leaves its file for the next enqueue of the same key to
 * overwrite, and [pruneStale] bounds orphans.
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

    private fun fileFor(context: Context, workKey: String): File =
        File(dir(context), "${LiterateCache.sha256Hex(workKey)}.json")

    fun write(
        context: Context,
        workKey: String,
        payload: DownloadWorkPayload
    ): Boolean {
        val json = JSONObject()
            .put("kind", payload.kind)
            .put("id", payload.id)
            .put("title", payload.title)
            .put("number", payload.number)
            .put("postId", payload.postId ?: JSONObject.NULL)
            .put("externalUrl", payload.externalUrl ?: JSONObject.NULL)
            .put("path", payload.path)
        return LiterateCache.writeTextAtomically(
            fileFor(context, workKey), json.toString()
        )
    }

    fun read(context: Context, workKey: String): DownloadWorkPayload? {
        val file = fileFor(context, workKey)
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

    fun delete(context: Context, workKey: String) {
        runCatching { fileFor(context, workKey).delete() }
    }

    /** Orphans from cancelled work must not accumulate forever. */
    fun pruneStale(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            dir(context).listFiles()?.forEach { file ->
                if (file.isFile && nowMs - file.lastModified() > STALE_MS) {
                    file.delete()
                }
            }
        }
    }
}
