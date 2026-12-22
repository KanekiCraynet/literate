# Contributing to LITERATE

Thank you for considering a contribution. LITERATE is maintained by a single
developer, so small, focused contributions are the most welcome: bug reports,
security fixes, and modest improvements. Large changes are best discussed first.

## Before you start

- Check the [open issues](https://github.com/KanekiCraynet/literate/issues) and
  [open pull requests](https://github.com/KanekiCraynet/literate/pulls) to avoid
  duplicating work that is already under way.
- For anything larger than a small fix, open an issue first and describe what
  you plan to change and why. This is especially important for changes to
  authentication, cryptography, network fetching, or the release pipeline.
- Security vulnerabilities must **not** be reported through a public issue.
  See [SECURITY.md](SECURITY.md).

## Workflow

1. Fork the repository and clone your fork.
2. Create a branch from `main` with a descriptive name:

   ```text
   fix/<short-description>      # bug fixes
   feat/<short-description>     # new features
   docs/<short-description>     # documentation only
   ```

3. Make your change. Keep each pull request to one logical change, and keep
   it as small as the change allows.
4. Verify your change locally (see below) and make sure CI passes.
5. Open a pull request against `main` in `KanekiCraynet/literate`. Describe what
   changed, why, and how you verified it. Link any related issue.

## Verifying your change

The repository has an automated unit-test suite (445+ tests under
`app/src/test`, plus Jazzer fuzz targets for the SafeHttps parser).
The CI workflow runs
four parallel jobs — action pin-check, `./gradlew :app:lintDebug`,
`./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug` — and
all four must pass. Run the same commands locally before pushing:

```bash
./gradlew :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
```

JDK 21 is required. The debug build needs no secrets; if you have a
`local.properties` file with Supabase and Google credentials it will be used,
but the build also works without them. Contributions that add tests for the
code they touch are particularly welcome.

## Code style

- Follow the style already used in the codebase: Kotlin, four-space
  indentation, and the existing naming conventions.
- Prefer small, readable functions over clever ones. If a change makes a file
  noticeably longer, consider whether a helper can be extracted first.
- Do not introduce a new dependency without a clear reason stated in the pull
  request description. Prefer the standard library and what is already in use.
- Write commit messages in the imperative mood, for example
  `Fix OAuth state validation` rather than `Fixed OAuth state validation`.

## Rules that are not negotiable

- **Never commit secrets.** No API keys, passwords, tokens, keystores
  (`.jks`, `.keystore`), or `local.properties` content — in code, in tests,
  in commit messages, or in screenshots. The files are already covered by
  `.gitignore`; if a secret ever reaches the repository, it must be treated
  as compromised and rotated.
- **Do not weaken a security control to make something work.** If a guard
  blocks a feature you are adding, change the feature, not the guard — or
  discuss it in an issue first.
- **Do not change release signing or the CI workflows** unless the pull
  request is specifically about them and the maintainer has agreed.
- **Do not add scraped or copyrighted content** to the repository, and do
  not add new catalogue sources that fetch content without respecting the
  source's terms of use.

## Review process

Every pull request is reviewed by the maintainer. Expect comments on
correctness, security, and fit with the existing architecture. A pull request
may be asked to be split, rescoped, or rebased. Merging is done by the
maintainer; please do not merge your own pull requests.

## Licence

This project is licensed under the Apache License 2.0 — see
[LICENSE](LICENSE). By submitting a pull request you agree that your
contribution is licensed under the same terms. Third-party components
keep their own licences.
