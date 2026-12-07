# Test suite, CI jobs and flakiness: 35 optimization points

Read-only audit of `.github/workflows/build.yml`, `tools/check.sh`, the Gradle build files, and the Android/desktop test sources. No builds or tests were run. Points are ordered by expected value: CI cost first, then build configuration, then host-test scripts, then individual flaky tests.

Effort: **S** under 30 minutes, **M** 1–3 hours, **L** more than a day.

---

## 1. Cache Gradle, the Android SDK and the NDK across all four jobs

**File:** `.github/workflows/build.yml:38-55`

**Problem:** Every job runs `apt-get update && apt-get install` and downloads `commandlinetools-linux-11076708_latest.zip`, then `sdkmanager` installs `platform-tools`, `platforms;android-37.0`, `build-tools;37.0.0`, `cmake;3.31.6` and `ndk;30.0.16248370` into an ephemeral `/opt/android-sdk`. Nothing is cached: not `~/.gradle`, not `/opt/android-sdk`, not the Gradle 9.8.2 distribution. The same setup is duplicated at lines 86-103, 140-157 and 204-212.

**Fix:** Add `gradle/actions/setup-gradle` (which caches `~/.gradle/caches` and `~/.gradle/wrapper`) and an `actions/cache` entry for `/opt/android-sdk` keyed by `ndkVersion` from `android/build.gradle.kts:33`, or move the whole toolchain into a prebuilt container image `FROM debian:trixie@sha256:...` with the SDK already installed.

**Impact:** Removes roughly 1–2 GB of downloads and 5–15 minutes of setup per job, i.e. 20–60 minutes per PR run; also removes the most common CI network failure source.

**Effort:** M

---

## 2. Cancel superseded PR runs

**File:** `.github/workflows/build.yml:3-22`

**Problem:** The workflow has no `concurrency` block. Every push to a PR starts four long jobs (170-minute timeouts); pushing again while they run leaves the old set consuming runners. `pages.yml:20-22` already shows the intended pattern.

**Fix:** Add

```yaml
concurrency:
  group: build-${{ github.workflow }}-${{ github.ref }}
  cancel-in-progress: ${{ github.event_name == 'pull_request' }}
```

and keep tags uncancelled.

**Impact:** On active PRs this eliminates one or more complete four-job runs per branch update, the single largest avoidable CI cost in the repository.

**Effort:** S

---

## 3. Stop building three APKs on every pull request

**File:** `.github/workflows/build.yml:25,73,127`

**Problem:** `foss-apk`, `compat-apk` and `x86_64-apk` all run for `pull_request` (`build.yml:19`) with no qualification. Each rebuilds Skia (`foss-apk:60-61`, `compat-apk:108-111`, `x86_64-apk:162-165`) and the native code, and none of them runs tests.

**Fix:** Gate the APK jobs with `if: github.event_name != 'pull_request' || contains(github.event.pull_request.labels.*.name, 'build-apk')`, and add a `workflow_dispatch` path for on-demand APK runs. Keep `verify` on every PR.

**Impact:** Removes three long-running jobs from the normal PR path, typically the majority of the workflow's wall-clock and runner minutes.

**Effort:** S

---

## 4. Skip the whole workflow for documentation-only changes

**File:** `.github/workflows/build.yml:19-20`

**Problem:** `pull_request:` and `push: tags: v*` have no `paths`/`paths-ignore`. A typo fix in `docs/`, `README.md` or `site/` still triggers the four-job Android/native pipeline.

**Fix:** Add `paths-ignore: ['docs/**', 'site/**', '**/*.md', '.github/social-preview.png']` to `pull_request` and keep a separate lightweight Markdown/link check if needed.

**Impact:** Documentation and website PRs finish with no runner consumption instead of a full build.

**Effort:** S

---

## 5. Run lint even when the quick tests fail

**File:** `.github/workflows/build.yml:257-261`

**Problem:** The compat test step only runs if `steps.quick.outcome == 'success'` (or diagnostic mode), and lint's condition requires `steps.compat.outcome` to be `success` or `failure`. When one unit test fails in `check.sh --quick`, compat is skipped, so lint is skipped as well. The job then reports a test failure without lint results and needs a second run after the test is fixed.

**Fix:** Change the lint condition to `if: ${{ !cancelled() }}` so it always runs, and let the final `Failed unit tests` step aggregate outcomes. Leave compat gated only if compile failure makes it meaningless.

**Impact:** Saves one full verify re-run per test failure and surfaces style/API errors in the same run.

**Effort:** S

---

## 6. Use one Gradle invocation for all verify tasks

**File:** `.github/workflows/build.yml:213-217,255-261`

**Problem:** The verify job calls Gradle at least three times: inside `tools/check.sh --quick` (`check.sh:119`), then `./gradlew :app:testCompatDebugUnitTest` (`build.yml:258`), then `./gradlew :app:lintFossDebug :app:lintCompatDebug` (`build.yml:261`). Each invocation pays configuration, project evaluation, and up-to-date checks; the daemon is reused but the configuration is not. `--continue` is not used, so a failure in one task can hide the rest.

**Fix:** Expose the Android task list from `check.sh` (for example `AM_ANDROID_TASKS`) and run one `./gradlew ... --continue :app:testFossDebugUnitTest :app:testCompatDebugUnitTest :app:lintFossDebug :app:lintCompatDebug` for CI, or add a dedicated `verifyCi` task. Keep the desktop compile as a separate step only because it uses a different wrapper.

**Impact:** Replaces three configuration phases with one and lets lint run in the same build graph; typically saves 30–90 seconds and one daemon start.

**Effort:** M

---

## 7. Make `check.sh --quick` actually quick

**File:** `tools/check.sh:99-115`

**Problem:** All 23 static checks (`check.sh:75-97`) and the four host-library builds are started before the `if [ "$mode" = quick ]` branch at line 117. `--quick` only changes the Android/desktop task list (lines 119 and 151-153); it still runs the licence, font, site, i18n, effect, parity, contract, WASM and native host checks. The verify job's `Quick checks` step is therefore bounded by the slowest static check, not by compiling and testing the app.

**Fix:** Split modes into `--quick` (Android compile/unit test + desktop compile only) and `--static` (the `CHECKS` list), and run them as two CI steps or two jobs. Keep the combined `--full` for releases.

**Impact:** Shortens the PR critical path to the Android/desktop work and moves 23 unrelated checks off it; on a 2-vCPU runner the static batch is often several minutes.

**Effort:** M

---

## 8. Cap the 23 concurrent static checks

**File:** `tools/check.sh:100-104`

**Problem:** The `while read` loop starts every entry in `CHECKS` in the background with no limit. On GitHub's 2-vCPU/7 GB runner this means 23 Python processes, several of which parse the 374 KB `i18n_source.json`, 87 MB of shared assets or the font manifest at the same time. Memory pressure and context switching make each check slower and make timings unstable.

**Fix:** Feed the list through `xargs -P "$(nproc)" -I{}` or a small job-slot loop; run at four workers on developer machines and two on CI.

**Impact:** Removes CPU oversubscription and OOM risk; total static-check time becomes predictable instead of collapsing under load.

**Effort:** S

---

## 9. Upload test reports only on failure and skip the HTML report

**File:** `.github/workflows/build.yml:282-290`

**Problem:** `test-results` is uploaded with `if: ${{ !cancelled() }}`, so every green run uploads the JUnit XML plus `android/build/reports/tests` (the full HTML report, whose size grows with the 5,000+ test cases) and lint XML. Artifact upload is on the critical path and retained for the default 90 days.

**Fix:** Upload `android/build/test-results/**/*.xml` and `lint-results-*.xml` with `if: failure() || inputs.diagnostic`, add `retention-days: 7`, and drop the HTML report or generate it only in diagnostic runs.

**Impact:** Saves 10–40 seconds per run and removes hundreds of MB of retained artifacts per week.

**Effort:** S

---

## 10. Do not install NDK and CMake in the verify job

**File:** `.github/workflows/build.yml:204-212`

**Problem:** `verify` runs `sdkmanager "platform-tools" "platforms;android-37.0" "build-tools;37.0.0" "cmake;3.31.6" "ndk;30.0.16248370"`, but its Gradle tasks are `compileFossDebugKotlin`, `testFossDebugUnitTest` (`tools/check.sh:119`), `testCompatDebugUnitTest`, `lintFossDebug`, `lintCompatDebug`, and the desktop compile (`check.sh:151-153`). No task runs CMake or the NDK toolchain; the APK jobs are the only ones that do.

**Fix:** Install only `platform-tools`, `platforms;android-37.0` and `build-tools;37.0.0` in verify. If AGP validates `ndkVersion` during configuration, cache the NDK instead of downloading it per run (see point 1).

**Impact:** Removes roughly 1–1.5 GB of download/install per verify run and several minutes of setup.

**Effort:** S

---

## 11. Pin the container digest and host toolchain

**File:** `.github/workflows/build.yml:29`

**Problem:** All four jobs use the mutable `debian:trixie` tag, and `apt-get install` (lines 42, 90, 144, 196) leaves `clang`, `lld`, `openjdk-21`, `python3` and `nodejs` unversioned. A Debian testing update can change Clang's diagnostics; `tools/tracker_check.sh:11` and `tools/audio_dsp.sh:7` compile with `-Werror`, so a new warning turns CI red without a source change.

**Fix:** Pin `container: debian:trixie@sha256:<digest>` and the clang/openjdk package versions, or publish the prepared image used by point 1 and reference it by digest.

**Impact:** Removes an entire class of "passed yesterday, fails today with no diff" failures and makes native test results reproducible.

**Effort:** S

---

## 12. Put timeouts on setup and build steps

**File:** `.github/workflows/build.yml:28`

**Problem:** Jobs have 60- or 170-minute timeouts (`:28`, `:76`, `:130`, `:185`) but individual steps have none. A stalled `apt-get`, `sdkmanager`, `curl` or Gradle download keeps a runner occupied until the job timeout; the timeout values are large enough that a hung PR burns an hour or more.

**Fix:** Add `timeout-minutes` per step: 10 for package/SDK installs, 90 for the APK Gradle step, 20 for unit tests, 15 for lint, and keep a 170-minute job ceiling only for the native builds.

**Impact:** Converts hour-long hangs into 10–20 minute failures, freeing runners and giving faster feedback.

**Effort:** S

---

## 13. Fail the report parser on malformed JUnit XML

**File:** `.github/workflows/build.yml:231-235`

**Problem:** The inline `test_failures.py` does `try: tree = ET.parse(f) except ET.ParseError: continue`. If a test JVM crashes, is killed by the job timeout, or writes a truncated XML file, that file is silently skipped. The step then exits 0 when no failures were parsed, so a crashed test process can produce a green run.

**Fix:** Record parse errors and exit non-zero (or emit `::error`), for example `bad.append(f)` in the `except` and `sys.exit(1 if failed or bad else 0)`. Also check each suite's `tests`/`failures`/`errors` attributes for consistency.

**Impact:** Prevents false-green CI from crashed forks, a common flakiness failure mode on memory-constrained runners.

**Effort:** S

---

## 14. Enable Gradle build cache and configuration cache

**File:** `gradle.properties:1-2`

**Problem:** The root properties contain only `org.gradle.jvmargs` and `android.useAndroidX`. `pc/gradle.properties:1-3` likewise has no caching flags. Every Gradle invocation reconfigures the project and recompiles what could be reused; CI cannot share task outputs between the four jobs.

**Fix:** Add `org.gradle.caching=true`, `org.gradle.configuration-cache=true`, and `org.gradle.configuration-cache.problems=warn` initially to both `gradle.properties` files. Use `--build-cache` in CI alongside `gradle/actions/setup-gradle`. Fix the few tasks that capture `System.currentTimeMillis()` at configuration time (`pc/build.gradle.kts:95`) before making the configuration cache strict.

**Impact:** Configuration cache typically saves 20–50% of configuration time per invocation; build cache avoids re-running unchanged compile/lint tasks across variants and local runs.

**Effort:** M

---

## 15. Run Android unit tests in parallel forks

**File:** `android/build.gradle.kts:214-224`

**Problem:** `tasks.withType<Test>().configureEach` sets JVM args, logging and inputs but never `maxParallelForks`, so 373 test classes / about 2,680 `@Test` methods run sequentially in a single JVM. Most of these are pure model/parser tests that parallelize well.

**Fix:** Set `maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)` and `forkEvery = 0` for `test*UnitTest`, then add a JUnit category or name filter for the timing-sensitive classes (points 29–32, 35) so they run in a dedicated single fork. Start with 2 forks on CI.

**Impact:** Roughly 1.5–2× faster Android unit-test execution on CPU-bound parser/model tests; also reduces the tail where one slow class holds the whole run.

**Effort:** M

---

## 16. Give Android test workers a real heap

**File:** `android/build.gradle.kts:214-216`

**Problem:** The test task only passes `--enable-native-access=ALL-UNNAMED`; Gradle's default test worker heap is 512 MB. Large suites (`BackupTest` is 47 KB of source, `ProjectStoreTest` 28 KB, `LargeProjectXmlTest`) build and serialize large XML trees. The workers spend time in GC and can OOM on the 3 GB Gradle daemon configuration.

**Fix:** Set `maxHeapSize = "1g"` per worker (or `2g` when a single fork is used), `minHeapSize = "512m"`, and `jvmArgs("-XX:+UseParallelGC")` for test workers; also reduce the Gradle daemon to `-Xmx2g` in `gradle.properties` so two workers fit on a 7 GB runner.

**Impact:** Fewer GC pauses and OOM flakes in the largest tests; no change to test logic.

**Effort:** S

---

## 17. Narrow the test task inputs from 8,401 files / 87 MB of assets

**File:** `android/build.gradle.kts:217-219`

**Problem:** Every Test task declares `inputs.dir("../shared/assets")` (8,401 files, 87,786,115 bytes), `../shared/res` and `../testdata`. Gradle fingerprints all of them for `testFossDebugUnitTest`, again for `testCompatDebugUnitTest`, and again for each diagnostic `--rerun`. Any effect thumbnail or help page change invalidates every test task, even though only a few tests read assets. The same pattern exists at `pc/build.gradle.kts:285-287`.

**Fix:** Generate a small `testAssets.manifest` containing the paths/hashes the tests actually read (or a test-only asset subset) and declare that file as the input. Keep the full asset tree as an input only for the packaging tasks.

**Impact:** Removes repeated 87 MB fingerprinting and stops unrelated asset edits from re-running the whole suite; saves seconds per task and avoids unnecessary CI test runs.

**Effort:** M

---

## 18. Stop running the entire suite twice for the compat flavor

**File:** `android/build.gradle.kts:139`

**Problem:** `named("testCompat") { kotlin.directories += "src/testFoss/kotlin" }` makes the compat variant run every class in `src/test` again. `src/testFoss` contains a single file, `BackgroundRemovalTest.kt`, and only `TierTest.kt` and `SmoothingTest.kt` actually read `BuildConfig.COMPATIBLE`. CI runs `testFossDebugUnitTest` and then `testCompatDebugUnitTest` (`build.yml:258`), doubling 373 classes for two flavor-sensitive tests.

**Fix:** Move `BackgroundRemovalTest.kt` into `src/test`, and restrict the compat task to the flavor-sensitive classes with `filter { includeTestsMatching("app.absentmotion.TierTest"); includeTestsMatching("app.absentmotion.SmoothingTest") }`, or parameterize those two tests over the flag and drop the compat test task.

**Impact:** Cuts Android unit-test time roughly in half in CI (about 2,680 tests instead of 5,360), with no loss of meaningful coverage.

**Effort:** S

---

## 19. Remove or wire up the unused `testCompat32` source set

**File:** `android/build.gradle.kts:146`

**Problem:** `named("testCompat32") { kotlin.directories += "src/testFoss/kotlin" }` is configured, but neither `tools/check.sh` (lines 119, 123) nor `build.yml` ever runs `:app:testCompat32DebugUnitTest`. The variant exists only as configuration and gives a false impression that 32-bit compat is tested.

**Fix:** Either delete the `testCompat32` source-set block, or add `:app:testCompat32DebugUnitTest` to the full (release) check on an emulator-free matrix shard. Do not leave it half-configured.

**Impact:** Removes dead configuration; if wired up, adds real 32-bit coverage instead of silent omission.

**Effort:** S

---

## 20. Replace `forkEvery = 25` with explicit state isolation

**File:** `pc/build.gradle.kts:273`

**Problem:** The desktop test task starts a new JVM every 25 test classes. With 229 test classes that is about ten JVM launches, each reloading Compose, Skiko and the native library, and each losing JIT warm-up. It is a workaround for tests that mutate global system properties (see point 34), not a real isolation boundary.

**Fix:** Add `@After` resets for `user.home`, `am.data`, `am.exports` and similar properties to the classes that set them, then raise `forkEvery` to 100 or remove it. If a few tests still need a clean JVM, move them to a separate task/fork.

**Impact:** Saves an estimated 1–2.5 minutes per desktop test run and makes test order less surprising.

**Effort:** M

---

## 21. Keep screenshot and timing diagnostics out of the default desktop test task

**File:** `pc/build.gradle.kts:272`

**Problem:** `tasks.test` has no `include`/`exclude` filter, so `./gradlew test` (called from `tools/check.sh:156`) runs screenshot generators and timing benchmarks alongside unit tests. Examples: `DeskShotsTest.kt:91-136` performs two real exports and waits up to 120 seconds each, `DeskTimelineTest.kt:768` sleeps 12 seconds, `DeskParityRoundTest.kt:399` sleeps 4 seconds, `ExportTimingTest`, `DeskAudioTest.kt:220-307` runs 2.6-second real-time playback checks, and multiple `*ShotsTest` classes capture images. These are slow, GPU/ffmpeg dependent, and flaky on CI.

**Fix:** Add a `diagnostics` source set or JUnit category, move/rename these classes (`*ShotsTest`, `*TimingTest`, `DeskParity*`, `DeskAudioTest`, `VideoDecodeTest`) behind `exclude("**/*ShotsTest.class", ...)`, and keep a `diagnostics` task for nightly runs. This also makes it feasible to run the fast desktop tests in CI, which currently only compiles them (`check.sh:151-153`).

**Impact:** Removes several minutes and the least reliable tests from every desktop run; enables a meaningful fast desktop CI test job.

**Effort:** M

---

## 22. Make `nativeBuild` incremental instead of always executing

**File:** `pc/build.gradle.kts:100-106`

**Problem:** `nativeBuild` is a plain `Exec` task with only `commandLine`; it declares no `inputs` or `outputs`. `tasks.test` depends on it (`pc/build.gradle.kts:283`), so every `./gradlew test` runs CMake configure and `cmake --build` even when nothing changed. On a fresh CI checkout this is unavoidable, but locally and in repeated CI runs it is pure overhead.

**Fix:** Declare `inputs.files(fileTree("native"), "build.gradle.kts", "../macos/build.sh")` and `outputs.file(layout.buildDirectory.file("$nativeDir/$nativeName"))`, or wrap the CMake build in a task with proper input/output declarations. Keep the current shell script for developer use.

**Impact:** Removes seconds to minutes of CMake work from each test invocation when the native sources are unchanged.

**Effort:** S

---

## 23. Lint one flavor, not both

**File:** `.github/workflows/build.yml:261`

**Problem:** Verify runs `:app:lintFossDebug :app:lintCompatDebug`. Both variants analyze the same `shared/kotlin` and `android/src/main` sources; compat only adds `src/foss/kotlin`, changes `minSdk` and sets `COMPATIBLE=true`. With `checkReleaseBuilds = false` (`android/build.gradle.kts:91`), lint is already debug-only, and the second run mostly repeats the same analysis.

**Fix:** Run `lintFossDebug` in CI, and run `lintCompatDebug` only in the full/release check or nightly. If a compat-specific manifest or `minSdk` rule is needed, add a targeted lint check instead of a full second variant.

**Impact:** Roughly halves Android lint time, typically 1–3 minutes per run.

**Effort:** S

---

## 24. Build the pivot host engine on Linux or fail closed

**File:** `tools/pivot.sh:7-11`

**Problem:** The script hardcodes `libs=$skia/out/mac-v2-2-arm64`, links with macOS frameworks (`-framework CoreText ...`, lines 25-26), and exits 0 with "skipped" when that directory is absent. CI's `verify` never builds host Skia and `check.sh --quick` calls `pivot.sh --lib` (line 112), so `PivotEngine.loaded` is false and nine test classes are silently skipped: `PivotEngineTest`, `ShapeGeometryTest`, `TiltedLayerBoundsTest`, `TiltedLayerHitTest`, `DeepParentChainTest`, `EdgeValueEngineTest`, `SceneEdgeOnPixelsTest`, `PointMarksBehindTheCameraTest`, `PointsBehindTheCameraTest`; one method of `TextSpacingEffectTest` is skipped too. The report parser prints but does not fail on `SKIPPED` (`build.yml:242-246`).

**Fix:** Add a Linux/CMake build of the pivot host library and use it in CI, or at minimum make `check.sh` record an explicit failure when the pivot library is missing in CI and add a nightly job that builds it. Treat unexpected skips of host-backed tests as errors in the parser.

**Impact:** Restores real coverage for the engine, geometry and pivot paths instead of a green run with ten skipped classes.

**Effort:** L (cross-platform build) / S (fail-closed)

---

## 25. Compile `tracker.cpp` once, not three times

**File:** `tools/tracker_check.sh:11-18`

**Problem:** The script does three separate Clang invocations over the 35 KB `tracker.cpp`: `-fsyntax-only` at line 11, the host test binary at line 14, and the JNI shared library at line 18. Each pays parse and optimization cost.

**Fix:** Compile `tracker.cpp` once to a PIC object with the common flags, then link it into both the host test and the JNI library. Drop the `-fsyntax-only` pass or make it conditional on a `--check` flag.

**Impact:** Saves roughly one third of the tracker host build time (about 10–20 seconds) on every `check.sh` run.

**Effort:** S

---

## 26. Cache the QuickJS compile and take it off the critical path

**File:** `tools/tool_js.sh:8-10`

**Problem:** The 3.1 MB `third_party/quickjs/quickjs-amalgam.c` is compiled at `-O2` on every `check.sh` run, then `tool_core.c`, `tool_jni.c` and `tool_wasm.c` are linked. `check.sh:112-113` runs `pivot.sh` and then `tool_js.sh` synchronously before starting the Android unit tests, while only `audio_dsp.sh` and `tracker_check.sh` are backgrounded (lines 108-111). The Android test task therefore waits for the QuickJS compile.

**Fix:** Store `quickjs.o` keyed by a hash of `quickjs-amalgam.c` and the compiler flags, skip recompilation when it matches, and start `tool_js.sh --lib` in the background alongside audio and tracker, with all four joined before the Gradle test step.

**Impact:** Removes a 20–60 second compile from the critical path on every run and makes host-test startup parallel.

**Effort:** S

---

## 27. Run static checks according to the changed paths

**File:** `tools/check.sh:75-97`

**Problem:** The `CHECKS` list always runs 23 whole-repository checks: fonts, site build, alight compat, 3D effects, test scenes, i18n extraction/translation, effect lint, shaders, publish scan, UI/remaining contracts, bug regressions, tier, parity, cutout, text animation, particles, warp, easing, WASM and the host engine. An Android-only change to `shared/kotlin` cannot affect `gen_fonts.py --check` or `site_build.py --check`, yet both consume time and CPU on every PR.

**Fix:** Add a `--changed` mode that maps `git diff --name-only` to check groups: `shared/assets/effects/**` and `tools/gen_3d_effects.py` → effect checks; `shared/res/values*/strings.xml`, `shared/assets/help/**` → i18n/site; `tools/fonts_manifest.json`/fonts → font check; `shared/kotlin/**` → contracts/parity/bug regressions. Run the full list on `main`, tags and nightly.

**Impact:** Most PRs skip the majority of the 23 checks, removing several minutes from the verify critical path while keeping full coverage on merges.

**Effort:** M

---

## 28. Fix `awaitCondition`'s 60-second deadline and 1 ms spin

**File:** `android/src/test/kotlin/app/absentmotion/TestFixtures.kt:68-73`

**Problem:** The helper defaults to a 60-second timeout and polls with `LockSupport.parkNanos(1_000_000L)` — a 1 ms busy loop. Audio tests call it inside per-frame loops (`PreviewSyncTest.kt:29`, `FxMixTest.kt:250`, `KeepPitchTest.kt:96`). A single missed condition can burn 60 seconds, and the 1 ms polling competes with the decoder threads it is waiting for, making the failure more likely.

**Fix:** Lower the default to 10 seconds, poll at 10–20 ms with exponential backoff, and use `CountDownLatch`/`Condition` in the tests that can signal completion. Keep an explicit long timeout only for the rare multi-second export cases.

**Impact:** Reduces worst-case failure time from 60 s to 10 s and cuts CPU contention in the audio test JVM.

**Effort:** S

---

## 29. Replace fixed sleeps in `MuxTest` with latches

**File:** `android/src/test/kotlin/app/absentmotion/export/MuxTest.kt:55,71,83`

**Problem:** Three tests start a writer thread and then `Thread.sleep(300)`/`Thread.sleep(200)` before asserting that it is blocked or that a queue is in a range. On a loaded runner the writer may not have reached the budget (the range assertion at line 57 fails), or may have already progressed (the "still alive" assertions pass for the wrong reason). This is a classic wall-clock race.

**Fix:** Have the writer count down a latch when it has enqueued the expected number of packets, and have the test await that latch (with a timeout) before asserting the blocked state. Replace `sink.queued(1) in 50L..60L` with an await on the exact budget boundary.

**Impact:** Removes 0.7 seconds of unconditional sleeps and the most likely source of intermittent `MuxTest` failures.

**Effort:** S

---

## 30. Remove the wall-clock assertion from `CommunityTest`

**File:** `android/src/test/kotlin/app/absentmotion/library/CommunityTest.kt:253-258`

**Problem:** `packPicturesDownloadSideBySide` runs 24 tasks with concurrency 12, each sleeping 100 ms, then asserts the whole batch took under 1,200 ms. That measures the CI runner's scheduling and GC, not the parallelism contract. A single 1-second pause or a noisy neighbour fails the test.

**Fix:** Assert the contract directly: track the maximum number of tasks active at once with an `AtomicInteger` and require it to reach 12, and use a `CyclicBarrier` to release all tasks together. Keep the sleep only as a cancellation hook, not as the measured work.

**Impact:** Removes a 200 ms test and a recurring CI flake without weakening coverage.

**Effort:** S

---

## 31. Synchronize the TLS-handshake abort test instead of sleeping 700 ms

**File:** `android/src/test/kotlin/app/absentmotion/tools/custom/ToolAttackTest.kt:55-70`

**Problem:** `aHandshakeThatNeverAnswersEndsOnStop` starts a request thread, sleeps 700 ms, then calls `http.abort()`. If the request has not reached the handshake yet (slow CI, cold JIT), `error` is still null and `assertTrue(error != null)` fails; if it finishes early, the test passes without exercising the intended state.

**Fix:** Count down a latch from the server accept (or from the first read on the accepted socket), await it before `abort()`, and assert on the request thread's eventual exception with a bounded join.

**Impact:** Removes 700 ms and the race that makes this security test intermittently red.

**Effort:** S

---

## 32. Drive the split-audio failure test with a fake clock

**File:** `android/src/test/kotlin/app/absentmotion/audio/SplitAudioTest.kt:114-125`

**Problem:** The test mixes 2,500 frames at 48 kHz in real time: after each 1,024-frame block it sleeps until the next wall-clock deadline (line 124). That makes the test take about 2.5 seconds — the slowest Android test in the recorded `test-results` XML — and makes its "sound came back before 2500 ms" assertions sensitive to scheduler delays.

**Fix:** Inject a time source into the stream/mixer or advance a virtual clock per block; assert the packet/time sequence, not elapsed wall time. If real-time pacing is essential, isolate it in a tagged slow test.

**Impact:** Removes ~2.5 seconds per variant (about 5 seconds in CI's double run) and makes the recovery assertions deterministic.

**Effort:** M

---

## 33. Reuse one child JVM for the red-team cases

**File:** `android/src/test/kotlin/app/absentmotion/tools/custom/ToolRedTeamTest.kt:46-60`

**Problem:** Every `child(...)` call starts a new JVM with the full test classpath and native library (`ProcessBuilder(java, ...)` at lines 51-54). There are at least four calls (lines 74, 77, 83, 91), with budgets up to 60 seconds; each pays JVM startup, class loading and native library load, and process spawn is itself a flake source.

**Fix:** Start one child JVM and feed it cases over stdin, or run the cases in-process behind a watchdog where the sandbox allows it. Keep a separate process only for the crash/leak cases that require it.

**Impact:** Saves several seconds per run and removes repeated JVM/native loading from the security suite.

**Effort:** M

---

## 34. Restore global system properties in desktop tests

**File:** `pc/src/test/kotlin/app/absentmotion/pc/DeskHomeTest.kt:38-43`

**Problem:** `prepare()` sets `am.data`, `user.home` and `am.exports` and never restores them; `DeskShotsTest.kt:23-31` does the same. Tests run in the same fork can therefore see another test's home/data directory depending on order. `forkEvery = 25` (`pc/build.gradle.kts:273`) only bounds the damage; it does not make the tests independent, and it is the reason the expensive fork setting cannot simply be removed.

**Fix:** Capture the previous values and restore them in `@After`, following the pattern already used in `DeskParityToolsTest.kt:49-67`. Then reduce `forkEvery` as described in point 20.

**Impact:** Removes order-dependent failures and unlocks cheaper desktop test forking.

**Effort:** S

---

## 35. Replace 1–2 second wall-clock assertions in Android tests

**File:** `android/src/test/kotlin/app/absentmotion/BookmarksTest.kt:69`

**Problem:** Several tests assert performance with tight wall-clock bounds: `BookmarksTest.kt:69` requires 3,000 bookmark merges in under 1,000 ms, `XmlNodeTest.kt:95` requires entity parsing to finish in under 2,000 ms, and `SoundLibraryTest.kt:62` requires sorting 5,000 tracks and building shelves in under 2,000 ms. These pass on a warm developer JVM and fail on a cold, shared CI runner.

**Fix:** Assert the algorithmic outcome (counts, ordering, no duplicate marks) and use a JUnit `@Test(timeout = ...)` only as a hang guard with a generous bound (30–60 seconds). Move actual performance tracking into a benchmark/diagnostic task.

**Impact:** Removes three sporadic failures without losing correctness coverage; the tests still catch accidental quadratic behavior via the hang guard.

**Effort:** S
