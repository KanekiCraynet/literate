# LITERATE — Novel & Comic Reader App

An Android novel, light novel, manga, manhwa, and webtoon reader built with Kotlin and Jetpack Compose, featuring multi-source catalogs, automatic Indonesian translation, offline caching, and GitHub Releases auto-updates.

```
     /\_/\     ♡     read every chapter,
    ( ˶• ༝ •˶)づ━☆  escape into new worlds
    /つ  ♡  \        with stories & coffee ☕
   (  づ   づ )      for every late-night reader!
```

## Architecture

| Component | Description |
|-----------|-------------|
| UI Layer (Jetpack Compose) | Material 3 AMOLED dark screens for Home, Explore, Comics, Library, Profile, and Readers |
| Repositories | `NovelRepository` and `ComicRepository` managing catalogs, bookshelves, and progress |
| Multi-Source APIs | Scrapers & resolvers for novel and comic sources (`SakuraNovelApi`, `NovelFireApi`, `KomikIndoApi`, `MangaPillApi`, etc.) |
| Translation & Music | `AutoTranslator` for chapter translation, plus `YouTubeMusicApi`, `LyricsApi`, and `ProfileMusicPlayer` |
| Storage & Cache | `GuestStorage` (`SharedPreferences`), `LiterateCache`, `ImageCache`, and `DownloadManager` |
| Auto-Updater | `AppUpdater` checking GitHub Releases (`Malfurra/literate`) with background APK download |

## Build & CI/CD

### Android Configuration

```
applicationId = com.literate.novel
minSdk        = 24
targetSdk     = 34
compileSdk    = 34
javaVersion   = 21
```

### GitHub Actions

```
Workflow : .github/workflows/build-apk.yml
Trigger  : push to main / master, or workflow_dispatch
Output   : Signed & R8-optimized LITERATE.apk published to GitHub Releases
```

## Project Structure

```
app/src/main/java/com/literate/novel/
├── MainActivity.kt                  # App entry point, navigation pager, drawer & updater trigger
├── data/
│   ├── AppUpdater.kt                # GitHub Releases update checker & background APK downloader
│   ├── AutoTranslator.kt            # Automatic Indonesian chapter translation
│   ├── ComicRepository.kt           # Comic catalog, chapters & bookshelf state
│   ├── DownloadManager.kt           # Chapter download management
│   ├── GuestStorage.kt              # Local SharedPreferences persistence
│   ├── LiterateCache.kt             # Disk & memory caching
│   ├── NovelRepository.kt           # Novel catalog, progress & favorite genre scoring
│   └── *Api.kt                      # Novel, comic, music & lyrics API clients
└── ui/
    ├── components/                  # Reusable UI widgets (AppUpdateCard, ManageableCollectionGrid, etc.)
    ├── dialogs/                     # Authentication dialogs
    ├── screens/                     # App screens (Beranda, Jelajah, Komik, Perpustakaan, Profil, Reader)
    └── theme/                       # Material 3 AMOLED theme & color tokens
```

## Key Features

| Feature | Description |
|---------|-------------|
| Unified Reader | Dedicated `ReaderScreen` (novels) and `ComicReaderScreen` (manga/manhwa/webtoon) with fullscreen & keep-screen-on support |
| Library & Collection | Save items directly, multi-select delete with confirmation, and drag-and-drop grid reordering |
| Accurate Genre Discovery | Expanded genre filters across novels/comics and weighted Favorite Genres based on reading activity |
| Profile Customization | Custom avatar/banner cropper, bio, and profile background music with synced lyrics |
| In-App Auto-Update | Checks latest GitHub Release, displays live download speed/progress, supports cancel & background download |

## Getting Started

1. Clone the repository:

```bash
git clone https://github.com/Malfurra/literate.git
cd literate
```

2. Build the release APK using Gradle Wrapper (JDK 21 required):

```bash
./gradlew assembleRelease
```

3. Or download the latest pre-built `LITERATE.apk` directly from the [GitHub Releases](https://github.com/Malfurra/literate/releases/latest) page.
