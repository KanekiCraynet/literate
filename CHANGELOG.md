# Changelog

All notable user-facing changes to this project are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project uses tag-derived versions: the release tag `vX.Y.Z` is the
source of truth for `versionName` and `versionCode` (see `docs/ci-cd.md`).

## [Unreleased]

### Added

- Industry-standard CI/CD: `ci.yml` (pin-check, lint, unit tests, debug
  build), Dependency Review, Dependency Submission, OpenSSF Scorecard,
  CodeQL default setup, secret scanning with push protection, private
  vulnerability reporting, and branch/tag rulesets.
- Release provenance: Sigstore/SLSA attestations and `SHA256SUMS.txt`
  on every release.
- Documentation restructure: `docs/` guide (architecture, development,
  CI/CD, security, ADRs), issue forms, pull request template,
  code of conduct, changelog and support guide.

### Security

- Dependency vulnerabilities: 64 open Dependabot alerts addressed
  (except the Kotlin Gradle plugin alert, see below).
  OkHttp forced 3.0.0 -> 4.12.0 and Okio 1.6.0 -> 3.6.0 (ML Kit
  Translate 17.0.3, the latest release, still depends on the old
  versions). AGP 8.5.2 buildscript transitives forced to patched
  versions: Netty 4.1.93 -> 4.1.137.Final, BouncyCastle 1.77 -> 1.85,
  Guava 32.0.1-jre -> 33.7.2-jre, Protobuf 3.22.3 -> 3.25.5,
  Commons IO 2.13.0 -> 2.14.0, Commons Compress 1.21 -> 1.26.0,
  JDOM 2.0.6 -> 2.0.6.1, jose4j 0.9.5 -> 0.9.6. AGP itself stays
  8.5.2; the next AGP upgrade should drop the buildscript forces.
  Not fixed: Kotlin Gradle plugin 2.0.20 (GHSA-r937-wjx7-w2jp) —
  the fix needs Kotlin >= 2.4.20, but Kotlin 2.4 turns the
  deprecated `kotlinOptions { jvmTarget }` and Compose
  `enableStrongSkippingMode` build-script APIs into hard errors,
  so the bump first requires migrating app/build.gradle.kts to the
  `compilerOptions` DSL and Compose `featureFlags`.
- Buildscript forces mirrored into the app project's buildscript
  classpath (it resolves separately from the root's; without the
  mirror the old versions stayed in the dependency graph and the
  alerts stayed open). Commons Lang3 forced to 3.18.0: Commons
  Compress 1.26.0 newly depends on Lang3 3.14.0 (1.21 did not),
  which introduced CVE-2025-48924.
- Same versions also forced in the app project's configurations
  (`configurations.all`): the UTP test-platform tree (grpc ->
  Netty/Guava/Protobuf, Commons IO) lives in a project
  configuration (androidTest runtime), not in any buildscript
  classpath, so the buildscript forces alone could not remove the
  old versions from the graph.

## [1.0.3] - 2026-11-30

Baseline version of this fork (the current default `versionName` in
`app/build.gradle.kts`). The app as it stands:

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
  private-address guard.
