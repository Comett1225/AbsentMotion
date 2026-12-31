# AGENTS.md — AbsentMotion

This file captures high-signal guidance for future OpenCode sessions. Every line answers: "Would an agent likely miss this without help?" If not, it's left out.

## Quick branching / PR flow

- One change per pull request (CONTRIBUTING.md:32-35)
- Bugs and ideas go in GitHub Issues or the bug report form
- Security problems: SECURITY.md
- New third-party code needs a compatible licence and an entry in THIRD_PARTY_NOTICES.md

## Build environment

- **JDK 21** — pinned; Homebrew's default JDK 27 does not work with AGP 9.4.1
- **Android SDK** — create `local.properties` in project root with `sdk.dir=/path/to/Android/sdk`
- **Android NDK** 30.0.16248370 — set `ANDROID_NDK` env var if not at `~/Library/Android/sdk/ndk/30.0.16248370`
- **CMake 3.31.6** — pinned in `android/build.gradle.kts`
- **Ninja** — must be on `PATH` (for Skia)
- **Python 3** — `tools/check.sh` needs `numpy`, `Pillow`, `fontTools`
- **Gradle** — wrapper downloads Gradle 9.8.2 itself

## Building the Android app

From the repository root:

```sh
# Debug APK, free (foss) flavour — no Google libraries
./gradlew :app:assembleFossDebug

# Debug APK, compatible flavour (Android 8–12)
./gradlew :app:assembleCompatDebug

# Release APK, foss flavour
./gradlew :app:assembleFossRelease

# Release APK, compat flavour (needs tools/build_skia.sh compat first)
./gradlew :app:assembleCompatRelease

# x86_64 APK (Chromebooks)
./gradlew -PamAbi=x86_64 :app:assembleFossRelease

# Test copy beside real app
./gradlew -PamTest=true :app:assembleFossDebug
```

**Flavor specifics:**

- `foss` — free, no Google libraries at all
- `compat` — Android 8–12 build, links foss sources/assets, uses API-28 Skia (`AM_COMPAT`), gates features via `Tier.kt`
- `compat32` — 32-bit ARM (`armeabi-v7a`), same sources/features as `compat`, `minSdk = 26`

**Signing:**

- Release signing needs `signing.properties` in project root (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`)
- Without it, release APKs are unsigned (`*-unsigned.apk`) — sign with `apksigner` yourself
- Debug builds use the debug key for your phone
- To create a release key: `keytool -genkeypair -v -keystore release.jks -alias absentmotion -keyalg RSA -keysize 4096 -validity 10000` — never commit it

**Test copy:**

- `-PamTest=true` creates `app.absentmotion.test` ("AbsentMotion Test") that installs beside the real app with its own projects/settings

## Building the desktop app (macOS/Windows/Linux)

From the `pc/` directory:

```sh
./gradlew run        # start the app
./gradlew test       # desktop tests
./gradlew createDistributable  # build platform-specific distro
```

**Platform-specific:**

- macOS: `./gradlew run -Ptarget=macos-arm64` (Apple silicon) or `./gradlew run -Ptarget=macos-x64` (Intel)
- Linux: Needs Skia built for the target (`linux/skia.sh`), FFmpeg deps, NASM on `PATH`
- Windows: Needs FFmpeg deps, NASM on `PATH`, `windows/build.ps1`

**Desktop test quirks:**

- Without Vulkan driver, engine draws on CPU; frame blending, optical-flow, motion blur, Datamosh fail
- Need `AM_VULKAN_CPU=1` to skip software Vulkan driver
- Need UTF-8 locale: `LC_ALL=C.UTF-8`; without one, file names outside ASCII fail
- Two sound tests need a real sound card; one AAC test expects macOS/Windows encoder bit rates; Linux AAC writes fewer bits
- `DeskParityRoundTest.filesFromTheSystemOpenOrImport` hangs headless on Linux — leave it out by passing `--tests` for every other class/method

**Timing tests:**

```sh
AM_TIMING=1 ./gradlew test --tests app.absentmotion.pc.ExportTimingTest
# prints fps for each export stage

AM_TIMING=1 ./gradlew test --tests app.absentmotion.pc.FirstProjectTimingTest
# prints time to first frame
```

## Running tests

From the repository root:

```sh
./gradlew test  # runs unit tests
```

**`tools/check.sh` — run before every commit:**

```sh
./tools/check.sh        # full check (compiles all flavours, runs unit tests, lint, publish check, etc.)
./tools/check.sh --quick  # quicker: compiles foss, runs its unit tests, compiles desktop app
```

Both modes build three host libraries (`tools/audio_dsp.sh --lib`, `tools/pivot.sh --lib`, `tools/tracker_check.sh --lib`).

`--quick` then compiles `foss`, runs its unit tests and compiles the desktop app.
`--full` compiles `foss`, `compat` and `compat32`, runs foss and compat unit tests and lint, checks native API floor and page alignment of release libraries, and runs desktop tests.

**Known skips in `--full`:** any skipped check except the publish check ends as INCOMPLETE (exit code 3). Checks that may be skipped: shader check (needs `tools/sksl_check/build.sh`), publish check (needs private word list).

## Build flavors and product flavors

The Android module has three distribution flavors (`foss`, `compat`, `compat32`) defined in `android/build.gradle.kts`:
- `foss` — `minSdk = 33`, arm64-v8a or x86_64, no Google libraries
- `compat` — `minSdk = 26`, same app id/version/key as `foss`, Android 8–12
- `compat32` — 32-bit ARM (`armeabi-v7a`), `minSdk = 26`, same as `compat` but 32-bit

Each flavor adds its own offline background remover (`android/src/foss/`).

## CI / reproducible builds

- `.github/workflows/build.yml` builds unsigned `foss` APK in a Debian container
- Two builds of the same commit must produce byte-identical unsigned APKs
- Compare artifacts with `cmp first.apk second.apk` before a release
- Keep Gradle wrapper, Android plugin, Kotlin, NDK, Skia and native source pins stable
- Release signing is a separate step

## Code organization

- **`shared/kotlin/app/absentmotion/`** — core Kotlin UI (Compose), effects, AI, library code used by all platforms
- **`android/`** — Android‑specific: manifest, activities, services, engine thread, camera, icons, flavours, unit tests
- **`pc/`** — desktop (Compose Multiplatform + JNI native library); `src/standins/kotlin/android/**` provides desktop versions of Android classes
- **`shared/cpp/`** — C++ engine on top of Skia; effects and text rendering
- **`third_party/skia/`** — Skia built from source via `tools/build_skia.sh`; pinned to `chrome/m156` commit `95ee33d7ec7791ab9c071675710a14fe6408ae4f`
- **`tools/`** — helper scripts (`check.sh`, `release.sh`, `build_skia.sh`, etc.)

## Development gotchas

- **`toolVerificationOff`** — set via `-PtoolVerificationOff=true` Gradle property; allows unsigned tools; release builds always check tool signatures
- **`testerBuild`** — creates `app.absentmotion.tester` ("AbsentMotion Tester"), separate from real app; use `-PtesterBuild=true` on release builds
- **`amAbi`** — default `arm64-v8a`; must be `arm64-v8a` or `x86_64`
- **`packLanguages`** task — copies `shared/assets` into APK; `packLanguagesCompat` also adds `android/src/compat/slow-assets` (12 fps versions of moving effect pictures)
- **Unit test inputs** — tests read `shared/assets`, `shared/res`, `testdata/`, 12 fps pictures, `version.properties`, `src/main/res/xml/locales_config.xml`, `src/foss/assets`; Gradle re-runs tests when these change
- **`toolVerificationOff` and `testerBuild` are separate** — `testerBuild && release` throws: "testerBuild and amTest are separate apps: pick one"
- **No `eval`, `new Function`, `import`, `require`, `Date`, `Promise`/`async`, timers, typed arrays, `Proxy`, `WeakRef`, `SharedArrayBuffer`, DOM, `fetch`** in tools (they run on QuickJS with explicit restrictions)
- **Kotlin compiler** — all warnings-as-errors for compile tasks (not Test tasks)

## Testing quirks

- Unit tests read `shared/assets` and `shared/res` as inputs — Gradle skips re-running when unchanged
- Tests have JVM arg `--enable-native-access=ALL-UNNAMED`
- `jvmArgs("--enable-native-access=ALL-UNNAMED")` in `android/build.gradle.kts` and `pc/build.gradle.kts`
- Some tests need real sound card; one AAC test expects macOS/Windows encoder bit rates
- Linux desktop tests: `DeskParityRoundTest.filesFromTheSystemOpenOrImport` hangs headless — filter with `--tests`
- Without Vulkan: engine draws on CPU; some effects fail (frame blending, optical-flow, motion blur, Datamosh)
- AAC test on Linux writes far fewer bits for quiet test clip
- Two sound tests need a real sound card

## Release workflow

```sh
# Bump version and build release APKs
./tools/release.sh [patch|minor|major]

# Needs signing.properties; bumps version.properties, runs tools/check.sh --quick,
# then on Mac runs the playback speed gate (tools/render_bench/run.py --base <last tag> --playing --gpu --gate 1.15),
# builds release APKs of every flavour, runs full tools/check.sh, and runs api_check.py + publish_check.sh --apk
```

Output APKs:
- `build/release/AbsentMotion-<version>-foss.apk`
- `build/release/AbsentMotion-<version>-compatible.apk`
- `build/release/AbsentMotion-<version>-compatible-32bit.apk`
- `build/release/AbsentMotion-<version>-foss-x86_64.apk` and `-compatible-x86_64.apk`

## How to investigate further

- `docs/BUILD.md` — full building instructions (sections 1–10)
- `docs/TOOLS.md` — tool system reference (permissions, API, limits, WebAssembly, Rust/C templates)
- `CONTRIBUTING.md` — contributing guidelines, licence, PR process
- `shared/kotlin/app/absentmotion/` — start with `ui/` for UI, `library/` for core functionality, `ai/` for AI models
- `android/build.gradle.kts` — flavor and build configuration
- `pc/build.gradle.kts` — desktop build configuration
- `tools/check.sh` — the pre-commit check script
