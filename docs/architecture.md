# Architecture

LITERATE is a single-module Android app (`:app`, `com.literate.novel`)
written in Kotlin with Jetpack Compose (Material 3). There is no
dependency injection framework. State historically lived in singleton
objects that Compose screens read directly; that is being migrated
screen by screen to ViewModels — see "UI state pattern" below and
"Known limitations" for what has not moved yet.

## Module and package map

All Kotlin sources live under `app/src/main/java/com/literate/novel/`.

```text
com.literate.novel/
├── MainActivity.kt              # App entry point, OAuth deep-link handler, navigation
├── core/
│   └── network/                 # Shared HTTPS policy (SafeHttps)
├── data/                        # Repositories, network clients, storage, sync
├── ui/
│   ├── components/              # Reusable Compose widgets
│   ├── dialogs/                 # Auth, bookmark, rating dialogs
│   ├── screens/                 # One file per screen
│   ├── viewmodel/               # Screen ViewModels + UiState (migration in progress)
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
| `NovelRepository.kt` (~1,000 lines) | Novel catalogue, bookshelf logic, reading progress, genre normalisation |
| `ComicRepository.kt` | Comic catalogue, chapters, progress, cloud sync |
| `SupabaseSync.kt` (~1,300 lines) | Supabase Auth (email/password, OTP, Google Sign-In), REST and Storage synchronisation by short-interval polling; cloud writes live in `CloudWriteSync.kt` |
| `CryptoVault.kt` | Android Keystore AES-256-GCM + PBKDF2 encryption vault for tokens |
| `GuestStorage.kt` | SharedPreferences persistence for guest mode (secrets via `CryptoVault`), Room dual-write for shelves/progress |
| `LiterateCache.kt` | Adaptive RAM + disk cache |
| `DownloadManager.kt` (~1,300 lines) | Offline novel/comic chapter storage; the WorkManager queue lives in `DownloadWorkScheduler.kt`, SAF export in `DownloadExporter.kt` |
| `AppUpdater.kt` | Checks GitHub Releases over HTTPS with a host allowlist, follows at most 6 redirects, verifies the APK signature before install |
| `AutoTranslator.kt` | On-device ML Kit translation with a cloud fallback |
| `NovelModel.kt` | Domain models |
| `SearchAliasHelper.kt` | Search alias/normalisation helpers |
| `ProfileMusicPlayer.kt` | Profile background music playback |
| `*Api.kt` | Source clients — see below |

### Catalogue sources — `data/*Api.kt`

Novel sources: `SyosetsuApi`, `KakuyomuApi`, `IndoWebNovelApi`,
`RanahNovelApi`, `KaoriTranslationApi`, `RueNovelApi`,
`EnglishNovelProviders` (NovelVibes, LightNovelsAI,
LightNovelsTranslations), `ScribdApi`, `FlipHtml5Api`. Comic
sources: `KeiyoushiComicApi`, `KomikIndoApi`, `BacaKomikApi`,
`MangaDexApi`, `MangaPillApi`, `WebtoonsIdApi`, `WeebCentralApi`,
`WurmzApi`, `ShinigamiApi`, `MangaSusukuApi`, `KiryuuApi`,
`IkiruApi`, `NHentaiApi`. Media/lyrics: `MusicCatalogApi`,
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

## UI state pattern

New and migrated screens follow one pattern, based on the official
Android app-architecture guidance (UI layer, ViewModel, unidirectional
data flow). `NotifikasiScreen` + `NotifikasiViewModel` is the pilot;
copy its shape, not the singleton access in unmigrated screens.

- One `StateFlow<XUiState>` per screen. `XUiState` is an immutable
  `data class`; loading/error/message are fields, not separate flows,
  unless the data is genuinely unrelated.
- The ViewModel is the writer of its screen's state. The composable
  renders `UiState` and forwards events; it never reads or writes
  singleton repositories (`NovelRepository`, `SupabaseSync`,
  `GuestStorage`, `ComicRepository`) directly. A migrated screen that
  reintroduces a singleton import fails review.
- Events are plain verb functions on the ViewModel
  (`onNewChapterChange`, `onSaveClick`), not a sealed Intent/MVI
  hierarchy. One-shot effects (snackbar text, navigation) stay in the
  composable or as state fields the UI consumes and clears.
- Platform effects that need an Activity (permission launchers, file
  pickers) stay in the composable; only their results are forwarded
  to the ViewModel as events.
- Dependencies are constructor-injected lambdas/interfaces, plus a
  small manual `factory()` (`viewModelFactory { initializer { } }`)
  when a Context-bound collaborator is needed. A collaborator that
  must never be skipped (e.g. schedule sync) has no default, so
  forgetting it fails compilation instead of failing silently.
  Defaults that point at a legacy singleton are a strangler
  transition only; the target shape is a repository interface behind
  the same seams. No Hilt until manual factories demonstrably hurt;
  introducing DI mid-migration mixes two changes.
- There is no NavHost yet, so ViewModels are Activity-scoped and
  outlive one visit to their screen. A screen whose underlying data
  can change elsewhere (cloud sync, account reset) refreshes on entry
  (`LaunchedEffect(Unit) { viewModel.onRefresh() }`) so it never
  renders or overwrites newer data with a stale copy.
- Pager-tab variant (Perpustakaan): when a tab's data can change
  while it is visible, bridge the singletons' snapshot state with
  `snapshotFlow` behind an injected `Flow` seam and reload on each
  emission, instead of refresh-on-entry alone. Gate collection to
  the active tab — start on activation, cancel on leaving and on
  dispose (`DisposableEffect` onDispose, because a far tab jump
  disposes the screen without the active flag flipping) — because
  an Activity-scoped collector otherwise reloads on the main thread
  for background changes on other tabs. The seam must emit an
  initial value on collect (`snapshotFlow` does) and that emission
  is the activation reload: no explicit reload, no `drop(1)`, so no
  change can fall between an explicit reload and subscription
  actually starting. Activation is that tab's
  entry refresh; do not also call `onRefresh()` on composition, or
  the first visit loads repeatedly. Reloads must not reorder under
  an in-flight drag, and must prune selections for removed items.
- Every migrated screen ships JVM unit tests for its ViewModel with
  fake seams, asserting `uiState.value` after each event.

- Detail overlay variant: an AnimatedContent overlay whose view key
  carries an entity id composes the outgoing and incoming screens
  together during the transition, so its ViewModel is keyed per
  entity (`viewModel(key = "detail_<novelId>")`) instead of one
  Activity-scoped instance reset per entity — a reset would make the
  outgoing screen render the incoming entity. Keying alone is not
  enough: the id passed to the screen must be derived from the
  AnimatedContent view key, not current navigation state, or the
  outgoing composition receives the incoming id. Keyed instances stay
  in the Activity store for the session, so dispose cancels
  collection and resets transient state (dialogs, queries,
  spoilers) to match the pre-ViewModel remember reset. Data that
  changes while visible (chapter loading, downloads, bookmark and
  review edits) uses the same snapshotFlow bridge as Perpustakaan,
  gated to entry/dispose with the initial emission as entry reload.

- Reader variant: Reader is swapped in directly for a
  (novel, initial chapter) target, not an AnimatedContent
  overlay, but its ViewModel is still keyed per target
  (`viewModel(key = "reader_<novelId>_<initialChapter>")`) so a
  different target gets its own instance and the outgoing one is
  cancelled on dispose instead of being reset under the new
  target; chapter changes inside one visit stay in the same
  instance, and entry resets to the entry target. Scroll state,
  keep-screen-on, and system bars stay in the composable; only
  their results (scroll position, near-end-of-stream) are
  forwarded as events. Every asynchronous writer (chapter load
  with progressive partial text, title translation, auto-append,
  next-page navigation) carries a generation guard bumped on
  chapter change, retry, and leave, so a superseded attempt that
  ignores cancellation cannot overwrite the current chapter.
  Reader has no one-shot message surface, so there is no message
  state; the active gate drops late async results after leave.
  The saved scroll position is kept out of UiState so debounced
  scroll saves do not recompose the reader while scrolling.

Migration order (strangler, one screen per PR, no visible behaviour
change): Notifikasi (done, pilot) → Privasi (done) → Perpustakaan (done) → Detail (done) →
Reader (done) → Komik catalog (done) → ComicReader, Profil and
EditProfil (done) → Beranda, Jelajah, GlobalSearch,
InformasiAkun, Bantuan (done) → comic detail and the auth
dialogs (done, seam-only ViewModels: form/detail state stays
where it was, the ViewModel fronts the singleton calls). No
screen, dialog, or component reads the four repository
singletons the metric counts (`ComicRepository`,
`NovelRepository`, `GuestStorage`, `SupabaseSync`) directly
any more (`ui_direct_singleton_refs` is 0 and
`scripts/architecture_metrics.py --check` enforces that
boundary in CI). Other data singletons (`DownloadManager`,
`AppUpdater`, `ProfileMusicPlayer`, …) are still called
directly from the UI and are outside this metric.
The singleton behind a migrated screen is replaced only after
the screen no longer reads it directly.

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
  DSL. All dependency and plugin versions live in the version
  catalog (`gradle/libs.versions.toml`); the root build applies
  plugins by catalog alias so no version is declared twice.
  Buildscript CVE forces are duplicated in the root and app
  builds on purpose (separate classpaths) and must stay in sync.
- AGP 8.13.2, Gradle 9.5.0, Kotlin 2.4.21, bytecode target 17
  (`sourceCompatibility`/`jvmTarget` 17) on JDK 21, `compileSdk`
  37 (required by OkHttp 5.5.1 AAR metadata), `targetSdk` 36,
  `minSdk` 24, `applicationId` `com.literate.novel`.
  The bytecode target is 17, not 21: Kotlin 2.4 compiles
  type-checking `when` to a `SwitchBootstraps.typeSwitch`
  invokedynamic at JVM target 21+ (KT-78079), which D8 cannot desugar
  below min-api 26.
- Release builds are minified (`isMinifyEnabled`), shrink resources,
  and are signed with `literate-release.jks` (see `docs/ci-cd.md`).
- `gradle.properties`: `android.useAndroidX=true`,
  `android.nonTransitiveRClass=true`, `kotlin.code.style=official`.

## Startup

Synchronous main-thread work before the first frame is kept to
what the first frame renders from: `GuestStorage.init` +
`NovelRepository.initGuestData` (preference snapshot: theme,
profile, shelves) and context-only inits (`LiterateCache`,
`DownloadManager`, `AgeGate`, `ResilientHttp`) that queue their
disk work on background scopes. Notification alarm re-arming and
the realtime sync loop start after the first frame is posted
(`window.decorView.post` in `MainActivity`); the VoxNexus model
probe (file stats + marker read) runs on its IO scope.

`androidx.profileinstaller` 1.4.1 ships with a hand-authored
seed baseline profile
(`app/src/main/baselineProfiles/baseline-prof.txt` +
`startup-prof.txt`, entry-path classes only:
`LiterateApplication`, `MainActivity`, and a few repository /
theme classes). It is **not** device-generated: no
Macrobenchmark or `BaselineProfileRule` run produced it, there
is no `baselineprofile` module in `settings.gradle.kts` (only
`:app` and `:fuzz`), and no benchmark dependency is declared.
It covers only the classes listed, so do not claim measured
startup improvement from it. Replace it with a generated
profile when a device run is available.

Generating the real profile (remains **partial/unmeasured**;
no suitable device was available for the 23 Dec 2026 passes,
and InstaBox/JVM timings never count as startup evidence).
`BaselineProfileRule` collection is supported on Android 13
(API 33)+ without root, or on a rooted device/emulator running
Android 9 (API 28)+; benchmark numbers for a claim must come
from a physical device:

1. Add a `:baselineprofile` module (Android Studio Baseline
   Profile Generator template, or manually: `com.android.test`
   plugin + `androidx.baselineprofile` plugin +
   `androidx.benchmark:benchmark-macro-junit4`, with
   `targetProjectPath = ":app"`), include it in
   `settings.gradle.kts`, apply the `androidx.baselineprofile`
   plugin to `:app` as well, and add
   `baselineProfile(project(":baselineprofile"))` to `:app`
   dependencies — that app-side plugin is what registers the
   generation tasks on `:app`.
2. Write the generator with `BaselineProfileRule.collect`:
   a startup journey (cold-start `MainActivity`, first frame,
   one Beranda scroll) with `includeInStartupProfile = true`,
   kept separate from any non-startup critical journey.
3. Attach the device and run
   `./gradlew :app:generateBaselineProfile` (or the
   variant task, e.g. `:app:generateReleaseBaselineProfile`,
   when `mergeIntoMain` is false). With
   `saveInSrc` the plugin writes the generated
   `baseline-prof.txt`/`startup-prof.txt` under
   `app/src/<variant>/generated/baselineProfiles/`; commit that
   generated output and delete the hand-written seed so only
   one profile source ships.
4. Measure on the same physical device with a
   `MacrobenchmarkRule` startup test (`StartupMode.COLD`,
   `StartupTimingMetric`, at least 10 iterations) comparing
   `CompilationMode.None()` against
   `CompilationMode.Partial(baselineProfileMode = Require)`
   (`UseIfAvailable` would silently pass without a profile).
   Record device model, API level, build variant, and the
   median time-to-initial-display for both modes in the PR;
   only that comparison counts as measured startup.

## Incremental rewrite

The rewrite is strangler-style: one measurable boundary per PR, no
behaviour change unless the PR says so. Run:

```bash
python3 scripts/architecture_metrics.py --check
```

Phase 1 moved the shared HTTPS policy from `ui/components/ImageCache` to
`core/network/SafeHttps`. Data-to-UI network references went from 36 to 0.
Phase 2 moved theme application into `LiterateTheme`, so total data-to-UI
references are now 0 and `--check` enforces that boundary. Phase 3 added
the `ComicSource` contract and `ComicSourceRegistry` under `data/source`:
all comic providers register id/chapter prefixes, hosts, adult flag, and
search priority in one place, and detail/chapter dispatch resolves through
the registry instead of prefix/host conditional chains. Kiryuu joined
through the registry (WordPress REST API, chapter list parsed from the
detail page), then Ikiru (Nuxt SSR HTML parsing; no public JSON API). Phase 4 wired
bookshelves to Room: legacy JSON imported once, every save dual-writes
full state per type (novel/comic), JSON stays as fallback. Phase 5 added
the Room catalog cache in its own disposable database file
(`catalog-cache.db`, destructive migration; the user-data schema in
`literate.db` stays v2 so a rollback never blocks progress/bookshelves):
stale-while-revalidate on catalog reset, network stays authoritative,
adult rows filtered on read. Later phases,
in order: remaining screen ViewModels, Supabase split with
WorkManager sync, then navigation and OkHttp/Coil.

## Known limitations

- **Singleton state, migrating.** Every screen now has a
  ViewModel (including comic detail and the auth dialogs), and
  no UI file reads the four counted repository singletons
  directly, but the
  ViewModels still reach the legacy singleton repositories
  through their default seams. Do not copy singleton access into
  new code; replace the seams when the repositories themselves
  stop being objects.
- **Tests.** 500+ JVM unit tests (JUnit + Robolectric) cover the
  data layer, migrated ViewModels and critical Compose UI
  (bottom bar, section actions, theme); there are no
  instrumented (`androidTest`) tests, so on-device behaviour
  (real rendering, baseline-profile generation) is unverified
  by CI.
- **God objects.** After the second 23 Dec 2026 extraction pass
  `DownloadManager` is 877 lines (was 1,189; comic downloads in
  the plain class `ComicDownloadStore`), `ReaderViewModel`
  1,101 (was 1,154; chrome/settings/word-rule events in
  `ReaderSettingsController`), and `GuestStorage` 904 (was
  1,114; bookshelf/progress persistence, caches, and generation
  counters in `GuestShelfProgressStore`, on top of the earlier
  profile/social/comic-library/settings/session stores).
  A third pass the same day split `ComicRepository` (1,104 ->
  647; ranked search in `ComicSearchEngine`, cloud progress
  merge in `ComicCloudProgressMerger`, catalog rules in
  `ComicCatalogRules`, provider fan-out in
  `ComicCatalogFetcher`, cross-source chapter enrichment in
  `ComicChapterEnrichment`) and `MainActivity` (1,056 -> 681;
  drawer in `AppDrawerContent`, global-search/detail overlays
  in `AppOverlayContent`/`GlobalSearchOverlay`). Delegation keeps
  every existing call site, prefs key, JSON shape, work key,
  and the adult age-gate lock identical.
- **Singleton budget.** 54 top-level `object` declarations
  remain: stateless
  provider APIs, the legacy
  repositories/storage ViewModels still reach through default
  seams, and infra/util singletons (`ResilientHttp`,
  `LiterateCache`, `AgeGate`, ...). Ten stateless utils
  (`ComicChapterResolver`, `CatalogWindow`, `SyncBackoff`,
  `PullPagination`, `PullFieldCaps`, `SyncPayloads`,
  `DownloadChapterFiles`, `ChapterNumberMigration`,
  `ApkAssetSelector`, `UpdatePolicy`) became plain classes
  owned by their callers in the third pass, and
  `scripts/architecture_metrics.py --check`
  enforces an exact ratchet budget of 54 in CI, so a new collaborator
  must be a plain class and converting a remaining object
  lowers the budget in the same PR. The baseline
  profile is still a hand-written seed (see Startup above),
  so no startup improvement is claimed.
- **No Gradle lockfile.** Resolved dependency versions are not pinned;
  the dependency graph is submitted to GitHub on every push to `main`
  (see `docs/ci-cd.md`) so Dependabot still sees the real graph.
