# Lumen

Android assistant (Kotlin, Compose). Architecture and features: `README.md`.
Checks, tests, commit format and how releases work: `CONTRIBUTING.md`.

- `core/` is pure Kotlin/JVM: agent loop, LLM client, tools, ports. No Android
  import ever lands there. `app/` implements the ports with Android APIs.
- New logic goes in `core` behind a port and comes with a test that fails
  without it. Tests are named after the behaviour (`` `a declined action is not executed` ``),
  use the fakes in `core/src/test/kotlin/app/lumen/core/testing`, and never
  assert on call order or private state.
- User-facing strings are French; code, comments and commits are English.
- Pull request titles follow Conventional Commits (`feat:`, `fix:`, …): the
  title is the squash commit, and `feat`/`fix`/`perf` publish a release.
  Never edit `version.txt`, `CHANGELOG.md` or `.release-please-manifest.json` by hand.
- Before pushing: `./gradlew :core:test :app:testDebugUnitTest :core:koverVerify :app:lintDebug :app:assembleDebug`.
- In the Jeeves `claude-code` container (4 GiB of RAM, shared), replace
  `./gradlew` with `/workspace/claude-code/toolchains/lumen-gradle.sh`: it
  caps the JVMs and queues builds. A plain `./gradlew` gets OOM-killed there.
