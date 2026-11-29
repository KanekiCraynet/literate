# CI/CD

This document describes the Continuous Integration / Continuous Delivery (CI/CD)
pipeline that runs in this repository through GitHub Actions. The pipeline
consists of two workflows: one that checks every pull request, and one that
builds and releases the APK.

> **Note:** this document describes the pipeline as it exists on `main` today.
> A redesign of the pipeline is being prepared separately.

## Overview

| Name | File | Trigger | Purpose |
| --- | --- | --- | --- |
| PR Check | `.github/workflows/pr-check.yml` | `pull_request` to `main`/`master` | Verifies that the code in a PR compiles (debug build) |
| Build LITERATE APK | `.github/workflows/build-apk.yml` | `push` to `main`/`master` and `workflow_dispatch` (manual) | Builds the optimised release APK and publishes it as a GitHub Release |

Both workflows run on `ubuntu-latest` runners and use JDK 21 (Temurin).

```mermaid
flowchart TD
    A["Pull request opened or updated"] --> B["PR Check"]
    B --> C["Check out code"]
    C --> D["Set up Temurin JDK 21"]
    D --> E["Set up Gradle"]
    E --> F["Run ./gradlew :app:assembleDebug"]
    F -->|Success| G["PR is ready to merge"]
    F -->|Failure| H["Fix the compile error"]
    G --> I["Merge to main"]
    W["Manual run (workflow_dispatch)"] --> J["Build LITERATE APK"]
    I --> J
    J --> K["Check out code"]
    K --> L["Set up Temurin JDK 21"]
    L --> M["Set up Gradle"]
    M --> N["Restore or generate release keystore"]
    N --> O["Compute next release version"]
    O --> P["Build release APK with R8"]
    P --> Q["Rename APK to LITERATE.apk"]
    Q --> R["Publish GitHub Release"]
    R --> S["Delete older releases and tags"]
    S --> T["Upload APK artefact (30 days)"]
```

## PR Check

This workflow verifies that every pull request compiles before it is merged.

### Steps

1. **Checkout** — checks out the PR code (`actions/checkout@v4`).
2. **Set up JDK** — installs Temurin JDK 21 (`actions/setup-java@v4`).
3. **Set up Gradle** — prepares Gradle (`gradle/actions/setup-gradle@v4`).
4. **Make `gradlew` executable** — `chmod +x gradlew`.
5. **Compile debug build** — runs `./gradlew :app:assembleDebug --stacktrace`.

This workflow needs no secrets and runs with the `contents: read` permission.

### How to trigger it

The workflow runs automatically whenever a pull request is opened or updated
with `main` or `master` as its target branch.

### How to read the result

- Open the **Actions** tab in the repository and select the matching
  **PR Check** run.
- The job is called **Compile debug build**:
  - **Green (success):** the code compiles; the PR is safe to merge from a
    compilation point of view.
  - **Red (failure):** compilation failed. Open the log of the
    **Compile debug build** step and look for the Gradle error
    (`--stacktrace` prints the full stack trace).

## Build & Release

This workflow builds the optimised release APK and publishes it as a GitHub
Release. It only runs on a `push` to `main`/`master` or when triggered
manually (`workflow_dispatch`).

### Steps (in order)

1. **Checkout** — checks out the code (`actions/checkout@v4`).
2. **Set up JDK** — installs Temurin JDK 21 (`actions/setup-java@v4`).
3. **Set up Gradle** — prepares Gradle (`gradle/actions/setup-gradle@v4`).
4. **Restore or Generate Release Keystore** — restores `app/literate-release.jks`
   from the `RELEASE_KEYSTORE_BASE64` secret. If no keystore file exists, this
   step generates a new one, using the password from the
   `LITERATE_STORE_PASS` / `LITERATE_KEY_PASS` secrets, or a hard-coded
   fallback password when those secrets are empty.
5. **Compute Next Release Version** — computes the next version number from
   the latest release tag through the GitHub API, using custom version
   arithmetic (the next patch number, rolling over into minor and major;
   `1.1.0` when there is no usable tag).
6. **Build Optimized Release APK** — runs
   `./gradlew assembleRelease -PversionName=<version> -PversionCode=<run_number>`
   with R8 and resource shrinking. The `SUPABASE_URL`, `SUPABASE_ANON_KEY`,
   and `GOOGLE_WEB_CLIENT_ID` secrets are passed as environment variables
   during the build.
7. **Prepare APK filename** — copies `app-release.apk` to `LITERATE.apk`.
8. **Publish New GitHub Release** — publishes a new release with the tag
   `v<version>` and attaches `LITERATE.apk`
   (`softprops/action-gh-release@v2`).
9. **Cleanup Previous Releases & Tags** — deletes every other release and
   every other tag through the GitHub API, keeping only the new one.
10. **Upload APK Artifact** — uploads the APK as a build artefact
    (`actions/upload-artifact@v4`, artefact name `LITERATE-apk`, retained for
    30 days).

This workflow runs with the `contents: write` permission, which is required to
create releases and delete old releases and tags.

### Required secrets

| Secret | Purpose |
| --- | --- |
| `SUPABASE_URL` | Supabase URL, passed as an environment variable during the release build |
| `SUPABASE_ANON_KEY` | Supabase anon key, passed as an environment variable during the release build |
| `GOOGLE_WEB_CLIENT_ID` | Google web client ID (OAuth), passed as an environment variable during the release build |
| `RELEASE_KEYSTORE_BASE64` | Release keystore in Base64, restored as `app/literate-release.jks` |
| `LITERATE_STORE_PASS` | Release keystore password |
| `LITERATE_KEY_PASS` | Release key password |

### Output

- A new **GitHub Release** with the tag `v<version>`, containing `LITERATE.apk`.
- An **artefact** named `LITERATE-apk` on the workflow run page, kept for 30 days.

### Versioning

- `versionName` is computed automatically from the latest release tag through
  the GitHub API (custom version arithmetic).
- `versionCode` comes from the workflow run number (`run_number`).
- Release tags follow the format `v<version>`.

## Secrets

### How to set a secret

1. Open the repository on GitHub.
2. Go to **Settings → Secrets and variables → Actions**.
3. Click **New repository secret**.
4. Enter the secret **Name** (see the table below) and its **Value**, then save.

> Never write a secret or password value in code, an issue, or a pull request.
> Refer to secrets by name only.

| Secret name | Purpose |
| --- | --- |
| `SUPABASE_URL` | Supabase URL for the release build |
| `SUPABASE_ANON_KEY` | Supabase anon key for the release build |
| `GOOGLE_WEB_CLIENT_ID` | Google web client ID (OAuth) for the release build |
| `RELEASE_KEYSTORE_BASE64` | Release keystore (Base64) for APK signing |
| `LITERATE_STORE_PASS` | Release keystore password |
| `LITERATE_KEY_PASS` | Release key password |

## Behaviour to Be Aware Of

- **A PR does not trigger a release build.** `build-apk.yml` currently runs
  only on a `push` to `main`/`master` and on manual dispatch
  (`workflow_dispatch`). A pull request only runs `pr-check.yml`
  (debug build).
- **The keystore generation and fallback password behaviour is proposed to
  change.** At present, when no keystore file exists the workflow generates a
  new keystore, and when `LITERATE_STORE_PASS` / `LITERATE_KEY_PASS` are empty
  it falls back to a hard-coded password. Changing this to fail fast is
  proposed in PR #6 (still open at the time of writing).
- **Cleanup deletes all older releases and tags.** The "Cleanup Previous
  Releases & Tags" step in `build-apk.yml` deletes every release and tag
  except the newest one. As a result, only the latest release is kept in the
  repository.
- **No test or lint job.** The pipeline currently has no test or lint job,
  because the repository has no tests yet.

## Troubleshooting

- **Release build fails because a secret is empty or not set.** Check that
  all six secrets above are set under
  **Settings → Secrets and variables → Actions**. When
  `RELEASE_KEYSTORE_BASE64` is not set, the workflow generates a new keystore
  instead of restoring the existing one; and when `LITERATE_STORE_PASS` /
  `LITERATE_KEY_PASS` are empty, the workflow uses the hard-coded fallback
  password.
- **PR Check fails at the compile step.** Open the log of the
  **Compile debug build** step on the failed run and check the Gradle error.
  Make sure the change compiles locally with
  `./gradlew :app:assembleDebug` before opening a PR.
- **No release appears after a push to `main`.** Make sure the push went to
  `main` or `master` (not another branch), then check the **Actions** tab to
  see whether the **Build LITERATE APK** run executed or failed. The workflow
  can also be triggered manually from
  **Actions → Build LITERATE APK → Run workflow**.
- **APK artefact not found.** Artefacts are kept for only 30 days after the
  run finishes. After that, download the APK from the latest GitHub Release.
