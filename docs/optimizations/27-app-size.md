# App size, packaged resources, assets and startup I/O

Read-only audit of the Android app. Measurements come from the current tree and from `android/build/outputs/apk/foss/debug/app-foss-debug.apk` (86.3 MB, built 2026-12-07). The debug APK overstates a minified release, so native/asset/resource byte counts are exact while JVM-size savings are stated as ranges.

Current APK composition: assets 43.8 MB, dex 24.75 MB compressed / 61.34 MB raw in 18 files, native libs 14.70 MB compressed / 33.55 MB raw, `resources.arsc` 6.47 MB, `res/` 0.16 MB.

Effort: **S** ≈ under a day, **M** ≈ a few days, **L** ≈ a week or more with cross-platform/testing work.

## Packaging and native binaries

### 1. Stop extracting the 33.5 MB of native libraries at install time
**Evidence:** `android/build.gradle.kts:24-27` sets `packaging { jniLibs { useLegacyPackaging = true } }`; the merged manifest has `android:extractNativeLibs="true"`; APK `lib/arm64-v8a` is 33.55 MB raw across 13 `.so` files, led by `libamengine.so` (20.6 MB), `libabsent_ai.so` (5.4 MB) and `libamffamp.so` (3.3 MB).
**Problem:** Legacy JNI packaging compresses the libraries in the APK and extracts a full second copy into the app's native library directory on install. The user pays both the compressed download and the extracted installed bytes, and first launch maps files that were just written.
**Fix:** Set `jniLibs.useLegacyPackaging = false` (the AGP 9 default) and validate 16 KB page alignment on Android 15/16. This requires uncompressed, page-aligned `.so` entries and allows direct mmap from the APK.
**Impact:** Installed footprint drops by ~14.7 MB because the compressed APK copy is no longer duplicated alongside the extracted libraries; download grows by ~18.9 MB because the libraries are stored uncompressed; native load avoids install-time extraction and maps pages directly from the APK.  
**Effort:** S.

### 2. Stop extracting the 61.3 MB dex set at install time
**Evidence:** `android/build.gradle.kts:26` sets `dex { useLegacyPackaging = true }`; the APK contains 18 `classes*.dex` files totalling 61.34 MB raw (`classes17.dex` 15.23 MB, `classes.dex` 14.44 MB, `classes18.dex` 7.21 MB).
**Problem:** Legacy dex packaging compresses dex in the APK and extracts/optimises a second copy at install. That is a 61 MB extracted copy on top of the compressed APK copy, and a longer install/first-start path.
**Fix:** For release artifacts built with R8, set `dex.useLegacyPackaging = false` and measure the download delta. If the direct-APK download budget cannot absorb the ~36.6 MB increase, keep compressed dex for the GitHub APK but use uncompressed dex for a Play/AAB artifact, where install-time delivery can be split per ABI/language. At minimum, use uncompressed dex for debug installs.
**Impact:** Installed footprint drops by ~24.75 MB because the compressed APK copy is no longer duplicated; download increases by ~36.6 MB in the uncompressed variant; startup avoids dex extraction.  
**Effort:** S (measurement), M if a dual-artifact release flow is added.

### 3. Remove `-dontoptimize` and `-dontobfuscate` from release R8
**Evidence:** `android/proguard-rules.pro:1-2` contains `-dontobfuscate` and `-dontoptimize`; release already enables R8 at `android/build.gradle.kts:79`.
**Problem:** These flags keep original class/member names and disable R8's optimisation passes. The debug dex set is already 61.3 MB across 18 files, so the release dex carries avoidable string tables, metadata and unoptimised method bodies. Startup also pays for larger dex maps and more class loading.
**Fix:** Delete both flags, keep only the narrow JNI keep rule (or replace it with `@Keep` on the classes that declare native methods), and diff the release mapping/dex size and startup profile.
**Impact:** Typically 5–15% of release dex (roughly 1–3 MB after shrinking), plus faster class verification/loading.  
**Effort:** S.

### 4. Enable resource shrinking for release
**Evidence:** `android/build.gradle.kts:75-81` enables minification but never sets `isShrinkResources`; `resources.arsc` is 6.47 MB and `shared/res/values*/strings.xml` contain 3,126 base strings plus 25 translated variants.
**Problem:** R8 removes unused code but not unreferenced resources. The audit found 47 string names that are not referenced anywhere in `shared/kotlin`, `android/src`, or `pc/src` (44 are leftover `fx_bumpmap2_*` entries), and they are replicated into 25 locales.
**Fix:** Set `isShrinkResources = true` in the release build type, add `android/src/main/res/raw/keep.xml` only for dynamically resolved resources, and delete the obsolete Bump Map 2 strings.
**Impact:** ~0.1–0.3 MB from `resources.arsc`, plus protection against future resource drift; no user-visible change.  
**Effort:** S.

### 5. Stop shipping all 26 UI locales in one APK
**Evidence:** `.github/workflows/build.yml:63,113,168` builds `assemble*Release` APKs, not bundles; `android/build.gradle.kts` has no `splits` or `resourceConfigurations`; `resources.arsc` is 6.47 MB and `shared/res` holds 26 `values*` directories (7.28 MB of XML).
**Problem:** Every install carries UI strings for 26 languages even though Android 13+ supports per-app languages and Play delivers per-language splits. The base resource table is dominated by translated strings no single user needs.
**Fix:** Produce an AAB for Play distribution (`bundleFossRelease`) so Play generates language splits, or add Gradle language splits for the direct-APK channel and publish a small base plus per-language APKs. Keep the universal APK only as a fallback.
**Impact:** Base download drops by roughly 5.9–6.2 MB for non-English users; the installed resource table shrinks to the selected language plus fallback.  
**Effort:** M.

### 6. Move optional native features out of the base APK
**Evidence:** APK native libs: `libabsent_ai.so` 5.39 MB (`shared/cpp/CMakeLists.txt:184`), `libamtool.so` 0.88 MB (`CMakeLists.txt:89`), `libamffamp.so` 3.30 MB (`CMakeLists.txt:196`).
**Problem:** AI matting/inpainting/interpolation, custom-tool QuickJS and the FFamp media reader are optional features, but their native code is linked into every install. Together they are 9.57 MB raw (~4.1 MB compressed) that a user who never opens those features still downloads and installs.
**Fix:** Put these libraries and their JNI entry points in an on-demand add-on (Play dynamic feature or a signed add-on APK/downloaded native payload), loading them only when the feature is opened. The existing model-download path already provides progress/error UX to reuse.
**Impact:** Up to ~9.6 MB raw / ~4.1 MB download removed from the base APK, and ~13.7 MB of installed bytes under the current legacy packaging.  
**Effort:** L.

### 7. Collapse the three Whisper JNI libraries to one runtime-dispatched library
**Evidence:** `shared/cpp/CMakeLists.txt:140-142` builds `whisper_jni_fast` and `whisper_jni_i8` in addition to the base `whisper_jni`; the APK contains three ~1.55 MB `.so` files (4.65 MB total). `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:359-361` tries `i8`, then `fast`, then the base library at runtime.
**Problem:** Each variant statically links its own copy of whisper/ggml, so the APK pays for the same inference code three times. Most devices only ever load one.
**Fix:** Build one library that selects the best ggml CPU backend at runtime (or dlopen a small per-arch plugin), or ship only the `fast` variant for arm64 and make the `i8` variant an optional add-on. Keep the existing `UnsatisfiedLinkError` fallback tests.
**Impact:** 1.55 MB if only the `i8` variant is dropped; 3.1 MB if only the base variant remains.  
**Effort:** L.

### 8. Link LAME into its JNI library instead of shipping two shared objects
**Evidence:** `shared/cpp/CMakeLists.txt:78` builds `mp3lame` as `SHARED`; `CMakeLists.txt:85` links `lame_jni` against it. APK has `libmp3lame.so` (221 KB) and `liblame_jni.so` (86 KB).
**Problem:** Two shared libraries mean two ELF headers, dynamic symbol tables, relocation passes and two `dlopen` operations for one small encoder. The standalone `mp3lame` also exports symbols that do not need to be public.
**Fix:** Make `mp3lame` a `STATIC` library and link it into `lame_jni` with `-Wl,--exclude-libs,ALL` and `-fvisibility=hidden`.
**Impact:** ~0.1–0.2 MB and one fewer library load.  
**Effort:** S.

### 9. Remove the runtime GLSL compiler from `libabsent_ai.so` if shaders can be precompiled
**Evidence:** `shared/cpp/CMakeLists.txt:170` compiles `ncnn glslang SPIRV GenericCodeGen MachineIndependent OSDependent glslang-default-resource-limits`; `libabsent_ai.so` is 5.39 MB with 3.4 MB of `.text`, and `llvm-strings` finds `SPIRV_*`, `GL_*_shader` and `create_shader_module` strings.
**Problem:** The Vulkan path appears to carry a full GLSL→SPIR-V compiler even though the app ships a fixed set of ncnn/RIFE shaders. That compiler is a large, rarely exercised part of the AI library.
**Fix:** Precompile the shaders used by `rife_warp`/ncnn to SPIR-V at build time, enable ncnn's precompiled-shader path for the supported Vulkan versions, and build ncnn without the runtime glslang compiler if the pinned ncnn version supports it.
**Impact:** Roughly 1–2 MB from the optional AI library; also reduces first-use shader compilation.  
**Effort:** L.

### 10. Filter the ICU data linked into `libamengine.so`
**Evidence:** `tools/skia-args.gn:20,27` sets `skia_use_icu = true` and `skia_use_system_icu = false`; `shared/cpp/CMakeLists.txt:62` links the static `icu` library. `libamengine.so` has a 9.9 MiB `.rodata` section, and `llvm-strings` finds `icudt78_dat`, `zoneinfo64`, `timezoneTypes` and the `icudt78l-*` data packages.
**Problem:** The binary carries a broad ICU data set (locales, collation, time zones, currency, break iterators) for an app that supports a fixed 26-language list and uses ICU mainly for shaping/bidi/segmentation.
**Fix:** Build ICU data with `icupkg` filtered to the languages in `locales_config.xml`, retaining only the break-iterator, normalisation and bidi data the text stack uses; drop time-zone, currency and unused collation data. Link that filtered data blob instead of the default `icudt78_dat`.
**Impact:** 4–6 MB from `libamengine.so` (the `.rodata` section is 9.9 MiB); also improves native load time.  
**Effort:** M–L.

### 11. Build the native code with function sections, LTO and ICF
**Evidence:** `shared/cpp/CMakeLists.txt:60` compiles `amengine` with `-O2 -fno-rtti -fno-exceptions -fvisibility=hidden -Wall` but no `-ffunction-sections -fdata-sections`; `CMakeLists.txt:70` still passes `-Wl,--gc-sections`, which can only discard whole object files when each function is not in its own section. No target enables LTO or `--icf=all`.
**Problem:** The linker cannot garbage-collect individual unused functions/data from the app objects, and the large Skia/C++ template surface is not folded. This leaves dead code and duplicate identical functions in the 20.6 MB engine library.
**Fix:** Add `-ffunction-sections -fdata-sections` and `-flto=thin` to the app/JNI targets, link with `-Wl,--gc-sections -Wl,--icf=all -Wl,--lto-O2`, and verify with `llvm-size`/`readelf`. Keep `-fno-rtti -fno-exceptions` on app code.
**Impact:** Typically 3–8% of the native libraries (0.5–2 MB across `libamengine`, `libabsent_ai`, `libamffamp`).  
**Effort:** M.

### 12. Drop unwind tables that no one consumes
**Evidence:** `llvm-readelf -S` shows `libamengine.so` has `.eh_frame` = 1,146,772 bytes (1.09 MiB) and `.gcc_except_table` = 24,376 bytes; `libabsent_ai.so` adds 260,896 bytes of `.eh_frame`. App code is compiled with `-fno-exceptions -fno-rtti` (`shared/cpp/CMakeLists.txt:60`).
**Problem:** The engine carries full DWARF unwinding tables for C++ exceptions even though app-level exceptions are disabled. On a 20.6 MB library this is pure file and page-cache weight unless native crash unwinding absolutely needs it.
**Fix:** Build app objects and the pinned Skia/ICU static libraries with `-fno-asynchronous-unwind-tables -fno-unwind-tables` (or strip `.eh_frame` in a post-link step for libraries with no C++ exceptions), then validate native crash symbolisation. Keep a symbolised unstripped copy for the release archive.
**Impact:** Up to ~1.5 MB across the native libraries.  
**Effort:** M.

### 13. Hide and version `libamengine.so` exports
**Evidence:** `llvm-readelf --dyn-syms` reports 4,392 dynamic symbols; `.dynstr` is 116,884 bytes and `.gnu.hash` is 15,792 bytes in `libamengine.so`. The link line at `shared/cpp/CMakeLists.txt:69-70` does not use `-Wl,--exclude-libs,ALL` or a version script.
**Problem:** Thousands of internal C++/Skia symbols are exported. That inflates the dynamic string/hash tables and makes dynamic linking resolve more symbols than the JNI surface needs.
**Fix:** Link with `-Wl,--exclude-libs,ALL` and a linker version script that exports only the `Java_app_absentmotion_*` JNI entry points plus the few symbols shared between the app's own libraries. Strip local symbols in the release packaging step.
**Impact:** ~0.1–0.3 MB and a small reduction in native load/relocation time.  
**Effort:** S.

## Assets

### 14. Ship the existing 12 fps effect previews instead of 30 fps
**Evidence:** `shared/assets/effects/thumb/` is 23.89 MB: 353 WebP files (18.88 MB, of which 126 animated files are 17.33 MB) plus 222 AVIF heroes (5.01 MB). `android/src/compat/slow-assets/effects/thumb/` already contains the same 126 animated effects at 12 fps in 7.32 MB. `tools/effect_thumbs.py:30` defines `BASE_FPS, ANIM_FPS = 12, 30` and writes both sets; `docs/BUILD.md` explains that Compatible builds overlay the 12 fps copies.
**Problem:** The base APK carries a 30 fps duplicate of every moving picture. The 12 fps versions prove the same animation at 42% of the bytes, and the compat overlay path exists only to swap them in. This is the largest single asset win.
**Fix:** Make 12 fps the only generated set in `shared/assets/effects/thumb`, delete the `slow-assets` overlay and `packLanguagesCompat` special case, and keep the 30 fps masters outside the APK. If 12 fps is visibly too choppy on flagship devices, generate a 15 fps set (about 8–9 MB) rather than 30 fps.
**Impact:** ~10.0 MB removed from the APK and installed assets (17.33 → 7.32 MB animated), plus one less asset-generation/overlay path.  
**Effort:** M (regenerate, screenshot/QA the previews, update `EffectPackTest`).

### 15. Re-encode the 222 AVIF heroes at their display size
**Evidence:** `shared/assets/effects/thumb/*.hero.avif`: 222 files, all 720×720, 5.01 MB. `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:900-910` draws the hero in a box at most 340 dp high, and `tools/effect_thumbs.py:27` sets `HERO, HERO_QUALITY = 720, 55`.
**Problem:** A 720 px hero is displayed at roughly 340 dp (≈1,020 px on a 3× screen, but cropped and often much smaller in the phone layout). Re-encoding at 640 px and a lower AVIF quality keeps the visible result while cutting the largest still-image budget.
**Fix:** Regenerate heroes at 640 px, AVIF quality 42–45, and use a separate 512 px variant for the phone layout if needed. Keep the 720 px masters out of the APK.
**Impact:** ~1.5–2.5 MB (5.01 MB → roughly 2.5–3.5 MB) with no layout change.  
**Effort:** S.

### 16. Make the Help library a downloadable pack
**Evidence:** Base `assets/help/` is 3.70 MB in the APK: 0.35 MB of root HTML, 2.58 MB under `help/assets/img` and 0.77 MB under `help/effects`. Translated help is already excluded from base and packed per language (`android/build.gradle.kts:169-188`).
**Problem:** The English help library and all screenshots are installed for every user, although Help is an optional screen. The app already has a language-pack extraction mechanism, so shipping this as another on-demand pack is consistent.
**Fix:** Move `help/` and `help/assets` into a `help.pack` downloaded on first Help open, or into a Play dynamic feature. Keep a small offline fallback page that explains how to download Help.
**Impact:** ~3.7 MB removed from the base APK.  
**Effort:** M.

### 17. Re-encode the Help screenshots
**Evidence:** `shared/assets/help/assets/img/` has 76 WebP screenshots totalling 2.57 MB; the largest are 59 KB each and all are stored uncompressed in the APK. They are shown in a WebView, not at full resolution.
**Problem:** Screenshots are encoded near-losslessly for their display size. Resizing the long edge to 640 px and encoding at quality 72 reduces the set to ~0.82 MB with no readable loss in the help layout.
**Fix:** Regenerate the Help screenshots at max 640 px, WebP q72 (or AVIF q45), and add the resize step to the asset tooling so future screenshots stay bounded.
**Impact:** ~1.75 MB (2.57 → 0.82 MB).  
**Effort:** S.

### 18. Move the bundled Noto Color Emoji fonts behind the optional emoji style
**Evidence:** `shared/assets/emoji/NotoColorEmoji.ttf` is 2.97 MB and `NotoColorEmojiFlags.ttf` is 0.85 MB (3.73 MB total). `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:179-181` returns these bundled files only when `androidEmoji()` is true; the default is false (`androidEmoji` preference), meaning the system emoji font is used unless the user opts into the Android style.
**Problem:** Every install pays 3.73 MB for fonts that the default configuration never opens. The setting that uses them is a visual preference, not a core feature.
**Fix:** Ship these two fonts as an optional “Android emoji” download (reuse the existing add-on download/copy logic), or load them from a Play asset pack. Keep the system emoji path as the default and show a small download progress row when the style is selected.
**Impact:** ~3.7 MB installed / ~2.5 MB download removed from the base APK.  
**Effort:** M.

### 19. Downscale and re-encode the six Bump Map 2 textures
**Evidence:** `shared/assets/effects/bumpmap2-*.png`: six 1024×1024 grayscale PNGs totalling 2.19 MB (494, 419, 387, 341, 294, 254 KB).
**Problem:** The textures are displacement/bump maps for a screen-space lighting effect; 1024² is more precision than the effect uses, and PNG stores them inefficiently. A 512×512 lossless WebP set measures 0.69 MB total in a read-only re-encode, with the same 8-bit height data at half the sampling resolution.
**Fix:** Regenerate the six maps at 512×512, lossless WebP, and keep the 1024² masters outside the APK. If the shader needs the higher frequency, use 1024² lossless WebP (1.78 MB) instead of PNG.
**Impact:** ~1.5 MB with 512², or ~0.4 MB with lossless WebP at 1024².  
**Effort:** S (visual check on Bump Map 2).

### 20. Move rarely used bundled fonts to the existing on-demand font path
**Evidence:** `shared/assets/fonts/` has 75 TTF files in 50 families, 8.65 MB raw (4.44 MB compressed in the APK). `shared/assets/licenses.txt` says 35 families are already subset and 15 reserved-name families are included exactly as published; those 15 account for ~2.67 MB. `shared/kotlin/app/absentmotion/fonts/GoogleFonts.kt` and `FontLibrary.googleFonts()` already download families from Google Fonts.
**Problem:** Fifty families are bundled for offline use, but the app already has a download-and-cache path for 100 more. The largest full (unsubsettable) families are the best candidates to move out of the base APK without touching the subset ones.
**Fix:** Keep a small offline core (the UI font and the most used display families) bundled; move the 15 reserved-name families, then optionally all 50, to the existing Google Fonts download cache. Mark them “Download” in the browser and reuse the progress UI.
**Impact:** ~2.7 MB raw / ~1.4 MB download if only the 15 full families move; up to ~8.6 MB installed / ~4.4 MB download if all bundled families move.  
**Effort:** M.

### 21. Replace 47 per-family OFL files with one generated font notice
**Evidence:** `shared/assets/fonts/**` contains 47 `OFL.txt` and 3 `LICENSE.txt` files totalling 240 KB; `shared/assets/licenses.txt` already contains the OFL 1.1 text and a per-family attribution table that references `assets/fonts/<Family>/OFL.txt`.
**Problem:** Every family ships the same OFL body with only the copyright header changed. This is 240 KB of duplicated text, and the attribution table already carries the unique copyright lines.
**Fix:** Generate one `font-licenses.txt` containing the OFL body once and each family's copyright/reserved-name line, update the references in `licenses.txt`, and keep the Apache/Ubuntu-licensed families' unique notices. Have legal review confirm the combined notice satisfies OFL §2.
**Impact:** ~0.24 MB raw / ~0.08 MB compressed; also makes font licence updates one file.  
**Effort:** M (legal review).

### 22. Compress `licenses.txt` and read it only for About
**Evidence:** `shared/assets/licenses.txt` is 396,667 bytes; `AboutScreen.kt:201` opens it with `assets.open(LICENCES_ASSET).bufferedReader().readText()` when the About screen is shown.
**Problem:** A 392 KB plain-text asset is installed and fully read into a String for a rarely opened screen. Gzipping it measures 102 KB (26%).
**Fix:** Store `licenses.txt.gz`, read it through `GZIPInputStream` in `AboutScreen`, and keep the plain master in `docs/` rather than `shared/assets/`.
**Impact:** ~0.29 MB installed / ~0.02 MB APK, plus lower About-screen allocation.  
**Effort:** S.

### 23. Trim old `whats-new` notes from the APK
**Evidence:** `shared/assets/whats-new/` contains 26 markdown files totalling 152 KB; `shared/kotlin/app/absentmotion/ui/home/WhatsNew.kt:332-357` only looks up the current version and its release line.
**Problem:** Notes for every past 5.x release are installed even though only the current and previous release can be shown. The archive is useful on the website, not in the APK.
**Fix:** Keep only the current version file and the current minor release in `shared/assets/whats-new`, and move the full history to `site/`/the changelog.
**Impact:** ~0.1 MB.  
**Effort:** S.

### 24. Ship only the selected language pack, not all 25
**Evidence:** `android/build.gradle.kts:169-188` packs every language directory into `assets/langpacks/<tag>.pack`; the APK contains 25 packs totalling 5.45 MB (200–260 KB each). `LanguagePacks.prepare()` extracts only the language the user selects.
**Problem:** The APK includes help and effect translations for every supported language, even though one install normally uses one. The packs are already independently addressable and stamped, so they can be downloaded on demand.
**Fix:** Keep English in the base and serve the other 24 packs from the existing update/add-on endpoint or a Play asset pack, downloading a pack when the language is selected. Cache the extracted pack as today.
**Impact:** ~5.2 MB removed from the base APK; users download only their ~0.22 MB pack.  
**Effort:** M.

### 25. Compress language packs with Brotli instead of gzip
**Evidence:** `android/build.gradle.kts:182` writes packs with `GZIPOutputStream` at `Deflater.BEST_COMPRESSION`; the 25 packs total 5.45 MB. `android/build.gradle.kts:236` already includes `org.brotli:dec:0.1.2`, and `shared/kotlin/app/absentmotion/fonts/FontFile.kt:581` already uses `BrotliInputStream`.
**Problem:** The packs are mostly HTML and JSON, where Brotli is substantially better than gzip. A read-only recompression of the generated packs measured 5.45 MB → 3.56 MB with Brotli quality 11 (65.3%).
**Fix:** Write `*.pack.br` with Brotli quality 11 in `PackLanguages.pack()`, extend the pack header/version, and decode with `BrotliInputStream` in `LanguagePacks.prepare()`. Keep a gzip fallback only if older packs must remain readable.
**Impact:** ~1.89 MB (5.45 → 3.56 MB).  
**Effort:** M.

### 26. Move English effect help pages out of the base assets
**Evidence:** `shared/assets/help/effects/` contains 252 HTML pages totalling 0.77 MB and is copied to base by `PackLanguages` because only `help/<locale>/` and `effects/i18n/` are packed (`android/build.gradle.kts:169-173`).
**Problem:** These are English-only per-effect help pages installed for everyone, while translated effect pages already live in each language pack. They are optional reading, not startup data.
**Fix:** Put the English effect pages in the English `langpacks/en.pack` (or a separate `help-effects.pack`) and let `LanguagePacks.open` fall back to it. Add `en` to the pack list explicitly rather than treating English as unpacked base.
**Impact:** ~0.77 MB.  
**Effort:** S.

### 27. Remove the dead `absent_bg.abg` from the flavor assets
**Evidence:** `android/src/foss/assets/absent_bg.abg` is 2,943,735 bytes. `android/src/foss/kotlin/app/absentmotion/ai/BackgroundRemoval.kt:18-22` defines it as `MODEL_ASSET`, but the runtime path at lines 135-147 calls `fetch(addon(MODEL_ASSET, ...), target, ...)`, downloading it to `filesDir`; the asset is not the source of the model. It is currently excluded from the foss APK only by the `!absent_bg.abg` entry in `android/build.gradle.kts:30`.
**Problem:** A 2.9 MB model duplicate sits in the source/build input and is one ignore-pattern change away from being packaged. It also makes tests/Gradle inputs hash a file the app never opens.
**Fix:** Delete the file or move it to `testdata/` if a test fixture needs it. If a compat fallback is intended, make that explicit with a separate source set and a documented reason.
**Impact:** 2.9 MB less build input and no risk of a 2.9 MB packaging regression (not in the current foss APK).  
**Effort:** S.

## Resources and translations

### 28. Stop duplicating the Spanish (Spain) resource file
**Evidence:** `shared/res/values-es-rES/strings.xml` is 236.8 KB and contains 3,115 strings; 2,178 of them are byte-identical to `shared/res/values-es/strings.xml`. Only 937 strings differ.
**Problem:** Android resource overlays can contain only overrides; keeping the full Spanish LatAm file under `values-es-rES` duplicates 70% of the file and its `resources.arsc` entries.
**Fix:** Reduce `values-es-rES/strings.xml` to the 937 strings that actually differ from `values-es`, and let the resource merger fall back for the rest. If maintenance cost matters more, keep one Spanish locale and add a region-specific override only for the strings that need it.
**Impact:** ~0.16 MB of source and roughly 0.05 MB of `resources.arsc`; less translation drift.  
**Effort:** S.

### 29. Drop translations that are identical to English
**Evidence:** Comparing every `shared/res/values-*/strings.xml` to `shared/res/values/strings.xml`: 2,459 translated entries are byte-identical to English (18,322 characters), concentrated in `values-fil` (423), `values-in` (224), `values-de` (171), `values-nl` (166), `values-fr` (154) and `values-ms` (135).
**Problem:** Android already falls back to the default resource when a translated string is absent. Shipping an English copy in a locale table adds an `arsc` entry without changing the UI.
**Fix:** Remove strings whose value equals the English default from each translated `strings.xml` (scriptable with the same comparison), and add a lint/test that flags new identical entries unless explicitly marked. Do not remove brand names that are intentionally the same; mark those `translatable="false"` in the base instead.
**Impact:** ~0.2 MB of `resources.arsc` and ~0.6 MB of source; fewer places for translators to drift.  
**Effort:** S.

### 30. Delete the 47 unused string resources
**Evidence:** 47 names in `shared/res/values/strings.xml` are not referenced from `shared/kotlin`, `android/src`, or `pc/src`; 44 are the obsolete `fx_bumpmap2_*` block. Each is copied into 25 locales.
**Problem:** These strings occupy `resources.arsc` and translation files, and `isShrinkResources` alone may not remove them if they are referenced by generated resource IDs or tests. They also hide real translation work behind dead entries.
**Fix:** Remove the 44 Bump Map 2 strings (the current Bump Map 2 definition no longer uses resource labels) and the remaining 3 dead names; run a resource-shrink build to confirm zero references. Add an `UnusedResources` lint gate for new strings.
**Impact:** ~1,175 fewer locale entries (~0.1 MB of `resources.arsc`); clearer translation surface.  
**Effort:** S.

## Startup I/O

### 31. Batch the 245 effect JSON files into one asset
**Evidence:** `shared/assets/effects/` has 245 effect JSON files (1.14 MB) plus `index.json` and `releases.json`. `EffectCatalog.parse()` (`shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:123-132`) opens `index.json`, then `text("$key.json")` for each key, then `releases.json` and `i18n/<language>.json` — roughly 248 separate `AssetManager.open` calls at engine startup (`EngineThread.kt:226-227`).
**Problem:** Startup performs hundreds of small asset opens and parses each JSON separately, then parses the language overlay. This is measurable I/O and allocation on cold start, and it happens on every process start even if the user never opens the effects browser.
**Fix:** Precompile the effect metadata at build time into one binary/JSON pack with an offset table (the same pattern as `langpacks/*.pack`), or load only the categories visible on the first browser page and cache the rest. The native `loadEffect` validation can stay lazy (see #35).
**Impact:** Removes ~245 file opens and ~1.1 MB of individual reads/parses; expect 50–150 ms of cold-start work.  
**Effort:** M.

### 32. Stop extracting the whole language pack on first use
**Evidence:** `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:16-42` reads a gzip pack and writes every entry to `filesDir/lang/<tag>/...` before returning. Each pack contains 281 files and 1.4–2.2 MB raw (e.g. `de.pack` 220 KB gzip → 1.43 MB, `th.pack` 244 KB → 2.21 MB). `EffectCatalog.read` calls `LanguagePacks.prepare` at line 117.
**Problem:** Selecting a language, or installing an update that changes any translated file, rewrites ~2 MB and 281 files in one synchronous `prepare` call. That competes with first-frame work and can jank the language switch.
**Fix:** Use a random-access container (zip with a central directory, or the existing pack plus an offset index) and extract individual entries on demand into a cache; alternatively extract only the files the current screen needs and stream help pages directly from the pack. Keep the existing stamp check to invalidate the cache.
**Impact:** ~100–300 ms and ~2 MB of writes removed from first use/language change.  
**Effort:** M.

### 33. Cache animated effect previews, not just static bitmaps
**Evidence:** `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:485-496` keeps only `BitmapDrawable` values in the 8 MB `effectStills` LRU; `AnimatedImageDrawable` results are not cached. `EffectPicture` (`AndroidPlatform.kt:489-516`) decodes the full animated WebP on each new composition. There are 126 animated previews, 100–400 KB each.
**Problem:** Scrolling the effect browser disposes and recomposes tiles; every reappearing animated tile re-opens and re-decodes its asset. With 100–400 KB files this is several MB of repeated asset I/O and decoder work per screenful, plus repeated `AnimatedImageDrawable` allocation.
**Fix:** Add a bounded cache for animated drawables (or their encoded bytes) keyed by path, stop drawables when offscreen, and reuse the decoded animation while it is in the viewport. Cap by total bytes and use `onDispose` to stop/recycle. Consider a static first frame for fast scrolling and start the animation only for the focused/visible-stable tile.
**Impact:** Removes repeated asset reads/decodes during scroll; lower jank and memory churn.  
**Effort:** M.

### 34. Sequence the concurrent startup I/O in `MainActivity.onCreate`
**Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:244-273` starts, in parallel: `recovery.pending` + `CrashLogs.collect` on `DiskThread`, `ShapeCatalog.load`, `AiDevice.recover`, `discardAbandoned`, `keepFolderGrants`, `sweepStaleTemps` and `AiModel.dropReplaced`; `EngineThread` also starts its media/effect jobs at construction (`EngineThread.kt:226`).
**Problem:** Cold start launches at least five independent disk-heavy coroutines while the engine is loading native libraries and parsing effects. On a slow device this contends for the same flash storage and delays first frame and the first project list.
**Fix:** Run one sequenced startup task on `Dispatchers.IO` after the first frame: recovery/crash check first (needed for the home dialog), then cleanup/sweep and AI recovery; make `ShapeCatalog.load` lazy until the shape picker opens. Use `reportFullyDrawn`/a startup trace to verify the split.
**Impact:** Less first-frame I/O contention; expected tens to low hundreds of ms on cold start.  
**Effort:** S–M.

### 35. Do not validate all 242 effect shaders on every engine start
**Evidence:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:226-243` reads the catalog, maps every effect to `runtimeXml()`, then calls `native.loadEffect(sources[at])` for each definition before setting the final `effectCatalog.value`; the catalog has 242 definitions.
**Problem:** Effect-catalog readiness waits for 242 native shader compilations/validations, even though the home screen and most projects use a small subset. This is startup CPU/GPU work and can delay the first effect browser, especially on drivers with slow pipeline compilation.
**Fix:** Validate lazily: load definitions and names first, mark statuses unknown, and compile/validate an effect when it is first previewed or applied. Persist known-good/known-bad statuses per app version and GPU, and run a background validation pass only when the device is idle.
**Impact:** Removes 242 native `loadEffect` calls from cold start (roughly 0.5–2 s of CPU/GPU work on mid-range devices).  
**Effort:** M.
