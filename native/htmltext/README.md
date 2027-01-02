# literate-htmltext

Single-pass Rust core for the chapter HTML-to-text conversion that
`NovelProvider.kt` used to do with about ten regexes compiled and
rescanned on every call, once per paragraph (`htmlText` /
`htmlParagraphs`, 46 call sites).

Scope is deliberately small: this crate converts HTML fragments
to reader text and runs the search ranking/dedupe core
(`src/search.rs`: normalize, canonical keys, curated aliases,
acronym, title/genre scoring, one batch call per rankResults
pass). UI, providers, storage, and translation stay Kotlin. The
Kotlin search version compiled several regexes per call and
re-normalized all 36 curated alias groups per title (44 ms per
300 titles for group keys alone on a server JVM). There is no Kotlin fallback for this feature: the
previous regex implementation was deleted, and a build without
cargo fails in Gradle.

## Build

Gradle builds it from source (`buildRustHtml` in
`app/build.gradle.kts`) for `armeabi-v7a` and `arm64-v8a` when
cargo is on the machine, and packages the result as
`libliterate_html.so`. No binary is checked in. A machine without
cargo fails the Gradle build; so does a failed Rust build.

There are no crate dependencies. JNI is four vtable slots
(`GetArrayLength`, `NewByteArray`, `GetByteArrayRegion`,
`SetByteArrayRegion`) over UTF-8 byte arrays; a null return is a
native failure and Kotlin throws.

## Measured

`examples/bench.rs` against a Java port of the Kotlin regex
implementation (same regex engine family, same per-call pattern
compilation), 250,730-byte chapter body, 2,000 paragraphs,
20 iterations, InstaBox x86-64, 1 Jan 2027:

- Rust: 137 ms total
- Java regex equivalent: 608 ms total

About 4.4x on the host. The A10s (armeabi-v7a) number is not
measured yet; the `.so` is 224 KB for armeabi-v7a, 323 KB for
arm64-v8a, 16 KB page aligned.

One deliberate divergence: numeric entities naming a lone UTF-16
surrogate (for example `&#55296;`) stay literal here; Kotlin emits
the lone surrogate. Such provider HTML is already malformed.
