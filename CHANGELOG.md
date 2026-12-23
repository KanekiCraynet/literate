# Changelog

All notable user-facing changes to this project are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project uses tag-derived versions: the release tag `vX.Y.Z` is the
source of truth for `versionName` and `versionCode` (see `docs/ci-cd.md`).
Only versions with a GitHub Release are listed below. Tags `v1.2.1` and
`v1.2.2` point at the same commit as `v1.1.0` and have no releases, so they
are not listed separately.

Entries from 1.3.0 onward are condensed from each GitHub Release's
generated notes (merged PR titles); the release page is the
authoritative detail.

## [Unreleased]

### Fixed

- Scheduled notification checks (new chapters, recommendation,
  reading reminder) now run as unique WorkManager work instead of
  inside the broadcast receiver, whose ~10 s window the sequential
  chapter check could overrun and be killed mid-check.
- Main navigation state (tab, sub-screen, open novel/comic detail,
  reader target, Jelajah genre) survives process death via
  `rememberSaveable` instead of resetting to Beranda.

### Changed

- `imageRefererFor` moved from `ui.components` to `data`, removing
  the last data -> UI dependency; `scripts/architecture_metrics.py
  --check` now runs in CI so the boundary cannot regress silently.
- Branch protection now also requires the Jazzer regression
  corpus check (CodeQL Analyze was already required; the fuzz
  regression ran on every PR but was advisory).
- Internal refactor, no behaviour change: the cloud write path
  moved out of `SupabaseSync` into `CloudWriteSync` and the
  WorkManager download queue out of `DownloadManager` into
  `DownloadWorkScheduler`; the comic detail screen and auth
  dialogs now reach the repositories through ViewModel seams,
  so no UI file reads the four counted repository singletons
  (`ComicRepository`, `NovelRepository`, `GuestStorage`,
  `SupabaseSync`) directly (enforced by the architecture
  metrics check in CI).
- Internal refactor, no behaviour change: comic downloads moved
  out of `DownloadManager` into `ComicDownloadStore`, reader
  settings/word-rule events out of `ReaderViewModel` into
  `ReaderSettingsController`, and bookshelf/progress persistence
  out of `GuestStorage` into `GuestShelfProgressStore` (all plain
  classes, delegation keeps call sites identical). The
  architecture metrics check now also enforces a singleton
  budget (64, counting `internal object` too) so new
  collaborators cannot be new singletons.
  Coverage gate ratcheted to 25% line / 19% branch (measured
  30.19% / 23.99%, 551 tests).
- Internal refactor, no behaviour change: `ComicRepository`
  split into `ComicSearchEngine`, `ComicCloudProgressMerger`,
  `ComicCatalogRules`, `ComicCatalogFetcher`, and
  `ComicChapterEnrichment`; `MainActivity` drawer and overlays
  moved to `AppDrawerContent`/`AppOverlayContent`. Ten
  stateless singleton utils became plain classes owned by
  their callers, so the exact singleton budget ratcheted
  64 -> 54. Age-gate, source chapter-number progress keys,
  and paywall behavior are unchanged.

## [1.3.27] - 2026-12-23

- fix(novel): align nine providers with 23 Dec audit (#131).

## [1.3.26] - 2026-12-23

- fix: novel provider audit findings and adult age gate (#130).

## [1.3.25] - 2026-12-23

- feat(novel): add English providers, remove NovelGratis (#127).
- fix: address external CodeRabbit review of PR #123-#127 (#129).

## [1.3.24] - 2026-12-22

- fix(reader): move chapter parse, split and progress commit off main thread (#125).
- feat: activate VoxNexus on-device translation (#126).

## [1.3.23] - 2026-12-22

- feat(novel): replace six novel providers (#117).
- feat(voxnexus): license compliance notices and attribution (#118).
- feat(catalog): show 30 first with Muat lagi button (#119).
- feat(dns): backup DoH operators, Private DNS guide, alt-IP retry, ECH gate (#120).
- refactor(data): split SupabaseSync and NovelRepository god-objects (#121).
- ci(security): move write token permissions to job level (#122).
- ci(fuzz): Jazzer targets for SafeHttps parser + OpenSSF badge status (#123).
- docs: OpenSSF passing badge and stale-docs refresh (#124).

## [1.3.22] - 2026-12-21

- fix(security): licence alignment, parseable trust anchors, binary hash pinning (#114).
- test: fix JaCoCo/Robolectric undercount, raise coverage gate to 19% line / 14% branch (#115).
- fix(auth): own session survives update, idle and transient refresh failure (#116).

## [1.3.21] - 2026-12-21

- fix(dns): split system/DoH budget, separate capped executors, strict-only Private DNS gate (#90).
- fix: age gate filter for Lanjutkan Membaca (#91).
- fix: download WorkManager fallback, race, retry class, staging resume (#93).
- fix(security): unify SafeHttps with ResilientHttp, strip credentials on cross-origin redirect (#92).
- fix(db): lock birth_date against delete+insert via lock table and insert/update/delete trigger (#95).
- fix(sync): merge reading progress per item, debounce progress push with anti-poll pause (#94).
- fix(crash,crypto): scrub headers/UUID/phone; keep master key on transient failure (#96).
- fix(cache): validate provider payloads before caching, async adult catalog, detail TTL (#97).
- fix(download,notif): SAF export never overwrites user files; alarms survive reboot (#98).
- docs(voxnexus): keep native libs by decision; strip/packaging assessment; pin .so set (#99).
- fix(permission): drop media/storage permissions, SAF covers picking (#101).
- fix(age-gate): purge adult caches on logout/lock, lock adult downloads (#100).
- fix(room): export schemas to app/schemas and pin them in tests (#102).
- fix(storage): raise comic progress/meta caps, keep newest (#103).
- fix(download): payload-file work input, 32-bit notif ids, retry body/429 (#105).
- fix(supabase): size caps, catalog_cache lockdown, paged client pulls (#104).
- fix(cache): deepen provider payload validation, bound stale fallback to 7 days (#107).
- fix(server): validate size caps after legacy cleanup, per-user row caps, pull field caps (#110).
- fix(download): notification cancel marks cancelling, page loop stops on permanent failure (#106).
- fix(detail): provider detail cache shares 6h TTL, gate unlock reloads open catalog/detail (#108).
- fix(crash): scrub edge forms - bare +62 phone, session pairs, Basic user:pass, hyphenless UUID (#109).
- fix(storage): announce progress/meta cap drops instead of dropping silently (#112).
- fix(adult): SAF export never carries adult pages, purge blocks reads immediately (#111).
- refactor(data): split sync helpers and bundled catalog out of god-objects (#113).

## [1.3.20] - 2026-12-21

- fix: honour Private DNS, multi-operator DoH, captive portal stage errors (#88).
- chore: OkHttp 5.5.1, narrow Akashic dispatch, lock MangaDex UA (#89).

## [1.3.19] - 2026-12-21

- feat: chapter downloads on WorkManager - unique queue, foreground progress, retry backoff, UI cancel (#85).
- feat: target Android 16 (API 36) — edge-to-edge, predictive back, large-screen (#86).
- feat: local-only crash reporting with Profil viewer (#87).

## [1.3.18] - 2026-12-21

- fix: review 2026-12-21 findings (schema, cache, chapter identity, downloads, sync) (#84).

## [1.3.17] - 2026-12-21

- fix: make Room the read source for progress and bookshelves (#79).
- fix: stamp catalog TTL only after success, stop duplicate pagination (#80).
- fix: serialize VoxNexus backend registration and model open (#81).
- fix: surface SAF export failures, overwrite instead of duplicating, export real image format (#82).
- fix: load all provider images through ResilientHttp DoH with anti-SSRF public-url guard (#83).

## [1.3.16] - 2026-12-21

- fix: nhentai DoH fallback and CDN shard spread (#78).

## [1.3.15] - 2026-12-21

- perf: load native libs directly from APK (extractNativeLibs=false) (#75).
- fix: BacaKomik parser, detail not-found guard, download failures (#76).
- fix: account-bound age gate, chapter source identity check (#77).

## [1.3.14] - 2026-12-20

- chore: Gradle version catalog (#63).
- feat: VoxNexus engine spike (JNI + prebuilt native libs) (#73).
- refactor: Komik catalog ViewModel (#74).

## [1.3.13] - 2026-12-20

- refactor: move SafeHttps to core network (#66).
- refactor: apply theme in UI layer (#67).
- refactor: comic source contract and registry (#68).
- feat: Kiryuu comic provider via WordPress REST (#69).
- feat: Ikiru comic provider via SSR HTML (#70).
- feat: wire bookshelves to Room (phase 4) (#71).
- feat: Room catalog cache (phase 5) (#72).

## [1.3.12] - 2026-12-20

- chore: add Apache-2.0 LICENSE (#62).
- fix: generic Referer fallback for image hosts (#64).
- feat: BacaKomik via Sanka replaces Komiku (#65).

## [1.3.11] - 2026-12-20

- test: Robolectric AgeGate tests (#57).
- feat: pull-to-refresh and 30-minute catalog TTL (#59).
- feat: visible chapter load error with retry (#60).
- feat: Room bookshelves table, migration 1-2, collections flow doc (#58).

## [1.3.10] - 2026-12-20

- fix: image loading keep-alive (#56).

## [1.3.9] - 2026-12-20

- fix: backup hardening (#53).
- feat: Room reading progress (#52).
- feat: 18+ age gate (#51).
- fix: release bundle splits (#54).
- fix: release build order (#55).

## [1.3.8] - 2026-12-19

- fix: MangaSusuku/nhentai catalog visibility (#49).

## [1.3.7] - 2026-12-19

- feat: add nhentai + MangaSusuku sources (#47).
- feat: download folder + file/media permissions (#48).

## [1.3.6] - 2026-12-19

- feat: KomikIndo via Sanka API (#46).

## [1.3.5] - 2026-12-19

- fix: notification permission via Activity Result API (#45).

## [1.3.4] - 2026-12-19

- fix(security): username login without email enumeration (#44).

## [1.3.3] - 2026-12-19

- fix(backend): username RPCs + profile contract (#42).
- fix: request notification permission at startup (#43).

## [1.3.2] - 2026-12-19

- refactor(ui): pilot ViewModel migration on Notifikasi screen (#31).
- refactor(ui): migrate Privasi screen to ViewModel (#32).
- refactor(ui): migrate Perpustakaan screen to ViewModel (#33).
- refactor(ui): migrate Detail novel screen to ViewModel (#34).
- refactor(ui): migrate Reader screen to ViewModel (#35).
- ci: environment gate, draft-verify-publish, SBOM+mapping, coverage ratchet (#36).
- ci: release notes format (Indonesian, download table, heading fix) (#37).
- feat(backend): tahap 0 schema, RLS, tests, migrate/backup workflows (#38).
- fix(backend): include item_type in collections/progress unique key (#39).
- chore(sync): sync fork with upstream Malfurra main (#40).
- feat(backend): catalog cache for Sanka (#41).

## [1.3.1] - 2026-12-15

- perf(release): per-ABI split APKs + ABI-aware updater asset selection (#29).
- fix(updater): read fork releases instead of upstream (#30).

## [1.3.0] - 2026-12-15

- Redesign CI/CD: replace build-apk.yml with pr-check + release + Dependabot (#4).
- Professional docs for this fork: README rewrite, CONTRIBUTING, SECURITY (#5).
- Fix docs: English CI-CD.md, correct CI claims, qualify upstream PR refs (#6).
- Fix workflows: dispatch ref resolution, concurrency group, drop master (#7).
- Industry-standard CI/CD + docs restructure (#8).
- docs: record verified security-settings state (#10).
- ci: CodeQL advanced setup with manual build (#11).
- deps: fix Dependabot vulnerabilities (Kotlin 2.4.21, OkHttp/Okio constraints, buildscript forces) (#12).
- deps: mirror buildscript forces into the app project (+ Commons Lang3 3.18.0) (#13).
- fix(scorecard): top-level permissions read-all so results publish (#14).
- deps: force patched versions in all project configurations (#15).
- docs: tidy README/CHANGELOG, one topic per doc, fix wrong claims (#16).
- ci: fix latent release JDK bug + small workflow hardening (#17).
- build: migrate to Kotlin 2.4.21 (closes Dependabot #56) (#18).
- security: remove hardcoded release keystore password fallback (port of upstream PR #6) (#19).
- security: CryptoVault fail-closed + random PBKDF2 salt groundwork (#1).
- security: SSRF guard canonicalization + OAuth state TTL (#2).
- security: scraper SSRF allowlists + capped reads (#3).
- fix: return null on connect failure in openSafeHttpsConnection (#20).
- fix: create profile music WebView lazily, MediaPlayer first, destroy on stop (#21).
- fix: downsample avatar/banner before full decode to avoid OOM (#22).
- fix: show empty state instead of crashing on unknown novel id (#23).
- fix: logout clears only account data, with correct media keys (#24).
- fix: never report success or show the wrong chapter's content (#25).
- fix: sanitize URLs and response bodies out of release logs (#26).
- Sync fork with upstream Malfurra/literate (15 commits) (#27).
- ci(release): dry-run publish input, APK verification, target_commitish (#28).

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


[Unreleased]: https://github.com/KanekiCraynet/literate/compare/v1.3.27...HEAD
[1.3.27]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.27
[1.3.26]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.26
[1.3.25]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.25
[1.3.24]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.24
[1.3.23]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.23
[1.3.22]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.22
[1.3.21]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.21
[1.3.20]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.20
[1.3.19]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.19
[1.3.18]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.18
[1.3.17]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.17
[1.3.16]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.16
[1.3.15]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.15
[1.3.14]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.14
[1.3.13]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.13
[1.3.12]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.12
[1.3.11]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.11
[1.3.10]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.10
[1.3.9]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.9
[1.3.8]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.8
[1.3.7]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.7
[1.3.6]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.6
[1.3.5]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.5
[1.3.4]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.4
[1.3.3]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.3
[1.3.2]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.2
[1.3.1]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.1
[1.3.0]: https://github.com/KanekiCraynet/literate/releases/tag/v1.3.0
[1.1.0]: https://github.com/KanekiCraynet/literate/releases/tag/v1.1.0
