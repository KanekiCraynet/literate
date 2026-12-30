package com.literate.novel.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import com.literate.novel.core.AppLog

object LiterateCache {
    private val INITIAL_RAM_BYTES: Int = (Runtime.getRuntime().maxMemory() / 8L)
        .toInt()
        .coerceIn(10 * 1024 * 1024, 64 * 1024 * 1024)
    private const val MAX_DISK_IMAGE_BYTES = 150L * 1024 * 1024
    internal const val API_TTL_MS = 24L * 60 * 60 * 1000

    /**
     * Hard age bound for the stale-if-error fallback: a validated
     * entry may be served past its TTL when the fetch fails, but
     * not forever. Without a bound, a provider that died (or a
     * work that was removed) kept serving its last response
     * indefinitely and the failure never surfaced (21 Dec 2026
     * re-check). Seven days covers a long offline stretch; past
     * it the entry is evicted and the fetch error is the answer.
     */
    internal const val MAX_STALE_MS = 7L * 24 * 60 * 60 * 1000

    /**
     * Completed translations (tr_id_* keys) are not provider
     * responses: they are bound to the exact source text by hash,
     * never go stale in content, and re-translating costs network
     * or ML Kit time. They keep a bound (a year) so the cache
     * still cannot grow forever, instead of expiring with the
     * provider stale window.
     */
    internal const val MAX_STALE_TRANSLATION_MS =
        365L * 24 * 60 * 60 * 1000

    internal fun maxStaleMsFor(cacheKey: String): Long =
        if (cacheKey.startsWith("tr_id_")) {
            MAX_STALE_TRANSLATION_MS
        } else {
            MAX_STALE_MS
        }

    /**
     * Detail payloads (chapter lists) refresh on the detail TTL,
     * not the 24h catalog TTL: ComicRepository re-checks detail
     * after 6h, but the provider cache underneath used to serve
     * the same 24h-old response, so new chapters stayed hidden
     * for up to a day (21 Dec 2026 re-check). Every provider
     * detail cache key carries "_detail_" by convention
     * (keiyoushi_komiku_detail_*, shinigami_detail_*,
     * sanka_*_detail_*, mangapill_detail_*, ...), so the TTL
     * class is decided in this one place instead of plumbing a
     * parameter through every source in the registry.
     */
    internal const val DETAIL_API_TTL_MS = 6L * 60 * 60 * 1000

    // Chapter-list payloads that do not carry "_detail_" in
    // their key: they hold the same chapter list the detail
    // refresh is trying to freshen, so they share its TTL.
    private val CHAPTER_LIST_KEY_PREFIXES = listOf(
        "shinigami_ch_",
        "kiryuu_chapters_",
        "keiyoushi_webtoons_eps_",
        "keiyoushi_wc_chapters_",
        "sakura_chapters_",
        "nf_chapters_",
        // Syosetsu/RanahNovel chapter lists were on the 24h
        // catalog TTL, not the 6h detail TTL (audit 23 Dec).
        "syo_ch_",
        "rn_chapters_"
    )

    internal fun apiTtlMsFor(cacheKey: String): Long =
        if ("_detail_" in cacheKey ||
            CHAPTER_LIST_KEY_PREFIXES.any { cacheKey.startsWith(it) }
        ) {
            DETAIL_API_TTL_MS
        } else {
            API_TTL_MS
        }

    /**
     * Serve decision for one API cache entry of age [ageMs]:
     * fresh within [ttlMs], stale only when [allowExpired] and
     * within [MAX_STALE_MS]. A negative age (clock moved back)
     * counts as fresh rather than evicting everything.
     */
    internal fun apiCacheServable(
        ageMs: Long,
        allowExpired: Boolean,
        ttlMs: Long = API_TTL_MS,
        maxStaleMs: Long = MAX_STALE_MS
    ): Boolean = when {
        ageMs <= ttlMs -> true
        !allowExpired -> false
        else -> ageMs <= maxStaleMs
    }

    @Volatile
    var isLowRamDeviceTier: Boolean = false
        private set

    private val cacheScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    private val diskWriteCounter = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Set by a gate-lock purge, cleared when the gate unlocks.
     * Requests from the adult session can finish after the purge
     * deleted the cache; without this their responses/covers
     * would write adult entries straight back for the next
     * session. Non-adult writes are unaffected.
     */
    @Volatile
    private var adultWritesBlocked = false

    /** Bumped by every purge; queued disk writes from before it abort. */
    private val purgeGeneration =
        java.util.concurrent.atomic.AtomicInteger(0)

    internal fun isAdultApiCacheKey(cacheKey: String): Boolean =
        cacheKey.startsWith("nhentai_") ||
            cacheKey.startsWith("sanka_mangasusuku_")

    internal fun isAdultImageKey(key: String): Boolean =
        key.contains("nhentai.net") || key.contains("mangasusuku")

    private fun adultWriteBlocked(isAdult: Boolean): Boolean {
        if (!isAdult || !adultWritesBlocked) return false
        // A minor who turns 18 while the process stays alive
        // unlocks by date alone, with no transition call: the
        // live gate state wins over the stale block flag.
        if (AgeGate.isAdult()) {
            adultWritesBlocked = false
            return false
        }
        return true
    }

    /** Gate unlocked again: adult cache writes may resume. */
    fun onGateUnlocked() {
        adultWritesBlocked = false
    }

    private var appContext: Context? = null
    private var rootDir: File? = null
    private var imagesDir: File? = null
    private var apiDir: File? = null
    private var coverMapFile: File? = null

    private val ramImages = object : LruCache<String, Bitmap>(INITIAL_RAM_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val coverUrlMap = ConcurrentHashMap<String, String>()
    private val bundledCoverNames = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    @Volatile
    private var assetsScanned = false

    fun init(context: Context) {
        if (rootDir != null) return
        val appCtx = context.applicationContext
        appContext = appCtx

        try {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val memInfo = android.app.ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            val totalRam = memInfo.totalMem
            val lowRam = (am?.isLowRamDevice == true) || (totalRam in 1L..2_700_000_000L)
            isLowRamDeviceTier = lowRam
            val maxHeap = Runtime.getRuntime().maxMemory()
            val targetRamBytes = if (lowRam) {
                (maxHeap / 10L).toInt().coerceIn(10 * 1024 * 1024, 20 * 1024 * 1024)
            } else {
                (maxHeap / 5L).toInt().coerceIn(32 * 1024 * 1024, 96 * 1024 * 1024)
            }
            ramImages.resize(targetRamBytes)
        } catch (e: Exception) {
            AppLog.swallowed("LiterateCache", e)
        }

        val base = File(appCtx.cacheDir, "literate_cache")
        val img = File(base, "images")
        val api = File(base, "api")
        rootDir = base
        imagesDir = img
        apiDir = api
        coverMapFile = File(base, "cover_urls.json")

        cacheScope.launch {
            img.mkdirs()
            api.mkdirs()
            try {
                appCtx.assets.list("covers")?.forEach { name ->
                    bundledCoverNames.add(name)
                }
            } catch (e: Exception) {
                AppLog.swallowed("LiterateCache", e)
            } finally {
                assetsScanned = true
            }
            loadCoverUrlMapFromDisk()
        }
    }

    fun isSafeLocalMediaFile(file: File): Boolean {
        val ctx = appContext ?: return false
        return try {
            val canon = file.canonicalPath
            val safeFiles = ctx.filesDir.canonicalPath + File.separator
            val safeCache = ctx.cacheDir.canonicalPath + File.separator
            canon.startsWith(safeFiles) || canon.startsWith(safeCache)
        } catch (e: Exception) {
            AppLog.swallowed("LiterateCache", e)
            false
        }
    }

    fun hasAsset(assetPath: String): Boolean {
        if (assetPath.startsWith("covers/") && assetsScanned) {
            return bundledCoverNames.contains(assetPath.removePrefix("covers/"))
        }
        val ctx = appContext ?: return false
        return try {
            ctx.assets.open(assetPath).close()
            true
        } catch (e: Exception) {
            AppLog.swallowed("LiterateCache", e)
            false
        }
    }

    fun getBitmapFromAssets(assetPath: String): Bitmap? {
        val key = "asset://$assetPath"
        ramImages.get(key)?.let { return it }
        val ctx = appContext ?: return null
        return try {
            ctx.assets.open(assetPath).use { stream ->
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeStream(stream, null, opts)?.also {
                    ramImages.put(key, it)
                }
            }
        } catch (e: Exception) {
            AppLog.swallowed("LiterateCache", e)
            null
        }
    }

    fun readAssetText(assetPath: String): String? {
        val ctx = appContext ?: return null
        return try {
            ctx.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            AppLog.swallowed("LiterateCache", e)
            null
        }
    }

    private fun md5(key: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(key.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Collision-resistant key material (hashCode() keys collide). */
    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * Write via a sibling temp file + rename so a crash or full disk
     * mid-write never leaves a truncated file where a good copy (or a
     * cache entry later served as valid) used to be.
     */
    fun writeFileAtomically(file: File, bytes: ByteArray): Boolean = try {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp-${System.nanoTime()}")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (tmp.renameTo(file)) true else {
                // Some filesystems refuse rename over an existing file.
                if (file.exists() && !file.delete()) false
                else tmp.renameTo(file)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    } catch (e: Exception) {
        AppLog.swallowed("LiterateCache", e)
        false
    }

    fun writeTextAtomically(file: File, text: String): Boolean =
        writeFileAtomically(file, text.toByteArray(Charsets.UTF_8))

    fun getBitmapFromRam(key: String): Bitmap? =
        // Read side of the gate-lock purge: deletion is async,
        // so adult entries must stop being served the moment the
        // purge starts, not when the files happen to be gone.
        if (adultWriteBlocked(isAdultImageKey(key))) null
        else ramImages.get(key)

    @Suppress("DEPRECATION")
    fun trimMemory(level: Int) {
        when {
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                ramImages.evictAll()
            }
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                ramImages.trimToSize(ramImages.maxSize() / 2)
            }
        }
    }

    fun getBitmapFromDisk(key: String, cacheInRam: Boolean = true): Bitmap? {
        if (adultWriteBlocked(isAdultImageKey(key))) return null
        if (cacheInRam) ramImages.get(key)?.let { return it }
        // Transfer, not copy: caller re-keys it in RAM once.
        else ramImages.remove(key)?.let { return it }
        val dir = imagesDir ?: return null
        val file = File(dir, "${md5(key)}.jpg")
        if (!file.exists()) return null
        return try {
            file.setLastModified(System.currentTimeMillis())
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, opts)
            if (decoded == null) {
                // Poisoned/truncated entry: evict so the network path
                // can refill it instead of failing on disk forever.
                runCatching { file.delete() }
                null
            } else decoded.also { if (cacheInRam) ramImages.put(key, it) }
        } catch (e: Exception) {
            AppLog.swallowed("LiterateCache", e)
            null
        }
    }

    fun putRamOnly(key: String, bitmap: Bitmap) {
        if (adultWriteBlocked(isAdultImageKey(key))) return
        ramImages.put(key, bitmap)
    }

    fun putBitmap(key: String, bitmap: Bitmap) {
        if (adultWriteBlocked(isAdultImageKey(key))) return
        ramImages.put(key, bitmap)
        putBitmapDiskOnly(key, bitmap)
    }

    /** Disk persistence without a second RAM entry for the same bitmap. */
    fun putBitmapDiskOnly(key: String, bitmap: Bitmap) {
        if (adultWriteBlocked(isAdultImageKey(key))) return
        val dir = imagesDir ?: return
        val generation = purgeGeneration.get()
        cacheScope.launch {
            // Queued before a gate-lock purge: the file must not
            // reappear after the purge deleted the cache. Covers
            // adult covers whose host is not recognizable as such.
            if (generation != purgeGeneration.get()) return@launch
            try {
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, "${md5(key)}.jpg")
                if (!file.exists() || file.length() == 0L) {
                    val tmp = File(dir, "${file.name}.tmp-${System.nanoTime()}")
                    try {
                        FileOutputStream(tmp).use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        }
                        if (tmp.length() > 0 && !tmp.renameTo(file)) tmp.delete()
                    } finally {
                        if (tmp.exists()) tmp.delete()
                    }
                    if (diskWriteCounter.incrementAndGet() % 40 == 0) {
                        trimImageDiskCacheIfNeeded(dir)
                    }
                }
            } catch (e: Exception) {
                AppLog.swallowed("LiterateCache", e)
            }
        }
    }

    private fun trimImageDiskCacheIfNeeded(dir: File) {
        val files = dir.listFiles() ?: return
        var totalSize = files.sumOf { it.length() }
        if (totalSize <= MAX_DISK_IMAGE_BYTES) return
        val sorted = files.sortedBy { it.lastModified() }
        for (f in sorted) {
            if (totalSize <= MAX_DISK_IMAGE_BYTES * 80 / 100) break
            val len = f.length()
            if (f.delete()) {
                totalSize -= len
            }
        }
    }

    fun getCachedCoverUrl(titleKey: String): String? =
        coverUrlMap[titleKey]?.takeIf {
            it.isNotBlank() && !adultWriteBlocked(isAdultImageKey(it))
        }

    fun putCachedCoverUrl(titleKey: String, url: String) {
        if (url.isBlank()) return
        if (adultWriteBlocked(isAdultImageKey(url))) return
        coverUrlMap[titleKey] = url
        saveCoverUrlMapToDisk()
    }

    private fun loadCoverUrlMapFromDisk() {
        val file = coverMapFile ?: return
        if (!file.exists()) return
        try {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = json.optString(k, "")
                if (v.isNotBlank()) {
                    coverUrlMap[k] = v
                }
            }
        } catch (e: Exception) {
            AppLog.swallowed("LiterateCache", e)
        }
    }

    @Synchronized
    private fun saveCoverUrlMapToDisk() {
        val file = coverMapFile ?: return
        try {
            val json = JSONObject()
            for ((k, v) in coverUrlMap) {
                json.put(k, v)
            }
            writeTextAtomically(file, json.toString())
        } catch (e: Exception) {
            AppLog.swallowed("LiterateCache", e)
        }
    }

    fun getCachedApiResponse(cacheKey: String, allowExpired: Boolean = false): String? {
        // Adult entries stop being served as soon as a gate-lock
        // purge starts; the async file deletion catching up must
        // not be a window where a locked session reads them.
        if (adultWriteBlocked(isAdultApiCacheKey(cacheKey))) return null
        val dir = apiDir ?: return null
        val file = File(dir, "${md5(cacheKey)}.json")
        if (!file.exists()) return null
        val age = System.currentTimeMillis() - file.lastModified()
        if (!apiCacheServable(
                age, allowExpired,
                ttlMs = apiTtlMsFor(cacheKey),
                maxStaleMs = maxStaleMsFor(cacheKey)
            )
        ) {
            // Past the stale bound the entry is dead weight that
            // would shadow every future fetch failure; evict it.
            if (age > maxStaleMsFor(cacheKey)) {
                runCatching { file.delete() }
            }
            return null
        }
        return try {
            file.readText(Charsets.UTF_8)
        } catch (e: Exception) {
            AppLog.swallowed("LiterateCache", e)
            null
        }
    }

    fun putCachedApiResponse(cacheKey: String, jsonText: String) {
        if (adultWriteBlocked(isAdultApiCacheKey(cacheKey))) return
        val dir = apiDir ?: return
        writeTextAtomically(File(dir, "${md5(cacheKey)}.json"), jsonText)
    }

    fun removeCachedApiResponse(cacheKey: String) {
        val dir = apiDir ?: return
        runCatching { File(dir, "${md5(cacheKey)}.json").delete() }
    }

    /**
     * Cache read that only serves entries passing [validate]. A
     * poisoned entry (error page, truncated JSON, wrong work) is
     * deleted instead of being served forever via allowExpired.
     */
    fun getValidatedApiResponse(
        cacheKey: String,
        allowExpired: Boolean = false,
        validate: (String) -> Boolean
    ): String? {
        val raw = getCachedApiResponse(cacheKey, allowExpired) ?: return null
        if (runCatching { validate(raw) }.getOrDefault(false)) return raw
        removeCachedApiResponse(cacheKey)
        return null
    }

    /** Store only responses that parse as the expected payload. */
    fun putValidatedApiResponse(
        cacheKey: String,
        jsonText: String,
        validate: (String) -> Boolean
    ): Boolean {
        if (!runCatching { validate(jsonText) }.getOrDefault(false)) return false
        putCachedApiResponse(cacheKey, jsonText)
        return true
    }

    /**
     * Fresh-validated -> fetch -> store-if-valid -> stale-validated.
     * The one cache pattern provider APIs should use: an unparseable
     * response is never written, and a poisoned entry is evicted on
     * read instead of shadowing the network forever.
     */
    fun cachedApiResponse(
        cacheKey: String,
        validate: (String) -> Boolean,
        fetch: () -> String?
    ): String? =
        getValidatedApiResponse(cacheKey, allowExpired = false, validate)
            ?: fetch()?.also { putValidatedApiResponse(cacheKey, it, validate) }
                ?.takeIf { runCatching { validate(it) }.getOrDefault(false) }
            ?: getValidatedApiResponse(cacheKey, allowExpired = true, validate)

    /** Suspend-fetch variant of [cachedApiResponse] (same contract). */
    suspend fun cachedApiResponseSuspend(
        cacheKey: String,
        validate: (String) -> Boolean,
        fetch: suspend () -> String?
    ): String? =
        getValidatedApiResponse(cacheKey, allowExpired = false, validate)
            ?: fetch()?.also { putValidatedApiResponse(cacheKey, it, validate) }
                ?.takeIf { runCatching { validate(it) }.getOrDefault(false) }
            ?: getValidatedApiResponse(cacheKey, allowExpired = true, validate)

    fun getTotalDiskCacheBytes(): Long {
        val dir = rootDir ?: return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun getFormattedCacheSize(): String {
        val bytes = getTotalDiskCacheBytes()
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
            else -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
        }
    }

    /**
     * Logout / gate lock purge. Image and API cache files are
     * named by hash of their URL/key, so adult entries cannot be
     * told apart from the rest on disk; the whole disposable
     * cache goes instead of leaving adult covers/responses
     * behind for the next account. Downloads are user data and
     * are NOT touched here (adult downloads are access-locked
     * in DownloadManager while the gate is locked).
     */
    fun purgeForGateLock() {
        // Block first, delete second: a write landing between
        // the two would survive the delete.
        adultWritesBlocked = true
        purgeGeneration.incrementAndGet()
        cacheScope.launch { clearAll() }
    }

    /** Synchronous variant for tests. */
    internal fun purgeForGateLockNow() {
        adultWritesBlocked = true
        purgeGeneration.incrementAndGet()
        clearAll()
    }

    /**
     * Test seam: when set, clearAll runs this before deleting
     * anything, so a test can hold the async purge open and
     * prove adult reads are blocked while files still exist.
     * Always null in production.
     */
    @Volatile
    internal var clearAllBarrierForTest: (() -> Unit)? = null

    fun clearAll() {
        clearAllBarrierForTest?.invoke()
        ramImages.evictAll()
        coverUrlMap.clear()
        try {
            imagesDir?.listFiles()?.forEach { it.delete() }
            apiDir?.listFiles()?.forEach { it.delete() }
            coverMapFile?.delete()
        } catch (e: Exception) {
            AppLog.swallowed("LiterateCache", e)
        }
    }
}

