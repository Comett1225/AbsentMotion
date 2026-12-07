# Onboarding, tutorial and help-page performance audit

Read-only audit of the first-run flow, the tutorial tour runtime and help-page loading/rendering on Android and desktop. Inputs inspected: 29 core English help pages plus 252 per-effect pages, a 281-file German language pack (1,276,453 bytes), 2.7 MB of help screenshots, a 16-step tour, and the onboarding device probe (30 s cap). No source code was changed.

## Onboarding

1. **Keep the device-check result when the user steps back to Look** — `shared/kotlin/app/absentmotion/ui/onboarding/Onboarding.kt:114-116,252-270`
   - **Problem:** `result`, `failed`, `progress` and the running `Job` live inside `CheckStep`. The back handler moves `Check -> Look`, which disposes `CheckStep`; continuing to Check again starts from an empty result and requires a fresh probe (up to 30 s).
   - **Fix:** Hoist the check outcome into `Onboarding` (or a small `rememberSaveable` cache), keyed by the device/report stamp. Re-enter Check showing the completed result and expose a separate "Run again" action.
   - **Impact:** high · **Effort:** S

2. **Use the cached `DeviceReport` before probing again** — `shared/kotlin/app/absentmotion/ui/onboarding/PhoneCheck.kt:16-17` and `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:280-285`
   - **Problem:** `runCheckNow` never calls `load()`, and always runs `probe` whenever an engine is supplied. A report persisted by a previous run or by the export screen is ignored, so on repeat onboarding the user waits for the full 1080p encode again.
   - **Fix:** Call `DeviceCapabilities.of(context).load()` first and populate the format/speed rows from `report.encoders` and `report.probe`; only probe when the stored report is missing or stale. Keep the current probe as an explicit refresh.
   - **Impact:** high · **Effort:** S

3. **Start encoder discovery during the Language or Look step** — `shared/kotlin/app/absentmotion/ui/onboarding/Onboarding.kt:261-271,299-307`
   - **Problem:** Encoder enumeration (up to the 5 s `ListLimitMs`) and the probe begin only after the user taps Run on the final step. On a cold install that is 5 s plus up to 30 s spent watching a disabled button.
   - **Fix:** After the onboarding screen first draws, launch `DeviceCapabilities.load()`/encoder listing on a low-priority IO dispatcher and keep the result for Check. Do not start the GPU probe automatically; prewarm only the cheap listing.
   - **Impact:** medium · **Effort:** S

4. **Build the placeholder codec rows once** — `shared/kotlin/app/absentmotion/ui/onboarding/Onboarding.kt:326-332`
   - **Problem:** While `result == null`, `Codec.entries.map { FormatSupport(it.label, 0, false) }` allocates a new list and a `FormatSupport` per codec on every `Results` recomposition, including progress updates and update-switch toggles.
   - **Fix:** Hoist a private `val UnknownFormats = Codec.entries.map { ... }` (or `remember`) and reuse it until the real result arrives.
   - **Impact:** low · **Effort:** XS

5. **Stop rebuilding `order.drop(1)` inside the language lists** — `shared/kotlin/app/absentmotion/ui/onboarding/Onboarding.kt:398,414`
   - **Problem:** The grid branch calls `order.drop(1)` in the item count and again in the key lambda for every key lookup; the column branch passes another copy. Scrolling and recomposition allocate the ~30-entry remainder repeatedly.
   - **Fix:** `val rest = remember(order) { order.drop(1) }` once in `LanguageList`, then use `rest.size`, `key = { rest[it].tag }` and `items(rest, key = { it.tag })`.
   - **Impact:** low · **Effort:** XS

6. **Cache the drawn theme preview** — `shared/kotlin/app/absentmotion/ui/onboarding/Onboarding.kt:202-230`
   - **Problem:** `HomeSketch` redraws a card list loop and allocates a `CornerRadius`, `Offset` and `Size` for roughly 40 primitives on every draw. Theme selection changes the palette and forces a redraw of both preview canvases.
   - **Fix:** Wrap the drawing in `Modifier.drawWithCache` and cache the round-rect specifications/paths by `(palette, size)`, or rasterise each palette preview to an `ImageBitmap` once and draw that.
   - **Impact:** low · **Effort:** S

7. **Score codec limits in one pass instead of four `fits` scans** — `shared/kotlin/app/absentmotion/ui/onboarding/PhoneCheck.kt:21-30`
   - **Problem:** For each codec, `fits` walks the encoder list for 2160, 1440, 1080 and 720, then walks it again for the hardware bit. `phoneCheckResult` repeats this whole work on every check.
   - **Fix:** Walk each encoder once to compute its maximum software short side and maximum hardware short side, then compare those maxima against the four thresholds. Return both values from one helper.
   - **Impact:** low · **Effort:** S

## Tutorial

8. **Drive the tour from a filtered fact signal** — `shared/kotlin/app/absentmotion/ui/tutorial/TutorialHost.kt:330` and `shared/kotlin/app/absentmotion/ui/tutorial/TourActions.kt:82-98`
   - **Problem:** `snapshotFlow { driver.facts() }` reads `state.frame`, `state.playing`, the whole scene, selection, panel and history. Frame changes during playback/scrubbing therefore call `facts()` at display rate, even when the current step ignores those fields.
   - **Fix:** Build the fact flow from a `snapshotFlow` over only the fields needed by the current step, or apply `distinctUntilChanged` on the resulting `TourFacts` after dropping volatile fields (frame/playing) for steps that do not use them. Keep the full snapshot for gesture checks.
   - **Impact:** high · **Effort:** M

9. **Do not rescan the whole scene tree on every fact update** — `shared/kotlin/app/absentmotion/ui/tutorial/TourActions.kt:38-61`
   - **Problem:** `sceneFacts` iterates every layer, allocates `layer.effects.filter { it["gen"] == null }` per layer, computes `own.hashCode()` and hashes each transform node. During playback this runs for the whole project whenever a frame or play state changes.
   - **Fix:** Maintain incremental counters in `EditorState` (media/text/audio/effect/keyframe/motion counts and a scene revision), or cache the `TourFacts` for a scene revision and only refresh fields that come from UI state.
   - **Impact:** high · **Effort:** M-L

10. **Reuse the `TourView` when only volatile facts changed** — `shared/kotlin/app/absentmotion/ui/tutorial/TutorialHost.kt:265-275`
    - **Problem:** `feed()` calls `settle()` for every snapshot emission; `settle()` builds a new `TourView`, recomputes hints and targets, and assigns it to `mutableStateOf`, even when only `frame`/`playing` changed and the card is identical.
    - **Fix:** Compare the step index and note first, or only call `settle()` from a flow that excludes frame/playback changes for steps without `moving`/`gesture` completion.
    - **Impact:** medium · **Effort:** S

11. **Evaluate `targets()` once per `TourView`** — `shared/kotlin/app/absentmotion/ui/tutorial/TutorialHost.kt:239` and `shared/kotlin/app/absentmotion/ui/tutorial/Tour.kt:99-105`
    - **Problem:** `TourView.of` calls `tour.targets()`; `tour.allowed()` then calls `step.targets(start, now)` again. Hints and the `pick` helper allocate additional lists, so a single settle evaluates the same step target lambdas two or three times.
    - **Fix:** Compute `val targets = step.targets(start, now)` once in `TourView.of` and derive `allowed` from it; pass the result to `hint` where possible.
    - **Impact:** low · **Effort:** XS

12. **Cache `GateMath.blocked` by frame and target set** — `shared/kotlin/app/absentmotion/ui/tutorial/TutorialHost.kt:344-350` and `shared/kotlin/app/absentmotion/ui/tutorial/Gate.kt:12-42`
    - **Problem:** Every `TourRunner` recomposition rebuilds the cut grid from all allowed and denied edges. Cost grows with the number of union targets and is repeated when any anchor moves, even if the blocked geometry is unchanged.
    - **Fix:** `remember(frame, allowed, denied) { GateMath.blocked(...) }`, or compute once when the step changes and recompute only on a real frame/target change.
    - **Impact:** medium · **Effort:** S

13. **Use one pointer gate instead of one node per blocked band** — `shared/kotlin/app/absentmotion/ui/tutorial/Gate.kt:60-75` and `shared/kotlin/app/absentmotion/ui/tutorial/TutorialHost.kt:359`
    - **Problem:** `GateMath.blocked` intentionally returns many rectangular bands, and `InputGate` composes and measures a `Box` plus `pointerInput` for each band. Step transitions rebuild and remeasure all of them.
    - **Fix:** Put a single full-screen `pointerInput` node in front of the editor; on each pointer down/move, test the position against the blocked bands (or the inverse holes) and consume only blocked events.
    - **Impact:** medium · **Effort:** M

14. **Guard only interactive roots during the tour** — `shared/kotlin/app/absentmotion/ui/tutorial/Tutorial.kt:162-192`
    - **Problem:** Over 100 `tutorialGuard()` call sites add a `GuardNode`. Every node runs `GateMath.shut` against the full blocked list on attach, global positioning and every `Tutorial.shut` change, then potentially invalidates semantics. Step changes touch all of them.
    - **Fix:** Add one guard per panel/dialog/root and let the root filter pointer events, or compute a single allowed/blocked map once and publish a lightweight Boolean per guard instead of the full list to every node.
    - **Impact:** medium · **Effort:** M

15. **Split target anchors or throttle anchor publishing** — `shared/kotlin/app/absentmotion/ui/tutorial/Tutorial.kt:50-54`
    - **Problem:** All target rectangles live in one `mutableStateMapOf<String, Rect>`. Any target moving during a panel slide, timeline scroll or playbar layout writes that map, invalidating every reader and re-running the spotlight/gate work.
    - **Fix:** Keep per-id states, or publish anchors through a snapshot flow coalesced by a frame/idle tick and only update the visible targets for the current step. Ignore sub-pixel changes (publish rounded bounds).
    - **Impact:** medium · **Effort:** M

16. **Resolve each target's bounds once per composition** — `shared/kotlin/app/absentmotion/ui/tutorial/TutorialHost.kt:344-347` and `shared/kotlin/app/absentmotion/ui/tutorial/Tutorial.kt:68`
    - **Problem:** `view.targets` and `view.allowed` commonly contain the same ids; `Tutorial.bounds` is called for both, and for regions it re-invokes the closure and filters the list each time. `denied` repeats the lookup again.
    - **Fix:** Build `val bounds = (targets + allowed + denied).distinct().associateWith(Tutorial::bounds)` once in `TourRunner` and map the results into marks/holes.
    - **Impact:** low · **Effort:** S

17. **Cache the spotlight dim path** — `shared/kotlin/app/absentmotion/ui/tutorial/TutorialHost.kt:424-431`
    - **Problem:** `drawBehind` constructs a new `Path`, adds a rounded rectangle per hole and then clips the scrim, on every draw. The infinite pulse invalidates the draw every frame, so this allocation and path build repeat at display rate.
    - **Fix:** Build the dim `Path` in `remember(holes, ox, oy, dim)` or `drawWithCache`, and only rebuild when the hole geometry or frame offset changes.
    - **Impact:** low · **Effort:** S

18. **Pause the pulse when there is nothing to point at** — `shared/kotlin/app/absentmotion/ui/tutorial/TutorialHost.kt:410-456`
    - **Problem:** `rememberInfiniteTransition` runs for the entire tour, driving `phase` and redrawing the scrim even when there are no marks, no tap target, the card is collapsed, or the app is in the background.
    - **Fix:** Start the transition only when `tap != null` or `marks.isNotEmpty()`, suspend it when `collapsed`, and tie it to the lifecycle. Keep the static scrim for steps without a pointer.
    - **Impact:** low · **Effort:** S

19. **Remember the overridden `Density` in `ScaledFonts`** — `shared/kotlin/app/absentmotion/ui/tutorial/TutorialHost.kt:394-398`
    - **Problem:** The provider constructs `Density(density.density, scale)` on every recomposition and reads `LocalConfiguration.current.fontScale`. Even if equality suppresses downstream work, the allocation and config read happen on each card change.
    - **Fix:** `val scaled = remember(density.density, scale) { Density(density.density, scale.coerceIn(0.85f, 2f)) }` and provide that value.
    - **Impact:** low · **Effort:** XS

20. **Publish `pointerHeld` only when the pressed state changes** — `shared/kotlin/app/absentmotion/ui/tutorial/Tutorial.kt:75-86`
    - **Problem:** The pointer loop evaluates `changes.any { it.pressed }` and assigns the global state on every pointer event, including every move while held. The assignment is constant most of the time but the event loop still allocates and wakes the tutorial snapshot.
    - **Fix:** Track the last value inside the pointer loop and assign only on transitions; optionally skip move events whose pressed bit matches the previous event.
    - **Impact:** low · **Effort:** XS

## Help pages and assets

21. **Never run language-pack preparation inside composition** — `android/src/main/kotlin/app/absentmotion/ui/home/HelpScreen.kt:63-67`
    - **Problem:** The `exists` lambda is created in `remember`, but its initializer calls `LanguagePacks.prepare` synchronously while the dialog is being composed on the main thread. A first-time non-English pack writes 281 files (1.28 MB) before the first help frame.
    - **Fix:** Move preparation to a `LaunchedEffect` or `produceState` on `Dispatchers.IO`, show the loading state already present in `DeskHelpReader`, and only construct the WebView/URL after preparation succeeds or falls back to English.
    - **Impact:** high · **Effort:** S

22. **Separate help pages from the effects catalog pack** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:115-119` and `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:17-40`
    - **Problem:** `EffectCatalog.read` calls `LanguagePacks.prepare`, but each language pack contains all 252 effect help pages plus the 29 core pages. On a fresh non-English install (or a pack-stamp change), engine startup extracts every help page even though the catalog only needs `effects/*.json` and `effects/i18n/<tag>.json`.
    - **Fix:** Emit separate `effects-<tag>.pack` and `help-<tag>.pack` files (or keep effects JSON in the APK and put only help in language packs). Call the effects preparation from `EffectCatalog.read` and help preparation from `HelpScreen`.
    - **Impact:** high · **Effort:** M

23. **Read the requested help page instead of extracting all 281 files** — `android/src/main/kotlin/app/absentmotion/ui/home/HelpScreen.kt:64` and `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:27-36`
    - **Problem:** Opening any help page extracts the whole pack to `filesDir`, including 252 effect pages the user may never visit. This is hundreds of `mkdirs`/`writeBytes`/`renameTo` calls and 1.28 MB of duplicated storage on first open, all before the page can render.
    - **Fix:** Make the pack a `ZipFile` (or indexed gzip) and expose `openEntry(language, path)`; `shouldInterceptRequest` can stream the requested HTML page directly from the pack. Cache only the extracted thumbnails/CSS that WebView needs repeatedly.
    - **Impact:** high · **Effort:** M-L

24. **Reuse a WebView between help opens** — `android/src/main/kotlin/app/absentmotion/ui/home/HelpScreen.kt:68-96`
    - **Problem:** Each help open creates a new `WebView` with a new themed `Configuration`, loads the URL, and the `DisposableEffect` destroys it on close. Every open pays Chromium initialisation and re-parses the CSS/HTML; no memory/disk cache survives.
    - **Fix:** Keep one activity-scoped WebView in a small pool, reset history and load the requested page on open, and hide rather than destroy it on close. If pooling is too invasive, preload a hidden WebView for `index.html` after the home screen is idle.
    - **Impact:** medium-high · **Effort:** M

25. **Cache path resolution in `shouldInterceptRequest`** — `android/src/main/kotlin/app/absentmotion/ui/home/HelpScreen.kt:126-134`
    - **Problem:** Every document, stylesheet and image request repeats `removePrefix`, two `substringBefore` calls, a `split('/')`, a set lookup and a `LanguagePacks.file` stat. A page with ten screenshots pays this per resource on the WebView request thread.
    - **Fix:** Normalise the URL once and memoise `path -> File?`/`WebResourceResponse` in a small `ConcurrentHashMap` for the lifetime of the help session. Prefer `WebViewAssetLoader` or direct in-memory assets for English/base files.
    - **Impact:** medium · **Effort:** S

26. **Stop probing APK assets with `open()` on the UI thread** — `android/src/main/kotlin/app/absentmotion/ui/home/HelpScreen.kt:63-67,77,95`
    - **Problem:** `exists` falls back to `context.assets.open(path).close()` to test whether an English page exists. That opens the asset on the main thread during URL construction and repeats for each missing localized page.
    - **Fix:** Build a `Set<String>` of available page paths once from the pack index (plus the English asset list) and test membership; no asset open needed during composition or loading.
    - **Impact:** low-medium · **Effort:** S

27. **Warm help before showing the dialog** — `android/src/main/kotlin/app/absentmotion/ui/home/HelpScreen.kt:84-96`
    - **Problem:** The WebView and its first page are created only after the dialog is composed, so the user sees an empty panel while Chromium starts and the asset is read. This is visible on every first open after process start.
    - **Fix:** Pre-create the WebView and load `index.html` + CSS during an idle period after the home screen appears, or display a skeleton/progress indicator and wait for `onPageCommitVisible` before revealing the dialog.
    - **Impact:** low-medium (perceived) · **Effort:** S

28. **Pause editor playback while a help page is open** — `shared/kotlin/app/absentmotion/ui/editor/panels/EffectsPanel.kt:281-283,313` and `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:385`
    - **Problem:** Help opens as a dialog over the editor, but `state.playing` and any effect preview continue to render behind it. Reading an effect page can keep the preview engine busy and drain battery for no visible benefit.
    - **Fix:** Before setting `help = true`/`helpPage`, save and clear the playing/preview state; restore it when the dialog closes. The same applies to `ThemeMaker` and settings help if a live preview is active.
    - **Impact:** medium · **Effort:** S

29. **Cache parsed help pages on desktop** — `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpPage.kt:258-261`
    - **Problem:** Every `page` or `system` change runs `fileFor(page).readText()` and the whole regex parser again. Back navigation, switching OS tabs and reopening the same effect page repeat the work; only the resulting `HelpBlock` list is retained for the current page.
    - **Fix:** Keep an LRU `Map<Triple<tag, page, system>, List<HelpBlock>>` (bounded to a few dozen pages) and reuse it until the language/tag or build changes. Stream the parse into the existing state so the cache is filled off the UI thread.
    - **Impact:** medium · **Effort:** S

30. **Hoist the whitespace regex in `helpBlocks`** — `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpPage.kt:121-123`
    - **Problem:** `Regex("\\s+")` is constructed inside `text()`, which runs for every text fragment between tags. A long effect page has hundreds of fragments, so the same pattern is compiled hundreds of times per parse.
    - **Fix:** Add `private val Whitespace = Regex("\\s+")` at file scope and call `Whitespace.replace(entities(t), " ")`.
    - **Impact:** low-medium · **Effort:** XS

31. **Hoist the comment-strip regex** — `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpPage.kt:142-143`
    - **Problem:** The DOT_MATCHES_ALL/IGNORE_CASE regex that removes comments and doctypes is compiled on every page parse, then scans the entire HTML. This happens on every navigation because there is no page cache.
    - **Fix:** Move it to a top-level `private val MarkupNoise = Regex(...)` and reuse it.
    - **Impact:** low · **Effort:** XS

32. **Resolve page and image files off the composition thread** — `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpPage.kt:243-247,273-275,301`
    - **Problem:** `fileFor(page)` runs during composition, and `imageFile(src)` runs inside each LazyColumn item, calling `isFile` and `canonicalFile`. Scrolling a screenshot-heavy page performs filesystem stats and path canonicalisation on the UI thread.
    - **Fix:** Resolve the page and all image paths once in the existing `produceState(Dispatchers.IO)` and pass a `File?`/map into item composition. Precompute the canonical asset root once; avoid per-item `canonicalFile`.
    - **Impact:** medium · **Effort:** S

33. **Downsample and cache help images** — `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpPage.kt:219-228`
    - **Problem:** `HelpPicture` reads the whole file with `readBytes()` and decodes it at the source resolution (720 px screenshots) on every item mount. There is no bitmap cache, so scrolling an image in and out of the LazyColumn re-reads and re-decodes it; displayed width is at most 560 dp.
    - **Fix:** Decode to the measured width with a subsampling/scale step, cache `ImageBitmap` in an LRU keyed by file path + size/mtime, and reuse it across pages. Keep the existing IO dispatcher.
    - **Impact:** high (memory/scroll) · **Effort:** M

34. **Give parsed help blocks stable keys** — `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpPage.kt:288-301`
    - **Problem:** `itemsIndexed(shown)` has only the positional key. Switching the OS tab reparses the page into a different block list, so Compose reuses slots by index and remounts pictures/paragraphs whose types or content changed, discarding decode state and causing extra work.
    - **Fix:** Use stable keys derived from block identity: heading id/text, picture src, row/paragraph text plus occurrence index. This lets Compose preserve unchanged image items when only the system-specific section changes.
    - **Impact:** medium · **Effort:** S

35. **Debounce help-window preference writes** — `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpWindow.kt:61-70`
    - **Problem:** `componentMoved` and `componentResized` fire continuously during a drag/resize, and each event performs four `Preferences.putInt` calls synchronously on the EDT. Dragging the help window can stutter while the preference store writes.
    - **Fix:** Keep the latest geometry in fields and persist it after 250-500 ms of inactivity or on window close, preferably on an IO dispatcher. Do not write on every component event.
    - **Impact:** medium · **Effort:** S
