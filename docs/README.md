# Documentation

Start here. The root files are the contract (what a visitor or
contributor needs in 60 seconds); this folder is the manual (what a
maintainer needs on release day).

| Document | What it answers |
| --- | --- |
| [architecture.md](architecture.md) | How is the app structured — packages, components, data flow? |
| [development.md](development.md) | How do I build, test and lint the app locally? |
| [ci-cd.md](ci-cd.md) | What runs in CI, how do I cut a release, what if it fails? |
| [security.md](security.md) | What is the threat model — signing, provenance, secrets, what CI checks? |
| [adr/](adr/) | Architecture Decision Records — why things are the way they are |

Root documents:

- [../README.md](../README.md) — project overview, install, features
- [../CONTRIBUTING.md](../CONTRIBUTING.md) — how to contribute
- [../SECURITY.md](../SECURITY.md) — supported versions, how to report a vulnerability
- [../CODE_OF_CONDUCT.md](../CODE_OF_CONDUCT.md) — community rules
- [../CHANGELOG.md](../CHANGELOG.md) — user-facing change history
- [../SUPPORT.md](../SUPPORT.md) — where to ask questions

One rule for this folder: the workflow files under `.github/workflows/`
are the executable truth. Docs explain them; they never duplicate their
logic. If a doc and a workflow disagree, the workflow is right and the
doc is a bug — fix the doc.

One more rule, for the whole repo: each topic lives in exactly one
place. The root README is the overview and quick start; this folder is
the manual. The README links to a doc, it does not repeat it.
