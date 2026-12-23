# Development

How to build, test and lint LITERATE locally. CI runs the same commands
(see `docs/ci-cd.md`); if a command fails in CI, run it here first.

## Prerequisites

- **JDK 21** (Temurin). CI uses Temurin 21 — use the same major
  locally so behaviour matches.
- **Android SDK** with API level 37 (`compileSdk` 37, `targetSdk` 36). Set `ANDROID_HOME` (or
  `ANDROID_SDK_ROOT`), or let Android Studio manage it.
- **Android Studio** (Ladybug or newer) is the easiest way to work on
  the app; the command line below works without it.
- A Supabase project and a Google OAuth client — only for cloud
  features. The app also works in guest mode without them.

## Setup

```bash
git clone https://github.com/KanekiCraynet/literate.git
cd literate
```

Create `local.properties` in the project root (it is excluded from
version control by `.gitignore`):

```properties
SUPABASE_URL=https://<your-project-ref>.supabase.co
SUPABASE_ANON_KEY=<your-supabase-publishable-anon-key>
GOOGLE_WEB_CLIENT_ID=<your-google-web-client-id>.apps.googleusercontent.com
```

The same three values can also be supplied as environment variables,
which take precedence over `local.properties`. Without them the app
still builds and runs, but cloud features are unavailable.

## Build variants

```bash
# Debug build — needs no secrets
./gradlew :app:assembleDebug

# Release build — needs the release keystore and its passwords
./gradlew :app:assembleRelease
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`.
Install it with `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

A release build is signed with `literate-release.jks`. It reads
`LITERATE_STORE_PASS` / `LITERATE_KEY_PASS` from the environment and
fails loudly when they are absent — there is no built-in fallback
password. The old fallback password that remains in early git history
has been rotated by the owner and is no longer valid (confirmed
22 December 2026).

## Tests

```bash
./gradlew :app:testDebugUnitTest
```

The repository has 500+ unit tests under `app/src/test` (60 test
files, JUnit + Robolectric, including Compose UI tests for the
bottom bar, section actions and theme), a JaCoCo coverage gate
(LINE 19% / BRANCH 14% floor), and Jazzer fuzz targets for the
SafeHttps parser (`docs/fuzzing.md`). There are no `androidTest`
instrumented tests yet. Contributions that add tests for the code they touch are
particularly welcome — put them under
`app/src/test/java/com/literate/novel/`.

## Lint

```bash
./gradlew :app:lintDebug
```

Android Lint is built into the Android Gradle Plugin and needs no
extra configuration. The report is at
`app/build/reports/lint-results-debug.html`. CI uploads it as an
artifact when the job fails. There is deliberately no ktlint/detekt in
CI (neither plugin is configured in `build.gradle.kts`); if you add
one, add it as a non-blocking CI job first — see `docs/ci-cd.md`.

## Running the CI checks locally

Before pushing a pull request, run exactly what CI runs:

```bash
./gradlew :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
```

## Common problems

| Symptom | Fix |
| --- | --- |
| `SDK location not found` | Set `ANDROID_HOME`, or create `local.properties` with `sdk.dir=/path/to/Android/Sdk` |
| `JAVA_HOME is not set` / wrong JDK | Install Temurin 21 and set `JAVA_HOME` to it |
| Build fails on `local.properties` | The file is optional; if present, check the three values are well-formed URLs/keys |
| Release build signs with the wrong key | Check `LITERATE_STORE_PASS` / `LITERATE_KEY_PASS` are set in the environment, not the fallback |
