package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import com.literate.novel.core.AppLog

/**
 * Profile avatar/banner media sync extracted verbatim from
 * [SupabaseSync]: upload, image compression and download-to-local.
 * Failed-write registration and sync error tracking stay with
 * SupabaseSync and are shared through the callbacks below, so
 * retry and error-key behavior is unchanged.
 */
internal class ProfileMediaSync(
    private val baseUrl: String,
    private val anonKey: String,
    private val scope: CoroutineScope,
    private val httpClient: SupabaseHttpClient,
    private val failedWrites: FailedWriteRetries,
    private val hasSessionProvider: () -> Boolean,
    private val currentAccessToken: () -> String,
    private val currentUserId: () -> String,
    private val recordResult: (String, Int, String, String, Long?) -> Boolean,
    private val recordException: (String, Exception, String, Long?) -> Unit
) {
    private val hasSession: Boolean get() = hasSessionProvider()

    private fun requestJson(
        method: String,
        url: String,
        bearer: String? = null,
        prefer: String? = null,
        body: String? = null
    ): Pair<Int, String> = httpClient.requestJson(method, url, bearer, prefer, body)

    private fun recordSyncResult(
        op: String,
        code: Int,
        body: String,
        key: String = op,
        generation: Long? = null
    ): Boolean = recordResult(op, code, body, key, generation)

    private fun recordSyncException(
        op: String,
        e: Exception,
        key: String = op,
        generation: Long? = null
    ) = recordException(op, e, key, generation)

    fun pushProfileMedia(isAvatar: Boolean, localPath: String) {
        if (!hasSession) return
        val op = profileMediaSyncOp(isAvatar)
        val generation = failedWrites.register(op) {
            pushProfileMedia(isAvatar, localPath)
        }
        scope.launch {
            try {
                val uid = currentUserId()
                val token = currentAccessToken()
                if (uid.isBlank() || token.isBlank()) return@launch
                val column = if (isAvatar) "avatar_url" else "banner_url"
                var finalUrl = ""
                if (localPath.isNotBlank()) {
                    val file = java.io.File(localPath)
                    if (file.exists()) {
                        val isPng = localPath.endsWith(".png", ignoreCase = true)
                        val ext = if (isPng) "png" else "jpg"
                        val contentType = if (isPng) "image/png" else "image/jpeg"
                        val objectPath = "$uid/${if (isAvatar) "avatar" else "banner"}.$ext"
                        // Bound the upload: an oversized local file skips the
                        // raw upload (uCode 0) and falls through to the
                        // compressed data-URL fallback below.
                        val bytes = if (file.length() > MAX_RESPONSE_BYTES) null else file.readBytes()
                        val (uCode, uBody) = if (bytes != null) {
                            uploadBinary(
                                url = "$baseUrl/storage/v1/object/profile-media/$objectPath",
                                bearer = token,
                                contentType = contentType,
                                bytes = bytes
                            )
                        } else {
                            0 to ""
                        }
                        if (uCode in 200..299) {
                            finalUrl = "$baseUrl/storage/v1/object/public/profile-media/$objectPath?t=${System.currentTimeMillis()}"
                        } else {
                            android.util.Log.e("SupabaseSync", "uploadBinary failed ($uCode); falling back to inline data URL")
                            val compressed = compressImageForCloud(file, if (isAvatar) 320 else 720)
                            if (compressed != null) {
                                val b64 = android.util.Base64.encodeToString(compressed, android.util.Base64.NO_WRAP)
                                finalUrl = "data:image/jpeg;base64,$b64"
                            } else {
                                recordSyncException(
                                    op,
                                    IllegalStateException(
                                        "Upload media gagal dan gambar tidak bisa dikompresi"
                                    ),
                                    generation = generation
                                )
                                return@launch
                            }
                        }
                    }
                }
                val patchBody = JSONObject().apply { put(column, finalUrl) }.toString()
                val (pCode, pBody) = requestJson(
                    method = "PATCH",
                    url = "$baseUrl/rest/v1/profiles?user_id=eq.$uid",
                    bearer = token,
                    body = patchBody
                )
                recordSyncResult(op, pCode, pBody, generation = generation)
            } catch (e: Exception) {
                recordSyncException(op, e, generation = generation)
            }
        }
    }

    private fun uploadBinary(
        url: String,
        bearer: String,
        contentType: String,
        bytes: ByteArray
    ): Pair<Int, String> {
        // Fixed host (the app's own Supabase project URL from BuildConfig);
        // the safe connection re-validates every redirect hop.
        val conn = SafeHttps.openSafeHttpsConnection(
            url,
            configure = { c ->
                c.requestMethod = "POST"
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.setRequestProperty("apikey", anonKey)
                c.setRequestProperty("Authorization", "Bearer $bearer")
                c.setRequestProperty("Content-Type", contentType)
                c.setRequestProperty("x-upsert", "true")
                c.doOutput = true
            },
            writeBody = { c -> c.outputStream.use { it.write(bytes) } }
        ) ?: return 0 to ""
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val resp = try { stream?.use { it.readCappedText() } ?: "" } catch (e: Exception) {
            AppLog.swallowed("ProfileMediaSync", e)
            ""
        }
        conn.disconnect()
        return code to resp
    }

    private fun compressImageForCloud(file: java.io.File, maxDim: Int): ByteArray? {
        return try {
            // Stage 1: read dimensions only — no pixel allocation. A 24 MP
            // photo decodes to ~96 MB in ARGB_8888, enough to OOM a 2 GB
            // device before the downscale below ever runs.
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null
            // Stage 2: downsample so the longest side is ~maxDim, and decode
            // in RGB_565 (JPEG has no alpha, so no quality loss for upload).
            var sample = 1
            while (maxOf(srcW, srcH) / sample > maxDim) sample *= 2
            val opts = android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }
            val raw = android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            val scale = minOf(1f, maxDim.toFloat() / maxOf(raw.width, raw.height).coerceAtLeast(1))
            val bmp = if (scale < 1f) {
                android.graphics.Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * scale).toInt().coerceAtLeast(1),
                    (raw.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else raw
            val baos = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 72, baos)
            if (bmp !== raw) bmp.recycle()
            raw.recycle()
            baos.toByteArray()
        } catch (e: Exception) {
            AppLog.swallowed("ProfileMediaSync", e)
            null
        }
    }

    fun downloadMediaToLocal(url: String, filePrefix: String): String {
        if (url.isBlank()) return ""
        val dir = GuestStorage.getAppFilesDir() ?: return ""
        return try {
            dir.listFiles()?.filter { it.name.startsWith(filePrefix) }?.forEach { it.delete() }
            val outFile = java.io.File(dir, "${filePrefix}_${System.currentTimeMillis()}.jpg")
            if (url.startsWith("data:image/")) {
                val b64 = url.substringAfter("base64,", "")
                if (b64.isBlank()) return ""
                // Bound the decode: base64 expands ~4/3, so reject anything
                // that could decode past the 10 MB cap before allocating.
                if (b64.length.toLong() > MAX_RESPONSE_BYTES * 4 / 3 + 4) return ""
                val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                if (bytes.size.toLong() > MAX_RESPONSE_BYTES) return ""
                outFile.writeBytes(bytes)
                return outFile.absolutePath
            }
            val conn = SafeHttps.openSafeHttpsConnection(url) { c ->
                c.requestMethod = "GET"
                c.connectTimeout = 10_000
                c.readTimeout = 15_000
            } ?: return ""
            val code = conn.responseCode
            if (code in 200..299) {
                val maxBytes = 10 * 1024 * 1024
                var total = 0
                conn.inputStream.use { input ->
                    outFile.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            total += n
                            if (total > maxBytes) {
                                conn.disconnect()
                                outFile.delete()
                                return ""
                            }
                            output.write(buf, 0, n)
                        }
                    }
                }
                conn.disconnect()
                outFile.absolutePath
            } else {
                conn.disconnect()
                ""
            }
        } catch (e: Exception) {
            AppLog.swallowed("ProfileMediaSync", e)
            ""
        }
    }
}
