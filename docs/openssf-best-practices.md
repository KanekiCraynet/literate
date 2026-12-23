# OpenSSF Best Practices badge — status

Status as of 22 December 2026: **passing (100%)**, project
[18507](https://www.bestpractices.dev/projects/18507) on
bestpractices.dev, achieved 22 December 2026. The badge is shown in
the README. Sections: Basics 13/13, Change Control 9/9, Reporting
8/8, Quality 13/13, Security 16/16, Analysis 8/8.

The `no_leaked_credentials` criterion was answered from the owner's
confirmation (22 December 2026) that the old keystore password in
early git history has been rotated and is no longer valid.

## Evidence in the repository

| Area | Evidence |
| --- | --- |
| Description, licence | README, Apache-2.0 `LICENSE`, repo description/topics |
| Contribution, conduct, support | `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SUPPORT.md` |
| Vulnerability reporting | `SECURITY.md`, private vulnerability reporting enabled |
| Version control, releases | GitHub, signed releases with `SHA256SUMS.txt`, `CHANGELOG.md` |
| Automated tests | 445+ unit tests in CI on PRs targeting `main`, coverage gate (LINE 19% / BRANCH 14% floor) |
| Static analysis | CodeQL (Java/Kotlin + Actions), Android Lint |
| Dependency hygiene | Dependabot alerts + updates, Dependency Review, Dependency Submission |
| Supply chain | Actions pinned to full SHAs (enforced), wrapper validation, Scorecard workflow, binary provenance hashes |
| Fuzzing | Jazzer targets for the SafeHttps parser, weekly fuzzing run (`docs/fuzzing.md`) |

## Honest gaps that remain (suggested-level, not passing blockers)

- Single maintainer; code review is Greptile/CodeRabbit plus CI
  gates, there is no second human approver (branch protection
  cannot require one without blocking the owner).
- `test_most` is unmet: the suite does not yet show coverage of
  most branches, input fields, and functionality; the CI coverage
  gate (LINE 19% / BRANCH 14%) is a floor, not that measurement.
- `androidTest` instrumented tests: none yet.
- Warnings are not yet treated as errors (`warnings_strict` unmet)
  and assertions are not force-enabled in dynamic analysis.
- Fuzzing covers the pure-JVM security parser, not yet the provider
  HTML/JSON parsers (see `docs/fuzzing.md`).

Keep this page and the questionnaire in sync: when a gap closes or
a practice changes, update both.
