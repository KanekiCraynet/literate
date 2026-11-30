![LITERATE — Novel and Comic Reader for Android](docs/assets/literate-banner.svg)

# LITERATE

[![CI](https://github.com/KanekiCraynet/literate/actions/workflows/ci.yml/badge.svg)](https://github.com/KanekiCraynet/literate/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/KanekiCraynet/literate)](https://github.com/KanekiCraynet/literate/releases/latest)
[![OpenSSF Scorecard](https://api.securityscorecards.dev/projects/github.com/KanekiCraynet/literate/badge)](https://securityscorecards.dev/viewer/?uri=github.com/KanekiCraynet/literate)

**LITERATE** is an Android reader for novels, light novels, manga, manhwa, manhua and
webtoons, built with Kotlin and Jetpack Compose. It aggregates catalogues from many
sources, translates chapters into Indonesian, synchronises collections and reading
progress to the cloud, works offline, and updates itself from signed GitHub Releases.

> **Status:** this project is under active development by a single maintainer.
> The documentation describes the code on `main` as it is today — including its
> known limitations. See [SECURITY.md](SECURITY.md) for the current security
> position and [docs/ci-cd.md](docs/ci-cd.md) for the build pipeline.

## Features

| Feature | Description |
| --- | --- |
| Multi-source catalogue | Novel and comic catalogues from many sources (SakuraNovel, NovelFire, Syosetsu, AkashicRecords, ZeroKaito, Umineko, KomikIndo, KeiyoushiComic, MangaDex, MangaPill, WebtoonsId, WeebCentral, Wurmz, Shinigami, Scribd, FlipHtml5, and more) |
| Novel and comic readers | Continuous chapter bridging, scroll restoration, and custom fonts |
| Smart bookshelf | A series is marked as read automatically when its final chapter is finished; reading progress is tracked per chapter |
| Cloud account and guest mode | Collections, reading progress, profile, avatar, banner, bio and settings synchronise through Supabase; signing out returns the app cleanly to guest mode |
| Email and Google sign-in | Email/password sign-in, email OTP verification (one-hour resend cooldown), and native Google Sign-In via Credential Manager with a PKCE fallback |
| Indonesian translation | On-device ML Kit translation with a cloud fallback for instant Indonesian chapters |
| Profile customisation | Cropped avatar and banner images, bio, and profile background music with synchronised lyrics |
| Offline downloads | Novel and comic chapters stored locally for offline reading |
| Verified auto-update | The app checks GitHub Releases and installs only APKs whose package name and signing certificate match the installed app |

## Architecture

```mermaid
flowchart TD
    UI["Jetpack Compose UI<br/>Screens, dialogs and components"]
    REPO["Repositories<br/>NovelRepository and ComicRepository"]
    SYNC["SupabaseSync<br/>Authentication and cloud sync"]
    STORE["GuestStorage<br/>Encrypted SharedPreferences"]
    VAULT["CryptoVault<br/>Android Keystore AES-256-GCM and PBKDF2"]
    CACHE["LiterateCache<br/>Adaptive RAM and disk cache"]
    DLM["DownloadManager<br/>Offline chapter storage"]
    UPD["AppUpdater<br/>Verified release downloads"]
    SRC["Catalogue sources<br/>Novel and comic scrapers"]
    SB["Supabase<br/>Auth, database and storage"]
    GH["GitHub Releases<br/>Signed APK distribution"]
    YT["YouTube and lyrics services<br/>Profile music"]
    TR["AutoTranslator<br/>ML Kit and cloud fallback"]

    UI --> REPO
    UI --> SYNC
    UI --> UPD
    UI --> YT
    REPO --> SRC
    REPO --> CACHE
    REPO --> DLM
    REPO --> TR
    SYNC --> SB
    SYNC --> STORE
    STORE --> VAULT
    UPD --> GH
```

| Component | Description |
| --- | --- |
| UI layer (Jetpack Compose) | Material 3 screens with AMOLED and multi-theme support |
| Repositories | `NovelRepository` and `ComicRepository` manage catalogues, bookshelves, reading progress, and genre scoring |
| Cloud sync and auth | `SupabaseSync` provides email/password auth, email OTP, native Google Sign-In, and profile, collection and settings synchronisation by short-interval polling |
| Security and encryption | `CryptoVault` (Android Keystore AES-256-GCM with PBKDF2-HMAC-SHA256), PKCE with OAuth `state` validation, SSRF and path-traversal guards, a hardened WebView, and APK signature verification |
| Multi-source APIs | Scrapers and cover resolvers for novel and comic sources |
| Translation and music | `AutoTranslator` (ML Kit with a multi-engine fallback) and `YouTubeMusicApi`, `LyricsApi` and `ProfileMusicPlayer` |
| Cache and offline | `LiterateCache` (adaptive RAM and disk cache) and `DownloadManager` for offline chapters |
| Auto-updater | `AppUpdater` checks GitHub Releases over HTTPS with a host allowlist, follows at most six redirects, and verifies the APK signature before installation |

## Tech Stack

| Area | Technology |
| --- | --- |
| Language | Kotlin 2.0.20 |
| UI | Jetpack Compose (BOM 2024.09.02), Material 3 |
| Build | Android Gradle Plugin 8.5.2, Gradle 9.5.0, Java 21 |
| Concurrency | Kotlin Coroutines 1.8.1 |
| Backend | Supabase (Auth, Postgres, Storage) over plain HTTPS — no Supabase SDK |
| Translation | Google ML Kit Translate 17.0.3 |
| Sign-in | AndroidX Credentials 1.3.0, Google ID 1.1.1, Play Services Auth 21.2.0 |
| Minimum / target SDK | 24 / 34 (`compileSdk` 34, `applicationId` `com.literate.novel`) |

## Getting Started

### Requirements

- JDK 17
- Android SDK with API level 34
- A Supabase project and a Google OAuth client (for cloud features only; the
  app also works in guest mode without them)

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

### Release signing

A release build is signed with `literate-release.jks`. In CI the keystore and
its passwords come from the repository secrets `RELEASE_KEYSTORE_BASE64`,
`LITERATE_STORE_PASS` and `LITERATE_KEY_PASS`. Note that on `main` a local
release build still falls back to a built-in default password when the
environment variables are absent; that fallback is insecure and is being
removed (see [upstream PR #6](https://github.com/Malfurra/literate/pull/6),
not yet ported to this fork). Set the secrets and rotate the keystore — see
[SECURITY.md](SECURITY.md).

## Project Structure

```text
app/src/main/java/com/literate/novel/
├── MainActivity.kt                  # App entry point, OAuth deep-link handler and navigation
├── data/
│   ├── AppUpdater.kt                # Verified GitHub Releases update checker and APK downloader
│   ├── AutoTranslator.kt            # On-device ML Kit and cloud fallback Indonesian translator
│   ├── ComicRepository.kt           # Comic catalogue, chapters, progress and cloud sync
│   ├── CryptoVault.kt               # Android Keystore AES-256-GCM and PBKDF2 encryption vault
│   ├── DownloadManager.kt           # Offline novel and comic chapter storage
│   ├── GuestStorage.kt              # Encrypted SharedPreferences persistence
│   ├── LiterateCache.kt             # Adaptive RAM and disk cache
│   ├── NovelModel.kt                # Domain models
│   ├── NovelRepository.kt           # Novel catalogue, bookshelf logic and genre normalisation
│   ├── ProfileMusicPlayer.kt        # Profile background music player
│   ├── SupabaseSync.kt              # Supabase Auth, REST and Storage synchronisation
│   └── *Api.kt                      # Novel, comic, music and lyrics source clients
├── notifications/                   # Local notification helpers
└── ui/
    ├── components/                  # Reusable UI widgets
    ├── dialogs/                     # Auth, rating and related dialogs
    ├── screens/                     # App screens (home, explore, comics, library, profile, readers)
    └── theme/                       # Material 3 colour tokens and themes
```

## Documentation

- [docs/](docs/) — maintainer manual: [architecture](docs/architecture.md),
  [development](docs/development.md), [CI/CD](docs/ci-cd.md),
  [security](docs/security.md) and [ADRs](docs/adr/).
- [CHANGELOG.md](CHANGELOG.md) — user-facing change history.
- [SUPPORT.md](SUPPORT.md) — where to ask questions.

## Security

LITERATE handles account credentials, cloud tokens and downloaded content, so
security is treated as a first-class concern. Highlights of the current
position:

- OAuth sign-in uses PKCE with a random `state` value that is validated and
  consumed exactly once; implicit access tokens from the redirect are never
  accepted (fixed in [upstream PR #2](https://github.com/Malfurra/literate/pull/2)).
- Image and media downloads re-validate every redirect hop against a
  private-address guard (fixed in [upstream PR #2](https://github.com/Malfurra/literate/pull/2)).
- Secrets are encrypted with Android Keystore AES-256-GCM before being stored
  (see [upstream PR #5](https://github.com/Malfurra/literate/pull/5), open —
  note that PR numbers here refer to `Malfurra/literate`, not this fork).
- The release keystore password fallback is being removed so that CI fails
  rather than signing with a known password (see [upstream PR #6](https://github.com/Malfurra/literate/pull/6), open).

Read [SECURITY.md](SECURITY.md) for the full picture, including known open
issues and how to report a vulnerability.

## Continuous Integration

Every pull request must pass CI (pin-check, Android Lint, unit tests and a
debug build, all in parallel, no secrets required). Releases are created
only from version tags (`vX.Y.Z`) or a manual dispatch — pushing to `main`
never creates a release. See [docs/ci-cd.md](docs/ci-cd.md) for the full
pipeline.

## Contributing

Contributions are welcome — bug reports, security fixes and small improvements
in particular. Please read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a
pull request.

## Licence

This repository has **no licence file**. That means the code is under the
default copyright of its author — all rights reserved — and it must not be
reused, redistributed or relicensed without the owner's permission. If you
intend to use this code in your own project, ask the owner first.
