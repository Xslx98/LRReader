# Contributing to LR Reader

Thank you for your interest in LR Reader. Bug reports, feature requests and pull
requests are welcome. Security problems go through private reporting instead —
see [SECURITY.md](SECURITY.md). Everyone taking part follows the
[Code of Conduct](CODE_OF_CONDUCT.md).

## Development environment

| Tool | Version |
|---|---|
| JDK | 21 (CI uses Temurin) |
| Android SDK | compileSdk / targetSdk 36, minSdk 28 |
| NDK, CMake | `ndk` and `cmake` in `gradle/libs.versions.toml`; the build installs the NDK, install CMake once with `sdkmanager "cmake;<version>"` |
| Android Gradle Plugin, Kotlin | see `gradle/libs.versions.toml` |

All library and plugin versions live in `gradle/libs.versions.toml`. Reference
them from `build.gradle` as `libs.<alias>`; never hard-code a version.

## Build and check

```bash
git clone https://github.com/Xslx98/LRReader.git
cd LRReader
./gradlew :app:assembleAppReleaseDebug          # debug APK (arm64 + x86_64)
./gradlew app:testAppReleaseDebugUnitTest :framework:testDebugUnitTest   # unit tests (Robolectric)
./gradlew app:lintAppReleaseDebug :framework:lintDebug                   # Android lint
./gradlew detekt detektMain                     # static analysis
bash scripts/ci-check.sh                        # every CI gate, locally
```

The debug APK is written to `app/build/outputs/apk/appRelease/debug/`.

`scripts/ci-check.sh` runs the same gates as CI, among them assemble, unit tests,
lint, detekt with type resolution, the release DEX log and retrace checks, Room
schema drift, baseline growth, the `runCatching` cap, the coverage floor and the
APK size and profile checks. Run it before opening a pull request. It finds the
Android SDK through `ANDROID_HOME`, `ANDROID_SDK_ROOT` or the `sdk.dir` line of
`local.properties`.

Release builds are signed with a key that is not part of the repository;
`:app:assembleAppReleaseRelease` needs your own keystore in `local.properties`
(`RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`,
`RELEASE_KEY_PASSWORD`). You do not need it to contribute. Never commit
`local.properties`, keystores or any credential.

Every R8 release build copies its mapping to
`build/release-mapping/mapping-<versionName>-<versionCode>.txt`; each GitHub
Release carries the mapping of its APK. A release crash frame such as
`at a3.b(r8-map-id-797e…:12)` names the mapping it needs (the `pg_map_id`
header); retrace it with `retrace <mapping> <trace>` from the Android SDK
command-line tools.

## Project layout

Three Gradle modules. `app/` depends on `framework/`, and the framework cannot see the
app; `benchmark/` holds macrobenchmarks and the baseline-profile generator, run
locally against the app (not part of CI):

- `app/`: `com.lanraragi.reader.*` — application code, 100% Kotlin.
  - `client/api/` — every LANraragi REST call and its `@Serializable` DTOs;
    `@Serializable` types the UI uses unchanged live in `domain` (`ReaderStamp`, `Tankoubon`).
  - `dao/` — Room entities, DAOs and migrations (`AppDatabase` is the only database).
  - `download/` — the download engine; other packages go through `DownloadManager`
    and never use `DownloadRepository`, `DownloadScheduler` or `DownloadEventBus`.
  - `ui/scene/` — screens (scenes) and their ViewModels.
- `framework/`: `com.lanraragi.framework.*` — the reader's OpenGL ES view system
  and page gallery (`lib/glview`, `lib/glgallery`), the scene stack (`scene`), a few
  widgets and the helpers they use (`util`), inherited from EhViewer and converted
  to Kotlin, with their resources and the JNI library. Its render, layout and touch
  paths run every frame: no allocations, boxing or lambdas there.
- `app/schemas/` — exported Room schemas; CI fails when they drift.
- `config/architecture/packages.txt` — every top-level package and what it
  holds. A source file outside these packages fails the build: a new package
  is a design decision and gets its line in the same change.
- `config/architecture/rules.txt` — which package may depend on which, with the
  reason for each rule. `verifyArchitecture` (part of every build) enforces it,
  including fully qualified references; `allowlist.txt` lists existing
  violations and may only shrink. Rules may only be added: removing or editing
  one needs an `Arch-Rule-Change: <reason>` commit trailer.

## Code conventions

### Language and style

- All code, tests included, is Kotlin: `verifyArchitecture` fails on any
  `.java` file under a module's `src/`. 4-space indent, braces on the same line, `CamelCase`
  types and `camelCase` members.
- JSON uses `kotlinx-serialization` `@Serializable` classes. Gson is not allowed.
- Build LANraragi URLs with `parseBaseUrl()`, not `toHttpUrlOrNull()!!`.

### Coroutines and threads

- Network and database work is `suspend fun` + `withContext(Dispatchers.IO)`.
- No `runBlocking`, `AsyncTask` or bare `Thread` for I/O.
- No database calls on the main thread.
- A fire-and-forget `scope.launch { … }` that writes data must catch and log
  its errors.
- Wrap suspending calls with `suspendRunCatching`, not `runCatching` — the
  latter swallows cancellation. CI caps the number of plain `runCatching`.

### Architecture

- Every functional screen has a ViewModel scoped to the scene
  (`ViewModelProvider(this)`); scenes observe `StateFlow` state and
  one-shot events from a buffered `Channel` (`receiveAsFlow()`, see
  `ServerListViewModel`), and hold no business logic.
- A ViewModel takes what it needs from `ServiceRegistry` as constructor
  parameters with defaults, and does not read the registry in its body; tests
  pass their own. Use a `() -> T` parameter for what must not be created with
  the screen. A `SavedStateHandle` comes first, with `@JvmOverloads`: the
  default factory finds the constructor by reflection
  (`ViewModelFactoryConstructorsTest`).
- UI code reaches persistence through the repositories on
  `ServiceRegistry.dataModule`, not through `LegacyDb` directly.
- Network and database work that is not screen state (membership changes,
  deletes, sync) belongs to a service in its concept's package (`tankoubon`,
  `download`, …), which owns any long-lived scope it needs. UI code never
  launches on `ServiceRegistry.coroutineModule.ioScope`.
- The reader is the deliberate exception to "every screen has a ViewModel":
  `GalleryActivity` and its `GalleryProvider2` subclasses own the session.
- New singletons go into a `ServiceRegistry` module, not `LRReaderApplication`
  or a top-level `object` holding state (CI caps their number).
- Caches implement `Cacheable` and register themselves.
- Lists use `DiffUtil` or `notifyItem*()`, never `notifyDataSetChanged()`.
- Keep the existing look (theme attributes, `RoundSideRectDrawable`); do not
  introduce Material 3 widgets or new themes.

### Database

- Every schema change gets a Room migration and an exported schema, and
  updates the schema version named in `README.md` and `README.en.md` (CI
  checks both). Never use `fallbackToDestructiveMigration()`.
- API keys and other secrets never go into source code or unencrypted
  `SharedPreferences`.

### Logging

- Release builds strip `Log.v/d/i/w` with R8. A call whose arguments have side
  effects (a `Throwable` argument, a string template reading properties) is not
  stripped and fails the DEX log check. Use `Log.e` for real errors or guard the
  call with `if (BuildConfig.DEBUG)`.

### Strings

- Every new user-visible string needs all ten translations (`de es fr ja ko th
  zh-rCN zh-rHK zh-rTW` plus the default English); lint's `MissingTranslation`
  is an error. Spanish and French plurals need the `many` quantity.

### Static analysis

- detekt runs with `maxIssues: 0` and a baseline. Fix new findings; do not add
  entries to `config/detekt/baseline*.xml` or to a module's lint baseline.

## Tests

- A bug fix comes with a test that fails without the fix. A new feature comes
  with tests for its logic (ViewModels, repositories, parsers, workers).
- Prove a new guard is tested: break it on purpose (remove the check, flip the
  condition), run its test, see it fail, then restore the code.
- Unit tests run on the JVM with Robolectric. Avoid `Thread.sleep`: wait for the
  event, or use the coroutine test dispatcher.
- Line coverage of each package listed in `scripts/ci/coverage-floor.txt` must
  not drop below its floor there. Raise the floor when your change raises
  coverage.
- Tests in `app/src/test/java/com/lanraragi/reader/contract/` run the client
  against a real LANraragi in Docker, weekly and on changes to that job. The
  default test run leaves them out. A new endpoint in `client/api` gets one; see
  `scripts/ci/contract/README.md`.

## Commits and pull requests

- Branch from `main`. One logical change per commit: each commit builds, passes
  the tests and detekt, and can be reverted on its own. If the subject needs
  "and" or "also", split the commit.
- Commit messages: `<type>(<scope>): <summary>` in English, for example
  `fix(downloads): keep the failure reason after a restart`. Types: `feat`,
  `fix`, `perf`, `refactor`, `test`, `docs`, `build`, `ci`, `chore`.
- Do not rewrite commits that are already pushed to a shared branch.
- Do not skip hooks or signing (`--no-verify`, `--no-gpg-sign`).
- Fill in the pull request template; CI must be green before review.

## Reporting bugs and requesting features

Use the issue templates on
[GitHub Issues](https://github.com/Xslx98/LRReader/issues). For crashes,
**Settings → Advanced → Share diagnostics** creates a zip with redacted logs and
local crash reports — attach it instead of screenshots of logs.

## License

Contributions are released under the project's [GPLv3 license](LICENSE).
