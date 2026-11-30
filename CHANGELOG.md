# Changelog

All notable user-facing changes to this project are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project uses tag-derived versions: the release tag `vX.Y.Z` is the
source of truth for `versionName` and `versionCode` (see `docs/ci-cd.md`).
Only versions with a GitHub Release are listed below. Tags `v1.2.1` and
`v1.2.2` point at the same commit as `v1.1.0` and have no releases, so they
are not listed separately.

## [Unreleased]

### Added

- Industry-standard CI/CD: `ci.yml` (action pin-check, Android Lint, unit
  tests, debug build), Dependency Review, Dependency Submission, OpenSSF
  Scorecard (published, score 5.2), CodeQL advanced setup (Java/Kotlin +
  Actions), secret scanning with push protection, private vulnerability
  reporting, and branch/tag rulesets.
- Release provenance: Sigstore/SLSA attestations and `SHA256SUMS.txt` on
  every release.
- Documentation restructure: `docs/` guide (architecture, development,
  CI/CD, security, ADRs), issue forms, pull request template, code of
  conduct, changelog and support guide.

### Security

- 64 Dependabot alerts fixed (3 critical, 25 high, 34 moderate, 2 low);
  none remain open (the last one, the Kotlin Gradle plugin, is fixed
  below).
- OkHttp forced 3.0.0 -> 4.12.0 and Okio 1.6.0 -> 3.6.0. ML Kit Translate
  17.0.3 (the latest release) still depends on the old versions, so the
  constraints are needed until it updates.
- Buildscript transitives forced to patched versions: Netty 4.1.93 ->
  4.1.137.Final, BouncyCastle 1.77 -> 1.85, Guava 32.0.1-jre ->
  33.7.2-jre, Protobuf 3.22.3 -> 3.25.5, Commons IO 2.13.0 -> 2.14.0,
  Commons Compress 1.21 -> 1.26.0, JDOM2 2.0.6 -> 2.0.6.1, jose4j
  0.9.5 -> 0.9.6, Commons Lang3 3.14.0 -> 3.18.0.
- The forces are applied in three layers because each covers a different
  resolution scope: the root buildscript, the app buildscript (it
  resolves separately from the root's), and the app's project
  configurations (`configurations.all`). The last layer was needed
  because the old versions also lived in the UTP test-platform tree
  (grpc -> Netty/Guava/Protobuf, Commons IO), which is a project
  configuration, not a buildscript classpath.
- Commons Lang3 3.18.0 is forced because Commons Compress 1.26.0 newly
  depends on Lang3 3.14.0 (1.21 did not), which has CVE-2025-48924.
- AGP stays 8.5.2: no newer AGP release bundles all patched versions.
  The next AGP upgrade should let the buildscript forces be dropped.
- Kotlin Gradle plugin 2.0.20 -> 2.4.21 (GHSA-r937-wjx7-w2jp,
  CVE-2026-53914). The bump required migrating `app/build.gradle.kts`
  first: `kotlinOptions { jvmTarget }` -> `compilerOptions` DSL
  (`jvmTarget.set(JvmTarget.JVM_17)`) and removing Compose
  `enableStrongSkippingMode` (strong skipping is now the default in
  the 2.4 compiler; the flag is a hard error, and there is no
  replacement).
- Hardcoded release keystore fallback password removed (ported from
  upstream PR #6, now merged upstream): `app/build.gradle.kts` no
  longer signs with a public default when `LITERATE_STORE_PASS` /
  `LITERATE_KEY_PASS` are unset — a release build without the secrets
  now fails fast with a clear error, for local builds as well as CI
  (the release workflow already failed fast; the build script is the
  part that was missing). Debug builds are unaffected.

### Changed

- Bytecode target 21 -> 17 (`sourceCompatibility`/`jvmTarget` 17;
  the JDK stays 21). Kotlin 2.4 compiles type-checking `when` to a
  `SwitchBootstraps.typeSwitch` invokedynamic at JVM target 21+
  (KT-78079), which the D8 bundled with AGP 8.5.2 cannot desugar
  below min-api 26, so the debug build failed at dexing. Targeting
  17 stops the lowering at the source.
- Four `remember { ... }` call sites rewritten (same values, same
  semantics) so the remembered value is an explicit local: the
  Compose lint bundled with Kotlin 2.4.21 newly flags them
  (`RememberReturnType`) when the lambda ends in a chained call
  (`.apply {}`, `.ifEmpty {}`, `List(48) {}`) — `PerpustakaanScreen`
  (saved order), `ProfilScreen` (collection order, favorite genres),
  `ProfileMusicSheets` (spectrum bar heights).

## [1.1.0] - 2026-11-29

First release of this fork (baseline: upstream `main` at the merge of
[upstream PR #2](https://github.com/Malfurra/literate/pull/2)).

### Added

- Multi-source novel and comic reader (Kotlin, Jetpack Compose,
  Material 3): novels, light novels, manga, manhwa, manhua and webtoons.
- Cloud account and guest mode via Supabase: collections, reading
  progress, profile, avatar, banner, bio and settings synchronisation.
- Email/password sign-in, email OTP verification, and native Google
  Sign-In via Credential Manager with a PKCE fallback.
- On-device ML Kit translation with a cloud fallback for Indonesian
  chapters.
- Offline downloads for novel and comic chapters.
- Verified self-update from signed GitHub Releases (package name and
  signing certificate are checked before install).

### Fixed

- OAuth sign-in now validates a random `state` value exactly once and
  never accepts implicit access tokens from the redirect.
- Image and media downloads re-validate every redirect hop against a
  private-address guard, and the guard now also blocks `172.16.0.0/12`
  and `::1`.

[Unreleased]: https://github.com/KanekiCraynet/literate/compare/v1.1.0...HEAD
[1.1.0]: https://github.com/KanekiCraynet/literate/releases/tag/v1.1.0
