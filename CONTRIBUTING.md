# Contributing

## Checks to run before a pull request

```bash
./gradlew :core:test :app:testDebugUnitTest :core:koverVerify   # unit tests, coverage floor of the core
./gradlew :app:lintDebug                                        # Android lint
./gradlew :app:assembleDebug :app:assembleRelease               # both APKs (R8 only runs on release)
```

CI (`.github/workflows/ci.yml`) runs the same commands on every pull request
and on `main`, shows the line coverage of each module in the job summary and
keeps the debug APK as an artifact (`lumen-debug-apk`).

## Tests

| Module | Runs on | With |
| --- | --- | --- |
| `core` | the JVM, no Android | JUnit 5, the fakes in `core/src/test/kotlin/app/lumen/core/testing` |
| `app` | the JVM (`app/src/test`) | JUnit 4, OkHttp's MockWebServer for the HTTP adapter |

Logic belongs in `core`, behind a port, where it is tested without a phone;
`app` holds the Android adapters. `:core:koverVerify` fails under 95 % of
lines covered.

## Trying a build on the phone

- A pull request: download `lumen-debug-apk` from its CI run. It installs as
  **Lumen debug** (`app.lumen.assistant.debug`), next to the released app,
  and every debug APK is signed with the same committed key
  (`app/debug.keystore`), so the next one installs over it.
- `main`: install `lumen-X.Y.Z.apk` from the
  [latest release](https://github.com/XavierChevalier/lumen/releases/latest).

## Commit messages and pull request titles

Releases are computed from them, so they follow
[Conventional Commits](https://www.conventionalcommits.org). Pull requests
are squash-merged: the title becomes the commit message, and the `PR title`
check enforces the format.

```text
<type>: <what changes, in the imperative>
```

| Type | For | Next version (from 0.x) | In the changelog |
| --- | --- | --- | --- |
| `feat` | a new feature | minor: 0.1.0 → 0.2.0 | Features |
| `fix` | a bug fix | patch: 0.1.0 → 0.1.1 | Bug Fixes |
| `perf` | faster, same behaviour | patch | Performance |
| `docs`, `refactor`, `test`, `ci`, `chore` | everything else | none: no release | hidden |

## Releases

Merging a `feat`, `fix` or `perf` pull request into `main` publishes a new
APK, with nothing to do by hand (`.github/workflows/release.yml`):

1. CI passes on `main`.
2. [release-please](https://github.com/googleapis/release-please) opens the
   `chore: release X.Y.Z` pull request (`version.txt`, `CHANGELOG.md`) and
   the workflow merges it.
3. release-please tags `vX.Y.Z` and publishes the GitHub release with its
   changelog section.
4. The `apk` job builds the release APK from that tag, checks it
   (`scripts/verify-apk.sh`: application id, version, signing certificate)
   and attaches `lumen-X.Y.Z.apk` and its SHA-256 to the release.

`version.txt` is the single source of the version: Gradle reads it for
`versionName` and derives `versionCode` from it (0.2.1 → 201), so each
release installs over the previous one.

If the `apk` job failed after the release was published, run the workflow by
hand with the tag (Actions → Release → Run workflow → `tag`: `vX.Y.Z`).

### Signing key

Android only updates an app with an APK signed by the same key, so releases
are signed with one long-lived key, kept out of the repository:

- Secret `LUMEN_KEYSTORE_B64`: the PKCS12 keystore, base64-encoded (alias
  `lumen`). Without it the release workflow stops before releasing anything.
- `app/release-cert.sha256`: the SHA-256 of its certificate. The release
  fails if the APK is signed with anything else.

Keep a copy of the keystore outside GitHub (a secret cannot be read back).
Losing it means uninstalling Lumen before installing a build signed with a
new key, and entering the settings again.

### Repository settings the workflow needs

- Settings → Actions → General → Workflow permissions → **Allow GitHub
  Actions to create and approve pull requests** (release-please opens the
  release pull request with the workflow's token).
- Optional secret `RELEASE_PLEASE_TOKEN` (a personal token): only needed if
  the release pull request itself should run CI.
