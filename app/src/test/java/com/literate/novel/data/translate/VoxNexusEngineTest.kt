package com.literate.novel.data.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class VoxNexusEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun languageCodeMapsAppCodes() {
        assertEquals("en", VoxNexusEngine.languageCode("en"))
        assertEquals("id", VoxNexusEngine.languageCode("id"))
        assertEquals("id", VoxNexusEngine.languageCode("in"))
        assertEquals("ja", VoxNexusEngine.languageCode("JA"))
        assertEquals("ko", VoxNexusEngine.languageCode("ko"))
        assertEquals("zh-Hans", VoxNexusEngine.languageCode("zh-CN"))
        assertEquals("zh-Hant", VoxNexusEngine.languageCode("zh-TW"))
        assertNull(VoxNexusEngine.languageCode("xx"))
        assertNull(VoxNexusEngine.languageCode(""))
    }

    @Test
    fun isModelFileRejectsMissingAndSmallFiles() {
        assertFalse(VoxNexusEngine.isModelFile(File(tmp.root, "missing.gguf")))
        val small = tmp.newFile("small.gguf").apply { writeBytes(ByteArray(1024)) }
        assertFalse(VoxNexusEngine.isModelFile(small))
        assertFalse(VoxNexusEngine.isModelFile(tmp.root))
    }

    @Test
    fun isModelFileAcceptsLargeFile() {
        val model = File(tmp.root, "model.gguf")
        RandomAccessFile(model, "rw").use { it.setLength(101L * 1024 * 1024) }
        assertTrue(VoxNexusEngine.isModelFile(model))
    }

    @Test
    fun openFailsCleanlyWithoutModel() {
        val result = VoxNexusEngine.open(File(tmp.root, "missing.gguf"))
        assertTrue(result.isFailure)
    }

    // Regression: concurrent open() raced nativeInit and the
    // process-global ggml backend registration behind it. The native
    // library cannot load on the JVM, so this pins the lock open()
    // wraps nativeInit in: blocks must never overlap.
    @Test
    fun openLockSerializesConcurrentBlocks() {
        val threads = 8
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        repeat(threads) {
            Thread {
                start.await()
                VoxNexusEngine.withOpenLock {
                    val now = active.incrementAndGet()
                    maxActive.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                    Thread.sleep(20)
                    active.decrementAndGet()
                }
                done.countDown()
            }.start()
        }
        start.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertEquals(1, maxActive.get())
    }

    // Locking test (21 Dec 2026 review): the VoxNexus .so set ships
    // by owner decision (main translation module, A10s benchmark is
    // the enable gate). Pin the exact set per ABI so a library
    // cannot silently disappear in a cleanup, and pin that every
    // ggml-cpu variant is registered by soname in the JNI shim —
    // an unregistered variant would be dead weight, a missing one
    // would break backend selection on that CPU class.
    @Test
    fun nativeLibrarySetIsPinnedAndRegistered() {
        val expected = mapOf(
            "armeabi-v7a" to setOf(
                "libc++_shared.so", "libggml-base.so", "libggml-cpu.so",
                "libggml.so", "libllama.so", "libvoxnexus-mt.so"
            ),
            "arm64-v8a" to setOf(
                "libc++_shared.so", "libggml-base.so",
                "libggml-cpu-android_armv8.0_1.so",
                "libggml-cpu-android_armv8.2_1.so",
                "libggml-cpu-android_armv8.2_2.so",
                "libggml-cpu-android_armv8.6_1.so",
                "libggml-cpu-android_armv9.0_1.so",
                "libggml-cpu-android_armv9.2_1.so",
                "libggml-cpu-android_armv9.2_2.so",
                "libggml.so", "libllama.so", "libvoxnexus-mt.so"
            )
        )
        val jniLibs = findUpwards("app/src/main/jniLibs")
        val shim = findUpwards("app/src/main/cpp/voxnexus_jni.cpp").readText()
        for ((abi, names) in expected) {
            val dir = File(jniLibs, abi)
            assertTrue("missing jniLibs dir $dir", dir.isDirectory)
            val actual = dir.listFiles()
                ?.filter { it.isFile }
                ?.map { it.name }
                ?.toSet()
                ?: emptySet()
            assertEquals("jniLibs/$abi set", names, actual)
            for (name in names) {
                val file = File(dir, name)
                assertTrue("$name empty", file.length() > 0)
                val magic = ByteArray(4).also { buf ->
                    file.inputStream().use { it.read(buf) }
                }
                assertTrue(
                    "$name not ELF",
                    magic.contentEquals(byteArrayOf(0x7F, 'E'.code.toByte(),
                        'L'.code.toByte(), 'F'.code.toByte()))
                )
                if (name.startsWith("libggml-cpu")) {
                    assertTrue(
                        "$name not registered in voxnexus_jni.cpp",
                        shim.contains("\"$name\"")
                    )
                }
            }
        }
    }

    // License compliance (22 Dec 2026): distributing the model
    // requires verbatim copies of the VoxNexus license, Gemma
    // Terms, and the unmodified NOTICE in the product legal
    // notices, plus "Powered by VoxNexus" attribution and the
    // USD 1,000,000 threshold / registration notice for
    // commercial recipients. Pin asset hashes so a cleanup or
    // edit cannot silently break compliance.
    @Test
    fun voxNexusLicenseAssetsArePinnedAndAttributionShown() {
        val expected = mapOf(
            "LICENSE" to "e7dfddce21a6631b28db9f4641e9e57adda3ec77d8f7fad17dc2d7b0b4a36370",
            "GEMMA_TERMS" to "8f14717ad1cb6e783cae8dc238640e5e15315ca0cbccba58dd96cc8da5b117a8",
            "NOTICE" to "5d65145c1310e96fc41de454f509c698d6b7562f7dae5c7ff3ffa0f6cf553d8a"
        )
        val dir = findUpwards("app/src/main/assets/licenses/voxnexus")
        for ((name, hash) in expected) {
            val file = File(dir, name)
            assertTrue("$name missing", file.isFile)
            val actual = java.security.MessageDigest.getInstance("SHA-256")
                .digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
            assertEquals("$name changed from official copy", hash, actual)
        }
        val about = findUpwards(
            "app/src/main/java/com/literate/novel/ui/screens/BantuanScreen.kt"
        ).readText()
        assertTrue(about.contains("Powered by VoxNexus"))
        assertTrue(about.contains("USD 1.000.000"))
        assertTrue(about.contains("voxnexus.ai/community-license/register"))
        assertTrue(about.contains("licenses/voxnexus/"))
        val settings = findUpwards(
            "app/src/main/java/com/literate/novel/ui/screens/InformasiAkunScreen.kt"
        ).readText()
        assertTrue(settings.contains("Powered by VoxNexus"))
    }

    private fun findUpwards(relative: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        fail("$relative not found above ${System.getProperty("user.dir")}")
        return File(relative)
    }
}
