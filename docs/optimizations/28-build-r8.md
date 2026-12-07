# Build, R8 and Packaging Optimizations

Read-only audit of the Gradle build, R8 configuration, native ABI and packaging.
Measurements below come from the existing debug artifact
`android/build/outputs/apk/foss/debug/app-foss-debug.apk` (86.3 MB) and from the
CMake/Ninja files under `android/.cxx/Debug/3u15t3e1/arm64-v8a/`; release sizes
will differ, but the ratios are representative. No source or build files were
changed.

The debug APK contains 18 dex files (61.34 MB uncompressed, 24.75 MB deflated),
13 native libraries (33.55 MB uncompressed, 14.70 MB deflated), 6.47 MB of
`resources.arsc`, and 47.4 MB of assets (1369 files). `libamengine.so` alone is
19.65 MB with 8.3 MB of `.text`, 10.4 MB of `.rodata`, a 65.8 KB `.dynsym`
(2742 entries), a 116.9 KB `.dynstr`, and 1.34 MB of `.eh_frame`/`.eh_frame_hdr`.

---

## 1. Configuration cache is not enabled

- **File:** `gradle.properties:1-2`
- **Problem:** The root properties file only sets `org.gradle.jvmargs` and
  `android.useAndroidX`. Every Gradle invocation re-runs the configuration phase,
  including the `androidComponents.onVariants` block, the CMake configuration
  model, and the custom `PackLanguages` task graph.
- **Fix:** Add `org.gradle.configuration-cache=true`; first run with
  `org.gradle.configuration-cache.problems=warn` to collect the (few) AGP or
  script issues, then make it an error. Keep the cache enabled for both the root
  build and `pc`.
- **Impact:** Configuration is a small share of a cold build but is paid on every
  incremental build and on each of the three CI jobs; cache hits remove it
  entirely.
- **Effort:** S

## 2. Gradle build cache is not enabled

- **File:** `gradle.properties:1-2`
- **Problem:** `org.gradle.caching` is unset, so Kotlin compilation, R8,
  dexing, lint and resource processing are never reused across branches, CI jobs
  or clean checkouts. The custom `PackLanguages` task is also not cacheable
  (point 5).
- **Fix:** Add `org.gradle.caching=true`. On CI, use
  `gradle/actions/setup-gradle` with read-only cache for pull requests and
  read-write for the default branch.
- **Impact:** Reuses 61 MB of debug dex work, the release R8 result, and lint
  outputs after a clean checkout; largest effect on CI and on switching branches.
- **Effort:** S

## 3. Gradle heap leaves no headroom for R8 and dex merging

- **File:** `gradle.properties:1`
- **Problem:** `-Xmx3g` is the only memory setting. The debug build already
  produces 61.34 MB of dex across 18 files; a release R8 run has to load the
  full program, library and generated-class graph, while Kotlin and AGP run in
  the same daemon. There is no `MaxMetaspaceSize` bound and no OOM dump.
- **Fix:** Raise to `-Xmx6g`, add `-XX:MaxMetaspaceSize=1536m` and
  `-XX:+HeapDumpOnOutOfMemoryError`; keep the Kotlin daemon separate with
  `kotlin.daemon.jvmargs=-Xmx2g` if it competes for the same heap.
- **Impact:** Avoids GC thrash and multi-minute retries on release builds; R8
  full-mode runs faster with a larger young generation.
- **Effort:** S

## 4. `PackLanguages` fingerprints all 86.6 MB of `shared/assets`

- **File:** `android/build.gradle.kts:151-153` and `:192-195`
- **Problem:** `source` is an `@InputDirectory` pointing at all of
  `shared/assets` (9188 files, 86.61 MB). The task deliberately excludes every
  `help/<language>/` page and `effects/i18n/` JSON from its copy, but Gradle
  still hashes those 35 MB of help pages and all other files on every build that
  runs `assemble*`.
- **Fix:** Replace `@InputDirectory` with an `@InputFiles` `FileTree` that
  contains exactly the files the task reads: top-level assets, `help/assets`,
  `help/effects`, non-language `help/*.html`, fonts, effects and the i18n files
  it does not pack. Alternatively split the task into a filtered input set and a
  pack step.
- **Impact:** Cuts Gradle's input snapshot from ~9188 files/86.6 MB to the
  ~1400 files actually copied; noticeable on Windows and on every incremental
  asset change.
- **Effort:** M

## 5. `PackLanguages` is not cacheable

- **File:** `android/build.gradle.kts:150`
- **Problem:** `PackLanguages` extends `DefaultTask` without `@CacheableTask`.
  Its output is the 25 language packs (5.45 MB) plus the filtered asset tree, so
  every clean CI job regenerates and re-gzips them even when inputs are
  identical.
- **Fix:** Add `@CacheableTask` to the class. The task is deterministic: input
  order is sorted (`:178`), paths are relative, and `GZIPOutputStream` writes a
  zero mtime; annotate `output` with `@PathSensitive(PathSensitivity.RELATIVE)`
  and keep the existing relative input sensitivity.
- **Impact:** Reuses the pack output across machines/CI; removes the gzip cost
  and the 47 MB output copy on every clean build.
- **Effort:** S

## 6. `PackLanguages` deletes and recopies the whole output on any asset edit

- **File:** `android/build.gradle.kts:167-175`
- **Problem:** `to.deleteRecursively()` followed by `from.walkTopDown()` and
  `file.copyTo(...)` rewrites all ~1369 copied files (47.4 MB) whenever one asset
  changes. There is no incremental or `Sync` behaviour, so editing one effect
  thumbnail also rewrites every font, help image and tutorial file.
- **Fix:** Use a `Sync`-style copy (Gradle's `Sync` task or a `@TaskAction` that
  compares relative paths and hashes) and rebuild only the affected language
  pack(s). The pack step can remain per-language because each output file is
  independent.
- **Impact:** Asset iteration drops from copying 47 MB to copying the changed
  file and re-packing one ~200 KB language pack.
- **Effort:** M

## 7. The Android test task fingerprints ~102 MB of inputs

- **File:** `android/build.gradle.kts:217-220`
- **Problem:** `inputs.dir("../shared/assets")`, `inputs.dir("../shared/res")`,
  `inputs.dir("../testdata")` and `inputs.dir("src/compat/slow-assets")` make
  every test run hash 86.6 MB + 6.5 MB + 1.84 MB + 7.32 MB (~102 MB). Gradle
  cannot tell which test class reads which file, so changing one help page
  invalidates and re-hashes the whole tree.
- **Fix:** Declare only the fixtures each test source set reads (or a single
  generated manifest of the files the tests open), and keep the full asset tree
  as an input only for the tests that actually iterate it.
- **Impact:** Faster up-to-date checks and test startup, especially on Windows
  where file hashing is slower; avoids re-running tests when an unrelated help
  page changes.
- **Effort:** M

## 8. The Android module has no Java/Kotlin toolchain pin

- **File:** `android/build.gradle.kts:95-98`
- **Problem:** `compileOptions` sets source/target 17, but no
  `java { toolchain { ... } }` or `kotlin { jvmToolchain(...) }` is declared.
  The compiler is whatever JVM runs Gradle. CI appends
  `org.gradle.java.home=/usr/lib/jvm/java-21-openjdk-amd64` to
  `gradle.properties`; a developer on JDK 17 or 25 gets a different compiler and
  potentially a different Kotlin `jvmTarget`, causing avoidable full rebuilds and
  target-mismatch failures.
- **Fix:** Pin a JDK 21 toolchain for Gradle/AGP, keep `compileOptions` at 17,
  and set Kotlin `compilerOptions.jvmTarget = JvmTarget.JVM_17` explicitly (or
  use `jvmToolchain(17)` if the build JVM is managed separately). Add
  `org.gradle.java.installations.auto-download=false` in CI.
- **Impact:** Reproducible compiler and bytecode across machines; removes
  "Inconsistent JVM-target" and toolchain reconfiguration churn.
- **Effort:** S

## 9. CI does not cache Gradle at all

- **File:** `.github/workflows/build.yml:62-63`, `:112-113`, `:167-168`
- **Problem:** The three build jobs run `./gradlew ... --no-daemon` without
  `actions/setup-gradle` or a `~/.gradle` cache. Each job downloads the wrapper,
  the AGP/Kotlin/Compose dependencies, and recompiles every Kotlin source and
  resource from scratch.
- **Fix:** Add `gradle/actions/setup-gradle@v4` before the build steps, with
  `cache-read-only: ${{ github.event_name == 'pull_request' }}` and a cache key
  that includes `gradle/wrapper/gradle-wrapper.properties` and the dependency
  versions. Keep `--no-daemon` if desired; the action caches dependencies and
  build-cache entries independently of the daemon.
- **Impact:** Removes repeated dependency downloads and recompilation in three
  jobs; typically several minutes per job on a cold runner.
- **Effort:** S

## 10. CI rebuilds Skia from source in every job

- **File:** `.github/workflows/build.yml:60-61`, `:108-111`, `:162-165`
- **Problem:** Each job runs `tools/build_skia.sh` for its ABI/variant. Per
  `docs/BUILD.md` that is about 25 minutes per Skia build, and the compat job
  builds two variants (`compat` and `compat32`) while the x86 job builds two
  more. The pinned commit and `tools/skia-args.gn` make the output deterministic.
- **Fix:** Cache `third_party/skia/out/android-arm64`, `android-arm64-compat`,
  `android-arm-compat`, `android-x64` and `android-x64-compat` with
  `actions/cache`, keyed by the pinned Skia commit, `tools/skia-args.gn`, the NDK
  version and the patch files. Restore before `tools/build_skia.sh`; the script
  already skips work when the output is present.
- **Impact:** Up to ~25 minutes saved per Skia variant, ~100 minutes across the
  three jobs; also makes CI less dependent on Skia's download server.
- **Effort:** S/M

## 11. Native libraries use legacy packaging for every variant

- **File:** `android/build.gradle.kts:25`
- **Problem:** `packaging.jniLibs.useLegacyPackaging = true` compresses the
  33.55 MB of `.so` files into 14.70 MB and sets `extractNativeLibs=true`.
  `minSdk` is 33, where the platform default is uncompressed, page-aligned,
  directly mapped libraries. Every install extracts 33.55 MB and first launch
  pays the extraction and mapping cost; the APK also cannot use the 16 KB
  direct-load path that `tools/apk_check.py` verifies when extraction is off.
- **Fix:** Remove the setting for release (or set it per variant to `false`) and
  keep the compressed form only if download size is the priority. Verify with
  `tools/apk_check.py`, which then enforces uncompressed, 16 KB-aligned `.so`
  zip entries.
- **Impact:** Saves 33.55 MB of install-time extraction and storage per install;
  faster cold start and updates. Costs ~19 MB of APK download size, so decide per
  channel (Play vs. direct APK) rather than globally.
- **Effort:** S

## 12. Dex uses legacy packaging for every variant

- **File:** `android/build.gradle.kts:26`
- **Problem:** `packaging.dex.useLegacyPackaging = true` stores the 61.34 MB of
  dex as 24.75 MB deflated entries. The installer must extract and dexopt them;
  ART cannot map the dex directly from the APK. This is especially costly for
  the debug APK (18 dex files) that developers install repeatedly.
- **Fix:** Set `useLegacyPackaging = false` for debug at least, and for release
  if install size/startup matters more than download size. Use
  `androidComponents.onVariants { variant.packaging.dex.useLegacyPackaging.set(...) }`
  to keep a compressed release artifact only where required.
- **Impact:** Faster `adb install`, faster first launch and less `/data/app`
  usage; costs ~36 MB of APK download for the debug tree.
- **Effort:** S

## 13. Resource shrinking is disabled

- **File:** `android/build.gradle.kts:75-81`
- **Problem:** `isMinifyEnabled = true` is set, but `isShrinkResources` is not.
  `resources.arsc` is 6.47 MB (412 `res/` entries) and contains all 26 locales;
  unused strings, drawables and the launcher variants survive into release.
- **Fix:** Add `isShrinkResources = true` to the release build type, run
  `lintRelease`/`apk_check.py`, and add a `res/raw/keep.xml` only for resources
  looked up by name from native or assets. Consider
  `android.r8.optimizedResourceShrinking=true`.
- **Impact:** Removes unused resource table entries and files; expected 5-15% of
  the 6.47 MB `resources.arsc` plus unused drawables, depending on how many
  translated keys are actually referenced.
- **Effort:** M

## 14. All 26 locales ship in every APK

- **File:** `android/src/main/res/xml/locales_config.xml:3-29`;
  `android/build.gradle.kts:105-128`
- **Problem:** Every flavor includes all 26 locales in `resources.arsc`
  (6.47 MB measured), although a device uses one. The app already has a
  per-language asset pack mechanism (`langpacks/*.pack`, 5.45 MB for 25 packs),
  but the string resources are not split the same way. No `bundle` language split
  or `splits.language` configuration exists.
- **Fix:** For Play, build an AAB with `bundle { language { enableSplit = true } }`
  and keep the universal APK for the in-app updater. For direct APK channels,
  either generate per-language resource splits or move translated UI strings into
  the existing language packs and load them through a resource overlay. At
  minimum, drop locales that are not actually maintained from `locales_config`
  and `values-*`.
- **Impact:** Up to ~6 MB per download/install for a single-language device; also
  smaller `resources.arsc` and faster resource lookup.
- **Effort:** H

## 15. The baseline profile marks every method of every app class hot

- **File:** `android/src/main/baseline-prof.txt:1-668`;
  `android/build.gradle.kts:79-81`
- **Problem:** The profile has 334 `HSPLapp/absentmotion/...->**(**)**` rules and
  334 class rules: every method of every outer class under `app/absentmotion` is
  marked hot. That is not a startup profile; it asks ART to AOT-compile the whole
  app. `docs/BUILD.md` already notes the cost: about 13 MB of compiled code per
  install. There is also no `androidx.baselineprofile` plugin or
  `BaselineProfileRule` test to regenerate it.
- **Fix:** Add the `androidx.baselineprofile` Gradle plugin and a
  `BaselineProfileRule` test that starts the app, opens a project, plays and
  exports; generate a real profile and commit it. Keep wildcard rules only for
  generated Compose singletons that cannot be enumerated.
- **Impact:** Smaller baseline profile, less AOT compile time and storage, and a
  profile that actually prioritizes startup/editor methods.
- **Effort:** M

## 16. Release signing does not enable V4 signatures

- **File:** `android/build.gradle.kts:60-63`
- **Problem:** The release config sets V2 and V3 but not V4. V4 is what enables
  incremental APK installation (`adb install --incremental`, Play's incremental
  install path), where only changed blocks are transferred.
- **Fix:** Add `enableV4Signing = true` (V2/V3 remain for compatibility), and
  keep the `.idsig` alongside the APK for `adb install --incremental`.
- **Impact:** Faster installs and updates for large APKs (86 MB debug, similarly
  large release); no runtime cost.
- **Effort:** S

## 17. R8 obfuscation is disabled

- **File:** `android/proguard-rules.pro:1`
- **Problem:** `-dontobfuscate` keeps every class, method and field name.
  `isMinifyEnabled = true` still removes unused code, but none of R8's renaming
  or member shortening runs. Class names and string constants remain large in
  the dex, and reflection-free code pays for long names in the constant pool.
- **Fix:** Remove `-dontobfuscate`, keep the JNI surface explicitly (native
  method names and the classes whose `Java_...` symbols are resolved by name),
  keep `@Keep`-annotated callbacks, and upload the R8 mapping to the crash
  pipeline. Test `compat`/`compat32` on device because JNI lookup is the main
  risk.
- **Impact:** Typically 5-10% smaller dex and somewhat faster class loading;
  also enables `-repackageclasses` (point 20).
- **Effort:** M

## 18. R8 optimization is disabled

- **File:** `android/proguard-rules.pro:2`
- **Problem:** `-dontoptimize` turns off inlining, class merging, staticization,
  devirtualization and dead-code elimination beyond shrinking. The build still
  uses `proguard-android-optimize.txt` (`android/build.gradle.kts:80`), so the
  configuration looks optimized but the optimizer never runs.
- **Fix:** Remove `-dontoptimize`, keep the default R8 full mode, and add
  `-optimizationpasses 5` only if measurements show a benefit. Re-run the JNI,
  reflection and Compose UI tests; keep rules narrow rather than disabling the
  optimizer globally.
- **Impact:** Typically 5-15% smaller dex and measurable startup/throughput
  gains from inlining and class merging.
- **Effort:** M

## 19. The native keep rule is global and blocks class merging

- **File:** `android/proguard-rules.pro:3-5`
- **Problem:** `-keepclasseswithmembers class * { native <methods>; }` applies to
  every class in every dependency that has a native method. It keeps the class
  name and all matching members, and it prevents R8 from merging or optimizing
  those classes. The app only needs this for its own JNI entry points.
- **Fix:** Narrow it to `app.absentmotion.**` and allow optimization of the rest:
  `-keepclasseswithmembers,allowoptimization class app.absentmotion.** { native <methods>; }`.
  Keep class names (required for `Java_...` lookup) but let R8 remove/merge other
  members. Add explicit rules only for JNI callbacks that are not `@Keep` and not
  overrides of JDK interfaces.
- **Impact:** Unblocks shrinking/merging of unused members in JNI-heavy classes
  and avoids keeping third-party native wrappers.
- **Effort:** S

## 20. No `-allowaccessmodification` or `-repackageclasses`

- **File:** `android/proguard-rules.pro:1-7`
- **Problem:** The rules file contains only `-dontobfuscate`, `-dontoptimize`, one
  native keep and two `-dontwarn`. Once obfuscation/optimization are enabled,
  R8 cannot widen access or move classes into a single package, which are two of
  the largest remaining dex-size wins.
- **Fix:** After points 17 and 18, add `-allowaccessmodification` and
  `-repackageclasses ''` (with a `-keep` for the manifest entry points and JNI
  classes), then verify with the full release test suite.
- **Impact:** Additional ~1-3% dex reduction and fewer cross-package references.
- **Effort:** S

## 21. There is no minified benchmark/profile build type

- **File:** `android/build.gradle.kts:71-82`
- **Problem:** Only `debug` and `release` exist. Debug is unminified and produces
  18 dex files / 61.34 MB; any startup or frame-time measurement on debug is not
  representative of release, and the baseline profile cannot be generated from a
  debuggable build.
- **Fix:** Add a `benchmark` build type that `initWith(release)`, sets
  `isDebuggable = false`, `isMinifyEnabled = true`, `isShrinkResources = true`,
  uses the debug signing config for local installs, and has
  `matchingFallbacks += "release"`. Use it for Macrobenchmark and
  `BaselineProfileRule`.
- **Impact:** Performance work and profile generation measure the real R8 output;
  prevents optimizing a debug-only code shape.
- **Effort:** M

## 22. The engine is compiled at `-O2` while smaller libraries use `-O3`

- **File:** `shared/cpp/CMakeLists.txt:60`
- **Problem:** `amengine` is the hot rendering/export library (8.3 MB of `.text`,
  19.65 MB total) and is explicitly compiled `-O2`, while `absent_bg`,
  `motion_tracker`, `face_detector`, `deep_filter` and the whisper libraries use
  `-O3`. The `-O2` appears after the NDK's own flags, so it wins.
- **Fix:** Compile `amengine` with `-O3` (or `-O3 -fno-math-errno` after
  verifying colour/audio math) and benchmark preview, export and scene load.
  Keep `-O2` only if `-O3` regresses instruction-cache behaviour on the target
  devices.
- **Impact:** Estimated 5-15% engine throughput improvement; no APK-size cost
  beyond possible code growth.
- **Effort:** S

## 23. No link-time optimization for the engine

- **File:** `shared/cpp/CMakeLists.txt:60-71`
- **Problem:** The build has no `-flto` in compile or link flags (confirmed in
  `android/.cxx/.../build.ninja`). `amengine` is 30 translation units plus four
  object libraries; cross-TU inlining and constant propagation are impossible.
- **Fix:** Add ThinLTO to the engine and its object libraries:
  `-flto=thin` at compile time and `-Wl,--lto-O2` at link time, with the NDK's
  `lld`. Do not apply it to the prebuilt Skia archives; they are not bitcode.
  Measure build time (ThinLTO adds a link step) and export performance.
- **Impact:** Estimated 3-10% engine throughput and 2-5% text-size reduction from
  cross-TU dead-code elimination; link time increases.
- **Effort:** M

## 24. `amengine` exports every Skia/ICU symbol

- **File:** `shared/cpp/CMakeLists.txt:68-71`
- **Problem:** The link line has `-Wl,--gc-sections` but no
  `-Wl,--exclude-libs,ALL` or version script. The resulting
  `libamengine.so` has a 65.8 KB `.dynsym` with 2742 entries, 1431 defined global
  symbols, 77 `Java_*` methods and a 116.9 KB `.dynstr`. Most are Skia, ICU,
  freetype, harfbuzz, expat and libc++ symbols from static archives.
- **Fix:** Add `-Wl,--exclude-libs,ALL` to `amengine` (the whisper, `absent_ai`
  and `amffamp` links already do this) and export only `Java_*`/`JNI_OnLoad`
  through a linker version script. Verify no `dlsym` consumer needs a hidden
  symbol; the only `dlsym` calls are in `py_bridge.c` against libpython.
- **Impact:** Shrinks `.dynsym`/`.dynstr` by roughly 150-200 KB, reduces dynamic
  relocation and symbol lookup at load, and prevents symbol interposition between
  the app's DSOs.
- **Effort:** S

## 25. No identical-code folding

- **File:** `shared/cpp/CMakeLists.txt:68-71`
- **Problem:** The link uses `--gc-sections` but not `--icf`. `libamengine.so`
  has 8.3 MB of `.text` built from heavily templated Skia, ICU and libc++ code;
  identical functions are duplicated across TUs.
- **Fix:** Try `-Wl,--icf=safe` first, then `-Wl,--icf=all` if the app does not
  compare function pointers across folded functions. Keep `.eh_frame` intact so
  native crash unwinding still works, and run the native crash/export tests.
- **Impact:** Estimated 1-3% `.text` reduction (tens to hundreds of KB), faster
  page-in and smaller APK; no runtime cost.
- **Effort:** M

## 26. Three full whisper/ggml copies ship in every arm64 APK

- **File:** `shared/cpp/CMakeLists.txt:110-143`
- **Problem:** `whisper_jni`, `whisper_jni_fast` and `whisper_jni_i8` each link
  `libwhisper.a`, `libggml.a` and a separate `ggml-cpu-*` archive. Each `.so` is
  1.48 MB, so 4.44 MB of each arm64 APK is three copies of the same code; only
  one is loaded at runtime (`AndroidPlatform.kt:359`).
- **Fix:** Build one `libwhisper_jni.so` with ggml's runtime CPU dispatch
  (`GGML_CPU_ALL_VARIANTS`/multi-backend), or ship only the baseline plus the
  highest-value variant (for example drop `_i8` until i8mm devices are common).
  If three libraries are kept, put `_fast`/`_i8` behind a Play feature/asset
  delivery split rather than the base APK.
- **Impact:** Saves up to 2.96 MB (two copies) of the 4.44 MB, one or two DSO
  loads, and the associated relocation work; keeps the same transcription
  quality.
- **Effort:** H

## 27. The "fast" whisper library is built for 32-bit ARM too

- **File:** `shared/cpp/CMakeLists.txt:140-143`
- **Problem:** `caption_library(fast armv8.2-a+dotprod+fp16)` is called
  unconditionally, including when `ANDROID_ABI` is `armeabi-v7a` for `compat32`.
  On 32-bit ARM the `-march` replacement does not apply (ggml does not set
  `-march=armv8-a` there), so `libwhisper_jni_fast.so` is a 1.48 MB duplicate of
  the baseline with no dotprod/fp16 benefit. `AndroidPlatform.kt:358-361` may
  still try to load it first when `/proc/cpuinfo` reports the features.
- **Fix:** Gate `caption_library(fast ...)` and the `i8` variant to
  `ANDROID_ABI STREQUAL "arm64-v8a"` (or x86_64 where the AVX2 variant is
  intentional), and make `loadCaptionLibrary` fall back to `whisper_jni` on
  `armeabi-v7a`.
- **Impact:** Removes 1.48 MB from every `compat32` APK and avoids loading a
  library that provides no speedup.
- **Effort:** S

## 28. LAME is a separate DSO with 248 exported symbols

- **File:** `shared/cpp/CMakeLists.txt:78-85`
- **Problem:** `mp3lame` is built as a `SHARED` library with `-O2 -w` and no
  `-fvisibility=hidden`; `libmp3lame.so` exports ~248 `lame_*`/encoder symbols
  (368 dynsym entries). `lame_jni` then links it as a second DSO, adding a
  `DT_NEEDED`, a second load and symbol resolution at every process start.
- **Fix:** Build `mp3lame` as `STATIC` (or `OBJECT`) and link it into
  `lame_jni` with `-Wl,--exclude-libs,ALL`, `-O3` and `-fvisibility=hidden`; the
  NDK already supplies `-ffunction-sections -fdata-sections`. Export only the
  `Java_*` JNI methods.
- **Impact:** One fewer DSO, ~350 fewer dynamic symbols, a smaller APK and less
  loader work; removes the `-w` blind spot for LAME warnings.
- **Effort:** M

## 29. Every C++ DSO statically links its own libc++

- **File:** `android/build.gradle.kts:46`;
  `shared/cpp/CMakeLists.txt:68-71`
- **Problem:** `-DANDROID_STL=c++_static` (plus the NDK's
  `-static-libstdc++` link flag) makes each of the C++ DSOs (`amengine`,
  `absent_ai`, `amffamp`, `whisper_jni*`, `lame_jni`) carry its own libc++,
  exception tables and `operator new`/`delete`. The APK has no
  `libc++_shared.so`; `libamengine.so` alone shows 872 libc++ symbol strings, and
  each additional DSO duplicates the same runtime.
- **Fix:** Switch to `c++_shared` and let AGP package one `libc++_shared.so`.
  Verify `System.loadLibrary` order and that no DSO was built against a
  different STL; the alternative is to keep `c++_static` but merge the C++ DSOs
  where the JNI boundary allows it.
- **Impact:** Estimated 1-4 MB saved across the C++ DSOs and one shared copy of
  the runtime; fewer static constructors and exception tables per library.
- **Effort:** M

## 30. Primary native targets are compiled with debug info that is later stripped

- **File:** `shared/cpp/CMakeLists.txt:34,38,42,46,50,60`
- **Problem:** AGP configures CMake with `CMAKE_BUILD_TYPE=RelWithDebInfo` for
  release (`-O2 -g -DNDEBUG`) and `Debug` for debug (`-g`). `rnnoise`,
  `absent_bg`, `motion_tracker`, `face_detector`, `deep_filter` and `amengine`
  do not add `-g0`, while `whisper`, `ncnn` and `absent_ai` already do
  (`:108`, `:111`, `:133`, `:172`, `:186`). Every engine TU therefore emits
  debug info that AGP strips from the final `.so`.
- **Fix:** Add `-g0` to the remaining targets (or a
  `$<$<CONFIG:Release>:-g0>` generator expression so debug builds keep symbols).
  Keep `-g` for the target you actually debug.
- **Impact:** Faster compile/link, much smaller `.o`/intermediate `.so` files and
  less disk I/O; no change to the stripped APK. Largest on `amengine`'s 30 TUs.
- **Effort:** S

## 31. `-XX:+VerifySharedSpaces` is enabled in the shipped desktop app

- **File:** `pc/build.gradle.kts:130`
- **Problem:** The Windows JVM args include `-XX:+VerifySharedSpaces`, a
  diagnostic flag that validates the CDS archive at every launch. It is not a
  production setting and adds startup work for no user benefit.
- **Fix:** Remove `-XX:+VerifySharedSpaces`. Keep
  `-XX:SharedArchiveFile=$appArchive` and `-XX:+AutoCreateSharedArchive`; verify
  the archive in a build/test task instead.
- **Impact:** Faster desktop startup on every launch; removes a diagnostic pass
  over the archive.
- **Effort:** S

## 32. The desktop CDS archive name changes on every Gradle configuration

- **File:** `pc/build.gradle.kts:95`
- **Problem:** `appArchive` embeds `System.currentTimeMillis()` and is evaluated
  during configuration. Every build gets a new `app-<hex>.jsa` name, so the
  previous archive is never reused, stale archives accumulate until the app
  deletes them, and the value is a configuration-cache/reproducibility
  violation.
- **Fix:** Derive the name from a stable input such as the app version plus a
  hash of the JVM/runtime inputs (or a Gradle `Provider` of the version), for
  example `app-${versionCode}.jsa`. If a fresh archive is required per build,
  make the value an explicit task input and clean old files.
- **Impact:** Reuses the CDS archive across launches/builds, removes stale files,
  and makes the `pc` build configuration-cache compatible.
- **Effort:** S

## 33. The desktop `nativeBuild` task has no inputs or outputs

- **File:** `pc/build.gradle.kts:100-106`
- **Problem:** `nativeBuild` is an `Exec` that runs `windows/build.ps1`,
  `macos/build.sh` or `linux/build.sh` with no `inputs`/`outputs`. Gradle always
  runs it for `run`, `test`, `createDistributable` and every packaging task, even
  when no native source changed. The scripts are incremental internally, but
  still pay PowerShell/CMake/Ninja startup on every invocation.
- **Fix:** Declare the native sources and build files as inputs
  (`pc/native`, `shared/cpp`, `third_party` sources used by the build, the
  platform build script, `CMakeLists.txt`, `FFAMP_DEPS`), declare the output
  (`pc/build/<nativeDir>/<nativeName>`) and let Gradle skip the task. Use
  `outputs.upToDateWhen` only as a fallback.
- **Impact:** Saves the native build script invocation (seconds to minutes,
  depending on host) on every `run`, `test` and package; makes the task
  cacheable/up-to-date correctly.
- **Effort:** M

## 34. The desktop distribution copies ~82 MB of assets, including 35 MB of help HTML

- **File:** `pc/build.gradle.kts:163-171`
- **Problem:** `prepareResources` copies all of `shared/assets` into the
  distribution except `effects/thumb/*.hero.avif` (~81.6 MB net), including 7306
  HTML help files (35.08 MB), 77 fonts (12.17 MB), 24.64 MB of effect images and
  6.87 MB of JSON. The Android build packs translated help/effect names into 25
  language packs (5.45 MB) for exactly this reason; the desktop build does not.
- **Fix:** Apply the same `PackLanguages` split on desktop, or exclude
  `help/<language>/` pages and load them on demand. At minimum, exclude
  languages not installed, the unused `.hero.avif` files (already excluded) and
  the tutorial/test-only assets from the release distribution.
- **Impact:** Cuts the distribution payload by tens of MB (the help tree alone is
  35 MB) and shortens the `Sync` copy; also reduces installer/DMG/AppImage size.
- **Effort:** M

## 35. Every desktop packaging task is forced to rerun

- **File:** `pc/build.gradle.kts:173`
- **Problem:** `tasks.matching { Regex("create(Release)?Distributable|package(Release)?(Dmg|Msi|Deb|Exe|Pkg|Rpm)") }.configureEach { outputs.upToDateWhen { false } }`
  disables up-to-date checks for all packaging tasks. The comment in
  `docs/BUILD.md` explains this is because Compose does not notice a changed
  native library, but the blanket override also repackages when nothing changed.
- **Fix:** Declare the native library and `prepareResources` output as inputs of
  the packaging tasks (or add a small marker file that changes when the native
  library changes, such as `inputs.file(nativeLib)` with a content hash), and
  remove the unconditional `false`.
- **Impact:** Skips repeated DMG/Deb/AppImage/ampack creation on unchanged
  builds; packaging is one of the slowest desktop steps.
- **Effort:** M
