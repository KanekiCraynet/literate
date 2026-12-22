# OpenSSF Best Practices badge — status

Honest status as of 22 December 2026: **not yet registered, no badge
claimed.** The project is not listed on
[bestpractices.dev](https://www.bestpractices.dev/) (checked via its
public projects API), and registration requires the repository owner
to sign in with GitHub and answer the criteria questionnaire — that
step cannot be done by automation or on the owner's behalf, and a
badge image must not be added to the README before registration
exists.

## Readiness against the passing criteria

Evidence already in the repository:

| Area | Evidence |
| --- | --- |
| Description, licence | README, Apache-2.0 `LICENSE`, repo description/topics |
| Contribution, conduct, support | `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SUPPORT.md` |
| Vulnerability reporting | `SECURITY.md`, private vulnerability reporting enabled |
| Version control, releases | GitHub, signed releases with `SHA256SUMS.txt`, `CHANGELOG.md` |
| Automated tests | 445+ unit tests in CI on every PR, coverage gate (LINE 19% / BRANCH 14% floor) |
| Static analysis | CodeQL (Java/Kotlin + Actions), Android Lint |
| Dependency hygiene | Dependabot alerts + updates, Dependency Review, Dependency Submission |
| Supply chain | Actions pinned to full SHAs (enforced), wrapper validation, Scorecard workflow, binary provenance hashes |
| Fuzzing | Jazzer targets for the SafeHttps parser, weekly fuzzing run (`docs/fuzzing.md`) |

Known gaps to answer honestly in the questionnaire:

- Single maintainer; code review is Greptile plus CI gates, there is
  no second human approver (branch protection cannot require one
  without blocking the owner).
- `androidTest` instrumented tests: none yet.
- Fuzzing covers the pure-JVM security parser, not yet the provider
  HTML/JSON parsers (see `docs/fuzzing.md`).

## Owner step to register

1. Sign in at <https://www.bestpractices.dev/> with the GitHub account
   that owns this repository.
2. Add the project URL `https://github.com/KanekiCraynet/literate`.
3. Answer the passing-level questionnaire using the evidence table
   above; mark the known gaps as they are.
4. Once a project ID exists, add the badge to `README.md` with that
   ID and update this page. Until then, no badge.
