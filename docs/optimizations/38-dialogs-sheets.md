# Dialogs, Bottom Sheets and Modal State — Performance Audit

Read-only audit of the shared and platform dialog/sheet surfaces (`shared/kotlin`, `android/src/main/kotlin`, and the desktop stand-ins). No source was changed and no build or test was run. Effort: S = a focused local change, M = a small refactor across a composable and its call sites, L = a new host/state layer.

---

## 1. Stop nesting a second modal host inside desktop editor sheets

**File:** `shared/kotlin/app/absentmotion/ui/editor/VoiceSheet.kt:104` (also `WideEditor.kt:190-192`, `DeskChrome.kt:147-160`)

**Problem:** Editor sheets already open a full-screen `Dialog` (`VoiceSheet.kt:104`, and the same pattern in `StretchSheet.kt:64`, `RecordSheet.kt:157`, `LoopSheet.kt:85`, `MotionSheets.kt:263`, `BeatLinkSheet.kt:98`). On desktop, `PhoneScreen(sheet = true)` sees `deskLayout && LocalDeskEditor.current` and wraps that content in `DeskSheetHost`, which paints another full-screen scrim, adds `padding(24.dp)`, creates `adaptiveWindowSize`, increments `DeskModals.open`, and starts its own `animateFloatAsState` fade. The sheet therefore has two modal surfaces and two scrims, and the inner one participates in the desktop modal counter.

**Fix:** Make the host exclusive. Either add a `hosted`/`scrim = false` path to `PhoneScreen`/`DeskSheetHost` when already inside a `Dialog`, or make desktop editor sheets call `DeskSheetHost` directly and skip the outer `Dialog`. Keep one scrim owner per sheet.

**Impact:** High on desktop: removes one full-screen composition, scrim draw, inset-padding layer and global modal-fade target for every editor sheet.

**Effort:** M.

---

## 2. Render exactly one dialog from `AddedEffectDialogs`

**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/AddedEffectDialogs.kt:488` (removal branch at `:539`)

**Problem:** The preview/loading/error branch (`488-538`) and the `importer.removing?.let` branch (`539-553`) are independent. If removal is requested while previews are present, or a project prompt/loading transition overlaps, two `AlertDialog`s are composed at once. Each is a separate full-screen window/scrim with its own back handling and composition of the effect list.

**Fix:** Derive a single sealed dialog state with a priority order (remove > prompt > preview > loading > error), render one `AlertDialog`, and clear conflicting importer state in the transitions.

**Impact:** Medium: prevents stacked dialog windows, duplicate list composition and ambiguous back behaviour during pack import/removal.

**Effort:** M.

---

## 3. Do not open a second `SquareDialog` over version history

**File:** `shared/kotlin/app/absentmotion/ui/home/ProjectSafetyUi.kt:226`

**Problem:** `VersionHistory` composes its main `SquareDialog` at `173-225`; selecting delete or restore then composes another `SquareDialog` at `226-239` or `232-239`. On desktop this creates nested `DeskDialog`s, each with its own full-screen scrim and fade and each reading `DeskModals.open`; on Android it creates two `Dialog` windows. The main history list and its thumbnail producers remain composed underneath the confirmation.

**Fix:** Keep one dialog and switch its content to the confirmation state, or use a shared modal host keyed by a single state. Compose the history list only in the list state.

**Impact:** Medium-high: removes one full-screen scrim/window and keeps the version list from staying composed under the confirmation.

**Effort:** M.

---

## 4. Keep the caption colour picker inside the captions dialog

**File:** `shared/kotlin/app/absentmotion/ui/editor/CaptionsSheet.kt:296`

**Problem:** `state.fullColor?.let { Dialog(...) { PhoneScreen { FullColorPicker(...) } } }` opens a second `Dialog` while the captions `Dialog` at `244` remains composed. Both windows stay live, both receive recompositions from the shared editor state, and the picker can be dismissed independently of the sheet.

**Fix:** Host the picker in the existing sheet via a `Swap`/overlay state (the way `StretchSheet.kt:111` hosts its keypad), or use one dialog state machine with a colour page.

**Impact:** Medium: one less full-screen window/scrim and no duplicate `FullColorPicker` composition while editing captions.

**Effort:** M.

---

## 5. Make AI help a section of the AI setup dialog, not a second window

**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/AiBrowser.kt:574`

**Problem:** `AiSmoothDialog` keeps its setup `AlertDialog` (`515-573`) composed and, when `help` is true, composes a second `AlertDialog` (`574-578`). This creates two dialog windows/focus owners, both reading `tools` state; the underlying setup is still measured and drawn while help is open.

**Fix:** Render the help text as an inline expandable block inside the existing dialog, or switch the dialog content between setup and help with one state.

**Impact:** Medium: one less dialog window and full content composition; simpler back/focus behaviour.

**Effort:** S.

---

## 6. Do not persist transient version-history confirmations

**File:** `shared/kotlin/app/absentmotion/ui/home/ProjectSafetyUi.kt:168`

**Problem:** `chosenTime` and `deleting` use `rememberSaveable` (`168-169`). After a configuration change or process restore, `items` starts as `null` while those flags restore, so a delete/restore confirmation can appear immediately over an empty/loading history. That composes a second `SquareDialog` during the first history load.

**Fix:** Use `remember` for these transient dialog flags, or restore only a stable version time and suppress the confirmation until `items != null`; reset when the list reloads.

**Impact:** Medium: avoids a surprising stacked modal and extra composition on rotation/restore.

**Effort:** S.

---

## 7. Pass the updated dismiss callback to `SquareDialog`'s `Dialog`

**File:** `shared/kotlin/app/absentmotion/ui/home/ProjectSafetyUi.kt:253`

**Problem:** `val dismiss by rememberUpdatedState(onDismiss)` is created at `253`, and the scrim pointer handler uses `dismiss()` at `255`, but the `Dialog` at `254` is given the original `onDismiss`. After the parent recomposes with a new callback, tapping outside/back invokes the stale lambda while tapping the scrim invokes the new one.

**Fix:** Use `Dialog({ dismiss() }, ...)` and the same updated callback for both dismiss paths.

**Impact:** Medium: fixes stale modal-state transitions that keep a dialog alive or close the wrong layer after recomposition.

**Effort:** S.

---

## 8. Avoid a global per-frame modal fade read in desktop chrome

**File:** `shared/kotlin/app/absentmotion/ui/home/DeskKit.kt:98` (readers at `DeskTitleBar.kt:260`, `DeskApp.kt:651`)

**Problem:** Every `DeskModal` animates `fade` and writes `DeskModals.fade` in a `SideEffect` on every frame (`98-99`). `DeskTitleBar` and `DeskApp` read that global float in composition to paint the title-bar scrim, so every frame of every modal open/close recomposes the title bar and app chrome. Nested modals also write the same global value, so their fades race.

**Fix:** Keep the fade local to the modal and draw the title-bar scrim from a draw lambda/overlay, or centralize one modal host that owns the single fade writer. Use the modal count for layout gating, not a global animated float read during composition.

**Impact:** Medium: removes per-frame chrome recompositions during modal transitions, especially when a second modal opens over the first.

**Effort:** M.

---

## 9. Pause playback when an editor sheet or dialog opens

**File:** `shared/kotlin/app/absentmotion/ui/editor/EditorScreen.kt:110` (also `LayerTools.kt:167-170`, `MotionSheets.kt:203,221`)

**Problem:** Opening `CaptionsSheet`, `RecordSheet`, `LoopSheet`, `BeatLinkSheet`, `StretchSheet`, or `AnimationSheet`/`TransitionSheet` does not generally stop `state.playing`. Captions stops playback only in `pick()`; Record stops it only when the record button is pressed. The preview/audio loop therefore keeps decoding and rendering under a modal that covers it, competing with sheet work and wasting GPU/CPU.

**Fix:** Add one `openEditorSheet`/sheet-host helper that saves and clears `state.playing` on open and restores it on close (or leaves it paused), and use it for every sheet entry point.

**Impact:** High on playback-heavy projects: removes hidden decode/render/audio work while modal UI is open and reduces heat/battery.

**Effort:** S.

---

## 10. Pick one scrim for wide dialogs, not `Dialog` plus `AdaptiveWindow`

**File:** `shared/kotlin/app/absentmotion/ui/home/ReportSheet.kt:168` (also `ProjectSafetyUi.kt:443`, `HomeScreen.kt:607`, `UpdateDialog.kt:183`, `UpdateCheck.kt:271`, `TutorialHost.kt:590`)

**Problem:** The wide branch wraps an `AdaptiveWindow` inside a `Dialog`. `AdaptiveWindow` itself paints a full-screen `Color.Black.copy(alpha = 0.6f)` and `systemBarsPadding` (`Adaptive.kt:73-75`), while the host `Dialog` already owns the modal window and dim on Android. Tablets/desktop therefore paint a second full-screen scrim and an extra `BoxWithConstraints` layer for every wide dialog.

**Fix:** Give `AdaptiveWindow` a `dim`/`scrim` parameter and pass it as false when the host `Dialog` provides dim, or disable the host dim and keep exactly one explicit scrim. Choose one policy per platform.

**Impact:** Medium: removes full-screen overdraw and an extra layout layer on wide dialogs; lower GPU/battery cost.

**Effort:** S.

---

## 11. Apply dialog status-bar appearance once per value change

**File:** `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:455` (called from `ToolSheet.kt:435`)

**Problem:** `DialogStatusBarIcons` runs a `SideEffect` that casts `view.parent` to `DialogWindowProvider` and writes `isAppearanceLightStatusBars` and `isAppearanceLightNavigationBars` after every successful recomposition of the sheet body. ToolSheet content recomposes on download progress, typing and list updates; About/Crash/Language dialogs do the same, so window inset-controller calls repeat unnecessarily.

**Fix:** Use `LaunchedEffect(darkIcons)` or compare against the last applied value, and restore the previous appearance in `DisposableEffect` on dispose.

**Impact:** Medium: removes two window/inset-controller calls per recomposition in active sheets and progress dialogs.

**Effort:** S.

---

## 12. Cache the shared `DialogProperties` object

**File:** `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:464` (desktop at `pc/src/standins/kotlin/app/absentmotion/platform/DesktopPlatform.kt:376`)

**Problem:** `sheetDialogProperties()` is a plain function called from composition by roughly thirty sheet/dialog call sites. Every call allocates a fresh `DialogProperties` and hands a new instance to `Dialog` on every recomposition of the sheet root, preventing stable property identity and forcing the Dialog parameter-update path.

**Fix:** Create one top-level `val SheetDialogProperties = DialogProperties(...)` per platform and return it, or `remember` it at call sites. The settings never vary per sheet, so there is no reason to allocate.

**Impact:** Low-medium: removes allocations and repeated Dialog property updates across all bottom sheets.

**Effort:** S.

---

## 13. Gate the motion-sheet preview clock to visible, focused content

**File:** `shared/kotlin/app/absentmotion/ui/editor/MotionSheets.kt:322`

**Problem:** `rememberClock()` starts a two-second `rememberInfiniteTransition` for the entire lifetime of `TransitionSheet`/`AnimationSheet` (`322-324`). Every visible `Tile` Canvas reads `clock.value` inside its draw lambda (`249-254`, `443-468`), so all transition/animation previews redraw at display refresh rate even when the window is not focused, the sheet is covered by a help dialog, or the tiles are scrolled out of view.

**Fix:** Gate the clock on lifecycle/window focus and sheet visibility, and/or drive it with `withInfiniteAnimationFrameNanos` at 30 fps while visible. Prefer animating only the selected/hovered tile, and stop the transition when no preview is visible.

**Impact:** Medium-high: cuts per-frame Canvas work for every visible tile; lower GPU/battery use while the sheet is open.

**Effort:** M.

---

## 14. Analyse all beat bands in one PCM pass

**File:** `shared/kotlin/app/absentmotion/ui/editor/BeatLinkSheet.kt:88`

**Problem:** `LaunchedEffect(audio.node, band)` creates a new `PcmDecoder`, decodes the clip range and runs `analyzeBeats` for the selected band whenever the user taps Bass/Mid/High. Switching between four bands decodes the same audio up to four times, and long clips make each switch take seconds.

**Fix:** Decode the requested range once, compute all band analyses/counts in the same pass (or cache decoded PCM/peaks by URI), store per-band results in `remember(audio.id)` and only cancel when the source or range changes.

**Impact:** High for long clips: up to 4× less decode/FFT work and near-instant band switching.

**Effort:** M.

---

## 15. Reuse the TextToSpeech engine across `VoiceSheet` opens

**File:** `shared/kotlin/app/absentmotion/ui/editor/VoiceSheet.kt:67`

**Problem:** Each opening constructs `Speech(context)` (`67-68`) and starts `speech.voices()` (`69`) to enumerate the engine's voices; `DisposableEffect` shuts the engine down on close (`68`). Reopening the sheet pays TextToSpeech service initialization, voice discovery and list grouping again.

**Fix:** Keep an app-scoped lazy `Speech`/voice-list cache (invalidated by engine or locale changes) and reuse it between sheet openings; shut it down only when the app leaves the foreground or exits.

**Impact:** Medium: faster voice sheet opens and fewer TTS service binds/enumerations on repeated use.

**Effort:** M.

---

## 16. Isolate the stretch percentage from the sheet root

**File:** `shared/kotlin/app/absentmotion/ui/editor/StretchSheet.kt:58`

**Problem:** `percent` is read directly in the root Column (`80`, `87`, `103-109`). The slider calls `set(value)` on every pointer sample (`87`), so each sample recomposes the whole sheet: title, selected-layer plural string, note, both action buttons, the `Swap` host and any open keypad.

**Fix:** Extract a `PercentControl` that owns the slider/label state and only lifts the committed value (or a `State<Int>`) on change; keep the action row and notes outside its recomposition scope. Optionally throttle to integer percentage changes.

**Impact:** Medium: slider drags invalidate one control subtree instead of the whole dialog; smoother on low-end devices.

**Effort:** M.

---

## 17. Stop checking caption model files during composition and phase changes

**File:** `shared/kotlin/app/absentmotion/ui/editor/CaptionsSheet.kt:165`

**Problem:** `installed = remember(phase) { listOf(false, true).map { CaptionModel.installed(context, it) } }` performs two file-length checks on the UI thread and reruns for every phase transition (Choose → Confirm → Work → Choose). The result is only needed on the setup page.

**Fix:** Compute it once per sheet in `produceState`/`LaunchedEffect` on `Dispatchers.IO`, keyed by a model revision, and reuse it in `SetupScreen`. Do not recompute during Work/Download.

**Impact:** Medium: removes main-thread file stats from caption sheet open and phase changes.

**Effort:** S.

---

## 18. Conflate caption recognition progress instead of launching per callback

**File:** `shared/kotlin/app/absentmotion/ui/editor/CaptionsSheet.kt:205`

**Problem:** The recognition progress callback does `scope.launch { if (phase == Work && job?.isActive) { progress = fraction; status = text } }` for every callback (`205-207`). Recognition can emit many updates per second, creating a coroutine and two state writes per update while the decoder is working; this competes with recognition and produces progress recomposition storms.

**Fix:** Funnel callbacks into a conflated `MutableStateFlow`/channel or a single long-lived collector that samples/throttles to whole percentages or ~10 Hz. Keep the status string on a slower cadence.

**Impact:** Medium: fewer coroutine objects and recompositions during caption generation; smoother progress and less CPU contention.

**Effort:** S.

---

## 19. Tick the recording clock once per displayed second

**File:** `shared/kotlin/app/absentmotion/ui/editor/RecordSheet.kt:147`

**Problem:** `LaunchedEffect(live)` updates `elapsed` every 100 ms (`150-152`) and `duration(elapsed)` only displays whole seconds (`AudioTab.kt:364-366`). Each tick recomposes the full sheet content, including the timer, meter lambdas and action buttons, ten times per second for no visible change.

**Fix:** Update elapsed at the next second boundary (or every 500 ms and derive the displayed second), and keep the level meter on its own peak state/draw path. Read elapsed only in the timer text leaf.

**Impact:** Medium: 10× fewer sheet recompositions and state writes while recording; less battery.

**Effort:** S.

---

## 20. Only animate marquee text while its offset actually changes

**File:** `shared/kotlin/app/absentmotion/ui/home/NewProjectSheet.kt:582`

**Problem:** When a saved-size name overflows, `MarqueeText` starts a `withFrameMillis` loop that writes `ms` every frame forever (`582-585`). `Marquee.frame` returns a constant offset during the 1 s wait, 800 ms hold and fade phases, yet the state write and `graphicsLayer` redraw continue at display rate. Every overflowing `SavedTile` owns such a loop, including pages retained by the pager.

**Fix:** Drive the marquee with a phase-aware `Animatable`/`withInfiniteAnimationFrameNanos` that only updates when translation or alpha changes, stop during idle phases, and gate the loop on `LocalPresence`/page visibility. Prefer one shared ticker for all marquee labels.

**Impact:** Medium: removes continuous text redraws while the New Project sheet is open; lower GPU/battery use.

**Effort:** M.

---

## 21. Derive the New Project pager page count directly

**File:** `shared/kotlin/app/absentmotion/ui/home/NewProjectSheet.kt:364`

**Problem:** `savedPages` starts empty, the pager is created with `1 + savedPages.size` (`365`), and `chunks` is measured later and written into `savedPages` from a `SideEffect` (`374`). The pager composes once with one page then changes to N pages, forcing a second measure/composition and a page-count update immediately after opening or resizing.

**Fix:** Compute `chunks = savedPagesFor(settings.savedSizes, maxWidth)` directly in the `BoxWithConstraints` scope and create `rememberPagerState(pageCount = { 1 + chunks.size })` keyed on the chunks. Remove the `SideEffect` state write.

**Impact:** Medium: eliminates one extra composition/layout and the initial pager page-count jump.

**Effort:** S.

---

## 22. Build report details off the composition thread

**File:** `shared/kotlin/app/absentmotion/ui/home/ReportSheet.kt:164`

**Problem:** `remember(summary) { reportDetails(context, summary, live) }` calls `CrashLogs.snapshot()` synchronously during composition. `snapshot()` reads `ActivityManager.MemoryInfo`, `StatFs`, preferences, media-reader state, project summary and breadcrumb history; the report dialog cannot appear until that work completes and it runs on the main thread.

**Fix:** Move `reportDetails` into `produceState`/`LaunchedEffect` on `Dispatchers.IO`; show the dialog immediately with a preparing state, then enable copy/links when details arrive. Capture the version/summary shell separately.

**Impact:** High: removes diagnostics I/O and project traversal from the dialog's first frame; avoids ANR risk on large scenes.

**Effort:** S.

---

## 23. Cache media metadata by media identity

**File:** `shared/kotlin/app/absentmotion/ui/editor/MediaInfoDialog.kt:42`

**Problem:** Every open constructs a `MediaExtractor`, opens the URI, reads all tracks and formats, then builds the rows inside `produceState` (`42-65`). The same media info is commonly reopened from `LayerMenu` and after a replace; each open repeats extractor setup and metadata IO, and the dialog first renders the duplicate two-row placeholder before the result arrives.

**Fix:** Add a process-level cache keyed by `record.uri`, size and duration (or file stamp); return cached rows immediately and recompute only on a miss. Show a small loading placeholder instead of duplicate name/dimension rows.

**Impact:** Medium: repeat opens become instant and stop reopening the demuxer for unchanged media.

**Effort:** S.

---

## 24. Hoist AI Remove model and missing-byte checks out of composition

**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/RemoveDialog.kt:133`

**Problem:** `missing` is recomputed on every composition from `quality.model.installed(context)` and `BackgroundRemoval.missingBytes(context)` (`133-135`). `tools.removal` changes on every tap/stroke, so selecting subjects repeatedly performs file-length checks and directory stats on the UI thread even though the model state has not changed.

**Fix:** Compute `missing` in `produceState`/`LaunchedEffect` keyed by `quality` and a model revision; store the result in a `State<Long>` used by the button label/enabled and invalidate after a download.

**Impact:** Medium: removes disk stats from the tap path and makes selection interaction smoother.

**Effort:** S.

---

## 25. Cache the enhance model-install sum

**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/AiBrowser.kt:402`

**Problem:** `options.models.filterNot { it.installed(context) }.sumOf { it.bytes }` checks each model file on the UI thread during every recomposition of `AiEnhanceDialog`. Changing mode, cartoon/realistic, max quality, grain or help toggles causes repeated file length checks and list allocations.

**Fix:** Compute the missing set in `produceState` keyed by `options.models` and a model revision, or cache installed state in `AiModel`; invalidate after downloads.

**Impact:** Medium: removes repeated model-file checks from option switching and help toggles.

**Effort:** S.

---

## 26. Compute the noise-model check once per dialog opening

**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/AiBrowser.kt:312`

**Problem:** `AiModel.Noise.installed(context)` runs in the `AiNoiseDialog` composition before the `AlertDialog`. Every source/amount change recomposes the dialog and repeats the file check, even though the model cannot change while the dialog is open.

**Fix:** Compute it once in `LaunchedEffect`/`produceState` keyed by a model revision, cache the `missing` value, and reuse it for the download label and confirm button.

**Impact:** Low-medium: removes a main-thread file stat from every noise-dialog interaction.

**Effort:** S.

---

## 27. Do not check the smooth model per option tap

**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/AiBrowser.kt:528`

**Problem:** `download = ai && !AiSmooth.installed(LocalContext.current, s.level)` runs file-length checks during composition. Every method/level/blur selection and every help toggle recomposes `AiSmoothDialog` and rechecks the model, although only a level change can affect it.

**Fix:** `produceState` keyed by `s.level` and a model revision, or memoize installed state in `AiSmooth`; use the cached boolean for the label and enabled state.

**Impact:** Medium: removes disk checks from option taps and keeps smooth-dialog interaction responsive.

**Effort:** S.

---

## 28. Rebuild the brush entry list only when its inputs change

**File:** `shared/kotlin/app/absentmotion/ui/editor/BrushBrowser.kt:149`

**Problem:** Every `BrushBrowser` recomposition rebuilds `entries` with `buildList`, and for every community item runs `installed.none { it.name == item.title }` (`149-153`). With a large community catalog and many imported brushes this is O(community × installed) string comparisons plus new `BrushEntry` wrappers, on top of the list allocation. Source selection, preview state and download state all trigger it.

**Fix:** `remember(source, installed, community) { ... }` the entry list, precompute an `installedNames` set, and key grid items by the existing entry key. Keep wrappers stable across unrelated recompositions.

**Impact:** Medium with large brush libraries: removes repeated O(n×m) scans and list allocation from the browser.

**Effort:** S.

---

## 29. Defer the community brush index until the community source is selected

**File:** `shared/kotlin/app/absentmotion/ui/editor/BrushBrowser.kt:129`

**Problem:** `wantsCommunity = source == BrushSource.Community || source == BrushSource.All`, so after community access has been granted the default `All` source immediately fetches `client.index()` (`130-135`) on every browser opening. Users who only browse built-in/imported brushes still pay the network request and JSON parsing, and the request competes with preview rendering.

**Fix:** Trigger the community index only when the Community tab is selected (or when its section becomes visible), cache it for the session, and show local brushes immediately. Keep the consent check at that point.

**Impact:** Medium: faster default brush-sheet open, offline-friendly local browsing, less network/JSON work.

**Effort:** S.

---

## 30. Isolate the project-link editor from the QR/results list

**File:** `shared/kotlin/app/absentmotion/ui/home/ProjectLinkDialog.kt:87`

**Problem:** `value` is read for the parsed `chosen` link (`188`), the text field (`202-220`), error state (`209`), paste button (`256`), and indirectly the body. Typing recomposes the whole `AlertDialog`, including `OutlinedTextFieldDefaults.colors(...)` allocation (`210-219`), preview card, failure list and every QR row. With scanned QR results this is a large amount of work per keystroke.

**Fix:** Extract a URL-editor composable that owns its text state and reports the parsed link; read it in the submit button only. Remember/host the text-field colors and split the QR/preview sections so they only recompose when `qrLinks`, `ticked` or preview data changes.

**Impact:** Medium: typing stays responsive with many QR results; fewer allocations and text-field property updates per key.

**Effort:** M.

---

## 31. Batch QR preview loads instead of updating a state map per result

**File:** `shared/kotlin/app/absentmotion/ui/home/ProjectLinkDialog.kt:127`

**Problem:** After a multi-QR scan, `LaunchedEffect(qrPreviewHttp)` walks every share candidate serially (`131-142`), performs the preview request and thumbnail decode, then writes each result into `qrPreviews` (`137`). Each map write recomposes the dialog and the QR row list, and all previews are fetched even if the user immediately starts importing.

**Fix:** Fetch with small bounded concurrency, collect results into one immutable list and publish once (or per batch), skip work when an import starts, and cache previews by URI. Only fetch rows that are visible/needed.

**Impact:** Medium: faster readiness for multi-QR imports and far fewer full-dialog recompositions while previews arrive.

**Effort:** M.

---

## 32. Decode the import-dialog community thumbnail off the main thread

**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:658`

**Problem:** `CommunityCard` decodes its thumbnail in `remember(info)` during composition: a bounds `BitmapFactory` decode followed by a sampled decode up to 1024 px (`658-667`). `ImportDialog` composes one or more `CommunityCard`s as soon as it opens, so the bitmap decode blocks the dialog's first frame and allocates far more pixels than the card displays. `DeskHome.kt:558` has the same path.

**Fix:** Load in `produceState`/`LaunchedEffect` on `Dispatchers.IO`, reuse `decodeCommunityThumb` (512 px) or a shared thumbnail cache, and show a placeholder until the bitmap is ready; sample to the actual card width.

**Impact:** High: removes main-thread image decoding from the import dialog; faster open and lower peak memory.

**Effort:** S.

---

## 33. Keep one `Dialog` host across update states

**File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateDialog.kt:130`

**Problem:** `UpdateFlowDialog` has a `when (step)` with a separate `UpdateCard` call in every branch (`130-176`). Since each branch is a different composition group, transitioning Downloading → Checking → Permission disposes one `Dialog` and creates another. The update window is torn down/recreated, focus and progress animation reset, and all content is recomposed at the transition.

**Fix:** Call one `UpdateCard`/`Dialog` host outside the `when` and switch its title, body and buttons inside; keep the window identity stable and only change the content state.

**Impact:** Medium: removes dialog-window churn and flicker during update state transitions.

**Effort:** M.

---

## 34. Isolate download progress from the update dialog's text and buttons

**File:** `android/src/main/kotlin/app/absentmotion/ui/home/UpdateDialog.kt:79`

**Problem:** `UpdateDialog` reads `Updater.step` and passes it down (`71-80`); `UpdateFlowDialog` then reads `step.done`/`step.total` and builds titles, bodies, `formatBytes` strings and the progress row from the same state (`130-143`). `Updater` replaces `step` with a new `Downloading(done, total)` on every progress event (`Updater.kt:135`), so the whole update dialog recomposes per tick, including `stringResource`, `UpdateCard` and the `Dialog` call.

**Fix:** Keep a separate progress `State` (bytes or fraction) and read it only inside the `LinearProgressIndicator` and its text leaf; key the dialog content by step type, not by the changing `done` value. Coalesce progress to whole percentages.

**Impact:** Medium-high: update downloads stop re-executing the entire dialog composition on every progress event.

**Effort:** S.

---

## 35. Keep downloader progress out of the whole tool sheet

**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:585` (progress writes at `:630-653`)

**Problem:** `DownloaderScreen` reads `engine`, `fetch`, `check` and `ready` at its root (`585-598`), and the install/download callbacks replace `Engine.Getting(percent)` (`630-633`) or `Fetch.Running(percent)` (`650-653`) on every tick. Because the root reads those states (including `LinkCard`/`EngineCard` at `730-733` and `DownloadBar` at `678-679`), every progress tick re-executes the entire ToolSheet content: URL field, link card, side choice rows, support block and both scroll columns.

**Fix:** Move progress into a small `DownloadProgressState` holder or pass `State<Int>` values that are read only inside the `EngineCard`/`DownloadBar` progress leaves. Keep step/type transitions separate from percentage changes.

**Impact:** Medium-high: downloader progress no longer recomposes the whole tool sheet; fewer allocations and a smoother UI during engine/model/media downloads.

**Effort:** M.
