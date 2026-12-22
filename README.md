![LITERATE — Novel and Comic Reader for Android](docs/assets/literate-banner.svg)

# LITERATE

[![CI](https://github.com/KanekiCraynet/literate/actions/workflows/ci.yml/badge.svg)](https://github.com/KanekiCraynet/literate/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/KanekiCraynet/literate)](https://github.com/KanekiCraynet/literate/releases/latest)
[![OpenSSF Scorecard](https://api.securityscorecards.dev/projects/github.com/KanekiCraynet/literate/badge)](https://securityscorecards.dev/viewer/?uri=github.com/KanekiCraynet/literate)
[![OpenSSF Best Practices](https://www.bestpractices.dev/projects/18507/badge)](https://www.bestpractices.dev/projects/18507)

**LITERATE** is an Android reader for novels, light novels, manga, manhwa, manhua and
webtoons, built with Kotlin and Jetpack Compose. It aggregates catalogues from many
sources, translates chapters into Indonesian, synchronises collections and reading
progress to the cloud, works offline, and updates itself from signed GitHub Releases.

> **Status:** this project is under active development by a single maintainer.
> The documentation describes the code on `main` as it is today — including its
> known limitations. See [SECURITY.md](SECURITY.md) for the current security
> position and [docs/ci-cd.md](docs/ci-cd.md) for the build pipeline.

## Features

| Area | What you get |
| --- | --- |
| Readers | Novel and comic readers with continuous chapter bridging, scroll restoration and custom fonts |
| Bookshelf | A series is marked as read automatically when its final chapter is finished; reading progress is tracked per chapter |
| Cloud account and guest mode | Collections, reading progress, profile, avatar, banner, bio and settings synchronise through Supabase; signing out returns the app cleanly to guest mode |
| Sign-in | Email/password sign-in, email OTP verification (one-hour resend cooldown), and native Google Sign-In via Credential Manager with a PKCE fallback |
| Translation | On-device ML Kit translation with a cloud fallback for instant Indonesian chapters |
| Profile | Cropped avatar and banner images, bio, and profile background music with synchronised lyrics |
| Offline | Novel and comic chapters stored locally for offline reading |
| Updates | The app checks GitHub Releases and installs only APKs whose package name and signing certificate match the installed app |

### Sources

- **Novels:** Syosetsu, Kakuyomu, IndoWebNovel, RanahNovel, Kaori Translation, RueNovel, NovelVibes, LightNovelsTranslations, LightNovelsAI
- **Comics:** Shinigami, KomikIndo, Kiryuu, Ikiru, BacaKomik, Wurmz, Komiku, MangaDex, Webtoons ID, WeebCentral, MangaPill, MangaSusuku, nhentai (adult, age-gated)

## Tech Stack

| Area | Technology |
| --- | --- |
| Language | Kotlin 2.4.21 |
| UI | Jetpack Compose (BOM 2024.09.02), Material 3 |
| Build | Android Gradle Plugin 8.13.2, Gradle 9.5.0, JDK 21, bytecode target 17 |
| Concurrency | Kotlin Coroutines 1.8.1 |
| Backend | Supabase (Auth, Postgres, Storage) over plain HTTPS — no Supabase SDK |
| Translation | Google ML Kit Translate 17.0.3 |
| Sign-in | AndroidX Credentials 1.3.0, Google ID 1.1.1, Play Services Auth 21.2.0 |
| Minimum / target SDK | 24 / 36 (`compileSdk` 37, `applicationId` `com.literate.novel`) |

## Quick Start

### Requirements

- JDK 21 (Temurin — the same major CI uses; JDK 17 does not compile this project)
- Android SDK with API level 37
- A Supabase project and a Google OAuth client — only for cloud features; the
  app also works in guest mode without them

### 1. Clone the repository

```bash
git clone https://github.com/KanekiCraynet/literate.git
cd literate
```

### 2. Configure local credentials

Create `local.properties` in the project root (it is excluded from version
control by `.gitignore`):

```properties
SUPABASE_URL=https://<your-project-ref>.supabase.co
SUPABASE_ANON_KEY=<your-supabase-publishable-anon-key>
GOOGLE_WEB_CLIENT_ID=<your-google-web-client-id>.apps.googleusercontent.com
```

The same three values can also be supplied as environment variables, which take
precedence over `local.properties`. Without them the app still builds and runs,
but cloud features are unavailable.

### 3. Build and run

```bash
# Debug build — needs no secrets
./gradlew :app:assembleDebug

# Release build — needs the release keystore and its passwords
./gradlew :app:assembleRelease
```

Or download the latest pre-built `LITERATE.apk` from the
[GitHub Releases](https://github.com/KanekiCraynet/literate/releases/latest) page.

> Release signing uses `literate-release.jks` with passwords from the
> environment (`LITERATE_STORE_PASS` / `LITERATE_KEY_PASS`). A local build
> still falls back to a built-in default password when they are absent —
> that fallback is insecure and is being removed (see
> [upstream PR #6](https://github.com/Malfurra/literate/pull/6), not yet
> ported to this fork). Never run `assembleRelease` locally without the
> environment variables set. See [docs/ci-cd.md](docs/ci-cd.md) and
> [SECURITY.md](SECURITY.md).

The full local guide — tests, lint, common problems — is in
[docs/development.md](docs/development.md).

## Architecture

Single-module app (`:app`, `com.literate.novel`): Jetpack Compose UI on top of
`NovelRepository` / `ComicRepository`, `SupabaseSync` for auth and cloud sync,
`CryptoVault` (Android Keystore) for token storage, `LiterateCache` and
`DownloadManager` for offline reading, and `AppUpdater` for verified
self-updates. There is no ViewModel / DI / MVVM layer — state lives in
singleton objects and repositories. See
[docs/architecture.md](docs/architecture.md) for the package map, the data-flow
diagram, the build configuration and the known limitations.

## Documentation

| Document | What it answers |
| --- | --- |
| [docs/architecture.md](docs/architecture.md) | How is the app structured — packages, components, data flow? |
| [docs/development.md](docs/development.md) | How do I build, test and lint the app locally? |
| [docs/ci-cd.md](docs/ci-cd.md) | What runs in CI, how do I cut a release, what if it fails? |
| [docs/security.md](docs/security.md) | What is the threat model — signing, provenance, secrets, what CI checks? |
| [docs/adr/](docs/adr/) | Architecture Decision Records — why things are the way they are |
| [CHANGELOG.md](CHANGELOG.md) | User-facing change history |
| [CONTRIBUTING.md](CONTRIBUTING.md) | How to contribute |
| [SECURITY.md](SECURITY.md) | Supported versions, how to report a vulnerability |
| [SUPPORT.md](SUPPORT.md) | Where to ask questions |

One rule: each topic lives in exactly one place. This README is the overview
and quick start — the `docs/` folder is the manual. If a doc and a workflow
disagree, the workflow is right and the doc is a bug.

## Security

- OAuth sign-in uses PKCE with a random `state` value, validated and consumed
  exactly once; implicit access tokens from the redirect are never accepted
  (merged, [upstream PR #2](https://github.com/Malfurra/literate/pull/2)).
- Image and media downloads re-validate every redirect hop against a
  private-address guard (merged, [upstream PR #2](https://github.com/Malfurra/literate/pull/2)).
- Tokens are encrypted with Android Keystore AES-256-GCM before storage —
  but `CryptoVault` still stores them **unencrypted if encryption fails**
  (fail-open), a known open issue tracked in
  [upstream PR #5](https://github.com/Malfurra/literate/pull/5).
- The release keystore password fallback is being removed so the build fails
  rather than signing with a known password (open,
  [upstream PR #6](https://github.com/Malfurra/literate/pull/6)).

PR numbers here refer to `Malfurra/literate` (upstream), not this fork. Read
[SECURITY.md](SECURITY.md) for the full picture, including known open issues
and how to report a vulnerability.

## Continuous Integration

Every pull request must pass CI (action pin-check, Android Lint, unit tests
and a debug build, all in parallel, no secrets required). Releases are created
only from version tags (`vX.Y.Z`) or a manual dispatch — pushing to `main`
never creates a release. See [docs/ci-cd.md](docs/ci-cd.md) for the full
pipeline.

## Contributing

Contributions are welcome — bug reports, security fixes and small improvements
in particular. Please read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a
pull request.

## Licence

This project is licensed under the Apache License, Version 2.0 — see the
[LICENSE](LICENSE) file for the full text. Bundled third-party components
keep their own licences (for example the prebuilt VoxNexus engine under
`third_party/voxnexus-mt/`, MIT); those licence files travel with the
components they cover.
