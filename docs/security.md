# Security

One-page summary of the threat model. The full policy — supported
versions, how to report a vulnerability, known open issues — lives in
[`SECURITY.md`](../SECURITY.md). This page explains *why* the controls
exist and what CI checks.

## What is at stake

LITERATE handles Supabase account credentials and tokens, profile media,
downloaded chapters, and self-updates from GitHub Releases. The
attackers in scope are: a malicious catalogue source or redirect, a
network attacker, a compromised dependency or GitHub Action, and anyone
who obtains a release keystore or its password.

## Controls, by threat

| Threat | Control | Where |
| --- | --- | --- |
| Stolen account / session | OAuth with PKCE + random `state`, validated and consumed once; implicit tokens from the redirect are never accepted | `SupabaseSync.kt`, `MainActivity.kt` |
| Token theft from storage | Tokens encrypted with Android Keystore AES-256-GCM (PBKDF2) before storage — **but `CryptoVault.encryptLocal` still returns the plaintext if encryption fails (fail-open)**; fail-closed is an open fix, upstream PR #5 | `CryptoVault.kt`, `GuestStorage.kt` |
| Malicious redirect / SSRF | Private-address guard re-applied at every redirect hop (max 5 hops for images, 6 for the updater) | `AppUpdater.kt`, image download paths |
| Malicious update | Updater checks GitHub Releases over HTTPS with a host allowlist and verifies the APK package name + signing certificate before install | `AppUpdater.kt` |
| Malicious release | Releases are built only from `v*` tags or reviewed dispatch, signed with a keystore from secrets (fail-fast, no fallback in CI), attested with Sigstore/SLSA provenance, checksummed (`SHA256SUMS.txt`); tags cannot be force-pushed or deleted | `.github/workflows/release.yml`, rulesets |
| Compromised dependency | Dependency Review blocks PRs introducing high-severity CVEs; Dependency Submission keeps the graph complete; Dependabot alerts + weekly updates | `.github/workflows/dependency-review.yml`, `dependency-submission.yml` |
| Compromised GitHub Action | Every action pinned to a full commit SHA, enforced by the `pin-check` CI job; Dependabot re-pins on update | `.github/workflows/ci.yml` |
| Tampered Gradle wrapper | `wrapper-validation` runs first in the CI build job | `.github/workflows/ci.yml` |
| Leaked secret in a push | Secret scanning + push protection block the push before the secret lands | Repository settings |
| Vulnerable code | CodeQL advanced setup (`.github/workflows/codeql.yml`, manual build) scans Java/Kotlin + Actions on push, PRs and weekly | `.github/workflows/codeql.yml` |
| Secret committed to the repo | Never commit keys, passwords, tokens, keystores (`.jks`, `.keystore`) or `local.properties` — they are in `.gitignore`. If one ever lands, treat it as compromised and rotate it. | `.gitignore`, `CONTRIBUTING.md` |

## What CI checks, and why

- **Pin-check** — an unpinned action can be silently replaced by a
  malicious version (the 2025 tj-actions tag compromise). CI fails the
  PR instead.
- **Android Lint** — catches API misuse, resource and manifest issues.
- **Dependency Review** — a new dependency with a known CVE must not
  merge without a decision.
- **Scorecard** — weekly drift detection on branch protection, pinning
  and token permissions; published to the Security tab.
- **CodeQL** — static analysis for injection, hardcoded secrets and
  similar issues in Java/Kotlin.
- **Binary provenance** — the 18 prebuilt VoxNexus `.so` files and
  `gradle-wrapper.jar` are pinned by SHA-256 in
  `third_party/binary-artifacts.sha256`; CI fails if a binary changes
  without a matching manifest update, or if a new binary appears
  unpinned. Provenance of the `.so` set itself (upstream release,
  version, what was copied) is documented in
  `third_party/voxnexus-mt/README.md`. This mitigates the Scorecard
  "binary artifacts" finding without removing the engine, which the
  owner has decided stays.

## What is still open

See `SECURITY.md` → "Known open issues". The important ones at the
time of writing: the release keystore password is in git history (must
be rotated before the next release), the SSRF guard compares host
strings rather than canonical IPs, catalogue fetches have no allowlist
or response-size cap, and the random-salt `CryptoVault` API has no
callers yet. None of these is hidden — they are listed there so
contributors know the current position.

## Reporting

**Do not open a public issue for a vulnerability.** Use GitHub's
private vulnerability reporting (Security tab → Report a
vulnerability). See `SECURITY.md` for the full procedure.
