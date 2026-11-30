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
