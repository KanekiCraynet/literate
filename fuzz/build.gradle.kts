// Coverage-guided fuzzing (Jazzer) for the pure-JVM security parsers.
//
// This is a plain JVM module on purpose: the app module's unit tests run
// on JUnit 4 + Robolectric, while Jazzer's JUnit integration needs
// JUnit 5. Keeping fuzzing here means the app test platform is untouched.
//
// SafeHttps.kt is compiled from its single canonical location in the app
// module (it depends only on java.net plus core/AppLog, which is pure
// java.util.logging), so the fuzzer exercises the exact code that
// ships — there is no copy to drift.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

sourceSets {
    main {
        kotlin {
            srcDir("../app/src/main/java/com/literate/novel/core/network")
            include("SafeHttps.kt")
            srcDir("../app/src/main/java/com/literate/novel/core")
            include("AppLog.kt")
        }
    }
}

dependencies {
    testImplementation(libs.jazzer.junit)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // Fuzzing must actually execute: JAZZER_FUZZ is a task input and
    // fuzz runs never reuse an up-to-date/build-cache result.
    val fuzzing = providers.environmentVariable("JAZZER_FUZZ")
        .map { it == "1" }.orElse(false)
    inputs.property("jazzerFuzz", fuzzing)
    if (fuzzing.get()) {
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }
    // Regression mode (default) replays the seed corpus and any saved
    // crashing inputs. Fuzzing mode is opt-in via JAZZER_FUZZ=1, run by
    // .github/workflows/fuzz.yml on a weekly schedule.
    testLogging {
        events("passed", "failed", "skipped")
    }
}
