# Startup, home screen, and first-frame optimizations

1. **Engine object is constructed on the UI thread during `onCreate`**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:304` (`engine.fonts?.let`), `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:67-81` (constructor creates `GpuCheck`, `FontLibrary`, `MediaLibrary`, `VideoLibrary`, `AudioEngine`).
   - **Problem:** `engine` is a `by lazy` property, but `onCreate` immediately dereferences it to install a font-revision collector. That forces construction of every media/font/audio subsystem, directory creation, and a lifecycle callback registration on the main thread before the first frame is submitted.
   - **Fix:** Remove the `engine.fonts` touch from `onCreate`; expose the font library through a lightweight provider or move the revision collector into `openNow()`/`TemplateEditor`. If the collector is required early, construct `EngineThread` on `Dispatchers.IO` behind a `Deferred` and collect the flow after that deferred completes.
   - **Impact:** High
   - **Effort:** M

2. **Font-library initialization rewrites imported font files synchronously**
   - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:43-46` (`unicodeMapsOnce` in `init`), `shared/kotlin/app/absentmotion/fonts/FontFile.kt:322-331` (reads every `.ttf`/`.otf`, writes a temp copy, atomically replaces the original).
   - **Problem:** On the first launch after an import or an app upgrade where the marker is absent, every imported font file is read, transformed, and rewritten while `FontLibrary` is being constructed on the main thread. A user with several large imported fonts gets a long, visible stall before the home screen appears.
   - **Fix:** Run `unicodeMapsOnce` from a background startup worker after the first frame; make the marker versioned (for example `fonts/.unicode-maps-v2`), skip already-mapped files cheaply, and let the UI use the original file until the migration finishes.
   - **Impact:** High
   - **Effort:** M

3. **The complete effect catalog is parsed at every launch, including plain home starts**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:226-228`, `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:115-132`, `pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:150-153`.
   - **Problem:** `effectJob` starts in the `EngineThread` initializer and immediately reads `index.json`, every effect JSON file, `releases.json`, the current language file, and the added-effect store. This happens even when the user only opens the home screen and never enters an editor.
   - **Fix:** Defer `EffectCatalog.read` until the first editor or effect browser is opened, or cache the parsed catalog on disk keyed by asset version and language. Keep a tiny metadata-only list for home/update checks.
   - **Impact:** Medium
   - **Effort:** M

4. **Every effect shader is compiled eagerly instead of on demand**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:232-243`, `pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:150-156`.
   - **Problem:** The catalog load loop calls `native.loadEffect` for every definition in sequence. This forces native engine creation and compiles hundreds of shaders during app startup, competing with first-frame rendering and with the engine start needed to open the first project.
   - **Fix:** Load effects lazily: first the effects referenced by the scene being opened, then background-load the remaining catalog at low priority (or only when the effect browser opens). Persist per-device shader status/compilation results where possible.
   - **Impact:** High
   - **Effort:** L

5. **GPU engine initialization starts immediately in `onCreate`**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:307` (`lifecycleScope.launch { engineWorks() }`), `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:300-332` (`startEngine` loads the native library and creates the GPU context).
   - **Problem:** `engineWorks()` is launched as soon as the activity is created, so native library loading, GPU device creation, memory queries, and the first effect load can overlap the first Compose frame and the initial layout pass. On low-end devices this is the main source of first-frame jank.
   - **Fix:** Start the engine only when a project/template/export is about to open, or schedule it from `OneShotPreDrawListener`/`Choreographer` after the first frame with a short idle delay. Keep the home path independent of a running engine.
   - **Impact:** High
   - **Effort:** M

6. **`onResume` forces a media refresh even on the home screen**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:1028` (`engine.refreshMedia()`).
   - **Problem:** Every resume, including returning to the project list with no editor visible, launches `media?.update`, cancels the previous media job, and forces the lazy engine object to exist. This performs file/URI work for a scene that the home screen never displays.
   - **Fix:** Guard the call with `editor != null` (or `engine` already started), and make `EngineThread.refreshMedia()` return immediately when `mediaScene == null`.
   - **Impact:** Medium
   - **Effort:** S

7. **Project rows are sorted, grouped, and date-formatted on the UI thread during composition**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:525-529` and `:690-697`, `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:334`.
   - **Problem:** `listRows` runs inside `remember` during composition. It sorts all projects, groups them with `Instant.ofEpochMilli(...).atZone(...).format(...)`, and allocates a formatter/date string per project. On a library with hundreds of projects this blocks the first home layout.
   - **Fix:** Compute rows on `Dispatchers.Default` from a `produceState` keyed by project list and sort mode. Precompute an epoch-day key per project and cache one `DateTimeFormatter` per locale instead of formatting every timestamp on the UI thread.
   - **Impact:** Medium
   - **Effort:** S

8. **Project listing walks every project's media directory to compute card sizes**
   - **Evidence:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:76-90` (line 90: `mediaDir(id).walkTopDown().filter { it.isFile }.sumOf { it.length() }`).
   - **Problem:** Each `list()` call recursively walks the entire media tree of every project and also stats every thumbnail, even when the project XML and media are unchanged. This makes home-list load proportional to total media file count, not project count.
   - **Fix:** Persist `sizeBytes` in `projects.index` and update it incrementally when media is added/removed, or compute it lazily only for cards the user opens. Avoid the recursive walk during the initial list pass.
   - **Impact:** High
   - **Effort:** M

9. **A cold list parses every project XML in full just to show metadata**
   - **Evidence:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:65-89`, `:335-336` (`bufferedReader().use { Scene.parse(it) }`).
   - **Problem:** When `projects.index` is missing or stale, each project file is parsed as a complete `Scene` to obtain title, dimensions, fps, duration, and type. Large projects therefore delay the first home-list render with parser work that is not otherwise needed.
   - **Fix:** Read only the `<scene>` opening tag and a bounded prefix (the `readPrefix` helper already exists for damaged projects) to extract metadata, then parse the full scene only on open. Alternatively persist metadata in the index at save time and never parse for a list.
   - **Impact:** High
   - **Effort:** L

10. **`ProjectStore.list()` writes the index synchronously before returning**
    - **Evidence:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:58-63` (`writeIndex`), `:72` (`if (parsed || listed.size != files.size) writeIndex(present)`).
    - **Problem:** When any project was parsed or the cached count differs, the list call serializes the whole index to JSON and writes it atomically before the caller can display the projects.
    - **Fix:** Return the computed list first and schedule the index write on an IO executor with debounce/coalescing, or write only changed entries. The index is only a cache, so it does not need to be durable before the first paint.
    - **Impact:** Medium
    - **Effort:** S

11. **Home re-lists the whole library on every `ON_RESUME`**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:236-240` (`LifecycleEventEffect(ON_RESUME)` increments `version`, then `LaunchedEffect(version, changes)` calls `store.list`).
    - **Problem:** Returning from an editor, a permission dialog, or simply backgrounding and foregrounding the app triggers a full project scan, media-size walk, and index check even when nothing changed.
    - **Fix:** Rely on the existing `changes` counter and bump it only on import/delete/close/thumbnail updates; add a cheap `FileObserver` or a single `projects.index` timestamp check for external changes. Skip the first `ON_RESUME` after creation (already partially handled by `replayed`).
    - **Impact:** Medium
    - **Effort:** S

12. **Project thumbnails are cached only inside the home composition**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:505-509` and `:897-911`, `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:336` and `:455-465`.
    - **Problem:** The `LinkedHashMap` cache is created with `remember` inside `ProjectsPane`. Opening a project removes the home composition, disposing the cache, so returning to home re-stats and re-decodes every visible thumbnail.
    - **Fix:** Move the thumbnail LRU to an application-scoped object keyed by project id plus file stamp, with a memory budget. Keep only the scroll position and selection in composition state.
    - **Impact:** Medium
    - **Effort:** M

13. **Android thumbnail decoding performs two full file reads and decodes at 512 px for 256 px thumbnails**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/TemplatesTab.kt:304-309` (`decodeThumbnail`), called from `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:906`.
    - **Problem:** The helper first decodes bounds, then decodes the same PNG again, and uses a 512 px limit while project thumbnails are generated at 256 px on the long side. Every card pays two content reads and allocates a larger bitmap than the 80 dp view can display.
    - **Fix:** Use a single decode with the known thumbnail size (256), or store dimensions in the index and set `inSampleSize` directly. Decode with an RGB config when alpha is not needed and reuse the same helper for both tabs.
    - **Impact:** Low
    - **Effort:** S

14. **Desktop project thumbnails are decoded at full resolution and then scaled by Compose**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:455-465` (line 461: `BitmapFactory.decodeFile(file.path)`).
    - **Problem:** `rememberProjectThumb` does not use `inJustDecodeBounds`/`inSampleSize`; a large PNG decodes to its full pixel size for a card roughly 250-400 dp wide. This increases allocation, GC, and first-paint time for every visible card.
    - **Fix:** Decode with a bounds pass and sample to the card's maximum size (for example 512 px), or reuse a shared thumbnail decoder that takes a target size. Store the resulting `ImageBitmap` in the app-level cache from item 12.
    - **Impact:** Medium
    - **Effort:** S

15. **Desktop home background is decoded at full resolution**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:681-693` (`rememberHomePicture`, line 690: `BitmapFactory.decodeFile(file.path)`).
    - **Problem:** A user-selected background is decoded to its original size (potentially 4K-8K) and kept as a full `ImageBitmap`, while it is drawn cropped to the window. This can allocate tens of MB and trigger GC during the first home frame.
    - **Fix:** Decode with `inSampleSize` based on the current window/container size, keep a scaled bitmap in the cache, and recycle/replace it when the window size changes.
    - **Impact:** Medium
    - **Effort:** S

16. **The closed settings drawer is fully composed on the home screen**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:274-279` (`ModalNavigationDrawer(drawerContent = { SettingsDrawer(...) })`), `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:122-140` (quick-settings list), `:237-240` (`AppCard` calls `appVersion()` and `WhatsNewNotes.currentName` during composition).
    - **Problem:** Material3 composes `drawerContent` even while the drawer is closed, so the entire settings sheet, its quick cards, version query, and what's-new asset check are built during the first home composition. None of it is visible.
    - **Fix:** Compose drawer content only when `drawer.isOpen || drawer.isAnimationRunning || drawer.targetValue == Open`, or use a placeholder sheet while closed. Move `appVersion()`/what's-new resolution out of first composition.
    - **Impact:** Medium
    - **Effort:** S

17. **`AppSettings` reads and parses the custom theme file in its constructor**
    - **Evidence:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:46-58` (line 48: `Themes.custom(context)`), `shared/kotlin/app/absentmotion/ui/theme/Themes.kt:60-62` (`File.readText` plus JSON parse).
    - **Problem:** Every launch attempts to read `themes/custom.json` and parse it as JSON on the main thread, even when the user has never chosen a custom theme. The constructor then resolves and installs the palette via `Snapshot.global`.
    - **Fix:** Check a lightweight `theme == custom` pref before touching the file, load/parse the theme on IO (or cache the parsed palette), and apply it asynchronously after the default palette is shown. Keep a last-known palette in preferences for the first frame.
    - **Impact:** Medium
    - **Effort:** S

18. **First-run and what's-new checks perform disk/package queries before `setContent`**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:308-309`, `shared/kotlin/app/absentmotion/ui/home/WhatsNew.kt:332-356` (line 339 checks an asset, line 356 reads it; `versionName` queries the package manager).
    - **Problem:** `FirstRun.of` reads onboarding prefs and `WhatsNewNotes.pending` calls `PackageManager.getPackageInfo` plus an asset open/read synchronously on the main thread before the Compose tree is created.
    - **Fix:** Compute both values in a `lifecycleScope.launch(Dispatchers.IO)` and update state when ready, or cache the version/what's-new name in prefs during install. `FirstRun` only needs prefs and can be read without touching assets.
    - **Impact:** Low
    - **Effort:** S

19. **Update-recovery probing runs before the home UI is built**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:306` (`Updater.atLaunch(...)`), `android/src/main/kotlin/app/absentmotion/ui/home/Updater.kt:407-429` (constructs `UpdateFiles`, calls `tidy`, reads resume/ask/flow), `shared/kotlin/app/absentmotion/ui/home/UpdateDownload.kt:97-111`.
    - **Problem:** Every launch calls `atLaunch`, which sets up update state and starts a coroutine that lists installer sessions and reads several files on IO. This work is unnecessary for the common case where no update was in progress and competes with home loading.
    - **Fix:** Add a cheap “pending update” marker/pref first; only call `atLaunch` when that marker exists or when launched from the update notification. Move the state setup itself into the IO coroutine.
    - **Impact:** Low
    - **Effort:** S

20. **Automatic update check starts immediately when home appears**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:342` (`Updates.atStart(...)`), `shared/kotlin/app/absentmotion/ui/home/UpdateCheck.kt:85-118` (network fetch, JSON parse, state writes).
    - **Problem:** Users who enabled update checks get a network request and release-list parse immediately after the home composition, while the list/thumbnails are still loading. On slow or metered networks this adds contention and can surface a dialog during startup.
    - **Fix:** Delay the check until the home list is loaded and the app has been idle for a few seconds; honor the `HttpCache` TTL and skip the network entirely when a fresh cached result exists.
    - **Impact:** Low
    - **Effort:** S

21. **`receiveAlightLink` performs a `PackageManager` query on every launch**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:502-518` (line 510-511: `packageManager.getApplicationInfo(AlightPackage, 0)`).
    - **Problem:** The query runs in `onCreate` before `setContent`, even for ordinary launcher starts that have no `VIEW`/`SEND` data. It is a binder call into the package manager on the critical path.
    - **Fix:** Return immediately unless `intent.action` is `ACTION_VIEW` or `ACTION_SEND` with usable data, and resolve the Alight package only when a link is actually opened and the chooser is needed.
    - **Impact:** Low
    - **Effort:** S

22. **Hardware and display probing runs on the main thread in `onCreate`**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:229-230` (`Peripherals.refresh`, `registerInputDeviceListener`), `:236` (`DeskDetect.refresh`), `android/src/main/kotlin/app/absentmotion/platform/DeskDetect.kt:30-42` (display/UiMode queries).
    - **Problem:** `Peripherals.refresh` enumerates input devices and `DeskDetect.refresh` queries `UiModeManager`/display ID before first layout. These are hardware service calls that are not needed to draw the first home frame.
    - **Fix:** Run the initial refresh after the first frame (for example in `OneShotPreDrawListener`), cache the results, and let the input-device listener refresh them later. Only read the values needed by the initial layout synchronously.
    - **Impact:** Low
    - **Effort:** S

23. **`followScreenSize` writes `requestedOrientation` during `onCreate`**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:231` and `:924-928` (sets `requestedOrientation` when it differs from the computed value).
    - **Problem:** On phones the manifest default is usually `UNSPECIFIED`, so the first call sets `PORTRAIT` before the window has been laid out. That can schedule an extra configuration/relayout pass during startup and can rotate an activity launched in landscape.
    - **Fix:** Apply the orientation policy after the first frame, and only when the current orientation is actually incompatible (or use a phone-specific manifest orientation and avoid runtime writes). Cache the last applied value to skip repeated writes.
    - **Impact:** Medium
    - **Effort:** S

24. **DEX is packaged with legacy compression**
    - **Evidence:** `android/build.gradle.kts:24-27` (`packaging { dex { useLegacyPackaging = true } }`).
    - **Problem:** Compressed DEX forces the runtime to extract/verify more data and prevents direct mmap-style access to classes. This slows cold start and class loading on every launch.
    - **Fix:** Set `dex.useLegacyPackaging = false` for the `minSdk 33` build, measure the APK size delta, and keep the change for release builds.
    - **Impact:** High
    - **Effort:** S

25. **Native libraries are packaged with legacy compression**
    - **Evidence:** `android/build.gradle.kts:24-27` (`packaging { jniLibs { useLegacyPackaging = true } }`).
    - **Problem:** Legacy JNI packaging stores compressed `.so` files that are extracted and mapped rather than loaded directly from the APK. The app's native engine is loaded on first use, so this adds extraction and mapping work to the startup/first-project path.
    - **Fix:** Set `jniLibs.useLegacyPackaging = false` (default for modern AGP) so the libraries are page-aligned and loaded directly; verify the engine still loads on all supported ABIs.
    - **Impact:** Medium
    - **Effort:** S

26. **The launch window uses the platform theme instead of a startup theme matching the home background**
    - **Evidence:** `android/src/main/AndroidManifest.xml:40` (`android:theme="@android:style/Theme.DeviceDefault.NoActionBar"`), `android/src/main/kotlin/app/absentmotion/MainActivity.kt:310` (home background is installed late in `onCreate`).
    - **Problem:** The system starting window is drawn with the platform theme's background until `MainActivity` replaces the window background at line 310. Users see a default-colored flash and an extra color transition before the home screen, which makes startup feel slower even when the first frame is fast.
    - **Fix:** Add a dedicated theme with `android:windowBackground` and `android:windowSplashScreenBackground` set to the saved home background, plus `postSplashScreenTheme` pointing at the normal theme; if the AndroidX splash-screen library is added, call `installSplashScreen()` and release it at the first Compose frame.
    - **Impact:** Medium
    - **Effort:** S

27. **`UiFontHost` builds a second `FontLibrary` and loads font files in composition**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/UiFont.kt:54-59`.
    - **Problem:** When a custom UI font is selected, `remember(name)` constructs a new `FontLibrary(context)` (which runs the font migration/init) and resolves/loads the font files on the UI thread during the first composition. The `EngineThread` already owns a `FontLibrary`, so this duplicates work and file handles.
    - **Fix:** Share a single application-scoped `FontLibrary`, resolve the UI font on `Dispatchers.IO`, and cache the resulting `FontFamily` by font name. Show the default typography until the family is ready.
    - **Impact:** Medium
    - **Effort:** S

28. **Desktop starts a second JVM GPU probe at launch and blocks engine creation on it**
    - **Evidence:** `pc/src/main/kotlin/app/absentmotion/pc/Main.kt:70` (`GpuGuard.start()`), `pc/src/standins/kotlin/app/absentmotion/engine/GpuGuard.kt:89-92` (spawns a probe process), `:118` (`pending.get()` inside `create`).
    - **Problem:** A second JVM initializes the same native GPU stack while the main window is starting, and `GpuGuard.create` waits for that probe with no independent timeout (the probe itself can wait up to 8 s). A slow or hung probe delays the first editor/preview.
    - **Fix:** Start the probe only after the first frame or on first project open, never block `create` on it, and fall back to the cached probe result. Consider reusing the previous session's GPU result instead of probing on every cold start.
    - **Impact:** High
    - **Effort:** M

29. **The single-instance claim can block the UI thread for two seconds**
    - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskOpen.kt:80-84` (`repeat(20) { if (forward(files)) ...; Thread.sleep(100) }`).
    - **Problem:** If a previous instance left a stale instance file or is unresponsive, `DeskInstance.claim` retries for up to 2 seconds synchronously in `main()` before the window is created. The user sees no window during that time.
    - **Fix:** Reduce the retry budget, perform the claim on a background thread, and show the window (with a disabled/loading home state) while forwarding is attempted. Validate the recorded PID before waiting.
    - **Impact:** Medium
    - **Effort:** S

30. **Desktop engine warm-up is delayed by 1.2 seconds and then runs at normal priority**
    - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskPreload.kt:14-25` (`delay(IdleMs)` then migration, `startProblem.await`, encoders), `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:544` (`DeskPreload.run`).
    - **Problem:** A user who immediately opens a project after launch pays the full cold engine/effect-compilation cost because the preload has not started yet. Starting it at 1.2 s also means it may overlap the first project open rather than finishing before it.
    - **Fix:** Start the low-priority preload immediately after the first frame (or on pointer hover over a project card), and let the first project open join the same in-flight `startProblem`/effect job instead of starting a second sequence.
    - **Impact:** Medium
    - **Effort:** S

31. **The pack-update alert awaits the entire effect catalog and then performs a network check from home**
    - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:537` (`PackUpdateAlert(app.settings) { app.engine }`), `shared/kotlin/app/absentmotion/ui/home/PackUpdateAlert.kt:36-39` (`engine()`, `awaitEffects()`, `PackUpdates.check`).
    - **Problem:** When auto-update is enabled, rendering the home screen starts the GPU engine, waits for every effect shader to load, and then calls the network to check pack updates. All of this is unrelated to showing the project list.
    - **Fix:** Gate the alert on a dedicated pack-update setting and an idle delay; check a cached catalog/manifest first, and do not call `engine()` until an update is actually found and the user accepts it.
    - **Impact:** Medium
    - **Effort:** S

32. **The desktop header reads the what's-new asset during composition**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:254-257` (line 257: `remember { WhatsNewNotes.currentName(context) != null }`), `shared/kotlin/app/absentmotion/ui/home/WhatsNew.kt:347-353` (asset existence check).
    - **Problem:** `currentName` calls `versionName` and opens `assets/whats-new/...` on the UI thread while the header is being composed. Even though the result is remembered, the first composition pays the asset lookup.
    - **Fix:** Resolve the current what's-new name once during app startup on IO and pass a simple `Boolean`/name into the header; invalidate only when the version changes.
    - **Impact:** Low
    - **Effort:** S

33. **Crash-log and display setup runs on the UI thread during desktop startup**
    - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:185-190` (`startup`: `CrashLogs.install`, `CrashLogs.display` enumerates `GraphicsEnvironment...screenDevices`), `shared/kotlin/app/absentmotion/library/CrashLogs.kt:226-233` (package-manager query and crash-folder setup).
    - **Problem:** `startup()` executes on the main dispatcher before it reaches the first suspension (`recovery.pending`). Installing crash handling, querying the package manager, and enumerating all displays therefore delays the home screen becoming interactive.
    - **Fix:** Wrap the crash-log/display setup in `withContext(Dispatchers.IO)` or a background startup job, and set only the uncaught-exception handler synchronously. Fill the display string lazily when a crash report is written.
    - **Impact:** Low
    - **Effort:** S

34. **Every thumbnail builds a checkerboard path with hundreds of rectangles**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:923-935` (`checkerboard` builds a `Path` of individual `addRect` cells), used at `HomeScreen.kt:912` and `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:491`.
    - **Problem:** An 80 dp mobile thumbnail with 5 dp cells builds well over a hundred rectangles; a desktop card with 6 dp cells builds several hundred. The path is built on first draw for every visible card, adding CPU and path-rendering cost to the first home paint.
    - **Fix:** Replace the path with a small two-color tiled bitmap drawn via `drawImage`/`ImageShader`, or draw a single background plus a lightweight shader. Cache the tile globally instead of rebuilding per thumbnail.
    - **Impact:** Low
    - **Effort:** S

35. **Window placement reads preferences and screen insets on the EDT before the window exists**
    - **Evidence:** `pc/src/main/kotlin/app/absentmotion/pc/Main.kt:78-87` (`Preferences.userNodeForPackage`, `DeskWindow.screens()`, `rememberWindowState`), `pc/src/standins/kotlin/app/absentmotion/desk/DeskTitleBar.kt:189-197` (`getScreenInsets` per display).
    - **Problem:** The first `Window` cannot be created until the saved geometry is loaded and `Toolkit.getScreenInsets` has been called for every monitor. On multi-monitor Windows setups these native queries can take noticeable time on the UI thread before any window is shown.
    - **Fix:** Cache monitor bounds/insets at startup on a background thread, or read the saved rectangle and use a single primary-screen placement for the first frame, then correct the position when the full screen list is available. Avoid `getScreenInsets` for displays that are not needed for placement.
    - **Impact:** Low
    - **Effort:** S
