package com.literate.novel.data.translate

import java.io.File

/**
 * On-device translation engine backed by libvoxnexus-mt
 * (voxnexus-mt.cpp v0.1.3, MIT; model VoxNexus-MT-0.6B Q4_0, 346 MiB,
 * downloaded separately, never bundled in the APK).
 *
 * Spike scope: load a model file, translate one paragraph synchronously,
 * close. No UI, no download manager, AutoTranslator/ML Kit untouched;
 * wiring and fallback land in later PRs. Requires Android 9 (API 28)+;
 * callers must gate on that and fall back below it.
 *
 * The native libraries ship in the APK by owner decision (main
 * translation module; A10s benchmark is the enable gate). They are
 * already stripped upstream and no ggml-cpu variant is dropped
 * without per-variant benchmark proof — see
 * third_party/voxnexus-mt/README.md.
 *
 * One instance wraps one native context. [translate] and [close] hold
 * the same instance lock, so closing waits for an active translation
 * and a double close cannot free the context twice. [open] calls are
 * serialized process-wide: backend registration inside nativeInit is
 * process-global, and the native header does not promise concurrent
 * init. [translate] blocks the calling thread, so call it off the
 * main thread. A translation
 * cut off at the output-token limit fails instead of returning
 * partial text as success.
 */
class VoxNexusEngine private constructor(private var handle: Long) : AutoCloseable {

    /** Translates [text] between app language codes, e.g. "ja" -> "id". */
    @Synchronized
    fun translate(text: String, sourceLang: String, targetLang: String): Result<String> {
        check(handle != 0L) { "VoxNexusEngine already closed" }
        val source = languageCode(sourceLang)
            ?: return Result.failure(IllegalArgumentException("Unsupported source language: $sourceLang"))
        val target = languageCode(targetLang)
            ?: return Result.failure(IllegalArgumentException("Unsupported target language: $targetLang"))
        if (text.isBlank()) return Result.success(text)
        val error = arrayOfNulls<String>(1)
        val output = nativeTranslate(handle, text, source, target, error)
            ?: return Result.failure(IllegalStateException(error[0] ?: "VoxNexus translate failed"))
        return Result.success(output)
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            val toFree = handle
            handle = 0L
            nativeFree(toFree)
        }
    }

    private external fun nativeTranslate(
        handle: Long,
        text: String,
        sourceLang: String,
        targetLang: String,
        errorOut: Array<String?>,
    ): String?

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
