# literate-htmltext

Single-pass Rust core for the chapter HTML-to-text conversion that
`NovelProvider.kt` used to do with about ten regexes compiled and
rescanned on every call, once per paragraph (`htmlText` /
`htmlParagraphs`, 46 call sites).

Scope is deliberately small: this crate only converts HTML
fragments to reader text. UI, providers, storage, and translation
stay Kotlin. The Kotlin implementation remains in the app as the
fallback when this library is not packaged, and as the parity
oracle (`HtmlTextParityTest` mirrors the cargo tests case for
case).

## Build

Gradle builds it from source (`buildRustHtml` in
`app/build.gradle.kts`) for `armeabi-v7a` and `arm64-v8a` when
cargo is on the machine, and packages the result as
`libliterate_html.so`. No binary is checked in. A machine without
cargo still builds the app and ships the Kotlin fallback;
`-PnoRustHtml` skips explicitly. If cargo is present and the Rust
build fails, the Gradle build fails with it.

There are no crate dependencies. JNI is four vtable slots
(`GetArrayLength`, `NewByteArray`, `GetByteArrayRegion`,
`SetByteArrayRegion`) over UTF-8 byte arrays; a null return makes
Kotlin fall back.

## Measured

`examples/bench.rs` against a Java port of the Kotlin regex
implementation (same regex engine family, same per-call pattern
compilation), 250,730-byte chapter body, 2,000 paragraphs,
20 iterations, InstaBox x86-64, 1 Jan 2027:

- Rust: 93 ms total
- Java regex equivalent: 608 ms total

About 6.5x on the host. The A10s (armeabi-v7a) number is not
measured yet; the `.so` is 224 KB for armeabi-v7a, 323 KB for
arm64-v8a, 16 KB page aligned.

One deliberate divergence: numeric entities naming a lone UTF-16
surrogate (for example `&#55296;`) stay literal here; Kotlin emits
the lone surrogate. Such provider HTML is already malformed.
