# Fuzzing

Coverage-guided fuzzing with [Jazzer](https://github.com/CodeIntelligenceTesting/jazzer)
for the parsers that guard the network boundary.

## Targets

| Target | Code under test | Invariant |
| --- | --- | --- |
| `fuzzPublicHttpsUrl` | `SafeHttps.isPublicHttpsUrl` | Never throws; an accepted URL is https, carries no credentials, and its host is a public FQDN or a canonical public IP literal — never loopback, private, link-local, CGNAT, ULA, obfuscated (`2130706433`, `0x7f000001`, `127.1`) or intranet names |
| `fuzzPublicAddress` | `SafeHttps.isPublicAddress` | Accepted exactly when an independent IANA special-purpose oracle in the test accepts — never loopback, private, CGNAT, ULA, link-local, documentation, reserved or multicast, including IPv4-mapped and NAT64-embedded forms |
| `fuzzSensitiveHeader` | `SafeHttps.isSensitiveHeader` | Any header name containing a credential marker (`token`, `secret`, `authorization`, `cookie`, …) is flagged sensitive, so it cannot follow a cross-origin redirect |

`SafeHttps` is the anti-SSRF check applied to provider fetches, every
redirect hop, downloads and image loads, so a parser bypass there is a
security bug, not a cosmetic one. The fuzz module compiles
`SafeHttps.kt` from its single canonical location in the app module —
there is no copy to drift.

## How it runs

- **Every pull request** (`.github/workflows/fuzz.yml`): regression
  mode, `./gradlew :fuzz:test` — replays the seed corpus in
  `fuzz/src/test/resources/com/literate/novel/fuzz/SafeHttpsFuzzTestInputs/<method>/`
  plus any saved crashing input. Fast and deterministic.
- **Weekly and on manual dispatch**: fuzzing mode (`JAZZER_FUZZ=1`),
  one matrix job per target (`fail-fast: false`, so one crash cannot
  starve the other targets), bounded by each target's `maxDuration`
  (2m/2m/1m), seeded from the per-method corpus directories with the
  generated `.cifuzz-corpus` cached between runs. A crash or violated
  invariant fails the job and uploads the offending input as the
  `fuzz-crashing-inputs-<target>` artifact (7-day retention).
- **Locally**: `./gradlew :fuzz:test` for regression;
  `JAZZER_FUZZ=1 ./gradlew :fuzz:test --tests "*SafeHttpsFuzzTest.fuzzPublicHttpsUrl"`
  for a fuzzing run.

## Handling a finding

1. Download the crashing input from the failed run's artifact.
2. Fix the parser, not the invariant.
3. Commit the input into `SafeHttpsFuzzTestInputs/<method>/` (the
   per-method directory is both the regression corpus and the
   fuzzing seed corpus) so regression mode keeps proving the fix on
   every PR.

## Scope and limits

Only pure-JVM parsers are fuzzed today. Provider HTML/JSON parsers run
against Android `org.json` under Robolectric in the app module, whose
JUnit 4 platform Jazzer does not support; fuzzing them needs either a
JUnit 5 migration of the app tests or extracting the parsers into a
JVM module. That is future work, not silently claimed here.
