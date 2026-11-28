package com.literate.novel.data

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Persistent on-device Download Manager for both Novel chapters (text) and Comic chapters (images).
 * Stored in app.filesDir/downloads so chapters remain readable offline even if cache is cleared.
 */
object DownloadManager {
    private var downloadsRoot: File? = null

    val downloadedNovelChapters = mutableStateMapOf<String, Set<Int>>()
    val downloadedComicChapters = mutableStateMapOf<String, Set<String>>()
    val activeDownloads = mutableStateMapOf<String, Boolean>()

    fun init(context: Context) {
        if (downloadsRoot != null) return
        val root = File(context.applicationContext.filesDir, "literate_downloads")
        root.mkdirs()
        downloadsRoot = root
        scanExistingDownloads()
    }

    private fun scanExistingDownloads() {
        val root = downloadsRoot ?: return
        val novelsDir = File(root, "novels")
        if (novelsDir.exists()) {
            novelsDir.listFiles()?.filter { it.isDirectory }?.forEach { nd ->
                val nums = nd.listFiles()
                    ?.mapNotNull { f ->
                        Regex("^ch_(\\d+)\\.txt$").find(f.name)?.groupValues?.get(1)?.toIntOrNull()
                    }
                    ?.toSet()
                    .orEmpty()
                if (nums.isNotEmpty()) downloadedNovelChapters[nd.name] = nums
            }
        }
        val comicsDir = File(root, "comics")
        if (comicsDir.exists()) {
            comicsDir.listFiles()?.filter { it.isDirectory }?.forEach { cd ->
                val chIds = cd.listFiles()
                    ?.filter { it.isDirectory && File(it, "manifest.json").exists() }
                    ?.map { it.name }
                    ?.toSet()
                    .orEmpty()
                if (chIds.isNotEmpty()) downloadedComicChapters[cd.name] = chIds
            }
        }
    }

    // --- Novel Chapter Downloads ---

    fun isNovelChapterDownloaded(novelId: String, chapterNumber: Int): Boolean =
        downloadedNovelChapters[novelId]?.contains(chapterNumber) == true

    fun isNovelChapterDownloading(novelId: String, chapterNumber: Int): Boolean =
        activeDownloads["novel_${novelId}_$chapterNumber"] == true

    fun getDownloadedNovelChapterText(novelId: String, chapterNumber: Int): String? {
        val root = downloadsRoot ?: return null
        val file = File(root, "novels/$novelId/ch_$chapterNumber.txt")
        if (!file.exists()) return null
        return try {
            file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadNovelChapter(novelId: String, chapter: ChapterItem): Boolean {
        val key = "novel_${novelId}_${chapter.number}"
        if (activeDownloads[key] == true) return false
        activeDownloads[key] = true
        return try {
            val content = NovelRepository.loadChapterContent(novelId, chapter)
            if (content.isNullOrBlank()) return false
            withContext(Dispatchers.IO) {
                val root = downloadsRoot ?: return@withContext false
                val dir = File(root, "novels/$novelId").apply { mkdirs() }
                File(dir, "ch_${chapter.number}.txt").writeText(content, Charsets.UTF_8)
                true
            }.also { ok ->
                if (ok) {
                    val cur = downloadedNovelChapters[novelId].orEmpty()
                    downloadedNovelChapters[novelId] = cur + chapter.number
                }
            }
        } finally {
            activeDownloads.remove(key)
        }
    }

    fun deleteNovelChapterDownload(novelId: String, chapterNumber: Int) {
        val root = downloadsRoot ?: return
        File(root, "novels/$novelId/ch_$chapterNumber.txt").delete()
        val cur = downloadedNovelChapters[novelId].orEmpty() - chapterNumber
        downloadedNovelChapters[novelId] = cur
    }

    // --- Comic (Manga / Manhwa / Webtoon) Chapter Downloads ---

    private fun safeKey(id: String): String = id.replace(Regex("[^a-zA-Z0-9_-]"), "_")

    fun isComicChapterDownloaded(comicId: String, chapterKey: String): Boolean =
        downloadedComicChapters[safeKey(comicId)]?.contains(safeKey(chapterKey)) == true

    fun isComicChapterDownloading(comicId: String, chapterKey: String): Boolean =
        activeDownloads["comic_${safeKey(comicId)}_${safeKey(chapterKey)}"] == true

    fun getDownloadedComicPages(comicId: String, chapterKey: String): List<String>? {
        val root = downloadsRoot ?: return null
        val dir = File(root, "comics/${safeKey(comicId)}/${safeKey(chapterKey)}")
        val manifest = File(dir, "manifest.json")
        if (!manifest.exists()) return null
        return try {
            val arr = JSONArray(manifest.readText(Charsets.UTF_8))
            val paths = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val f = File(dir, arr.optString(i))
                if (f.exists() && f.length() > 0) {
                    paths.add("file://${f.absolutePath}")
                }
            }
            paths.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadComicChapter(comicId: String, chapter: ComicChapter): Boolean {
        val cId = safeKey(comicId)
        val chId = safeKey(chapter.path)
        val dlKey = "comic_${cId}_$chId"
        if (activeDownloads[dlKey] == true) return false
        activeDownloads[dlKey] = true
        return try {
            val pageUrls = KeiyoushiComicApi.fetchChapterPages(chapter.path)
            if (pageUrls.isEmpty()) return false
            withContext(Dispatchers.IO) {
                val root = downloadsRoot ?: return@withContext false
                val dir = File(root, "comics/$cId/$chId").apply { mkdirs() }
                val fileNames = JSONArray()
                pageUrls.forEachIndexed { idx, imgUrl ->
                    val fname = "page_${idx.toString().padStart(3, '0')}.jpg"
                    val outFile = File(dir, fname)
                    if (!outFile.exists() || outFile.length() == 0L) {
                        val conn = (URL(imgUrl).openConnection() as HttpURLConnection).apply {
                            instanceFollowRedirects = true
                            connectTimeout = 9000
                            readTimeout = 12000
                            setRequestProperty("User-Agent", "Mozilla/5.0")
                            if (imgUrl.contains("komiku")) {
                                setRequestProperty("Referer", "https://komiku.org/")
                            } else if (imgUrl.contains("pstatic.net") || imgUrl.contains("webtoons.com")) {
                                setRequestProperty("Referer", "https://www.webtoons.com/")
                            } else if (imgUrl.contains("weebcentral.com") || imgUrl.contains("compsci88.com") || imgUrl.contains("lastation.us")) {
                                setRequestProperty("Referer", "https://weebcentral.com/")
                            } else if (imgUrl.contains("komikindo") || imgUrl.contains(".lol/")) {
                                setRequestProperty("Referer", "https://komikindo.ch/")
                            } else if (imgUrl.contains("wurmz.net") || imgUrl.contains("klikcdn.com") || imgUrl.contains("uqni.net")) {
                                setRequestProperty("Referer", "https://wurmz.net/")
                            } else {
                                setRequestProperty("Referer", "https://mangapill.com/")
                            }
                        }
                        try {
                            if (conn.responseCode in 200..299) {
                                val bytes = conn.inputStream.use { it.readBytes() }
                                outFile.writeBytes(bytes)
                            }
                        } finally {
                            conn.disconnect()
                        }
                    }
                    if (outFile.exists() && outFile.length() > 0) {
                        fileNames.put(fname)
                    }
                }
                if (fileNames.length() == 0) return@withContext false
                File(dir, "manifest.json").writeText(fileNames.toString(), Charsets.UTF_8)
                true
            }.also { ok ->
                if (ok) {
                    val cur = downloadedComicChapters[cId].orEmpty()
                    downloadedComicChapters[cId] = cur + chId
                }
            }
        } finally {
            activeDownloads.remove(dlKey)
        }
    }
}
