# Security Policy

LITERATE handles account credentials, cloud tokens, profile media and
downloaded content. Security reports are taken seriously, and reporters will
be credited in the release notes if they wish.

## Reporting a vulnerability

**Do not open a public issue for a vulnerability.** Instead, open a GitHub
issue with a minimal, non-sensitive description — what area is affected and
how severe it seems — and state that full details will follow privately. The
maintainer will arrange a private channel for the details.

Please include, where you can:

- The affected version or commit.
- A description of the impact (what an attacker could do, and what they
  would need).
- Steps to reproduce, without live credentials or other people's data.

If a report is confirmed, the fix is prepared in a fork, verified, and then
submitted as a pull request. Do not publish details of a vulnerability before
a fix has been released.

## Supported versions

Only the latest release published on the
[Releases page](https://github.com/KanekiCraynet/literate/releases) receives
security fixes. Older releases are not patched.

## How sign-in works (OAuth with PKCE and state)

OAuth sign-in goes through Supabase Auth with PKCE and a random `state`
value. The sequence below is taken from `SupabaseSync.kt`
(`buildOAuthUrl`, `completeOAuthFromUri`) and `MainActivity.kt`.

```mermaid
sequenceDiagram
    autonumber
    participant User
    participant App as Literate app
    participant Store as GuestStorage
    participant Browser as System browser
    participant Auth as Supabase Auth

    User->>App: Choose Google sign-in
    App->>App: Generate 32-byte PKCE verifier (SecureRandom)
    App->>Store: Save pending PKCE verifier (encrypted)
    App->>App: Derive S256 code challenge (SHA-256)
    App->>App: Generate 32-byte OAuth state (SecureRandom)
    App->>Store: Save pending OAuth state (encrypted)
    App->>Browser: Open /auth/v1/authorize (provider, code_challenge, state)
    Browser->>Auth: User authenticates
    Auth->>Browser: Redirect literate://auth-callback?code=...&state=...
    Browser->>App: Deep link received (MainActivity)
    App->>Store: Load and clear pending state (single-use)
    App->>App: Reject if state is blank or does not match
    App->>Store: Load and clear pending verifier
    App->>App: Reject if verifier is blank
    App->>Auth: POST /auth/v1/token?grant_type=pkce (code + verifier)
    Auth->>App: access_token and refresh_token
    App->>Auth: GET /auth/v1/user (Bearer token)
    Auth->>App: User profile
    App->>App: Complete authenticated session
```

Security properties of this flow:

- The `state` value is generated with `SecureRandom`, stored encrypted, and
  cleared as soon as it is read, so it can be used exactly once. A callback
  whose `state` does not match the stored value is rejected.
- The authorisation code is exchanged for tokens only together with the
  PKCE verifier. An access token carried in the redirect itself is never
  accepted — the only source of tokens is the code exchange with Supabase.
- A missing or blank verifier also fails the sign-in, so a callback cannot
  succeed without a matching sign-in attempt.

## What has already been fixed

| Issue | Fix | Status |
| --- | --- | --- |
| OAuth callback had no `state` validation, and implicit access tokens from the redirect were accepted | PKCE `state` is generated, stored encrypted, validated before any token is processed, and consumed once; implicit tokens are rejected | Merged (PR #2) |
| SSRF guard could be bypassed through redirects, and did not block `172.16.0.0/12` or `::1` | Redirects are followed manually (at most five hops) with the guard re-applied at every hop; the private-address block was extended | Merged (PR #2) |
| `CryptoVault.encryptLocal` returned plaintext when encryption failed, so tokens could be stored unencrypted | Fail closed (return empty) and use a random per-account PBKDF2 salt | Open (PR #5) |
| Release keystore password had a hard-coded fallback in the Gradle build and in CI | Remove the fallback and fail the build when the secrets are missing | Open (PR #6) |

## Known open issues

The following are known and tracked; they are listed here so that users and
contributors know the current position. They are described without exploit
detail.

- **Release keystore password in Git history.** The default password is still
  present in earlier commits. It must be rotated and the history purged by the
  owner before any release is made from a keystore using it. Until that is
  done, do not treat any release signed with the affected keystore as trusted
  on the basis of its signature alone.
- **SSRF guard is lexical, not canonical.** The guard added in PR #2 compares
  the host string, so non-canonical forms of private addresses need a
  follow-up fix based on canonical IP resolution.
- **Catalogue fetch validation.** Chapter and cover URLs taken from scraped
  content are fetched without an allowlist, and response bodies are read
  without a size cap in several paths.
- **Deterministic PBKDF2 salt and fail-open storage.** PR #5 makes
  `encryptLocal` fail closed and adds a random-salt API, but that API
  currently has no callers in the app, so the deterministic salt used by the
  existing cloud-key code is unchanged until a call-site is wired up. The
  underlying issue therefore remains open even after PR #5.
- **OAuth state has no expiry.** The stored `state` and verifier have no
  timestamp, so they remain valid until consumed rather than expiring after a
  few minutes.
- **Dependencies are not pinned by a lockfile.** The project has no Gradle
  lockfile, and the GitHub Actions are pinned to major tags rather than commit
  SHAs. A CI/CD redesign addressing this has been prepared on a separate
  branch and is awaiting review.

## Good practice for users

- Download LITERATE only from the
  [GitHub Releases page](https://github.com/KanekiCraynet/literate/releases) of
  this repository.
- Do not share your Supabase credentials or your `local.properties` file.
- If the app asks you to sign in through an unexpected browser page, stop
  and check the address before entering credentials.
