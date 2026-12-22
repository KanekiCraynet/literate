package com.literate.novel.data.translate

import java.io.File

/**
 * On-device translation engine backed by libvoxnexus-mt
 * (voxnexus-mt.cpp v0.1.3, MIT; model VoxNexus-MT-0.6B Q4_0, 346 MiB,
 * downloaded separately, never bundled in the APK).
 *
 * Active module scope: load a model file once, translate paragraphs
 * with streaming partials and cross-thread cancel, close. Requires
 * Android 9 (API 28)+; callers must gate on that and fall back below it.
 *
 * The native libraries ship in the APK by owner decision (main
 * translation module; A10s benchmark is the enable gate). They are
 * already stripped upstream and no ggml-cpu variant is dropped
 * without per-variant benchmark proof — see
 * third_party/voxnexus-mt/README.md.
 *
 * One instance wraps one native context. Translation and cancel hold
 * a shared read lock; [close] takes the write lock, so closing waits
 * for active work and a double close cannot free the context twice.
 * [open] calls are
 * serialized process-wide: backend registration inside nativeInit is
 * process-global, and the native header does not promise concurrent
 * init. [translate] blocks the calling thread, so call it off the
 * main thread. A translation
 * cut off at the output-token limit fails instead of returning
 * partial text as success.
 */
class VoxNexusEngine private constructor(@Volatile private var handle: Long) : AutoCloseable {
    private val lifecycle = java.util.concurrent.locks.ReentrantReadWriteLock()

    fun interface ProgressCallback {
        /** Return false to cancel the running translation. */
        fun onProgress(partial: String): Boolean
    }

    /** Translates [text] between app language codes, e.g. "ja" -> "id". */
    fun translate(text: String, sourceLang: String, targetLang: String): Result<String> =
        translateStreaming(text, sourceLang, targetLang, null)

    fun translateStreaming(
        text: String,
        sourceLang: String,
        targetLang: String,
        onPartial: ((String) -> Boolean)?,
    ): Result<String> {
        val source = languageCode(sourceLang)
            ?: return Result.failure(IllegalArgumentException("Unsupported source language: $sourceLang"))
        val target = languageCode(targetLang)
            ?: return Result.failure(IllegalArgumentException("Unsupported target language: $targetLang"))
        if (text.isBlank()) return Result.success(text)
        lifecycle.readLock().lock()
        try {
            check(handle != 0L) { "VoxNexusEngine already closed" }
            val error = arrayOfNulls<String>(1)
            val callback = onPartial?.let { ProgressCallback(it) }
            val output = nativeTranslate(handle, text, source, target, callback, error)
                ?: return Result.failure(
                    IllegalStateException(error[0] ?: "VoxNexus translate failed")
                )
            return Result.success(output)
        } finally {
            lifecycle.readLock().unlock()
        }
    }

    /** Cancels the translation running on this context, if any. */
    fun cancel() {
        lifecycle.readLock().lock()
        try {
            if (handle != 0L) nativeCancel(handle)
        } finally {
            lifecycle.readLock().unlock()
        }
    }

    override fun close() {
        lifecycle.writeLock().lock()
        try {
            if (handle != 0L) {
                val toFree = handle
                handle = 0L
                nativeFree(toFree)
            }
        } finally {
            lifecycle.writeLock().unlock()
        }
    }

    private external fun nativeTranslate(
        handle: Long,
        text: String,
        sourceLang: String,
        targetLang: String,
        callback: ProgressCallback?,
        errorOut: Array<String?>,
    ): String?

    private external fun nativeCancel(handle: Long)

    private external fun nativeFree(handle: Long)

    companion object {
        /** App language code -> VoxNexus language code, null if unsupported. */
        internal fun languageCode(appCode: String): String? = when (appCode.lowercase()) {
            "en" -> "en"
            "id", "in" -> "id"
            "ja" -> "ja"
            "ko" -> "ko"
            "zh", "zh-cn", "zh-hans" -> "zh-Hans"
            "zh-tw", "zh-hant" -> "zh-Hant"
            else -> null
        }

        /** True when [file] looks like a usable model file. */
        internal fun isModelFile(file: File): Boolean =
            file.isFile && file.length() > MIN_MODEL_BYTES && file.canRead()

        // The Q4_0 model is 346 MiB; anything far smaller is a partial
        // download or the wrong file. Exact checksum checks belong to
        // the download manager PR.
        private const val MIN_MODEL_BYTES = 100L * 1024 * 1024

        @Volatile
        private var libraryLoaded = false

        private fun loadLibrary() {
            if (!libraryLoaded) {
                synchronized(this) {
                    if (!libraryLoaded) {
                        System.loadLibrary("literate_voxnexus_jni")
                        libraryLoaded = true
                    }
                }
            }
        }

        // Serializes nativeInit across threads; see class doc.
        private val openLock = Any()

        internal fun <T> withOpenLock(block: () -> T): T = synchronized(openLock, block)

        /**
         * Loads the model at [modelFile]. Blocking and slow (mmap plus
         * backend probe); call off the main thread. Concurrent opens
         * queue behind each other instead of racing nativeInit.
         */
        fun open(modelFile: File): Result<VoxNexusEngine> {
            if (!isModelFile(modelFile)) {
                return Result.failure(
                    IllegalArgumentException("Model file missing or too small: ${modelFile.path}")
                )
            }
            return runCatching {
                loadLibrary()
                withOpenLock {
                    val error = arrayOfNulls<String>(1)
                    val handle = nativeInit(modelFile.absolutePath, error)
                    check(handle != 0L) { error[0] ?: "VoxNexus model load failed" }
                    VoxNexusEngine(handle)
                }
            }
        }

        @JvmStatic
        private external fun nativeInit(modelPath: String, errorOut: Array<String?>): Long

        /** Native library version; loads the library if needed. */
        @JvmStatic
        fun nativeVersion(): String {
            loadLibrary()
            return nativeVersionNative()
        }

        @JvmStatic
        private external fun nativeVersionNative(): String
    }
}
