package com.literate.novel.data

import com.literate.novel.core.network.SafeHttps
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object DownloadManager {
    private var downloadsRoot: File? = null

    val downloadedNovelChapters = mutableStateMapOf<String, Set<Int>>()
    val downloadedComicChapters = mutableStateMapOf<String, Set<String>>()
    val activeDownloads = mutableStateMapOf<String, Boolean>()

    private val dmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var appContext: Context? = null

    /** User-picked download folder (SAF tree URI), persisted. */
    fun exportTreeUri(): Uri? {
        val ctx = appContext ?: return null
        val raw = ctx.getSharedPreferences("literate_downloads", Context.MODE_PRIVATE)
            .getString("export_tree_uri", null) ?: return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun setExportTree(uri: Uri) {
        val ctx = appContext ?: return
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        ctx.getSharedPreferences("literate_downloads", Context.MODE_PRIVATE)
            .edit().putString("export_tree_uri", uri.toString()).apply()
    }

    /**
     * Copy a finished download into the user's folder so the files are
     * theirs and visible in a file manager, Mihon-style. The internal
     * copy stays as the reader's working copy. Best-effort: a revoked
     * folder grant never fails the download itself.
     */
    private fun exportToUserFolder(relativePath: String, source: File) {
        val ctx = appContext ?: return
        val tree = exportTreeUri() ?: return
        runCatching {
            val resolver = ctx.contentResolver
            var parentDocId = DocumentsContract.getTreeDocumentId(tree)
            val parts = relativePath.split('/')
            for (dir in parts.dropLast(1)) {
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
                var found: String? = null
                resolver.query(
                    childrenUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null, null, null
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        if (cursor.getString(1) == dir) { found = cursor.getString(0); break }
                    }
                }
                parentDocId = found ?: run {
                    val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentDocId)
                    val created = DocumentsContract.createDocument(
                        resolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, dir
                    ) ?: return
                    DocumentsContract.getDocumentId(created)
                }
            }
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentDocId)
            val mime = if (source.extension.equals("txt", true)) "text/plain" else "image/jpeg"
            val doc = DocumentsContract.createDocument(resolver, parentUri, mime, parts.last())
                ?: return
            resolver.openOutputStream(doc)?.use { out ->
                source.inputStream().use { it.copyTo(out) }
            }
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        if (downloadsRoot != null) return
        val root = File(context.applicationContext.filesDir, "literate_downloads")
        downloadsRoot = root
        dmScope.launch {
            root.mkdirs()
            scanExistingDownloads()
        }
    }

    private suspend fun scanExistingDownloads() {
        val root = downloadsRoot ?: return
        val foundNovels = mutableMapOf<String, Set<Int>>()
        val foundComics = mutableMapOf<String, Set<String>>()
        val novelsDir = File(root, "novels")
        if (novelsDir.exists()) {
            novelsDir.listFiles()?.filter { it.isDirectory }?.forEach { nd ->
                val nums = nd.listFiles()
                    ?.mapNotNull { f ->
                        Regex("^ch_(\\d+)\\.txt$").find(f.name)?.groupValues?.get(1)?.toIntOrNull()
                    }
                    ?.toSet()
                    .orEmpty()
                if (nums.isNotEmpty()) foundNovels[nd.name] = nums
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
                if (chIds.isNotEmpty()) foundComics[cd.name] = chIds
            }
        }
        withContext(Dispatchers.Main) {
            downloadedNovelChapters.putAll(foundNovels)
            downloadedComicChapters.putAll(foundComics)
        }
    }

    fun isNovelChapterDownloaded(novelId: String, chapterNumber: Int): Boolean =
        downloadedNovelChapters[safeKey(novelId)]?.contains(chapterNumber) == true

    fun isNovelChapterDownloading(novelId: String, chapterNumber: Int): Boolean =
        activeDownloads["novel_${safeKey(novelId)}_$chapterNumber"] == true

    fun getDownloadedNovelChapterText(novelId: String, chapterNumber: Int): String? {
        val root = downloadsRoot ?: return null
        val file = File(root, "novels/${safeKey(novelId)}/ch_$chapterNumber.txt")
        if (!file.exists()) return null
        return try {
            file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadNovelChapter(novelId: String, chapter: ChapterItem): Boolean {
        val sId = safeKey(novelId)
        val key = "novel_${sId}_${chapter.number}"
        val alreadyActive = withContext(Dispatchers.Main) {
            if (activeDownloads[key] == true) true else {
                activeDownloads[key] = true
                false
            }
        }
        if (alreadyActive) return false
        var saveStarted = false
        return try {
            val content = NovelRepository.loadChapterContent(novelId, chapter)
            if (content.isNullOrBlank()) return false
            val savedOk = withContext(Dispatchers.IO) {
                val root = downloadsRoot ?: return@withContext false
                val dir = File(root, "novels/$sId").apply { mkdirs() }
                val out = File(dir, "ch_${chapter.number}.txt")
                saveStarted = true
                out.writeText(content, Charsets.UTF_8)
                exportToUserFolder("novels/$sId/ch_${chapter.number}.txt", out)
                true
            }
            if (savedOk) {
                withContext(Dispatchers.Main) {
                    val cur = downloadedNovelChapters[sId].orEmpty()
                    downloadedNovelChapters[sId] = cur + chapter.number
                }
            }
            savedOk
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // IOException etc. must surface as a failed download (the
            // caller shows the failure message), not crash the
            // launching scope. Drop any partial file so the chapter
            // is not later scanned as downloaded.
            if (saveStarted) {
                downloadsRoot?.let { root ->
                    runCatching {
                        File(root, "novels/$sId/ch_${chapter.number}.txt").delete()
                    }
                }
                withContext(NonCancellable + Dispatchers.Main) {
                    val cur = downloadedNovelChapters[sId].orEmpty()
                    downloadedNovelChapters[sId] = cur - chapter.number
                }
            }
            false
        } finally {
            // NonCancellable: on a cancelled coroutine plain
            // withContext throws before remove runs, leaking the
            // active entry and blocking re-download all session.
            withContext(NonCancellable + Dispatchers.Main) {
                activeDownloads.remove(key)
            }
        }
    }

    fun deleteNovelChapterDownload(novelId: String, chapterNumber: Int) {
        val root = downloadsRoot ?: return
        val sId = safeKey(novelId)
        File(root, "novels/$sId/ch_$chapterNumber.txt").delete()
        val cur = downloadedNovelChapters[sId].orEmpty() - chapterNumber
        downloadedNovelChapters[sId] = cur
    }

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
        val alreadyActive = withContext(Dispatchers.Main) {
            if (activeDownloads[dlKey] == true) true else {
                activeDownloads[dlKey] = true
                false
            }
        }
        if (alreadyActive) return false
        var saveStarted = false
        return try {
            val pageUrls = KeiyoushiComicApi.fetchChapterPages(chapter.path)
            if (pageUrls.isEmpty()) return false
            val savedOk = withContext(Dispatchers.IO) {
                val root = downloadsRoot ?: return@withContext false
                saveStarted = true
                val dir = File(root, "comics/$cId/$chId").apply { mkdirs() }
                // Bind reusable page files to the exact page list they
                // came from: if this attempt's list differs from the
                // stored one (or none was stored), prior files cannot
                // be trusted by position and are fetched again.
                val sourceFile = File(dir, "source.json")
                val sourceJson = JSONArray(pageUrls).toString()
                val bound = runCatching {
                    sourceFile.readText(Charsets.UTF_8)
                }.getOrNull() == sourceJson
                if (!bound) {
                    dir.listFiles()
                        ?.filter { it.name.startsWith("page_") }
                        ?.forEach { it.delete() }
                    sourceFile.writeText(sourceJson, Charsets.UTF_8)
                }
                val fileNames = JSONArray()
                pageUrls.forEachIndexed { idx, imgUrl ->
                    if (!SafeHttps.isSafeExternalHttpsUrl(imgUrl)) return@forEachIndexed
                    val fname = "page_${idx.toString().padStart(3, '0')}.jpg"
                    val outFile = File(dir, fname)
                    if (!outFile.exists() || outFile.length() == 0L) {
                        val conn = SafeHttps.openSafeHttpsConnection(imgUrl) { c ->
                            c.connectTimeout = 9000
                            c.readTimeout = 12000
                            c.setRequestProperty("User-Agent", "Mozilla/5.0")
                            if (imgUrl.contains("shinigami")) {
                                c.setRequestProperty("Referer", "https://s1.shinigami.mx/")
                            } else if (imgUrl.contains("komiku")) {
                                c.setRequestProperty("Referer", "https://komiku.org/")
                            } else if (imgUrl.contains("pstatic.net") || imgUrl.contains("webtoons.com")) {
                                c.setRequestProperty("Referer", "https://www.webtoons.com/")
                            } else if (imgUrl.contains("weebcentral.com") || imgUrl.contains("compsci88.com") || imgUrl.contains("lastation.us")) {
                                c.setRequestProperty("Referer", "https://weebcentral.com/")
                            } else if (imgUrl.contains("komikindo") || imgUrl.contains(".lol/")) {
                                c.setRequestProperty("Referer", "https://komikindo.ch/")
                            } else if (imgUrl.contains("wurmz.net") || imgUrl.contains("klikcdn.com") || imgUrl.contains("uqni.net")) {
                                c.setRequestProperty("Referer", "https://wurmz.net/")
                            } else {
                                c.setRequestProperty("Referer", "https://mangapill.com/")
                            }
                        } ?: return@forEachIndexed
                        // Write via a temp file + rename so a failed
                        // write (e.g. storage full) never leaves a
                        // nonempty truncated page a retry would count
                        // as complete.
                        val tmpFile = File(dir, "$fname.tmp")
                        try {
                            if (conn.responseCode in 200..299) {
                                val bytes = conn.inputStream.use { it.readCappedBytes() }
                                tmpFile.writeBytes(bytes)
                                if (outFile.exists() && outFile.length() == 0L) {
                                    outFile.delete()
                                }
                                if (!tmpFile.renameTo(outFile)) tmpFile.delete()
                            }
                        } finally {
                            conn.disconnect()
                            if (tmpFile.exists()) tmpFile.delete()
                        }
                    }
                    if (outFile.exists() && outFile.length() > 0) {
                        fileNames.put(fname)
                    }
                }
                // Partial downloads are failures: only a chapter with
                // every page on disk gets a manifest (the downloaded
                // marker). Pages already fetched stay for the retry.
                if (fileNames.length() != pageUrls.size) {
                    runCatching { File(dir, "manifest.json").delete() }
                    return@withContext false
                }
                File(dir, "manifest.json").writeText(fileNames.toString(), Charsets.UTF_8)
                for (i in 0 until fileNames.length()) {
                    val fname = fileNames.optString(i)
                    exportToUserFolder("comics/$cId/$chId/$fname", File(dir, fname))
                }
                true
            }
            withContext(Dispatchers.Main) {
                val cur = downloadedComicChapters[cId].orEmpty()
                downloadedComicChapters[cId] = when {
                    savedOk -> cur + chId
                    saveStarted -> cur - chId
                    else -> cur
                }
            }
            savedOk
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // IOException etc. must surface as a failed download (the
            // caller shows the failure message), not crash the
            // launching scope, and must not leave the chapter marked
            // downloaded.
            if (saveStarted) {
                downloadsRoot?.let { root ->
                    runCatching {
                        File(root, "comics/$cId/$chId/manifest.json").delete()
                    }
                }
                withContext(NonCancellable + Dispatchers.Main) {
                    val cur = downloadedComicChapters[cId].orEmpty()
                    downloadedComicChapters[cId] = cur - chId
                }
            }
            false
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                activeDownloads.remove(dlKey)
            }
        }
    }
}
