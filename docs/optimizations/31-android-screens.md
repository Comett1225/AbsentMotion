# Android phone/tablet screens and navigation - optimization audit

Read-only inspection of the Android and shared phone UI: the navigation shell in `MainActivity`, home/tab composition, the tool-sheet screens, and the secondary phone screens and dialogs reachable from them. No source files were modified and nothing was built or run. Line numbers refer to the working tree at audit time. Thirty-five concrete findings follow.

Impact is the estimated user-visible payoff; effort is **S** (under half a day), **M** (1-2 days) or **L** (3+ days).

## Navigation shell

### 1. Bottom-bar drag switches pages while the finger is still down
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:1006-1023`

**Problem:** The long-press slide in `BottomBar` calls `go(next)` as soon as the pointer crosses a tab boundary (`slide()` lines 1007-1012). `go` is `onPage`, so crossing Projects -> Community -> Templates composes and disposes the target tab mid-gesture. `TemplatesTab` starts template/preset loads, `CommunityTab` starts its index/count work, and every crossed page change rebuilds the bar icons and haptic state. The user's finger is still down, so several full page compositions can run before release.

**Fix:** Keep a `previewPage` during the gesture and only tint/scale the target `BarItem`; call `go(next)` once in `finally` (or on pointer-up) with the final page. If immediate feedback is required, gate tab content on `!held` or debounce page composition by one frame.

**Impact:** high
**Effort:** M

### 2. Tab screens are not hosted in a `SaveableStateHolder`
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:293-295`; `shared/kotlin/app/absentmotion/ui/home/TemplatesTab.kt:90`; `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:214`

**Problem:** Tabs are switched by a plain `when (page)`, so every tab composable leaves composition on every switch. `rememberSaveable` state is not preserved without a `SaveableStateHolder`: the Templates sub-tab and its scroll reset to Templates, an open tool screen in `ToolsTab` is silently closed, and Community/Templates/Tools scroll positions are lost. Returning re-runs `TemplateStore.list`, tool availability checks and scroll-to-top work.

**Fix:** Wrap each page in a `rememberSaveableStateHolder()` keyed by `page`, or move tab state (sub-tab, list/grid state, active tool id) above the `when` and pass it down. Restore the scroll state per tab when it is re-entered.

**Impact:** medium
**Effort:** M

### 3. Home composition is discarded while the editor is open
**File:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:341-392`; `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:212-240`

**Problem:** The home screen is only composed in the `open == null` branch. Opening a project disposes `HomeScreen` with its project list, thumbnail LRU, tab state and drawer state; closing the editor recomposes everything, reruns `store.list`, re-decodes visible thumbnails and plays `enterFade` over the rebuilt tree (line 344). On a large library the round trip pays a full home startup again.

**Fix:** Keep the home destination composed under the editor (draw only the editor) or hoist the project summaries, thumbnail cache and tab state into an activity-scoped holder. If the tree must be disposed, wrap it in a `SaveableStateHolder` and skip the `enterFade` on a warm return.

**Impact:** medium
**Effort:** M

### 4. Opaque full-screen destinations are kept as overlays on a live home
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:345`; `android/src/main/kotlin/app/absentmotion/MainActivity.kt:374-377`

**Problem:** `SettingsPage` is composed by `Presence(settingsOpen)` above the still-composed home Column, and `TemplateEditor`, `ExportScreen` and `PresetShareScreen` are siblings of `HomeScreen`. All three paint an opaque background but the home list, drawer and tab content remain composed, measured and drawn underneath. Any home state change while settings/export is open invalidates both trees.

**Fix:** Model these destinations as replacements in the navigation state (compose home only when no destination is active), or at minimum skip composing/drawing the home subtree while an opaque destination is on top and restore it with a `SaveableStateHolder`.

**Impact:** medium
**Effort:** M

### 5. Global dialog and effect hosts are always composed and active
**File:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:393-421`; `shared/kotlin/app/absentmotion/ui/home/UserTools.kt:604-608`

**Problem:** `AddedEffectDialogs`, `MobileDataDialog`, `DeviceSendHost`, `ToolHost`, `deskSheet` and `TutorialHost` are mounted for every destination, including first-run onboarding and the editor. `ToolHost` starts a permanent `ToolEffects.haptics` collector, `TutorialHost` starts its request/snapshot collectors, and `AddedEffectDialogs` registers an effect picker and reads three importer states on every root recomposition. None of those hosts can do anything on most of those screens.

**Fix:** Mount `AddedEffectDialogs`/`ToolHost` only in the home and editor branches that can open them, mount `TutorialHost` only where `homeFree` or a tour can start, and gate the haptics collector on at least one installed user tool.

**Impact:** low
**Effort:** S

### 6. A full-screen swipe detector is added to every home touch
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:280,350-366`

**Problem:** `swipeOpens` attaches a `pointerInput` to the root home `Box` that runs `awaitFirstDown` and `awaitHorizontalTouchSlopOrCancellation` for every touch anywhere on the screen, including touches that start on the project list. Every gesture therefore goes through an extra arbiter before the Lazy list can claim it.

**Fix:** Restrict the detector to a narrow left-edge (`widthIn`/pointer region) strip, or let `ModalNavigationDrawer` handle gestures and use the custom detector only while a tutorial/one-handed mode is active. Re-key the `pointerInput` on the enabled flag so the gesture handler is removed when the drawer is disabled.

**Impact:** low
**Effort:** S

## Home and secondary phone screens

### 7. Import-dialog community artwork is decoded on the composition thread
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:657-667`

**Problem:** `CommunityCard` decodes the report thumbnail inside `remember(info)`: one `BitmapFactory.decodeByteArray` pass for bounds and a second sampled pass, both on the UI thread while the import dialog is being composed. A large community cover stalls the dialog's first frame exactly when the user is waiting for import feedback.

**Fix:** Move both passes into `produceState`/`LaunchedEffect` on `Dispatchers.IO`, show a placeholder until the bitmap arrives, and cache the decoded result by `info` identity in the dialog host so a recomposition does not repeat it.

**Impact:** high
**Effort:** S

### 8. `NewProjectSheet` marquee runs an endless frame loop per overflowing tile
**File:** `shared/kotlin/app/absentmotion/ui/home/NewProjectSheet.kt:577-605`

**Problem:** For every saved-size tile whose name overflows, `MarqueeText` starts a `LaunchedEffect` that loops `withFrameMillis` forever, writing `ms` on every display frame for the lifetime of the sheet. The loop is not tied to visibility, sheet presence or reduced-motion, and `overflow` is written from inside the custom measure pass (line 602), causing another layout/recomposition round.

**Fix:** Use a single sheet-level frame clock and only run it while the marquee is actually visible and the sheet is not animating; pause when the app is not resumed; set `overflow` through `onTextLayout`/`SideEffect`, not from measure. For short saved-size lists, remove the marquee entirely.

**Impact:** medium
**Effort:** S

### 9. `UpdateDialog` is mounted on every home frame and builds its notify ask eagerly
**File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateDialog.kt:64-83,108-122`; `android/src/main/kotlin/app/absentmotion/MainActivity.kt:463`

**Problem:** Once `settings.updatesAsked` is true, `UpdateDialog()` is called on every home composition even when `Updater.step == Idle` and `Updates.answer == null`. Before checking either, it calls `rememberUpdateNotifyAsk`, which reads preferences and registers a notification-permission launcher, and reads `Updater.step`/`Updates.answer` (keeping the host subscribed to update state).

**Fix:** Return immediately when there is no update prompt, then create the notify ask and permission launcher only inside the download path. Keep the idle host as a lightweight collector that gates the full dialog.

**Impact:** low
**Effort:** S

### 10. Update progress recomposes the whole update card
**File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateDialog.kt:125-137`

**Problem:** `UpdateFlowDialog` receives the whole `UpdateStep` and computes `fraction` in composition. Each progress callback produces a new `UpdateStep.Downloading(done, total)`, so the dialog title, body, `UpdateCard` surface, buttons and progress text are all rebuilt for every chunk.

**Fix:** Split the progress into a child that reads a `State<Long>`/`State<UpdateStep>` and passes lambdas to `LinearProgressIndicator`; keep the card chrome/buttons outside that scope so they recompose only on state transitions.

**Impact:** low
**Effort:** S

### 11. Crash details lay out up to 64 KB as one `Text`
**File:** `shared/kotlin/app/absentmotion/ui/home/CrashLogsUi.kt:133-159`

**Problem:** After `CrashLogs.text` returns a redacted report of up to `MaxDetail` (64 KB), `CrashDetails` renders the entire string as one monospace `Text` inside a `SelectionContainer`. Text layout and selection geometry scale with the full document, so opening a large native/ANR crash blocks the dialog for a noticeable time.

**Fix:** Split the report into fixed-size line chunks (for example 200 lines) and render them in a `LazyColumn` of selectable text, or show the first N lines with a "show full report" action that loads the rest.

**Impact:** medium
**Effort:** S

### 12. Crash-detail copy scrubs the full report on the UI thread
**File:** `shared/kotlin/app/absentmotion/ui/home/CrashLogsUi.kt:144-150`

**Problem:** The Copy button calls `scrubReport("$time\n$sentence\n\n$detail")` synchronously in the click handler. `scrubReport` runs path/home redaction regexes over the whole 64 KB detail before placing it on the clipboard.

**Fix:** Run the scrub on `Dispatchers.Default`, disable the button while it runs, then set the clipboard from the main thread. Better, cache the scrubbed text with the detail when the crash entry is opened.

**Impact:** low
**Effort:** S

### 13. Licences are re-read and re-parsed on every open
**File:** `shared/kotlin/app/absentmotion/ui/home/AboutScreen.kt:196-223,230-249`

**Problem:** `LicencesPage` reads `assets/licenses.txt` and runs `licenceParts` again each time the page is opened. `licenceParts` splits every line, reflows blocks with a per-line regex and allocates a `LicencePart` per 24 lines. The LazyColumn items also have no stable keys.

**Fix:** Cache the parsed parts keyed by the asset's size/last-modified (or a version constant) in an application-level holder, and give the LazyColumn `items(shown, key = { it.text.hashCode() to it.heading })` or an explicit part id.

**Impact:** low
**Effort:** S

### 14. Every project card animates its selection border even when nothing is selected
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:767,785-786,789`

**Problem:** `ProjectCard` always calls `animatedColor(...)` for the 2 dp border, and during selection also for the checkbox fill and border. Each call creates an `Animatable`/`animateColorAsState` frame callback per visible card, even though the usual state is a transparent border on every card.

**Fix:** Apply the animated border only while `selecting`/`selected` is true; use a plain `Am.Card` background and no border otherwise. Replace the two checkbox `animatedColor` calls with one pane-level selected tint.

**Impact:** low
**Effort:** S

### 15. Community item sheet subscribes to the entire effects list
**File:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:830-832`

**Problem:** `installed` is computed with `e().effects.collectAsState().value` inside `CommunityItemSheet`, then passed through `item.installedIn(...)`. Any effect-list revision (install, remove, relabel) recomposes the open sheet and re-scans the full catalog to answer a yes/no question. The `collectAsState` sits inside an `engine?.let`, so a changing engine also changes the composition structure.

**Fix:** Use a `derivedStateOf`/`select` over the effect ids relevant to this item, or compute `installed` once when the sheet opens and update it only from the install callback.

**Impact:** low
**Effort:** S

### 16. Community download-count polling ignores lifecycle and reruns on every visit
**File:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:370-378`

**Problem:** The `LaunchedEffect` starts a `while (true)` loop that immediately calls `client.downloadCounts()` and then sleeps for the TTL. The loop runs for as long as the composition exists (including background time), and because `counts` is local to `CommunityTab`, every return to the tab starts with an immediate network refresh instead of reusing the previous map.

**Fix:** Store counts in a session cache keyed by index revision and TTL, check freshness before the first request, and wrap the polling in `repeatOnLifecycle(Lifecycle.State.RESUMED)` so it stops in the background.

**Impact:** medium
**Effort:** S

### 17. QR link previews are fetched strictly sequentially
**File:** `shared/kotlin/app/absentmotion/ui/home/ProjectLinkDialog.kt:127-144`

**Problem:** After a QR picture containing several Alight links, the dialog loops over every candidate, fetches its link card and decodes its thumbnail one by one. There is no concurrency, progress or cancellation grouping: one slow candidate delays every row below it, and re-scanning the same image recreates the `qrLinks`-keyed map and repeats all lookups.

**Fix:** Fetch with bounded concurrency (for example a `Semaphore(2)` and `coroutineScope`), update each row as it arrives, cancel the group when the dialog closes, and keep completed previews in a cache keyed by link so a re-scan is a cache hit.

**Impact:** medium
**Effort:** S

### 18. Tablet sheets always inflate a fixed phone-sized frame
**File:** `shared/kotlin/app/absentmotion/ui/editor/WideEditor.kt:195-216`

**Problem:** On a portrait tablet, `PhoneScreen` wraps sheet content in a fixed `384 x 832` dp `requiredSize` and multiplies density by `fit` (which can exceed 1 on large tablets). A simple confirm or settings sheet therefore lays out a full phone-sized tree and rasterises it at the scaled size; `Density(density.density * fit, ...)` is also constructed anew on every composition of the frame, invalidating all descendants that read density.

**Fix:** Clamp `fit` to 1 and use the actual available size for simple sheets, or route non-phone-modal sheets through `AdaptiveWindow` instead of the phone frame. `remember(fit, density.density, fontScale)` the provided `Density`.

**Impact:** medium
**Effort:** S

## Tool screens

### 19. `ToolWork.running` makes every progress percent recompose the whole tool screen
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolKit.kt:79`; `shared/kotlin/app/absentmotion/ui/home/CompressScreen.kt:130`; `shared/kotlin/app/absentmotion/ui/home/GifScreen.kt:44-64`; `shared/kotlin/app/absentmotion/ui/home/MergeScreen.kt:67-84`

**Problem:** `ToolWork.running` is a plain getter over `step`. Tool screens read it in their body (for `CompressScreen` line 130, `GifScreen` line 44, `MergeScreen` line 67 and many guards), so every integer percent update recomposes the whole screen: choice rows, pick cards, hint strings and plan derivations, not just the progress bar. A long encode causes 100 full-screen recompositions.

**Fix:** Derive a `running` boolean with `derivedStateOf { step is ToolStep.Running }` and expose progress as a separate `State<Int>` consumed only by the bar/indicator. Keep `step` reads inside the bar and result sections.

**Impact:** high
**Effort:** M

### 20. Downloader install progress in `ToolsTab` recomposes the whole tools list
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:213-251`

**Problem:** `engine` is local state read at the top of `ToolsTab` and captured by `cardFor`, so every install percent sets `engine = Engine.Getting(percent)` and recomposes all tool cards, the AddedTools section and the footer. The engine progress is only relevant to the downloader card.

**Fix:** Keep the downloader engine state in a small holder read by the downloader `ToolCard`/`DownloaderScreen`; pass a `State<Engine>` or progress lambda instead of a top-level value. Recompute `missing` only in that branch.

**Impact:** medium
**Effort:** S

### 21. The global install coroutine retains the screen Activity
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:151-153,233-251`

**Problem:** `installScope` is a process-wide `CoroutineScope` and `getDownloader` passes `context` from `LocalContext.current` into `downloader.install(context)`. If the user leaves the Tools tab while the engine downloads, the global job keeps the Activity (and its view tree) reachable for the rest of the download. `installPercent` is also global state, so the next ToolsTab starts from another screen's install.

**Fix:** Use `context.applicationContext` for the install, or bind the job to the screen's `rememberCoroutineScope` and move install state into an application-level downloader model exposed as a `StateFlow`.

**Impact:** medium
**Effort:** S

### 22. `ToolGrid` measures every tool card twice on tablets
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:357-366`

**Problem:** `ToolGrid` builds each row with `Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min))`; the intrinsic pass measures every `ToolCard` (icon, title, about text, download text) to compute the row height, then the real pass measures all of them again. This runs on tablets and desktop, where `ToolGrid` is selected.

**Fix:** Give the grid fixed row heights (cards already have `heightIn(min = 104.dp)`), or use `LazyVerticalGrid` with equal-height items. If intrinsic sizing is needed, measure text separately once and cache its height.

**Impact:** medium
**Effort:** S

### 23. The tools list stays composed and measured under the open tool dialog
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:267-307`

**Problem:** `ToolsTab` always composes its `Column` (tool cards, AddedToolsSection, footer, spacers) and then opens the selected tool as a full-screen `Dialog` through the `when (open)` after it. While a tool screen is open, the list is still composed, measured and drawn behind an opaque window.

**Fix:** When `open != 0`, skip the list subtree (or replace it with the tool content in the same destination) and preserve scroll state with a `SaveableStateHolder` for the return.

**Impact:** low
**Effort:** S

### 24. Opening a tool clears the compressed temp directory twice
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolKit.kt:159`; `CompressScreen.kt:131`

**Problem:** `rememberToolWork()` runs `clearCompressed(context)` in a `LaunchedEffect`, and `CompressScreen` runs the same cleanup again in its own `LaunchedEffect(Unit)`. Opening Compress therefore enumerates and deletes the temp directory twice; every other tool screen also performs the shared cleanup even if it never used compressed output.

**Fix:** Keep one cleanup, preferably in a process-level "on first tool open" guard or in the export service; remove the duplicate from `CompressScreen`. Optionally clear only files older than the current session.

**Impact:** low
**Effort:** S

### 25. GIF size estimation re-decodes sample frames for every option change
**File:** `shared/kotlin/app/absentmotion/ui/home/GifScreen.kt:42-51`

**Problem:** `measured` is reset and `gifSizeEstimate` runs after a 450 ms delay whenever `job` changes. Changing size, frame rate, loop or range creates a new `GifJob`, opens a new `FrameReader` and decodes the sampled frames again on IO. Scrubbing several quality options therefore repeatedly decodes the same source.

**Fix:** Cache the sampled YUV/RGBA frames per `(uri, range)` for the sheet session and only re-encode/re-estimate when size/fps/loop changes; keep the previous estimate visible while the new one computes.

**Impact:** medium
**Effort:** S

### 26. Trim handles decode a 640 px exact still on every pause in the drag
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolRange.kt:82-89`

**Problem:** `shownAt` changes with every handle movement, and `produceState(shownAt)` cancels/restarts for each value. After the 120 ms delay it opens a `MediaMetadataRetriever` and decodes an exact 640 px frame. A slow drag or repeated small adjustments produces a stream of decoder opens/closes and 640 px allocations; the same timestamp can be decoded several times.

**Fix:** Quantise the preview timestamp to a frame/100 ms bucket, keep the last decoded bitmap while a new one loads, and decode only when the gesture ends (or when the user pauses beyond a longer threshold). Reuse one grabber for the duration of the sheet.

**Impact:** medium
**Effort:** S

### 27. Trim range is owned by the screen, so every drag sample recomposes the whole trim sheet
**File:** `shared/kotlin/app/absentmotion/ui/home/TrimScreen.kt:39-55`; `shared/kotlin/app/absentmotion/ui/home/ToolRange.kt:91-98,130-134`

**Problem:** `RangePicker` calls `onRange` on every pointer move, and `TrimScreen` stores it in `range`, which is read by `planTrim` (`remember(range, cuts, fast)`), the hint, `ToolBar` and the chooser. Dragging a handle therefore re-plans the trim and recomposes the whole sheet at touch-move frequency, although only the picker canvas and the time label need live updates.

**Fix:** Keep a live range inside `RangePicker` (or pass a `MutableState` read only by the canvas/labels) and commit the value to `TrimScreen` on drag end or after a short debounce. Plan the trim from the committed range.

**Impact:** medium
**Effort:** M

### 28. Fast-trim availability waits for a full sample scan
**File:** `shared/kotlin/app/absentmotion/ui/home/TrimScreen.kt:40-48`; `shared/kotlin/app/absentmotion/tools/MediaTools.kt:166-187`

**Problem:** `keyframeTimes` selects the video track and advances through every sample with `MediaExtractor.advance()` to collect sync flags. Start is disabled (`waiting = fast && cuts == null`) until the entire file has been walked, so opening a long video in Trim shows "finding cuts" and a disabled button for seconds before the user can act.

**Fix:** For fast trim, collect keyframes lazily from the current range (seek near the start and scan forward), cap the scan per range, or enable exact trim immediately and switch to fast trim when the keyframe list arrives. Run the scan at lower priority and keep it cancellable.

**Impact:** medium
**Effort:** M

### 29. Result previews decode up to 2048 px regardless of their display size
**File:** `shared/kotlin/app/absentmotion/ui/export/ExportPreview.kt:102,122-138`; `shared/kotlin/app/absentmotion/ui/home/CompressScreen.kt:234-238`

**Problem:** `ExportMediaPreview`'s `StillImage` samples with `previewSample` against `MaxSide = 2048`, and the GIF path decodes the full animated drawable at the same limit, even though the tool-sheet result box is only 260-320 dp tall (about 960 px at 3x). The `large` argument only affects the surrounding layout, not decode size.

**Fix:** Pass the target preview side (from the box size and density, or `large` -> screen size) into `StillImage`/`GifPreview`, insist on a bounded `inSampleSize`/decoder target, and use a still for animated GIFs until the user taps to play.

**Impact:** medium
**Effort:** S

### 30. Phone send screen lists every project and thumbnail in a non-lazy column
**File:** `shared/kotlin/app/absentmotion/ui/home/DeviceSend.kt:801-804,814`

**Problem:** On phones `SendScreen` builds `list` as a `for (info in projects) SendRow(...)` inside the `ToolSheet` content column. Every project is composed, every `SendRow` decodes its thumbnail (`rememberFileBitmap`), and every title/size is laid out, even though only a screenful is visible. With a large library this is a large one-shot composition and bitmap allocation before the sheet appears.

**Fix:** Use a `LazyColumn` with `key = { it.id }` and a bounded height, and serve rows from the shared thumbnail cache at display size. Reuse the same lazy list for the desktop side panel.

**Impact:** high
**Effort:** M

### 31. Merge clip list is composed in full, thumbnails included
**File:** `shared/kotlin/app/absentmotion/ui/home/MergeScreen.kt:91-98`

**Problem:** `clips.forEachIndexed { ClipRow(...) }` composes every clip row eagerly in the `ToolSheet` scroll column. Each `ClipRow` calls `slotPicture` for its 56 dp thumbnail. A merge of many clips composes and decodes all rows before the user can reorder anything.

**Fix:** Move the clip list to a `LazyColumn` keyed by clip identity, with reorder handles retained; keep `slotPicture` results in a small LRU so moving a clip does not re-decode.

**Impact:** medium
**Effort:** S

### 32. Enhance screen probes every model's installation during composition
**File:** `shared/kotlin/app/absentmotion/ui/home/EnhanceImageScreen.kt:74`

**Problem:** `missing = options.models.filterNot { it.installed(context) }.sumOf { it.bytes }` runs on every recomposition, including each option chip and each estimate update. `installed` performs a filesystem check per model, so changing options or the source triggers repeated disk probes on the UI thread.

**Fix:** Compute installed states in a `produceState` keyed by `options`, refresh after a download, and keep the result in a small model-state cache shared with the AI settings screen.

**Impact:** low
**Effort:** S

### 33. User tool page reads settings from disk during composition
**File:** `shared/kotlin/app/absentmotion/ui/home/UserTools.kt:294-310`

**Problem:** `ToolPage` initializes `values` with `remember(tool) { mutableStateMapOf<String, Any?>().apply { putAll(ToolSettings.values(context, tool)) } }`. `ToolSettings.values` reads the tool's settings store while the page is being composed, so opening a user tool blocks the first frame on storage I/O.

**Fix:** Load the settings in a `produceState(emptyMap())` on `Dispatchers.IO`, show the tool page with defaults/placeholder fields, and merge the loaded values when ready.

**Impact:** low
**Effort:** S

### 34. Every tool screen is a separate full-screen dialog window
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:428-479`

**Problem:** `ToolSheet` always creates a new `Dialog` with `sheetDialogProperties()` and applies `InstantSheet()`/`DialogStatusBarIcons` for the new window. Opening, closing and switching tool screens therefore creates/destroys a window (and its composition) each time, while the home screen is also alive. On phones the dialog is full-screen and the window transition is unnecessary for what is effectively an in-app destination.

**Fix:** Make tool screens ordinary destinations in the home navigation state (with a shared surface/back handling), or keep one reusable dialog host and switch only its content. Reserve the separate window for the cases that truly need to float above the editor.

**Impact:** medium
**Effort:** M

## Import flow

### 35. Shared-file intake classifies every URI serially in two passes
**File:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:541-563`

**Problem:** `importShared` first maps every URI through `readAddedEffectUri` in one `withContext(IO)`, partitions the results, then maps the remaining URIs through `readSharedMedia` in a second serial pass. Each step performs ContentResolver queries (display name/MIME/size), so sharing 20-50 photos or clips runs dozens of binder round-trips before the shared-media dialog or import begins.

**Fix:** Classify each URI once and run the work with bounded parallelism (a `Semaphore(4)`/`coroutineScope`), using the MIME type to skip the effect sniff for obvious images/videos. Publish results as they arrive so the dialog can open after the first files instead of waiting for all of them.

**Impact:** medium
**Effort:** S
