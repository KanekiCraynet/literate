package com.literate.novel.data.translate

import android.content.Context
import android.os.Build
import com.literate.novel.core.network.SafeHttps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import com.literate.novel.core.AppLog

/**
 * Optional on-device model lifecycle: resumable download, SAF import,
 * exact size + SHA-256 verification, delete. The model is never bundled
 * and no Hugging Face token exists in the client. The pinned public
 * mirror below is byte-identical to the official gated file; trust comes
 * from the pinned SHA-256, not from the mirror. Commercial registration
 * VNCL-MT-000025 covers redistribution, and the verbatim license, Gemma
 * Terms, and NOTICE ship in the APK legal notices.
 */
object VoxNexusModelManager {
    const val MODEL_FILE_NAME = "VoxNexus-MT-0.6B-Q4_0.gguf"
    const val MODEL_BYTES = 362_850_848L
    const val MODEL_SHA256 =
        "8e5bb02399d158d5d4ddf0f9a705115b60d8c2af4f301de43d2bcea7e2b9cd97"
    private const val MODEL_URL =
        "https://huggingface.co/kaptionai/VoxNexus-MT-0.6B-GGUF/resolve/" +
            "bc4101ae0ce43ad1a9e81a558ff38adf07cc1a82/$MODEL_FILE_NAME"
    private val ALLOWED_HOSTS = setOf("huggingface.co", "*.cdn.hf.co")

    enum class Phase { NOT_INSTALLED, PARTIAL, DOWNLOADING, IMPORTING, VERIFYING, INSTALLED, ERROR }

    data class State(
        val phase: Phase = Phase.NOT_INSTALLED,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = MODEL_BYTES,
        val error: String? = null,
        val supported: Boolean = Build.VERSION.SDK_INT >= 28,
    ) {
        val installed: Boolean get() = phase == Phase.INSTALLED
        val busy: Boolean
            get() = phase == Phase.DOWNLOADING || phase == Phase.IMPORTING ||
                phase == Phase.VERIFYING
        val progress: Float
            get() = if (totalBytes <= 0) 0f else
                (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val operationMutex = Mutex()
    @Volatile private var modelFile: File? = null
    @Volatile private var partialFile: File? = null
    @Volatile private var markerFile: File? = null
    private fun importTempFile(): File? =
        partialFile?.let { File(it.parentFile, "$MODEL_FILE_NAME.import.part") }
    private var job: Job? = null
    @Volatile private var probeJob: Job? = null
    @Volatile private var activeConnection: java.net.HttpURLConnection? = null

    fun init(context: Context) {
        if (modelFile != null) return
        val dir = File(context.applicationContext.filesDir, "models")
        modelFile = File(dir, MODEL_FILE_NAME)
        partialFile = File(dir, "$MODEL_FILE_NAME.part")
        markerFile = File(dir, "$MODEL_FILE_NAME.verified")
        // Startup: directory creation, stale-temp deletion and the
        // installed-state probe (file stats + marker read) are
        // disk work the first frame does not need; state lands in
        // the StateFlow when the probe finishes.
        probeJob = scope.launch {
            // Same mutex as download/import: an import started
            // before the probe finishes must not have its
            // .import.part deleted or its busy state overwritten.
            operationMutex.withLock {
                dir.mkdirs()
                importTempFile()?.delete() // stale import temp from a killed process
                refresh()
            }
        }
    }

    /**
     * Wait for the startup probe before judging the model
     * missing: a translation requested in the first moments
     * after launch must not read "not installed" while the
     * probe is still checking the disk. No-op once probed or
     * when init never ran.
     */
    suspend fun awaitProbe() {
        probeJob?.join()
    }

    fun installedModel(): File? = modelFile?.takeIf {
        _state.value.installed && it.isFile && it.length() == MODEL_BYTES
    }

    fun refresh() {
        val model = modelFile ?: return
        val partial = partialFile
        _state.value = when {
            model.isFile && model.length() == MODEL_BYTES && markerMatches(model) ->
                State(Phase.INSTALLED, MODEL_BYTES)
            partial != null && partial.isFile && partial.length() in 1 until MODEL_BYTES ->
                State(Phase.PARTIAL, partial.length())
            else -> State(Phase.NOT_INSTALLED)
        }
    }

    fun startDownload() {
        if (job?.isActive == true || _state.value.installed) return
        job = scope.launch {
            operationMutex.withLock {
                try {
                    download()
                } catch (ce: CancellationException) {
                    refresh()
                    throw ce
                } catch (e: Exception) {
                    fail(e.message ?: "Unduhan model gagal")
                }
            }
        }
    }

    fun cancelDownload() {
        activeConnection?.disconnect() // unblock a stalled read now
        job?.cancel()
    }

    fun importModel(openInput: () -> InputStream?) {
        if (job?.isActive == true) return
        job = scope.launch {
            operationMutex.withLock {
                try {
                    importFrom(openInput)
                } catch (ce: CancellationException) {
                    importTempFile()?.delete()
                    refresh()
                    throw ce
                } catch (e: Exception) {
                    importTempFile()?.delete()
                    fail(e.message ?: "Impor model gagal")
                }
            }
        }
    }

    suspend fun deleteModel() {
        job?.cancel()
        operationMutex.withLock {
            withContext(Dispatchers.IO) {
                VoxNexusTranslator.closeEngineAnd {
                    modelFile?.delete()
                    partialFile?.delete()
                    importTempFile()?.delete()
                    markerFile?.delete()
                }
                refresh()
            }
        }
    }

    private suspend fun download() {
        val partial = partialFile ?: error("Model manager belum diinisialisasi")
        partial.parentFile?.mkdirs()
        val existing = listOfNotNull(modelFile, partial).firstOrNull {
            it.isFile && it.length() == MODEL_BYTES
        }
        if (existing != null) { // full file present: verify, never re-download
            verifyAndInstall(existing)
            return
        }
        if (partial.length() > MODEL_BYTES) partial.delete()
        var offset = if (partial.isFile) partial.length() else 0L
        _state.value = State(Phase.DOWNLOADING, offset)
        val conn = SafeHttps.openSafeHttpsConnection(
            MODEL_URL,
            allowedHosts = ALLOWED_HOSTS,
            configure = { c ->
                c.connectTimeout = 15_000
                c.readTimeout = 30_000
                c.setRequestProperty("User-Agent", "LiterateReader/1.0")
                if (offset > 0) c.setRequestProperty("Range", "bytes=$offset-")
            },
        ) ?: error("Tidak dapat membuka koneksi unduhan model")
        activeConnection = conn
        try {
            when (conn.responseCode) {
                200 -> offset = 0L // Server ignored Range; restart cleanly.
                206 -> {
                    val range = conn.getHeaderField("Content-Range").orEmpty()
                    check(range.startsWith("bytes $offset-")) {
                        "Server mengembalikan rentang unduhan yang salah"
                    }
                }
                else -> error("Unduhan model gagal: HTTP ${conn.responseCode}")
            }
            conn.inputStream.use { input ->
                FileOutputStream(partial, offset > 0).use { output ->
                    copyCapped(input, output, offset) { written ->
                        _state.value = State(Phase.DOWNLOADING, written)
                    }
                }
            }
        } finally {
            activeConnection = null
            conn.disconnect()
        }
        verifyAndInstall(partial)
    }

    private suspend fun importFrom(openInput: () -> InputStream?) {
        val base = partialFile ?: error("Model manager belum diinisialisasi")
        base.parentFile?.mkdirs()
        val partial = importTempFile() ?: error("Model manager belum diinisialisasi")
        _state.value = State(Phase.IMPORTING, 0L)
        val input = openInput() ?: error("File model tidak dapat dibuka")
        input.use { stream ->
            FileOutputStream(partial, false).use { output ->
                copyCapped(stream, output, 0L) { written ->
                    _state.value = State(Phase.IMPORTING, written)
                }
            }
        }
        verifyAndInstall(partial)
    }

    private suspend fun copyCapped(
        input: InputStream,
        output: FileOutputStream,
        startBytes: Long,
        onProgress: (Long) -> Unit,
    ) {
        val buffer = ByteArray(128 * 1024)
        var written = startBytes
        var lastReport = written
        while (true) {
            coroutineContext.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            written += read
            check(written <= MODEL_BYTES) { "File model lebih besar dari ukuran resmi" }
            output.write(buffer, 0, read)
            if (written - lastReport >= 1024 * 1024 || written == MODEL_BYTES) {
                output.flush()
                onProgress(written)
                lastReport = written
            }
        }
        output.flush()
        output.fd.sync()
        check(written == MODEL_BYTES) {
            "File model belum lengkap: $written dari $MODEL_BYTES byte"
        }
    }

    private suspend fun verifyAndInstall(partial: File) {
        val model = modelFile ?: error("Model manager belum diinisialisasi")
        _state.value = State(Phase.VERIFYING, MODEL_BYTES)
        check(sha256Hex(partial) == MODEL_SHA256) {
            partial.delete()
            "Checksum model tidak cocok; file dibuang"
        }
        VoxNexusTranslator.closeEngine()
        if (partial.absolutePath != model.absolutePath) {
            if (model.exists()) model.delete()
            check(partial.renameTo(model)) { "Model terverifikasi gagal dipasang" }
        }
        markerFile?.writeText("${model.length()}:${model.lastModified()}:$MODEL_SHA256")
        _state.value = State(Phase.INSTALLED, MODEL_BYTES)
    }

    private fun markerMatches(model: File): Boolean = try {
        markerFile?.readText()?.trim() ==
            "${model.length()}:${model.lastModified()}:$MODEL_SHA256"
    } catch (e: Exception) {
        AppLog.swallowed("VoxNexusModelManager", e)
        false
    }

    private fun fail(message: String) {
        val partialBytes = partialFile?.takeIf { it.isFile }?.length() ?: 0L
        _state.value = State(
            phase = if (partialBytes in 1 until MODEL_BYTES) Phase.PARTIAL else Phase.ERROR,
            downloadedBytes = partialBytes,
            error = message,
        )
    }

    internal suspend fun sha256Hex(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
}
