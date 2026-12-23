// Dependabot: the AGP/Kotlin buildscript classpath pulls old transitive
// versions with known CVEs (Netty 4.1.93, BouncyCastle 1.77, Guava
// 32.0.1, Protobuf 3.22.3, Commons IO 2.13, Commons Compress 1.21,
// JDOM 2.0.6, jose4j 0.9.5). No newer AGP 8.5.x release bundles the
// patched versions, so force them on the buildscript classpath until
// the next AGP upgrade. Every forced version was verified to exist on
// Maven Central; all are same-line/minor bumps of what AGP 8.5.2
// resolves today, except Guava 32 -> 33 (see note below).
buildscript {
    configurations["classpath"].resolutionStrategy {
        force(
            // Netty 4.1.137.Final clears every open Netty alert: the
            // newest CVE fixes land in 4.1.137 (4.1.x line).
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
            // BouncyCastle 1.85 clears every open BC alert (newest
            // fixes are in 1.85; bcpkix needs 1.84, bcprov needs 1.85).
            "org.bouncycastle:bcprov-jdk18on:1.85",
            "org.bouncycastle:bcpkix-jdk18on:1.85",
            "org.bouncycastle:bcutil-jdk18on:1.85",
            // Guava 32.0.1-jre -> 33.7.2-jre (CVE-2026-102554).
            // Guava 33 removed some long-deprecated APIs; if the build
            // breaks on a removed API, drop this line and revisit with
            // the AGP upgrade instead.
            "com.google.guava:guava:33.7.2-jre",
            "com.google.protobuf:protobuf-java:3.25.5",
            "com.google.protobuf:protobuf-java-util:3.25.5",
            "com.google.protobuf:protobuf-kotlin:3.25.5",
            "commons-io:commons-io:2.14.0",
            "org.apache.commons:commons-compress:1.26.0",
            // Commons Compress 1.26.0 newly depends on Commons Lang3
            // 3.14.0 (1.21 did not), which has CVE-2025-48924;
            // force the patched 3.18.0.
            "org.apache.commons:commons-lang3:3.18.0",
            "org.jdom:jdom2:2.0.6.1",
            "org.bitbucket.b_c:jose4j:0.9.6"
        )
    }
}

// Plugin versions live only in gradle/libs.versions.toml; the
// root build used to hardcode copies that could drift from the
// catalog the modules resolve against.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}
