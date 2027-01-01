import java.util.Properties
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension

// Dependabot: same buildscript forces as the root build.gradle.kts.
// The app project's buildscript classpath resolves separately from
// the root project's, so the root forces alone do not cover it — the
// snapshot still contained the old versions (Netty 4.1.93, Guava
// 32.0.1, Protobuf 3.22.3, Commons IO 2.13.0) until this block was
// added. Keep the two lists in sync.
buildscript {
    configurations["classpath"].resolutionStrategy {
        force(
            "io.netty:netty-buffer:4.1.137.Final",
            "io.netty:netty-codec:4.1.137.Final",
            "io.netty:netty-codec-http:4.1.137.Final",
            "io.netty:netty-codec-http2:4.1.137.Final",
            "io.netty:netty-codec-socks:4.1.137.Final",
            "io.netty:netty-common:4.1.137.Final",
            "io.netty:netty-handler:4.1.137.Final",
            "io.netty:netty-handler-proxy:4.1.137.Final",
            "io.netty:netty-resolver:4.1.137.Final",
            "io.netty:netty-transport:4.1.137.Final",
            "io.netty:netty-transport-native-unix-common:4.1.137.Final",
            "org.bouncycastle:bcprov-jdk18on:1.85",
            "org.bouncycastle:bcpkix-jdk18on:1.85",
            "org.bouncycastle:bcutil-jdk18on:1.85",
            "com.google.guava:guava:33.7.2-jre",
            "com.google.protobuf:protobuf-java:3.25.5",
            "com.google.protobuf:protobuf-java-util:3.25.5",
            "com.google.protobuf:protobuf-kotlin:3.25.5",
            "commons-io:commons-io:2.14.0",
            "org.apache.commons:commons-compress:1.26.0",
            "org.apache.commons:commons-lang3:3.18.0",
            "org.jdom:jdom2:2.0.6.1",
            "org.bitbucket.b_c:jose4j:0.9.6"
        )
    }
}

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    jacoco
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val supabaseUrl = (System.getenv("SUPABASE_URL") ?: localProps.getProperty("SUPABASE_URL") ?: "").trim()
val supabaseAnonKey = (System.getenv("SUPABASE_ANON_KEY") ?: localProps.getProperty("SUPABASE_ANON_KEY") ?: "").trim()
val googleWebClientId = (System.getenv("GOOGLE_WEB_CLIENT_ID") ?: localProps.getProperty("GOOGLE_WEB_CLIENT_ID") ?: "").trim()

// Release signing credentials come ONLY from environment variables.
// There is intentionally no fallback password: a release build without
// LITERATE_STORE_PASS / LITERATE_KEY_PASS must fail loudly instead of
// silently signing with a public default (see docs/ci-cd.md,
// "Secrets the release needs").
val releaseStorePassword = (System.getenv("LITERATE_STORE_PASS") ?: "").trim()
val releaseKeyPassword = (System.getenv("LITERATE_KEY_PASS") ?: "").trim()
val releaseKeystoreFile = rootProject.file("app/literate-release.jks")

// Base versionCode from the release tag (workflow passes
// MAJOR*10000 + MINOR*100 + PATCH, e.g. v1.4.0 -> 10400). The shipped
// versionCode is base*10 + abiIndex (universal/AAB = 0, armeabi-v7a = 1,
// arm64-v8a = 2) so every split APK has a unique, monotonically rising
// code and no variant ever goes backwards across releases: the first
// split release already exceeds the last universal-only release
// (v1.3.0 = 10300) on every variant. See docs/ci-cd.md.
val baseVersionCode = project.findProperty("versionCode")?.toString()?.toIntOrNull() ?: 4

android {
    namespace = "com.literate.novel"
    // Android 16 (API 36): edge-to-edge is enforced (target 35+),
    // predictive back is the default, and portrait/resizeable
    // restrictions are ignored on large screens (sw >= 600dp).
    // compileSdk 37 is required by okhttp-android 5.5.1 AAR metadata
    // (minCompileSdk=37); compile-time only, targetSdk stays 36 so
    // runtime behaviour is unchanged.
    compileSdk = 37
    // Only the VoxNexus JNI shim is compiled here; the engine itself is
    // the prebuilt voxnexus-mt.cpp v0.1.3 release in jniLibs/<abi>/.
    ndkVersion = "27.0.12077973"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        applicationId = "com.literate.novel"
        minSdk = 24
        targetSdk = 36
        versionCode = baseVersionCode * 10
        versionName = project.findProperty("versionName")?.toString()?.takeIf { it.isNotBlank() } ?: "1.0.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        resourceConfigurations += listOf("en", "in")
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"$supabaseAnonKey\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
    }

    signingConfigs {
        create("release") {
            storeFile = file("literate-release.jks")
            storePassword = releaseStorePassword
            keyAlias = "literate_release"
            keyPassword = releaseKeyPassword
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    // Per-ABI split APKs for GitHub Release sideload distribution: the
    // ML Kit Translate native library is ~28 MB across both ABIs, and a
    // universal APK forces every device to download, extract and scan
    // the foreign architecture too. Splits are ignored for the AAB
    // (Play splits it at delivery), and the universal APK is still
    // built as a fallback. AppUpdater picks the asset matching
    // Build.SUPPORTED_ABIS (see ApkAssetSelector).
    splits {
        abi {
            isEnable = !project.hasProperty("noSplits")
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = true
        }
    }

    buildTypes {
        debug {
            enableUnitTestCoverage = true
        }
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Robolectric loads app classes through its sandbox
            // classloader, which the JaCoCo agent skips by default:
            // every Robolectric-covered line measured as uncovered
            // (LiterateCache/SyosetsuApi read 0% while their tests
            // passed). includeNoLocationClasses is the documented
            // Robolectric+JaCoCo configuration.
            // Robolectric fetches its android-all runtime itself at
            // test time, ignoring Gradle repositories; point it at
            // the same Google mirror so a cold ~/.m2 cache does not
            // depend on Maven Central's 429-prone endpoint.
            it.systemProperty(
                "robolectric.dependency.repo.url",
                "https://maven-central.storage-download.googleapis.com/maven2"
            )
            it.systemProperty("robolectric.dependency.repo.id", "google-mirror")
            it.extensions.configure<JacocoTaskExtension> {
                isIncludeNoLocationClasses = true
                excludes = listOf("jdk.internal.*")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    configurations.all {
        resolutionStrategy.force("org.jetbrains.kotlin:kotlin-reflect:2.4.21")
        // Dependabot: the same versions as the buildscript forces.
        // The UTP test-platform tree (grpc -> Netty/Guava/Protobuf,
        // Commons IO) lives in a project configuration (androidTest
        // runtime), not in any buildscript classpath, so the
        // buildscript forces alone never removed the old versions
        // from the dependency graph — force them here too.
        resolutionStrategy.force(
            "io.netty:netty-buffer:4.1.137.Final",
            "io.netty:netty-codec:4.1.137.Final",
            "io.netty:netty-codec-http:4.1.137.Final",
            "io.netty:netty-codec-http2:4.1.137.Final",
            "io.netty:netty-codec-socks:4.1.137.Final",
            "io.netty:netty-common:4.1.137.Final",
            "io.netty:netty-handler:4.1.137.Final",
            "io.netty:netty-handler-proxy:4.1.137.Final",
            "io.netty:netty-resolver:4.1.137.Final",
            "io.netty:netty-transport:4.1.137.Final",
            "io.netty:netty-transport-native-unix-common:4.1.137.Final",
            "org.bouncycastle:bcprov-jdk18on:1.85",
            "org.bouncycastle:bcpkix-jdk18on:1.85",
            "org.bouncycastle:bcutil-jdk18on:1.85",
            "com.google.guava:guava:33.7.2-jre",
            "com.google.protobuf:protobuf-java:3.25.5",
            "com.google.protobuf:protobuf-java-util:3.25.5",
            "com.google.protobuf:protobuf-kotlin:3.25.5",
            "commons-io:commons-io:2.14.0",
            "org.apache.commons:commons-compress:1.26.0",
            "org.apache.commons:commons-lang3:3.18.0",
            "org.jdom:jdom2:2.0.6.1",
            "org.bitbucket.b_c:jose4j:0.9.6"
        )
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    // No composeCompiler block: enableStrongSkippingMode was removed
    // in Kotlin 2.4, and its featureFlags replacement
    // (OptimizeNonSkippingGroups) is deprecated as an error in the
    // 2.4 compiler because strong skipping is now the default.
    packaging {
        jniLibs {
            // Load .so directly from the APK (page-aligned, uncompressed)
            // instead of extracting ~17 MB of native libs at install
            // time; extraction was the slow phase on low-end devices.
            useLegacyPackaging = false
        }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/*.kotlin_module",
                "/META-INF/versions/**",
                "DebugProbesKt.bin"
            )
        }
    }
}

// Per-ABI versionCode (scheme documented at baseVersionCode above).
// The universal output has no ABI filter and keeps base*10.
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.find {
                it.filterType ==
                    com.android.build.api.variant.FilterConfiguration.FilterType.ABI
            }?.identifier
            output.versionCode.set(
                baseVersionCode * 10 + when (abi) {
                    "armeabi-v7a" -> 1
                    "arm64-v8a" -> 2
                    else -> 0
                }
            )
        }
    }
}

// kotlinOptions inside android {} was removed in Kotlin 2.4 (hard
// error) — jvmTarget now lives in the top-level compilerOptions DSL.
//
// Bytecode target is 17, NOT 21, even though the JDK is 21: Kotlin
// 2.4 compiles type-checking `when` to a
// `java.lang.runtime.SwitchBootstraps.typeSwitch` invokedynamic when
// the JVM target is 21+ (KT-78079, default since 2.4.20), and the D8
// version bundled with AGP 8.5.2 cannot desugar that bootstrap below
// min-api 26 (this app's minSdk is 24) — the debug build fails at
// dexing with "Invoke-customs are only supported starting with
// Android O". Targeting 17 stops the lowering at the source (the
// bootstrap is a JDK 21 API). The JDK stays 21 everywhere.
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // Belt and braces for the same min-api 26 line: keep string
        // concatenation on StringBuilder instead of invokedynamic
        // (Kotlin's indy-with-constants default for JVM targets 9+).
        freeCompilerArgs.add("-Xstring-concat=inline")
    }
}

// Fail fast when a release build is actually requested without signing
// secrets — but ONLY then. This hook runs after the task graph is known,
// so plain `./gradlew assembleDebug` (and the PR Check workflow) never
// touches it and keeps working with no secrets set. Checking here, rather
// than at configuration time, is what keeps debug builds working: Gradle
// configures every build type on every invocation, while this guard only
// fires when a release signing/packaging task is in the execution plan.
gradle.taskGraph.whenReady {
    val needsReleaseSigning = allTasks.any {
        it.name == "assembleRelease" ||
            it.name == "bundleRelease" ||
            it.name.startsWith("validateSigningRelease") ||
            it.name.startsWith("packageRelease")
    }
    if (needsReleaseSigning) {
        val missing = mutableListOf<String>()
        if (releaseStorePassword.isBlank()) missing += "LITERATE_STORE_PASS"
        if (releaseKeyPassword.isBlank()) missing += "LITERATE_KEY_PASS"
        if (!releaseKeystoreFile.exists()) {
            missing += "RELEASE_KEYSTORE_BASE64 (keystore file app/literate-release.jks not found)"
        }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "Release signing secrets are not set: ${missing.joinToString(", ")}. " +
                    "Set the LITERATE_STORE_PASS and LITERATE_KEY_PASS environment variables " +
                    "and provide the release keystore (app/literate-release.jks, in CI via the " +
                    "RELEASE_KEYSTORE_BASE64 secret). There is no default password — " +
                    "see docs/ci-cd.md, \"Secrets the release needs\". Debug builds are unaffected."
            )
        }
    }
}

// Both Room databases declare exportSchema = true, but without a
// schemaLocation the compiler only warns and writes nothing, so no
// schema JSON ever landed in the repo and migrations could not be
// tested against the exported schema. Export into app/schemas and
// commit the JSON: a schema change must show up as a diff there.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    // ML Kit Translate 17.0.3 (latest) still depends on OkHttp 3.0.0 /
    // Okio 1.6.0, both with known CVEs (GHSA-3cqm-mf7h-prrj,
    // GHSA-4hc2-jh7r-wrc3, GHSA-w33c-445m-f8w7). Force the patched
    // versions; OkHttp 5.5.1 was built against Okio 3.18.1, so the
    // Okio constraint pins exactly that over ML Kit's 1.6.0.
    constraints {
        implementation(libs.okhttp)
        implementation(libs.okio)
    }

    implementation(libs.okhttp)
    implementation(libs.okhttp.dnsoverhttps)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.profileinstaller)
    ksp(libs.androidx.room.compiler)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.play.services.auth)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.work.testing)
    // Compose UI tests run on the JVM under Robolectric (no
    // emulator in CI/InstaBox); ui-test-manifest supplies the
    // ComponentActivity the compose test rule launches. It must
    // be debugImplementation, not testImplementation: only the
    // debug manifest merge puts the activity where Robolectric
    // resolves it. Release builds never see it.
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// Coverage gate (ratchet): floor over unit-tested logic, set below the
// measured coverage so normal code churn cannot flake it, but close
// enough that deleting tests or landing a large untested module fails.
// Measured 22 Dec 2026 after the Robolectric/JaCoCo fix in testOptions:
// LINE 20.97%, BRANCH 15.99% (the earlier 12.57%/9.52% CI figure
// undercounted every Robolectric-covered line). Re-measured
// 23 Dec 2026 on InstaBox (551 tests): LINE 30.19%, BRANCH
// 23.99%; floor raised by about half the gain since the last
// measurement, keeping ~5 points of churn margin.
// Ratchet rule: when a PR raises measured coverage by >= 1 point, raise
// the floor by about half the gain in the same PR; never lower the
// floor to make a PR pass — add tests or split the change instead.
// Compose screens/dialogs and Activity glue dominate the uncovered
// lines and need instrumented tests (none yet); the floor therefore
// tracks the JVM/Robolectric-testable share, not a vanity target.
val coverageExcludes = listOf(
    "**/R.class", "**/R\$*.class", "**/BuildConfig.*", "**/Manifest*.*",
    "**/*Test*.*", "android/**/*.*"
)
tasks.register<JacocoReport>("jacocoDebugCoverageReport") {
    dependsOn("testDebugUnitTest")
    reports { xml.required.set(true); html.required.set(true) }
    classDirectories.setFrom(files(
        fileTree(layout.buildDirectory.dir("tmp/kotlin-classes/debug")) { exclude(coverageExcludes) },
        fileTree(layout.buildDirectory.dir("intermediates/javac/debug/classes")) { exclude(coverageExcludes) }
    ))
    sourceDirectories.setFrom(files("src/main/java", "src/main/kotlin"))
    executionData.setFrom(fileTree(layout.buildDirectory) {
        include("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
    })
}
tasks.register<JacocoCoverageVerification>("jacocoDebugCoverageVerification") {
    dependsOn("jacocoDebugCoverageReport")
    classDirectories.setFrom(files(
        fileTree(layout.buildDirectory.dir("tmp/kotlin-classes/debug")) { exclude(coverageExcludes) },
        fileTree(layout.buildDirectory.dir("intermediates/javac/debug/classes")) { exclude(coverageExcludes) }
    ))
    executionData.setFrom(fileTree(layout.buildDirectory) {
        include("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
    })
    violationRules {
        rule {
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = "0.25".toBigDecimal()
            }
            limit {
                counter = "BRANCH"
                value = "COVEREDRATIO"
                minimum = "0.19".toBigDecimal()
            }
        }
    }
}

// Rust HTML-to-text core (native/htmltext). Built from source here,
// never checked in as a binary: the provenance gate pins every .so
// in jniLibs, and a checked-in Rust binary could not be reviewed.
// There is no Kotlin fallback: a machine without cargo fails
// here, so a release can never silently ship without the core.
val rustHtmlOut = layout.buildDirectory.dir("generated/rustJniLibs")
val buildRustHtml by tasks.registering {
    val crateDir = rootProject.layout.projectDirectory.dir("native/htmltext")
    inputs.dir(crateDir.dir("src"))
    inputs.file(crateDir.file("Cargo.toml"))
    inputs.file(crateDir.file("Cargo.lock"))
    outputs.dir(rustHtmlOut)
    outputs.dir(layout.buildDirectory.dir("generated/rustHost"))
    doLast {
        val outDir = rustHtmlOut.get().asFile
        outDir.deleteRecursively()
        val cargo = listOf("cargo", "${System.getProperty("user.home")}/.cargo/bin/cargo")
            .firstOrNull { name ->
                runCatching {
                    ProcessBuilder(name, "--version").redirectErrorStream(true)
                        .start().waitFor() == 0
                }.getOrDefault(false)
            }
        check(cargo != null) {
            "cargo not found: the Rust HTML core is required and has " +
                "no Kotlin fallback. Install Rust (https://rustup.rs)."
        }
        val ndkDir = android.ndkDirectory
        val hostTag = when {
            System.getProperty("os.name").startsWith("Mac") -> "darwin-x86_64"
            System.getProperty("os.name").startsWith("Windows") -> "windows-x86_64"
            else -> "linux-x86_64"
        }
        val llvmBin = File(ndkDir, "toolchains/llvm/prebuilt/$hostTag/bin")
        // ABI -> (rust target, NDK clang wrapper for minSdk 24)
        val targets = mapOf(
            "armeabi-v7a" to ("armv7-linux-androideabi" to "armv7a-linux-androideabi24-clang"),
            "arm64-v8a" to ("aarch64-linux-android" to "aarch64-linux-android24-clang")
        )
        fun run(vararg command: String, env: Map<String, String> = emptyMap()) {
            val process = ProcessBuilder(*command)
                .directory(crateDir.asFile)
                .redirectErrorStream(true)
                .apply { environment().putAll(env) }
                .start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) {
                "Rust HTML core build failed: ${command.joinToString(" ")}\n$output"
            }
        }
        val rustup = listOf("rustup", "${System.getProperty("user.home")}/.cargo/bin/rustup")
            .firstOrNull { name ->
                runCatching {
                    ProcessBuilder(name, "--version").redirectErrorStream(true)
                        .start().waitFor() == 0
                }.getOrDefault(false)
            }
        check(rustup != null) {
            "rustup not found: cannot install the Android Rust targets " +
                "the HTML core needs. Install Rust via https://rustup.rs."
        }
        run(rustup, "target", "add", *targets.values.map { it.first }.toTypedArray())
        for ((abi, targetAndClang) in targets) {
            val (target, clang) = targetAndClang
            val linker = File(
                llvmBin,
                if (hostTag.startsWith("windows")) "$clang.cmd" else clang
            )
            check(linker.exists()) { "NDK clang wrapper missing: $linker" }
            run(
                cargo, "build", "--release", "--locked", "--target", target,
                env = mapOf(
                    "CARGO_TARGET_${target.uppercase().replace('-', '_')}_LINKER" to linker.path,
                    // 16 KB page alignment, same as the VoxNexus shim.
                    "RUSTFLAGS" to "-C link-arg=-Wl,-z,max-page-size=16384"
                )
            )
            val built = File(
                crateDir.asFile,
                "target/$target/release/libliterate_html.so"
            )
            val dest = File(outDir, "$abi/libliterate_html.so")
            dest.parentFile.mkdirs()
            built.copyTo(dest, overwrite = true)
            logger.lifecycle("Rust HTML core: $abi (${dest.length()} bytes)")
        }
        // Host build so JVM unit tests exercise the real Rust path
        // (provider parser tests call htmlText/htmlParagraphs).
        run(cargo, "build", "--release", "--locked")
        // Cargo names the host cdylib per platform, and
        // System.loadLibrary expects that same name in rustHost.
        val hostLibName = when {
            hostTag.startsWith("darwin") -> "libliterate_html.dylib"
            hostTag.startsWith("windows") -> "literate_html.dll"
            else -> "libliterate_html.so"
        }
        val hostLib = File(crateDir.asFile, "target/release/$hostLibName")
        val hostDest = File(outDir.parentFile, "rustHost/$hostLibName")
        hostDest.parentFile.mkdirs()
        hostLib.copyTo(hostDest, overwrite = true)
    }
}
android.sourceSets.getByName("main") {
    jniLibs.srcDir(rustHtmlOut)
}
tasks.configureEach {
    if (name.startsWith("merge") &&
        (name.endsWith("NativeLibs") || name.endsWith("JniLibFolders"))
    ) {
        dependsOn(buildRustHtml)
    }
    if (this is Test) {
        dependsOn(buildRustHtml)
        systemProperty(
            "java.library.path",
            layout.buildDirectory.dir("generated/rustHost").get().asFile.absolutePath
        )
    }
}
