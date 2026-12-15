# Architecture

LITERATE is a single-module Android app (`:app`, `com.literate.novel`)
written in Kotlin with Jetpack Compose (Material 3). There is no MVVM
layer, no dependency injection and no ViewModel — state lives in
singleton objects and repositories, and Compose screens read them
directly. That is the honest current state, not a design goal: see
"Known limitations" below.

## Module and package map

All Kotlin sources live under `app/src/main/java/com/literate/novel/`.

```text
com.literate.novel/
├── MainActivity.kt              # App entry point, OAuth deep-link handler, navigation
├── data/                        # Repositories, network clients, storage, sync
├── ui/
│   ├── components/              # Reusable Compose widgets
│   ├── dialogs/                 # Auth, bookmark, rating dialogs
│   ├── screens/                 # One file per screen
│   └── theme/                   # Material 3 colour tokens (Color.kt, Theme.kt)
├── notifications/               # Local notification helpers
└── res/                         # Android resources (drawables, strings, themes)
    ├── drawable/, mipmap-*/     # Launcher icon and artwork
    ├── raw/                     # PEM root certificates for TLS pinning checks
    ├── values/                  # strings.xml, themes.xml
    └── xml/                     # file_paths.xml, network_security_config.xml
```

### Entry point — `MainActivity.kt`

Owns the Compose navigation graph and the OAuth deep-link callback
(`literate://auth-callback`). It is also where the pending PKCE verifier
and OAuth `state` are completed after sign-in (see
`docs/security.md`).

### Data layer — `data/`

| File | Role |
| --- | --- |
| `NovelRepository.kt` (~2,150 lines) | Novel catalogue, bookshelf logic, reading progress, genre normalisation. The largest file in the repo. |
| `ComicRepository.kt` | Comic catalogue, chapters, progress, cloud sync |
| `SupabaseSync.kt` (~1,750 lines) | Supabase Auth (email/password, OTP, Google Sign-In), REST and Storage synchronisation by short-interval polling |
| `CryptoVault.kt` | Android Keystore AES-256-GCM + PBKDF2 encryption vault for tokens |
| `GuestStorage.kt` | Encrypted SharedPreferences persistence for guest mode |
| `LiterateCache.kt` | Adaptive RAM + disk cache |
| `DownloadManager.kt` | Offline novel/comic chapter storage |
| `AppUpdater.kt` | Checks GitHub Releases over HTTPS with a host allowlist, follows at most 6 redirects, verifies the APK signature before install |
| `AutoTranslator.kt` | On-device ML Kit translation with a cloud fallback |
| `NovelModel.kt` | Domain models |
| `LocalNovelChapters.kt` | Local chapter storage helpers |
| `SearchAliasHelper.kt` | Search alias/normalisation helpers |
| `ProfileMusicPlayer.kt` | Profile background music playback |
| `*Api.kt` | Source clients — see below |

### Catalogue sources — `data/*Api.kt`

Novel sources: `SakuraNovelApi`, `NovelFireApi`, `SyosetsuApi`,
`AkashicRecordsApi`, `ZeroKaitoApi`, `UminekoApi`, `ScribdApi`,
`FlipHtml5Api`. Comic sources: `KeiyoushiComicApi`, `KomikIndoApi`,
`MangaDexApi`, `MangaPillApi`, `WebtoonsIdApi`, `WeebCentralApi`,
`WurmzApi`, `ShinigamiApi`. Media/lyrics: `YouTubeMusicApi`,
`LyricsApi`. Each client scrapes its source over HTTPS and returns
catalogue/chapter data to the repositories. There is no shared
allowlist for the URLs these clients fetch — see `SECURITY.md`.

### UI layer — `ui/`

- `ui/screens/` — one file per screen: `BerandaScreen` (home),
  `JelajahScreen` (explore), `GlobalSearchScreen`, `PerpustakaanScreen`
  (library), `KomikScreen`, `ComicReaderScreen`, `ReaderScreen`,
  `DetailNovelScreen`, `ProfilScreen`, `EditProfilScreen`,
  `InformasiAkunScreen`, `NotifikasiScreen`, `PrivasiScreen`,
  `BantuanScreen` (help).
- `ui/components/` — reusable widgets: `CommonComponents`,
  `ManageableCollectionGrid`, `ImageCropDialog`, `ProfileMusicSheets`,
  `AppUpdateCard`, `LiterateIcons`.
- `ui/dialogs/` — `AuthDialogs`, `BookmarkDialog`, `RatingDialog`.
- `ui/theme/` — `Color.kt`, `Theme.kt` (AMOLED and multi-theme support).

### Notifications — `notifications/`

`LiterateNotificationManager`, `LiterateNotificationReceiver`,
`LiterateNotificationScheduler` — local notification helpers.

## Data flow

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

1. A screen asks a repository for catalogue/chapter data.
2. The repository checks `LiterateCache` (RAM/disk), then fetches from
   a source client (`*Api.kt`) or from local downloads
   (`DownloadManager`).
3. Reading progress and collections sync to Supabase through
   `SupabaseSync` (short-interval polling); in guest mode they persist
   locally in `GuestStorage`, encrypted by `CryptoVault`.
4. `AppUpdater` periodically checks GitHub Releases and installs only
   APKs whose package name and signing certificate match.

## Build configuration

- `build.gradle.kts` (root) and `app/build.gradle.kts` — Gradle Kotlin
  DSL. No version catalog (`gradle/libs.versions.toml` does not exist);
  versions are declared inline in `app/build.gradle.kts`.
- AGP 8.5.2, Gradle 9.5.0, Kotlin 2.4.21, bytecode target 17
  (`sourceCompatibility`/`jvmTarget` 17) on JDK 21, `compileSdk`/
  `targetSdk` 34, `minSdk` 24, `applicationId` `com.literate.novel`.
  The bytecode target is 17, not 21: Kotlin 2.4 compiles
  type-checking `when` to a `SwitchBootstraps.typeSwitch`
  invokedynamic at JVM target 21+ (KT-78079), which D8 cannot desugar
  below min-api 26.
- Release builds are minified (`isMinifyEnabled`), shrink resources,
  and are signed with `literate-release.jks` (see `docs/ci-cd.md`).
- `gradle.properties`: `android.useAndroidX=true`,
  `android.nonTransitiveRClass=true`, `kotlin.code.style=official`.

## Known limitations

- **No ViewModel / DI / MVVM.** Singleton objects hold state. Do not
  mistake this for a pattern to copy into new code — new screens should
  keep state as local as possible until a ViewModel layer exists.
- **No tests.** There is no `src/test` or `src/androidTest` directory.
  CI runs the (vacuous) unit-test job so the gate exists when the first
  test lands.
- **God objects.** `NovelRepository` (~2,150 lines) and `SupabaseSync`
  (~1,750 lines) are the two largest files; split them before adding
  more responsibilities to either.
- **No Gradle lockfile.** Resolved dependency versions are not pinned;
  the dependency graph is submitted to GitHub on every push to `main`
  (see `docs/ci-cd.md`) so Dependabot still sees the real graph.
