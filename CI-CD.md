# CI/CD — LITERATE

This document explains the CI/CD pipeline on `main`: what each workflow
does, how to cut a release, which secrets are required, and how the current
pipeline differs from the old one. The pipeline was redesigned and merged
into this fork's `main` (see "What changed vs the old CI" at the end).
The old release workflow (`.github/workflows/build-apk.yml`) was deleted
and replaced by `release.yml`.

## Overview

| Workflow | File | Trigger | What it does |
| --- | --- | --- | --- |
| PR CI | `.github/workflows/pr-check.yml` | Pull request and push to `main` | Pin-check + lint + unit tests + debug build, in parallel |
| Release CI | `.github/workflows/release.yml` | Tag `v*` or manual dispatch | Signed release build + GitHub Release + retention |
| Dependabot | `.github/dependabot.yml` | Weekly, Monday 03:00 WIB | Dependency updates for Gradle and GitHub Actions |

Design principles:

- **Releases only come from tags.** Pushing to `main` never creates a
  release. A release is a deliberate act: push a tag.
- **No secret means fail fast.** No keystore is generated automatically
  and there is no fallback password in the workflows. If a required
  secret is missing, the release build fails immediately with a clear
  error.
- **Least privilege.** Default permission is `contents: read`; only the
  `release` and `cleanup` jobs get `contents: write`. Only the `build`
  job touches secrets. The built-in `GITHUB_TOKEN` is used throughout —
  no personal access token is needed.
- **Reproducible.** Every action is pinned to a full commit SHA, not a
  major tag. The `pin-check` job fails any PR that introduces an
  unpinned action.
- **Limited retention.** The 5 most recent releases are kept; older
  ones are deleted automatically.

## PR CI (`pr-check.yml`)

- Triggers: `pull_request` to `main`, and `push` to `main`.
- Permissions: `contents: read`. **It uses no secrets at all** — a PR
  from a fork runs exactly the same gates as a PR from a branch.
- Concurrency: a new push to the same PR or branch cancels the older
  run (`cancel-in-progress: true`).
- Four jobs run **in parallel** and all of them block the PR:

| Job | Timeout | Command | Notes |
| --- | --- | --- | --- |
| `pin-check` | 5 min | (Python script) | Fails the PR if any action is not pinned to a full SHA |
| `lint` | 15 min | `./gradlew :app:lintDebug` | Lint report uploaded as an artifact on failure (7 days) |
| `test` | 20 min | `./gradlew :app:testDebugUnitTest` | Test reports uploaded on failure (7 days) |
| `build` | 30 min | `./gradlew :app:assembleDebug` | Proves the PR compiles and packages |

- **The repo currently has zero tests**, so the `test` job passes
  vacuously today. Keep it blocking — it becomes a real gate the moment
  the first test lands. Do not remove it "because it does nothing".
- **Deliberately no ktlint / detekt.** Neither plugin is configured in
  `build.gradle.kts`, so adding them here would need build-script
  changes (outside the scope of a workflow-only redesign) and would fail
  every PR on style violations the codebase was never written to
  satisfy. If they are introduced later: add them as a non-blocking
  job first, fix the backlog, then make them blocking. Android Lint
  already covers the highest-value static checks (API usage, resources,
  manifest) with no extra configuration.
- The Gradle cache is read-only for `pull_request` events, so fork PRs
  never write to the shared cache.
- Every action is pinned to a SHA (checkout v4, setup-java v4,
  setup-gradle v6.4.1, upload-artifact v4, download-artifact v4,
  softprops/action-gh-release v2). The `pin-check` job enforces this.

## How to release

Create a tag `vX.Y.Z` from a commit on `main` that has passed PR CI:

```bash
git checkout main
git pull origin main
git tag v1.2.0
git push origin v1.2.0
```

Pushing the tag triggers Release CI: it builds the signed release, then
creates a GitHub Release with the APK and AAB as assets.

> **Do not tag a commit that has not been reviewed or has not passed
> PR CI.** A tag is a release trigger — once pushed, the APK is built
> and published.

Second option: **manual dispatch** from Actions → "Release" → "Run
workflow", filling in `tag` (required, format `vX.Y.Z`) and `ref`
(branch, tag or commit to build from; default `main`). Rules for `ref`:

- Leave it empty and the workflow builds from the tag itself **if that
  tag already exists on the remote**, otherwise from `main`. (An empty
  `ref` with a brand-new tag used to fail at checkout, because the tag
  did not exist yet — this is fixed by resolving the ref before
  checkout.)
- Any other value must be `main` or a `vX.Y.Z` tag. An unreviewed
  branch is never built and signed. When in doubt, release by pushing
  a tag instead.

### Version scheme

The version comes from the tag itself — never from the GitHub API or
from `run_number`:

- The tag must match `^vMAJOR.MINOR.PATCH$` (e.g. `v1.2.3`). A tag that
  does not match fails the workflow with a clear message.
- `versionName` = `MAJOR.MINOR.PATCH` (tag `v1.2.3` → `"1.2.3"`).
- `versionCode` = `MAJOR * 10000 + MINOR * 100 + PATCH`
  (tag `v1.2.3` → `10203`).
- If the computed `versionCode` exceeds Android's maximum
  (`2100000000`), the workflow fails.

**Limitation the workflow enforces:** this scheme only increases
monotonically while `MINOR` and `PATCH` are each **below 100**.
`v1.2.100` and `v1.3.0` both produce versionCode `10300`, and `v1.100.0`
equals `v2.0.0` (`20000`). The workflow fails explicitly if any
component is ≥ 100 — never release a version with a component ≥ 100.

Local defaults when no `-P` properties are given (see
`app/build.gradle.kts`): `versionCode = 4`, `versionName = "1.0.3"`.

## Secrets the release needs

Release CI needs three secrets in **Settings → Secrets and variables →
Actions**:

| Secret | Contents |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | The release keystore file (`literate-release.jks`) as base64 |
| `LITERATE_STORE_PASS` | Keystore password |
| `LITERATE_KEY_PASS` | Key password |

To base64-encode an existing keystore:

```bash
base64 -w0 app/literate-release.jks
```

Optional secrets (may be empty; the build still works because
`build.gradle.kts` defaults them to `""`): `SUPABASE_URL`,
`SUPABASE_ANON_KEY`, `GOOGLE_WEB_CLIENT_ID`.

### If a secret is empty, the build fails fast

The `build` job checks all three secrets **before** any build work. If
one is missing, the run fails immediately with an error naming the
missing secret — **no** fallback password and **no** keystore is ever
generated automatically.

Consequences the owner must understand:

- **Release CI will not run** until all three secrets are set.
- Never fill a secret with a password that has already been exposed in
  git history (see "Rotating the exposed keystore password" below).
- PR CI is unaffected — it uses no secrets at all.

## Rotating the exposed keystore password

> **Required before the next release.**

The old keystore password was written as a fallback in
`build.gradle.kts` and in the old workflow, in old commits, so it is in
git history and effectively public. Removing the fallback from HEAD does
**not** remove it from history.

Owner steps:

1. Create a **new random** keystore password and key password.
2. Change the passwords on the existing keystore
   (`keytool -storepasswd` and `keytool -keypasswd`), or create a new
   keystore.
3. Set the three secrets above to the new values.
4. Note: the old password stays in history until history is purged
   (optional, risky; coordinate if you want to do it).
5. If the keystore itself is replaced (not just its password), Android
   treats that as a different app for updates: users must uninstall and
   reinstall.

> Note: on this fork's `main`, `app/build.gradle.kts` **still contains
> the old fallback password** in `signingConfigs` — removing it is
> prepared in [upstream PR #6](https://github.com/Malfurra/literate/pull/6)
> (against `Malfurra/literate`, not merged there yet, and not ported to
> this fork). The new workflows are already clean; the pipeline is fully
> clean once that fix lands here. Until then, never run
> `assembleRelease` locally without the `LITERATE_STORE_PASS` /
> `LITERATE_KEY_PASS` environment variables — a local build without them
> silently uses the exposed old password.

## Release retention policy

- **The 5 most recent releases are kept.** The `cleanup` job (runs
  after a successful `release` job) deletes older releases and tags.
- Only tags matching `^v\d+\.\d+\.\d+$` are **ever** deleted. Other tags
  (hand-made tags, pre-release markers) are left alone.
- Draft releases **do not** count toward the window of 5 — the
  `cleanup` job ignores drafts, so a manual draft never pushes a
  published release out of the window.
- Release assets (APK/AAB) live on the GitHub Release permanently.
  Workflow artifacts (`upload-artifact`, named `literate-<tag>`) are
  only a handoff between jobs and a short-term backup — retention
  **14 days**.
- Failed PR CI lint/test reports are kept **7 days**.
- **A release deleted from GitHub can no longer be downloaded** from
  the Releases page — back up important release APKs outside GitHub if
  needed.
- If two tags are pushed almost simultaneously, two `cleanup` jobs can
  run in parallel; the operation is idempotent (a double delete yields
  a tolerated 404, and the release currently being created is always
  excluded).

## How to roll back

Two paths, depending on the situation:

### 1. Re-release from an old tag (recommended)

If release `v1.2.0` is broken and `v1.1.0` was last known good,
re-release from the old tag via **workflow_dispatch**:

- Actions → "Release" → "Run workflow".
- `tag`: `v1.1.0`, `ref`: `v1.1.0` (must equal the tag).

This rebuilds the code from the old tag and updates the `v1.1.0` GitHub
Release with the freshly built APK/AAB.

Alternative if the old tag still exists: delete the tag and push the
same tag again — pushing a tag triggers Release CI again:

```bash
git push origin :refs/tags/v1.1.0
git tag v1.1.0 <same-commit>
git push origin v1.1.0
```

> **Note:** pushing an already-existing tag without deleting it first
> is a no-op (`Everything up-to-date`) and triggers no workflow.

### 2. Release a new patch version from the old good commit

If the old tag was already deleted by retention (only 5 releases are
kept), tag the old good commit with a **new** version number, so that
`versionCode` still increases:

```bash
git tag v1.2.1 <good-commit>
git push origin v1.2.1
```

> **Warning:** never reuse the same version number for different code.
> Android users will not receive the update if `versionCode` does not
> increase.

### 3. Delete a broken tag / release

If a release tag was created by mistake (e.g. from the wrong commit)
and few people have downloaded it yet:

```bash
# Delete the tag on the remote (and locally)
git push origin :refs/tags/v1.2.0
git tag -d v1.2.0
# Delete its GitHub Release from the Releases page on github.com
# (or: gh release delete v1.2.0 --yes)
```

> **Warning:** deleting a tag that users have already downloaded does
> not un-install the APK on their devices. The correct rollback is to
> release a new good version (path 1 or 2), not just to delete the tag.

## Dependabot

- Schedule: weekly, Monday 03:00 WIB, for `gradle` (app dependencies)
  and `github-actions`, each with at most 5 open PRs.
- A Dependabot PR for a GitHub Action **must be re-pinned to the full
  commit SHA** of the new version before merging — never merge a tag
  reference (`@v4`) as-is, because every workflow is SHA-pinned.
- Gradle dependency updates only need a normal review and a green PR
  Check.

## Troubleshooting

| Symptom | Common cause | Fix |
| --- | --- | --- |
| Release CI fails early: empty secret | One of the 3 secrets is not set | Set all three secrets in repo Settings → Secrets and variables → Actions, then re-create the tag / re-run the workflow |
| Release CI fails: invalid keystore | `RELEASE_KEYSTORE_BASE64` is not base64 of the correct `.jks` file, or a password is wrong | Re-generate the base64 from the correct keystore; check that `LITERATE_STORE_PASS` and `LITERATE_KEY_PASS` match it |
| Release CI fails: tag does not match format | Tag is not `vMAJOR.MINOR.PATCH` (e.g. `1.2.0` without `v`, or `v1.2`) | Delete the tag, create a correctly formatted one, push again |
| Tag pushed but no release appears | Tag does not match the `v*` pattern, or the build failed | Check the Actions tab; if the build failed, the tag stays but has no release — fix the cause, delete the tag (`git push origin :refs/tags/vX.Y.Z`), re-create it |
| Release contains the wrong code after dispatch | `ref` pointed at an unreviewed branch | The workflow now only accepts `main` or a `vX.Y.Z` tag as `ref`; leave `ref` empty to build from the tag (if it exists) or from `main` |
| PR CI fails: lint | New lint finding | Run `./gradlew :app:lintDebug` locally, fix the finding, push again |
| PR CI fails: unit tests | A test fails (the repo currently has zero tests — applies once tests are added) | Run `./gradlew :app:testDebugUnitTest` locally, fix, push again |
| PR CI fails: debug build | Compilation error | Run `./gradlew :app:assembleDebug` locally |
| Old release disappeared | The 5-release retention deleted old releases/tags | By design — back up important APKs outside GitHub; re-release from an old tag/commit if needed (rollback paths 1–2) |
| Dependabot Action PR cannot be merged as-is | Dependabot opens updates as a tag (`@v5`), workflows are SHA-pinned | Re-pin to the full commit SHA of the new version before merging |

## What changed vs the old CI

| Aspect | Old CI | New CI (this `main`) |
| --- | --- | --- |
| Release trigger | Every push to `main` | Only `v*` tags + `workflow_dispatch` |
| Release workflow file | `build-apk.yml` | `release.yml` (replaces `build-apk.yml`) |
| Version numbering | Computed from the last release tag via `MAJ*100 + MIN*10 + PAT + 1` (broke when a component reached 10; e.g. `1.9.9` → `1.10.0` was inconsistent) | From the tag: `versionName` = tag without `v`, `versionCode` = `MAJ*10000 + MIN*100 + PAT` (workflow fails clearly if a component is ≥ 100) |
| `versionCode` | `github.run_number` (rose per run, unrelated to the version) | From the tag (deterministic, reproducible from the same tag) |
| Build output | Only APK (`LITERATE.apk`) | APK + AAB (`LITERATE-<tag>.apk`, `LITERATE-<tag>.aab`) — the AAB is for Google Play upload |
| Password fallback | Hardcoded fallback password in the workflow + `build.gradle.kts` | Removed from the workflows; fail-fast when a secret is empty (the fallback in `build.gradle.kts` is removed by upstream PR #6, not yet ported to this fork) |
| Keystore | Generated automatically when missing | Never generated automatically; must come from the `RELEASE_KEYSTORE_BASE64` secret |
| Retention | Deleted **all** old releases/tags, keeping only the newest release | Keeps the 5 most recent releases; only semver `vX.Y.Z` tags are deleted |
| Artifact upload | 30 days | 14 days (job handoff only) |
| Action pinning | Major tags (`@v4`) | Full commit SHAs |
| Permissions | Release CI had `contents: write` on all jobs | Default `contents: read`; `write` only for the `release` and `cleanup` jobs |
| Token | PAT (`GH_TOKEN` secret) for the GitHub API | Built-in `GITHUB_TOKEN` |
| PR CI | Only `assembleDebug`, one job | 4 parallel jobs: pin-check + lint + unit tests + debug build, concurrency cancel-in-progress, per-job timeouts, no secrets |
| Dependabot | None | Weekly (Monday 03:00 WIB), Gradle + GitHub Actions, max 5 open PRs |

## Checklist before the first release with the new CI

- [ ] All three secrets are set (and the password has been rotated — see above).
- [ ] The keystore fallback in `build.gradle.kts` is removed (upstream PR #6, to be ported to this fork).
- [ ] PR CI is green on `main`.
- [ ] The tag is created from a `main` commit that passed PR CI.
- [ ] After release: download the APK from the Releases page, install it on a device, verify the version (`versionName`/`versionCode`) and the main flows (sign-in, loading content).
- [ ] (Recommended) Enable branch protection on `main`: require a PR + green PR CI status check before merging. Without it, direct pushes to `main` are still possible and PR CI only runs after the merge.
