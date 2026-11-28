# LITERATE — Novel & Comic Reader App

An Android novel, light novel, manga, manhwa, and webtoon reader built with Kotlin and Jetpack Compose, featuring multi-source catalogs, automatic Indonesian translation, cloud account sync, hardware-adaptive performance (from 2 GB RAM phones to flagship devices), offline downloads, and signed GitHub Releases auto-updates.

```
     /\_/\     ♡     read every chapter,
    ( ˶• ༝ •˶)づ━☆  escape into new worlds
    /つ  ♡  \        with stories & coffee ☕
   (  づ   づ )      for every late-night reader!
```

## Architecture

| Component | Description |
|-----------|-------------|
| UI Layer (Jetpack Compose) | Material 3 AMOLED & multi-theme screens with `@Immutable` models and Strong Skipping for zero-jank scrolling |
| Repositories | `NovelRepository` and `ComicRepository` managing catalogs, smart bookshelves, reading progress, and normalized genre scoring |
| Cloud Sync & Auth | `SupabaseSync` providing Email/Password auth, 2-step Email OTP (MFA), Native Google Sign-In (`CredentialManager` + PKCE fallback), and real-time profile/collection/settings sync |
| Security & Encryption | `CryptoVault` (Android Keystore AES-256-GCM + PBKDF2-HMAC-SHA256), PKCE deep-link verification, SSRF/path-traversal guards, hardened WebView, and APK signature verification |
| Multi-Source APIs | Scrapers & cover resolvers for novel and comic sources (`SakuraNovelApi`, `NovelFireApi`, `SyosetsuApi`, `AkashicRecordsApi`, `KomikIndoApi`, `KeiyoushiComicApi`, `MangaPillApi`, `WebtoonsIdApi`, `WurmzApi`, `WeebCentralApi`) |
| Translation & Music | `AutoTranslator` (ML Kit + multi-engine fallback) for instant Indonesian chapters, plus `YouTubeMusicApi`, `LyricsApi`, and `ProfileMusicPlayer` |
| Adaptive Cache & Offline | `LiterateCache` (hardware-adaptive RAM LRU `10–96 MB` + `150 MB` disk cache + `onTrimMemory` eviction), `GuestStorage`, and `DownloadManager` |
| Auto-Updater | `AppUpdater` checking GitHub Releases (`Malfurra/literate`) with HTTPS host pinning, size caps, and v2/v3 APK signature verification |

## Key Features

| Feature | Description |
|---------|-------------|
| Unified Novel & Comic Reader | Dedicated `ReaderScreen` and `ComicReaderScreen` with continuous chapter bridging, per-novel word replacement, custom `.ttf`/`.otf` fonts, fullscreen, and exact scroll restoration |
| Smart Reading Lifecycle | Automatically marks series as **Finished** when the final chapter reaches `100%`, and automatically reverts **Ongoing** series back to **Currently Reading** when new chapters release |
| Cloud Account & Clean Guest Mode | Seamless sync of collections, reading progress, avatar, banner, bio, profile music, and app/privacy/notification settings; logging out cleanly resets local state to Guest mode |
| Native Google & Secure Email Auth | In-app Google account picker via Android Credential Manager (with Chrome Custom Tabs PKCE fallback), real-time username availability check, 2FA Email OTP, and 1-hour email cooldown protection |
| Hardware-Adaptive Smoothness | Dynamically scales memory cache, bitmap color config (`RGB_565` / `ARGB_8888`), and download concurrency to run smoothly on 2 GB RAM devices while maximizing speed on 8–16 GB+ RAM devices |
| Profile Customization | Sequential UIDs, custom cropped avatar & banner images/colors, bio, and 30-second profile background music trimmer with synced lyrics |
| In-App Verified Auto-Update | Live download speed & progress bar, cancelable background download, and cryptographic certificate check before installation |

## Project Structure

```
app/src/main/java/com/literate/novel/
├── MainActivity.kt                  # App entry point, OAuth deep-link handler, memory trim hook & navigation
├── data/
│   ├── AppUpdater.kt                # Verified GitHub Releases update checker & APK downloader
│   ├── AutoTranslator.kt            # On-device ML Kit & cloud fallback Indonesian translator
│   ├── ComicRepository.kt           # Comic catalog, chapters, progress & cloud sync integration
│   ├── CryptoVault.kt               # Android Keystore AES-256-GCM & PBKDF2 encryption vault
│   ├── DownloadManager.kt           # Sanitized offline novel & comic chapter storage
│   ├── GuestStorage.kt              # Encrypted SharedPreferences persistence & cooldown tracking
│   ├── LiterateCache.kt             # Hardware-adaptive 2-layer RAM + Disk cache
│   ├── NovelModel.kt                # @Immutable domain models for Compose skippability
│   ├── NovelRepository.kt           # Novel catalog, smart completion logic & genre normalization
│   ├── ProfileMusicPlayer.kt        # Hardened 30s profile audio player
│   ├── SupabaseSync.kt              # Supabase Auth, REST & Storage cloud synchronization
│   └── *Api.kt                      # Novel, comic, music & lyrics source clients
└── ui/
    ├── components/                  # Reusable UI widgets (CommonComponents, ProfileMusicSheets, ImageCropDialog, etc.)
    ├── dialogs/                     # AuthDialogs (Login, Sign Up, Native Google, OTP, Post-Login Username), RatingDialog
    ├── screens/                     # App screens (Beranda, Jelajah, Komik, Perpustakaan, Profil, EditProfil, Reader, ComicReader)
    └── theme/                       # Material 3 AMOLED & multi-theme color tokens
```

## Build & CI/CD

### Android Configuration

```
applicationId = com.literate.novel
minSdk        = 24
targetSdk     = 34
compileSdk    = 34
javaVersion   = 21
```

### Local Environment (`local.properties`)

Create `local.properties` in the project root (excluded via `.gitignore`):

```properties
SUPABASE_URL=https://<your-project-ref>.supabase.co
SUPABASE_ANON_KEY=<your-supabase-publishable-anon-key>
GOOGLE_WEB_CLIENT_ID=<your-google-web-client-id>.apps.googleusercontent.com
```

### GitHub Actions (`build-apk.yml`)

- **Workflow:** `.github/workflows/build-apk.yml`
- **Trigger:** Push to `main` / `master`, or manual `workflow_dispatch`
- **Output:** Signed & R8-minified `LITERATE.apk` published directly to GitHub Releases
- **Repository Secrets (`Settings → Secrets and variables → Actions`):**
  - `SUPABASE_URL`
  - `SUPABASE_ANON_KEY`
  - `GOOGLE_WEB_CLIENT_ID`
  - `RELEASE_KEYSTORE_BASE64` *(Base64-encoded `literate-release.jks` to preserve APK signature across updates)*
  - `LITERATE_STORE_PASS` / `LITERATE_KEY_PASS` *(optional if using custom keystore passwords)*

## Getting Started

1. Clone the repository:

```bash
git clone https://github.com/Malfurra/literate.git
cd literate
```

2. Add your `local.properties` configuration, then build the release APK using Gradle Wrapper (JDK 21 required):

```bash
./gradlew assembleRelease
```

3. Or download the latest pre-built `LITERATE.apk` directly from the [GitHub Releases](https://github.com/Malfurra/literate/releases/latest) page.
