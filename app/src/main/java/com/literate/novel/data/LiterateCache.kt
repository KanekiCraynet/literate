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

/**
 * 2-Layer Cache System (RAM LRU + Persistent Disk Cache up to 150 MB)
 * - Images: RAM LruCache (24 MB) + Disk JPEG cache (up to 150 MB, auto-evicts oldest)
 * - API JSON (SakuraNovel catalog, search, chapters): Disk cache with 24h TTL + offline fallback
 * - Cover URL map (SakuraNovel title -> HD cover URL): Persisted JSON map on disk
 */
object LiterateCache {
    private val INITIAL_RAM_BYTES: Int = (Runtime.getRuntime().maxMemory() / 8L)
        .toInt()
        .coerceIn(10 * 1024 * 1024, 64 * 1024 * 1024)
    private const val MAX_DISK_IMAGE_BYTES = 150L * 1024 * 1024 // 150 MB Disk image cache
    private const val API_TTL_MS = 24L * 60 * 60 * 1000         // 24 hours

    @Volatile
    var isLowRamDeviceTier: Boolean = false
        private set

    private val cacheScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    private val diskWriteCounter = java.util.concurrent.atomic.AtomicInteger(0)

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

        // Hardware-adaptive RAM cache sizing: ultra-light on 2GB RAM, ultra-spacious on 4GB-16GB+ RAM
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
        } catch (_: Exception) {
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
            } catch (_: Exception) {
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
        } catch (_: Exception) {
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
        } catch (_: Exception) {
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
        } catch (_: Exception) {
            null
        }
    }

    fun readAssetText(assetPath: String): String? {
        val ctx = appContext ?: return null
        return try {
            ctx.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }

    private fun md5(key: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(key.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    // --- 1. Image RAM + Disk Cache ---

    fun getBitmapFromRam(key: String): Bitmap? = ramImages.get(key)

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

    fun getBitmapFromDisk(key: String): Bitmap? {
        ramImages.get(key)?.let { return it }
        val dir = imagesDir ?: return null
        val file = File(dir, "${md5(key)}.jpg")
        if (!file.exists()) return null
        return try {
            file.setLastModified(System.currentTimeMillis())
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)?.also {
                ramImages.put(key, it)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun putRamOnly(key: String, bitmap: Bitmap) {
        ramImages.put(key, bitmap)
    }

    fun putBitmap(key: String, bitmap: Bitmap) {
        ramImages.put(key, bitmap)
        val dir = imagesDir ?: return
        cacheScope.launch {
            try {
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, "${md5(key)}.jpg")
                if (!file.exists() || file.length() == 0L) {
                    FileOutputStream(file).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                    }
                    if (diskWriteCounter.incrementAndGet() % 40 == 0) {
                        trimImageDiskCacheIfNeeded(dir)
                    }
                }
            } catch (_: Exception) {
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

    // --- 2. Cover URL Map Persistent Cache ---

    fun getCachedCoverUrl(titleKey: String): String? =
        coverUrlMap[titleKey]?.takeIf { it.isNotBlank() }

    fun putCachedCoverUrl(titleKey: String, url: String) {
        if (url.isBlank()) return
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
        } catch (_: Exception) {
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
            file.writeText(json.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    // --- 3. API Response Disk Cache (with TTL + Offline Fallback) ---

    fun getCachedApiResponse(cacheKey: String, allowExpired: Boolean = false): String? {
        val dir = apiDir ?: return null
        val file = File(dir, "${md5(cacheKey)}.json")
        if (!file.exists()) return null
        val age = System.currentTimeMillis() - file.lastModified()
        if (!allowExpired && age > API_TTL_MS) return null
        return try {
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun putCachedApiResponse(cacheKey: String, jsonText: String) {
        val dir = apiDir ?: return
        try {
            val file = File(dir, "${md5(cacheKey)}.json")
            file.writeText(jsonText, Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    // --- 4. Cache Stats & Clear ---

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

    fun clearAll() {
        ramImages.evictAll()
        coverUrlMap.clear()
        try {
            imagesDir?.listFiles()?.forEach { it.delete() }
            apiDir?.listFiles()?.forEach { it.delete() }
            coverMapFile?.delete()
        } catch (_: Exception) {
        }
    }
}

