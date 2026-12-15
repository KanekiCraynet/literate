# ADR 001: Distribute via GitHub Releases, not the Play Store

- **Status:** Accepted
- **Date:** 2026-11-30
- **Context:** LITERATE needs a way to ship signed APKs to users. The
  two realistic channels are the Google Play Store and GitHub Releases.

## Decision

Distribute releases as signed APKs (and AABs) attached to GitHub
Releases, built by the `release.yml` workflow from `v*` tags. Do not
publish to the Google Play Store.

## Rationale

- **No Play account or review process.** A single maintainer can ship a
  release by pushing a tag; there is no store listing, review queue or
  policy review.
- **The app already self-updates.** `AppUpdater` checks GitHub Releases
  and verifies the APK signature before installing, so the distribution
  channel and the update mechanism are the same thing.
- **The content is scraped catalogues.** Novel/comic catalogue sources
  fetch third-party content; a store listing invites policy risk that
  GitHub Releases do not.
- **The AAB is still built** (`bundleRelease`) so the Play option stays
  open without extra work.

## Consequences

- Users must enable sideloading ("Install unknown apps") to install
  the APK; the README must say so.
- The project owns its own release security: signing secrets, tag
  protection, build provenance and checksums are the project's
  responsibility (see `docs/ci-cd.md` and `docs/security.md`).
- No Play review means no external quality gate — CI, required status
  checks and the release checklist are the only gates before a release
  reaches users.

## Alternatives considered

- **Google Play Store** — rejected for the reasons above; revisit if
  the app gains a second maintainer and a clean, fully licensed
  catalogue.
- **F-Droid** — rejected: it requires reproducible builds and a
  metadata repo, which is more process than the project can carry now.
