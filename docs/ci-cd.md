# CI/CD — LITERATE

This document explains the CI/CD pipeline on `main`: what each workflow
does, how to cut a release, which secrets are required, and how the current
pipeline differs from the old one. The workflow files under
`.github/workflows/` are the executable truth; this guide explains them
and does not duplicate their logic.

## Overview

| Workflow | File | Trigger | What it does |
| --- | --- | --- | --- |
| CI | `.github/workflows/ci.yml` | Pull request and push to `main` | Pin-check + lint + unit tests + debug build, in parallel |
| Release | `.github/workflows/release.yml` | Tag `v*` or manual dispatch | Signed release build + provenance + SHA-256 + GitHub Release |
| Dependency Review | `.github/workflows/dependency-review.yml` | Pull request to `main` | Blocks PRs introducing high-severity CVEs |
| Dependency Submission | `.github/workflows/dependency-submission.yml` | Push to `main` | Submits the resolved Gradle graph to GitHub |
| Scorecard | `.github/workflows/scorecard.yml` | Push to `main`, weekly, branch-protection changes, manual dispatch | OpenSSF Scorecard, SARIF to the Security tab, published score (badge in README) |
| CodeQL | `.github/workflows/codeql.yml` | Push and pull request to `main`, weekly | Advanced setup, manual build; scans Java/Kotlin + Actions |
| Dependabot | `.github/dependabot.yml` | Weekly, Monday 03:00 WIB | Dependency updates for Gradle and GitHub Actions |

Design principles:

- **Releases only come from tags.** Pushing to `main` never creates a
  release. A release is a deliberate act: push a tag.
- **No secret means fail fast.** No keystore is generated automatically
  and there is no fallback password in the workflows. If a required
  secret is missing, the release build fails immediately with a clear
  error.
- **Least privilege.** Default workflow permission is `contents: read`
  (also set as the repository default); only the jobs that need more
  get it. Only the release `build` job touches secrets. The built-in
  `GITHUB_TOKEN` is used throughout — no personal access token is needed.
- **Reproducible.** Every action is pinned to a full commit SHA, not a
  major tag. The `pin-check` job fails any PR that introduces an
  unpinned action. Dependabot's `github-actions` updates re-pin to the
  new SHA — never merge a tag reference as-is.
- **All releases are kept.** Releases are the distribution channel —
  users on old versions need old APKs — so nothing is ever deleted
  automatically.

## CI (`ci.yml`)

- Triggers: `pull_request` to `main`, `push` to `main`, and manual
  `workflow_dispatch`.
- Permissions: `contents: read`. **It uses no secrets at all** — a PR
  from a fork runs exactly the same gates as a PR from a branch.
- Concurrency: a new push to the same PR or branch cancels the older
  run (`cancel-in-progress: true`).
- Four jobs run **in parallel** and all of them block the PR. Their
  names are required status checks (see "Branch protection" below) —
  renaming a job breaks merging, so do not rename them:

| Job | Timeout | Command | Notes |
| --- | --- | --- | --- |
| `Action pinning check` | 5 min | (Python script) | Fails the PR if any action is not pinned to a full SHA |
| `Android Lint (debug)` | 15 min | `./gradlew :app:lintDebug` | Lint report uploaded as an artifact on failure (7 days) |
| `Unit tests (debug)` | 20 min | `./gradlew :app:testDebugUnitTest` | Test reports uploaded on failure (7 days) |
| `Build debug APK` | 30 min | `./gradlew :app:assembleDebug` | Proves the PR compiles and packages; validates the Gradle wrapper first |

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
- Toolchain: Temurin JDK 21 (required: the JDK is 21; the bytecode target is 17 — see `docs/architecture.md`) and `gradle/actions/setup-gradle` v6 with
  the Basic Caching provider (`cache-provider: basic` — the fully
  open-source caching path). The Gradle cache is read-only for
  `pull_request` events, so fork PRs never write to the shared cache.
- The `build` job validates the Gradle wrapper
  (`gradle/actions/wrapper-validation`) right after checkout, before
  anything else — a tampered `gradle-wrapper.jar` is a classic Android
  supply-chain attack.

### Dependency Review (`dependency-review.yml`)

Runs on every pull request to `main` and fails the PR when a newly
introduced dependency has a known vulnerability of **high** severity or
above. It reads the dependency graph, which is kept complete by
Dependency Submission. No licence denylist is configured — add one only
if the project adopts a licence policy.

### Dependency Submission (`dependency-submission.yml`)

Runs on every push to `main` and submits the resolved Gradle dependency
graph to GitHub. This is what powers Dependabot alerts, Dependency
Review, and the exportable SPDX SBOM (Insights → Dependency graph →
Export SBOM). Without it GitHub only sees the version catalog, not the
dependencies actually resolved. It never runs on PRs — a PR submission
would overwrite the graph with unmerged code.

### Scorecard (`scorecard.yml`)

Runs on push to `main`, weekly (Monday 03:00 UTC), whenever branch
protection changes, and manually (`workflow_dispatch` — the only way to
run it from a branch, since publishing only works from `main`). It runs
the OpenSSF Scorecard, uploads the SARIF results to the Security tab,
and publishes the score to the public Scorecard API (badge in README).
The score is drift detection, not a target — do not chase a perfect 10.
Top-level permissions are `read-all`; the job keeps the `security-events`
and `id-token` writes it needs — a top-level write makes the Scorecard
API reject the publish.

## How to release

Create a tag `vX.Y.Z` from a commit on `main` that has passed CI:

```bash
git checkout main
git pull origin main
git tag v1.2.0
git push origin v1.2.0
```

Pushing the tag triggers Release CI: it builds the signed release,
attests the APKs and AAB with Sigstore/SLSA provenance, writes
`SHA256SUMS.txt`, and creates a GitHub Release with all files as
assets. The release ships per-ABI split APKs
(`LITERATE-<tag>-arm64-v8a.apk`, `LITERATE-<tag>-armeabi-v7a.apk`)
plus a universal fallback (`LITERATE-<tag>.apk`); the in-app updater
selects the asset matching the device ABI (`ApkAssetSelector`).

> **Do not tag a commit that has not been reviewed or has not passed
> CI.** A tag is a release trigger — once pushed, the APK is built and
> published.

Second option: **manual dispatch** from Actions → "Release" → "Run
workflow", filling in `tag` (required, format `vX.Y.Z`) and `ref`
(branch, tag or commit to build from; default `main`). Rules for `ref`:

- Leave it empty and the workflow builds from the tag itself **if that
  tag already exists on the remote**, otherwise from `main`.
- Any other value must be `main` or a `vX.Y.Z` tag. An unreviewed
  branch is never built and signed. When in doubt, release by pushing
  a tag instead.
- If dispatch creates the tag, the tag points at the exact commit the
  build job checked out (`target_commitish`), even if `main` moves
  before the publish job runs.

Dispatch also takes a `publish` input (default `true`). Set it to
`false` for a **dry-run**: the workflow builds, signs, verifies,
attests and uploads the artifact, but skips the publish job, so no tag
and no GitHub Release are created. The run summary states that it is a
dry-run. Use a dry-run to prove the release path green — in particular
the `assembleRelease` + R8 path, which regular CI never exercises —
before publishing for real. A pushed tag always publishes; tags have
no dry-run.

### Verifying a release

The workflow verifies every APK itself before publishing: `apksigner
verify --print-certs` must pass, and the `versionCode`/`versionName`
read back from each APK with `aapt2` must match the tag and its ABI
variant, or the run fails and nothing is published.

Each release ships `SHA256SUMS.txt` and a Sigstore attestation:

```bash
# Check the checksums
sha256sum -c SHA256SUMS.txt

# Verify build provenance (binds the file to the exact workflow run)
gh attestation verify LITERATE-v1.2.0.apk --repo KanekiCraynet/literate
```

### Version scheme

The version comes from the tag itself — never from the GitHub API or
from `run_number`:

- The tag must match `^vMAJOR.MINOR.PATCH$` (e.g. `v1.2.3`). A tag that
  does not match fails the workflow with a clear message.
- `versionName` = `MAJOR.MINOR.PATCH` (tag `v1.2.3` → `"1.2.3"`).
- Base `versionCode` = `MAJOR * 10000 + MINOR * 100 + PATCH`
  (tag `v1.2.3` → `10203`). The shipped `versionCode` is
  `base * 10 + abiIndex` (universal/AAB = 0, armeabi-v7a = 1,
  arm64-v8a = 2, applied in `app/build.gradle.kts`) so each split APK
  has a unique, monotonically rising code.
- If the computed `versionCode` exceeds Android's maximum
  (`2100000000`), the workflow fails.

**Limitation the workflow enforces:** this scheme only increases
monotonically while `MINOR` and `PATCH` are each **below 100**.
`v1.2.100` and `v1.3.0` both produce versionCode `10300`, and `v1.100.0`
equals `v2.0.0` (`20000`). The workflow fails explicitly if any
component is ≥ 100 — never release a version with a component ≥ 100.

Local defaults when no `-P` properties are given (see
`app/build.gradle.kts`): base `versionCode = 4` (shipped `40`–`42`),
`versionName = "1.0.3"`.
The tag is the source of truth for releases; keep `CHANGELOG.md`
in sync — each release gets a `## [X.Y.Z] - YYYY-MM-DD` entry.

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
- CI is unaffected — it uses no secrets at all.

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

- **All releases are kept.** Releases are the distribution channel, so
  no release or tag is ever deleted automatically. (An earlier design
  pruned old releases to 5; that was removed — deleting releases breaks
  users on old versions.)
- Release assets (APK/AAB/SHA256SUMS.txt) live on the GitHub Release
  permanently. Workflow artifacts (`upload-artifact`, named
  `literate-<tag>`) are only a handoff between jobs and a short-term
  backup — retention **14 days**.
- Failed CI lint/test reports are kept **7 days**.
- **Back up important release APKs outside GitHub anyway** — a release
  deleted by hand from GitHub can no longer be downloaded from the
  Releases page.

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

If the old tag was deleted by hand, tag the old good commit with a
**new** version number, so that `versionCode` still increases:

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
  The `pin-check` CI job enforces this.
- Patch/minor updates are grouped per family (compose, androidx,
  kotlin, testing, actions) into one PR each; major updates stay
  individual. Gradle dependency updates only need a normal review
  and a green CI.

## Branch protection (rulesets)

`main` is protected by a branch ruleset (Settings → Rules → Rulesets),
and `v*` tags by a tag ruleset:

- **main:** no direct pushes, no force-push, no deletion. Every change
  goes through a pull request. **0 approvals required** — a deliberate
  choice for a single maintainer: requiring 1 approval would block the
  only maintainer from merging anything until a second maintainer
  exists. The protection that actually guards `main` is the required
  status checks, not the approval count. Move to 1 approval when a
  second maintainer joins.
- Required status checks (exact CI job names): `Action pinning check`,
  `Android Lint (debug)`, `Unit tests (debug)`, `Build debug APK`,
  `Dependency Review`. Branches are not required to be up to date
  with `main` before merging (strict status checks are off —
  re-requiring a rebase on every `main` push adds friction for a
  single maintainer; the checks must still pass on the PR head).
- Stale approvals are dismissed on push; conversations must be
  resolved. Approval of the most recent push is deliberately **not**
  required: with a single maintainer it blocks every merge, because
  GitHub demands the approver be someone other than the last pusher
  (proven when this PR's first merge attempt was rejected with HTTP
  405). Turn it on together with 1 required approval when a second
  maintainer exists. Bypass list is empty — there is no break-glass
  account; disable the ruleset deliberately (leaving an audit trail)
  if truly stuck.
- **Tags `v*`:** no deletion, no force-push. A moved tag is how
  supply-chain compromises spread.
- Signed commits are **not** enforced in the ruleset. Sign your own
  commits and tags (`git tag -s`) as a habit, but do not turn on
  enforcement until signing is habitual — it blocks web-UI edits and
  Dependabot PRs otherwise.

## Security automation (settings)

These are repository settings, not workflow files:

- **CodeQL** — advanced setup via `.github/workflows/codeql.yml`
  (manual build: JDK 21 + `./gradlew assembleDebug --no-daemon`).
  Scans **Java/Kotlin and Actions** on push/PR to `main` and weekly.
  History: default setup was enabled 30 Nov 2026 but could only scan
  Actions — its autobuild cannot build this Gradle project, so the
  setup auto-adjusted to Actions-only. This workflow replaces it, but
  default setup must be disabled first (Settings → Code security →
  Code scanning → Switch to advanced setup); until then the advanced
  workflow's SARIF upload is rejected.
- **Secret scanning + push protection** — enabled (verified via the
  API); pushes containing a known secret format are blocked before
  the secret lands. Validity checks have no toggle in Settings for
  this repository (checked 30 Nov 2026), so they are not available
  here.
- **Dependency graph** — enabled (verified via the SPDX SBOM
  export); **Dependabot security updates** — enabled (verified via
  the API). Alerts come from the submitted Gradle graph once
  `dependency-submission.yml` runs on `main`.
- **Private vulnerability reporting** — enabled 30 Nov 2026 via
  Settings → Code security. See `SECURITY.md` for the reporting flow.
- **Default workflow permissions** — read-only; jobs raise their own
  permissions only where needed.
- **Immutable releases** — enabled 30 Nov 2026 via Settings → General →
  Releases → *Enable release immutability*. New releases lock their
  assets and tag.

## Troubleshooting

| Symptom | Common cause | Fix |
| --- | --- | --- |
| Release CI fails early: empty secret | One of the 3 secrets is not set | Set all three secrets in repo Settings → Secrets and variables → Actions, then re-create the tag / re-run the workflow |
| Release CI fails: invalid keystore | `RELEASE_KEYSTORE_BASE64` is not base64 of the correct `.jks` file, or a password is wrong | Re-generate the base64 from the correct keystore; check that `LITERATE_STORE_PASS` and `LITERATE_KEY_PASS` match it |
| Release CI fails: tag does not match format | Tag is not `vMAJOR.MINOR.PATCH` (e.g. `1.2.0` without `v`, or `v1.2`) | Delete the tag, create a correctly formatted one, push again |
| Tag pushed but no release appears | Tag does not match the `v*` pattern, or the build failed | Check the Actions tab; if the build failed, the tag stays but has no release — fix the cause, delete the tag (`git push origin :refs/tags/vX.Y.Z`), re-create it |
| Release contains the wrong code after dispatch | `ref` pointed at an unreviewed branch | The workflow only accepts `main` or a `vX.Y.Z` tag as `ref`; leave `ref` empty to build from the tag (if it exists) or from `main` |
| CI fails: lint | New lint finding | Run `./gradlew :app:lintDebug` locally, fix the finding, push again |
| CI fails: unit tests | A test fails (the repo currently has zero tests — applies once tests are added) | Run `./gradlew :app:testDebugUnitTest` locally, fix, push again |
| CI fails: debug build | Compilation error | Run `./gradlew :app:assembleDebug` locally |
| CI fails: pin-check | An action is not pinned to a full SHA | Re-pin the `uses:` line to the full commit SHA of the version (keep the `# vX.Y.Z` comment) |
| Dependency Review fails | The PR introduces a dependency with a high-severity CVE | Upgrade or replace the dependency, or document why the CVE does not apply and ask the maintainer |
| Scorecard run fails | Ruleset or permissions changed | Check the Actions log; the job needs `security-events: write` and `id-token: write` at the job level (top-level permissions are `read-all` — a top-level write breaks publishing) |
| Dependabot Action PR cannot be merged as-is | Dependabot opens updates as a tag (`@v5`), workflows are SHA-pinned | Re-pin to the full commit SHA of the new version before merging |

## What changed vs the old CI

| Aspect | Old CI | New CI (this `main`) |
| --- | --- | --- |
| Release trigger | Every push to `main` | Only `v*` tags + `workflow_dispatch` |
| Release workflow file | `build-apk.yml` | `release.yml` (replaces `build-apk.yml`) |
| Version numbering | Computed from the last release tag via `MAJ*100 + MIN*10 + PAT + 1` (broke when a component reached 10) | From the tag: `versionName` = tag without `v`, `versionCode` = `MAJ*10000 + MIN*100 + PAT` (workflow fails clearly if a component is ≥ 100) |
| `versionCode` | `github.run_number` (rose per run, unrelated to the version) | From the tag (deterministic, reproducible from the same tag) |
| Build output | Only APK (`LITERATE.apk`) | APK + AAB (`LITERATE-<tag>.apk`, `LITERATE-<tag>.aab`) + `SHA256SUMS.txt` + Sigstore attestation |
| Password fallback | Hardcoded fallback password in the workflow + `build.gradle.kts` | Removed from the workflows; fail-fast when a secret is empty (the fallback in `build.gradle.kts` is removed by upstream PR #6, not yet ported to this fork) |
| Keystore | Generated automatically when missing | Never generated automatically; must come from the `RELEASE_KEYSTORE_BASE64` secret |
| Retention | Deleted **all** old releases/tags, keeping only the newest release | Keeps **all** releases; nothing is deleted automatically |
| Artifact upload | 30 days | 14 days (job handoff only) |
| Action pinning | Major tags (`@v4`) | Full commit SHAs, enforced by `pin-check` |
| Permissions | Release CI had `contents: write` on all jobs | Default `contents: read`; `write` only where needed (`release` job, attestation permissions on `build`) |
| Token | PAT (`GH_TOKEN` secret) for the GitHub API | Built-in `GITHUB_TOKEN` |
| CI | Only `assembleDebug`, one job | 4 parallel jobs: pin-check + lint + unit tests + debug build, concurrency cancel-in-progress, per-job timeouts, no secrets, Gradle wrapper validation |
| Dependabot | None | Weekly (Monday 03:00 WIB), Gradle + GitHub Actions, max 5 open PRs |
| Security automation | None | CodeQL advanced setup (codeql.yml, manual build, Java/Kotlin + Actions), Dependency Review, Dependency Submission, Scorecard, secret scanning + push protection, private vulnerability reporting (enabled) |
| Branch protection | None | Rulesets for `main` (PR required, 0 approvals, required checks) and `v*` tags |

## Checklist before the first release with the new CI

- [ ] All three secrets are set (and the password has been rotated — see above).
- [ ] The keystore fallback in `build.gradle.kts` is removed (upstream PR #6, to be ported to this fork).
- [ ] CI is green on `main`.
- [x] Release immutability is enabled (Settings → General → Releases) — done 30 Nov 2026.
- [ ] The tag is created from a `main` commit that passed CI.
- [ ] After release: download the APK from the Releases page, verify `SHA256SUMS.txt` and the attestation, install it on a device, verify the version (`versionName`/`versionCode`) and the main flows (sign-in, loading content).
