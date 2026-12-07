# Settings, shared preferences and state persistence — optimization audit

Scope: `AppSettings`, `SettingsPage`, `SettingsDrawer`, `DeskSettings`, theme storage, preference helpers and every settings-backed write reachable from those screens. Read-only review; no code was changed or built.

---

## 1. Make desktop preference writes asynchronous and coalesced

**File:** `pc/src/standins/kotlin/android/content/Context.kt:171-181`

**Problem:** The desktop `SharedPreferences.Editor.apply()` calls `commit()`, which mutates `Properties`, writes the complete file to a temporary file, and performs an atomic move — synchronously on the calling thread. Every `AppSettings` setter is invoked from a Compose click/slider handler, so a toggle or drag performs a full serialise-plus-rename of `prefs/settings.properties` on the UI thread.

**Fix:** Keep the `Properties` map as the in-memory source of truth and hand persistence to a single-thread executor with a dirty flag and trailing-edge coalescing (e.g. 50–100 ms). Expose `flush()` for shutdown and tests. `apply()` should return immediately; only explicit `commit()` may block.

**Impact:** High on desktop. Removes per-toggle and per-slider-step disk latency from the UI thread and collapses bursts of writes into one file replace. **Effort:** M.

---

## 2. Split hot UI state out of the single `settings` preference file

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:20`; `pc/src/standins/kotlin/android/content/Context.kt:176-178`

**Problem:** All settings — theme, folders, onboarding, backup metadata, home-picture opacity, tool order, quick-settings order — live in one `settings` preference file. The desktop writer serialises every key on every write, so changing one slider rewrites backup URLs, folder grants and tool lists as well. The same file is also opened directly by `FontLibrary`, `MobileData`, `ReportSheet`, `PanelParts`, `ExportScreen` and `CrashLogs`, increasing write contention on one lock/file.

**Fix:** Move frequently written transient fields (`homePictureOpacity`, drag-produced `toolOrder`/`toolsHidden`, `soundView`, window/UI state) into a separate `ui_state` preference file. Keep cold configuration in `settings`, or move both to a versioned store with per-domain files.

**Impact:** Medium. Eliminates write amplification on desktop and reduces the chance of a hot UI update colliding with a settings write; also makes each file smaller to serialise. **Effort:** M.

---

## 3. Stop reading roughly 50 preferences and allocating 57 snapshot states in the constructor

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:23-50`, `79-111`, `185-266`, `278-314`, `385-411`, `428-452`

**Problem:** `AppSettings` eagerly resolves its entire state in the constructor: about 50 `prefs` lookups and 57 `mutableStateOf`/`mutableIntStateOf` fields. `MainActivity` constructs it in `onCreate` before `setContent`, and `DeskAppState` constructs it during app-state creation. Every `mutableStateOf` creates a snapshot state object even for settings the current platform/screen never reads.

**Fix:** Read the full preference map once (`prefs.all`) and decode values from that snapshot, then back only the fields that are actually observed with `mutableStateOf`. Make platform-specific settings (`ffamp`, `openGl`, `askMobileData`, desktop folders) lazy. Alternatively move to a single settings data class held in one `MutableStateFlow`.

**Impact:** Medium. Cuts startup pref reads and snapshot allocations; on desktop each avoided lookup also avoids `Properties` synchronisation and string parsing. **Effort:** M.

---

## 4. Remove global side effects from the `AppSettings` constructor

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:56-59`, `266-274`

**Problem:** The constructor writes the `theme` preference on first run and calls `show(look())`, which assigns the global `Am.palette` inside `Snapshot.global`. The `highDetailModels` initialiser also writes `ModelDetail.budget`. Constructing a secondary `AppSettings` therefore resets the application palette and model budget, even when the caller only wants to read one flag.

**Fix:** Make construction pure. Resolve the initial palette in a `loadLook()`/`applyLook()` method called once at app entry, and set `ModelDetail.budget` from the same explicit initialisation path. Do not write defaults during construction; use the read-time default instead.

**Impact:** Medium. Prevents full-tree recomposition and preview/theme clobbering when an auxiliary settings object is created; removes a synchronous preference write from startup. **Effort:** S.

---

## 5. Reuse the application `AppSettings` instance instead of constructing copies

**File:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:2038`; `shared/kotlin/app/absentmotion/ui/editor/MediaInfoDialog.kt:38`

**Problem:** `ThumbnailPicker` builds a fresh `AppSettings(context)` inside its `remember` block, and `MediaInfoDialog` builds one inside the media-picker callback. Each copy pays the constructor cost from point 3, rewrites the global palette (point 4), and then diverges from the main instance: a change made through the copy is invisible to the already-composed app state until it is reconstructed.

**Fix:** Pass the application-scoped settings object through `EditorState`/`LocalEditorScope` (or read `keepMediaCopies` through a small preference accessor). If a look-only editor truly needs isolated settings, give it an explicit `settings` constructor parameter.

**Impact:** Medium. Removes per-dialog construction and global palette resets, and eliminates lost updates between duplicate instances. **Effort:** S.

---

## 6. Persist home-picture opacity on drag end, not on every slider step

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:102-107`; `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:804-813`

**Problem:** The opacity slider calls `settings.homePictureOpacity = round(value * 100)` for every pointer sample. The setter compares against the last integer, but a full 0–100 drag still performs up to 101 `prefs.edit().apply()` calls; on desktop each one is a synchronous whole-file replace (point 1).

**Fix:** Keep a local `draftOpacity` in `HomePictureRows`, render the preview from the draft, and write `settings.homePictureOpacity` in `onValueChangeFinished` (or a 200 ms debounce). Also update the numeric field only on commit.

**Impact:** High for desktop users; eliminates a burst of disk writes and the associated hitches while dragging. **Effort:** S.

---

## 7. Keep tool reordering in memory until the drag is committed

**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsCustomize.kt:177-188`, `215-228`; `shared/kotlin/app/absentmotion/library/AppSettings.kt:396-402`, `413-418`

**Problem:** `reorder()` calls `write()` as soon as the dragged tool crosses a neighbour. `write()` assigns `settings.toolOrder` and `settings.toolsHidden`, each of which performs its own preference edit. On desktop that is two synchronous whole-file replacements per reorder step, plus recomposition of the sheet while the pointer is down.

**Fix:** Use the existing `ToolBoard.order` as the draft, update only local state during drag, and persist once in `board.drop()`/`onClose` (the same pattern `CustomizeQuickSheet` already uses with its `draft`). Batch the order and hidden-set writes into one editor.

**Impact:** High. Removes repeated disk writes and I/O jitter from the drag gesture. **Effort:** M.

---

## 8. Do not rewrite the complete `toolsKnown` list on every visibility toggle

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:413-418`

**Problem:** `toolsHidden`'s setter joins the entire `DefaultToolOrder` into a comma-separated string and writes it to `toolsKnown` every time a tool is hidden or shown. The value is effectively a schema/migration stamp but is rebuilt and rewritten on each toggle.

**Fix:** Write `toolsKnown` only once when the stored default order changes (or store a small version integer instead of the list). The hidden-set write can then be a single `putString`.

**Impact:** Low–medium. Saves list joining and a second preference assignment per toggle; on desktop it also avoids growing the delta of the whole-file rewrite. **Effort:** S.

---

## 9. Cache the `newProject` defaults instead of re-reading six keys per access

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:470-478`

**Problem:** Every read of `settings.newProject` constructs a `NewProjectChoice` and performs six preference lookups (`np.aspect`, `np.resolution`, `np.customWidth`, `np.customHeight`, `np.fps`, `np.background`). `NewProjectSheet` calls it in `remember(opening)`, and both `SharedMedia` and `DeskApp` call it when creating a project from external content.

**Fix:** Hold a `NewProjectChoice` in `mutableStateOf`, initialise it once from prefs, and write the six keys with one editor in the setter (as today) while updating the cached state.

**Impact:** Low–medium. Removes six synchronised/parsed lookups per new-project flow and makes the value observable across screens. **Effort:** S.

---

## 10. Cache the parsed sound-view preference

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:303-305`

**Problem:** The `soundView` getter reads the preference string and runs `SoundView.parse(...)` on every access. `AudioTab` and `DeskSoundBrowser` already copy it into local state, but any other consumer pays parsing per read, and the value is not observable.

**Fix:** Store a `SoundView` in `mutableStateOf`, initialised with `SoundView.parse(prefs.getString(...))`; the setter updates state and writes the text.

**Impact:** Low. Avoids repeated parsing and makes the audio panel update consistently when the setting changes elsewhere. **Effort:** S.

---

## 11. Back the remaining preference accessors with snapshot state

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:283-285`, `338-348`, `434-465`

**Problem:** `communityCreator`, `lastAutoBackup`, `autoBackupUri`, `autoBackupFailed`, `templateHints`, `lookChosen`, `onboarding`, `tutorialProject` and `tutorialAsk` bypass Compose state and call `prefs.get*` on every getter. `BackupRows` reads `autoBackupFailed` (line 138) but cannot recompose when a background backup sets it; `TemplateEditor` reads `templateHints` only into `remember(templateId)`, so external changes are invisible. Each read is also a preference lookup during composition.

**Fix:** Give each of these a `mutableStateOf` backing field (or expose a single `State<SettingsSnapshot>`); setters update state and prefs. For backup metadata, write all three fields through one editor.

**Impact:** Medium. Fixes stale UI and removes repeated preference reads from composing screens. **Effort:** M.

---

## 12. Remove duplicate preference accessors from hot paths

**File:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:179`, `181`; `shared/kotlin/app/absentmotion/engine/EngineThread.kt:190`; `pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:205`; `shared/kotlin/app/absentmotion/library/AppSettings.kt:482-486`; `shared/kotlin/app/absentmotion/platform/MobileData.kt:46`

**Problem:** `FontLibrary.androidEmoji()` opens the `settings` preferences on every call, and `textIdentity()` calls it while building the text identity used for engine cache invalidation. `AppSettings.lighterPreview(context)` and `AppSettings.vibrates(context)` re-open preferences and duplicate the default-resolution logic already in the instance. `MobileData.check()` reads the `askMobileData` preference for every network operation. On desktop, `getSharedPreferences` also resolves `Desk.dataDir` with a `mkdirs()` call each time.

**Fix:** Cache `androidEmoji` in `FontLibrary` (updated by the settings setter/revision), cache `weakComputer` in `AppSettings`, and keep one process-level `askMobileData` boolean updated by `AppSettings`/`MobileData`. Remove the static helpers once callers receive the shared state.

**Impact:** Medium. Eliminates preference-file lookups from the text-identity/render path and from every mobile-data-gated request. **Effort:** S.

---

## 13. Stop re-reading and re-parsing `custom.json` on every palette resolution

**File:** `shared/kotlin/app/absentmotion/ui/theme/Themes.kt:60-72`; `shared/kotlin/app/absentmotion/library/AppSettings.kt:48`, `73`

**Problem:** `Themes.custom(context)` does `runCatching { ThemeFile.parse(customFile(context).readText()) }`. When no custom theme exists (the default state), `readText()` throws and the exception is swallowed on every call — once per `AppSettings` construction and again for every palette resolution while a custom theme/accent preview is active. When the file exists, the JSON is reparsed for every accent drag sample and theme-resolution call.

**Fix:** Return `null` immediately when `customFile(context).isFile` is false. Cache the parsed `Theme` keyed by `lastModified`/`length`, invalidate it in `Themes.import`, and reuse it from `palette()` and `themeAccent`.

**Impact:** Medium. Removes exception construction from the default path and repeated JSON parsing from the custom-theme path. **Effort:** S.

---

## 14. Write imported themes off the main thread

**File:** `shared/kotlin/app/absentmotion/ui/theme/Themes.kt:74-79`; `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:752-757`

**Problem:** `ThemeRow` correctly reads the selected document with `withContext(Dispatchers.IO)`, but then calls `settings.importTheme(text)` on the main thread. `Themes.import` parses the JSON and calls `writeAtomically(file, text, sync = false)` — a file write of up to 64 KB — from the UI thread. `importTheme` also assigns `theme = CUSTOM`, which starts the theme fade.

**Fix:** Make the import path suspend: parse on `Dispatchers.Default`, write and update the custom-theme cache on `Dispatchers.IO`, then assign the theme on the main thread. Alternatively have `AppSettings.importTheme` launch an IO write and update state optimistically.

**Impact:** Low–medium. Removes a main-thread file write and JSON parse from a user-visible action, avoiding a hitch before the theme transition. **Effort:** S.

---

## 15. Cache theme labels and the `themes` list

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:366-376`; `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:767-769`

**Problem:** `themes` allocates a new list, prepends the system entry, maps every built-in palette through `builtInThemeName()` (which calls `txt`), and conditionally appends the custom theme on every read. `themeLabel` calls `themes` again and can call `builtInThemeName` a third time. `ThemeRow` evaluates `settings.themeLabel.text()` as an argument on every recomposition; during a 400 ms theme fade the row is invalidated by palette changes each frame, so the list is rebuilt dozens of times.

**Fix:** Cache the label list in `mutableStateOf`, recomputed only when `theme`, `customThemeState` or the locale changes; have `themeLabel` read from that cached list. In `ThemeRow`, wrap the label resolution in `remember(settings.theme, custom name, locale)`.

**Impact:** Low–medium. Removes repeated list/`UiText` allocations from settings recomposition and theme-transition frames. **Effort:** S.

---

## 16. Downscale the home background when it is imported

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:91-100`

**Problem:** `copyHomePicture` copies the source stream byte-for-byte into `filesDir/home/background-<time>` with no size limit or re-encode, then runs `BitmapFactory.decodeFile(..., inJustDecodeBounds = true)` only to validate it. A 12–50 MP camera image or an arbitrary large file is fully copied, occupies internal storage indefinitely, and is later decoded at full resolution (point 17).

**Fix:** Decode bounds first from a fresh input stream, choose an `inSampleSize` targeting the device's home-screen resolution (or a fixed 2560 px long edge), decode the sampled bitmap, and write it as JPEG/WebP with a size cap. Keep the existing delete-on-failure behaviour.

**Impact:** High. Cuts internal-storage use and import time substantially; also bounds the later decode. **Effort:** M.

---

## 17. Decode the home background at screen size and bound its cache

**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:681-694`

**Problem:** `rememberHomePicture` calls `BitmapFactory.decodeFile(file.path)` with no options, so a 12 MP image becomes a ~48 MB ARGB_8888 bitmap, and the result is retained in a top-level `homePictureCache` for the life of the process. The same function runs in `HomePictureRows`, so opening settings can trigger the full decode if home has not already done so.

**Fix:** Decode with `inJustDecodeBounds` plus a screen-sized `inSampleSize`, use `RGB_565` when the image has no alpha, and replace the single static pair with a small `LruCache` keyed by `(file, lastModified)` or a `WeakReference`. Clear it in `chooseHomePicture(null)`.

**Impact:** High on memory-constrained devices; avoids tens of megabytes of retained bitmap and the GC pauses and OOM risk that follow. **Effort:** M.

---

## 18. Stop mutating one global palette every animation frame

**File:** `shared/kotlin/app/absentmotion/ui/theme/Am.kt:493`; `shared/kotlin/app/absentmotion/ui/theme/Motion.kt:357-378`

**Problem:** `Am.palette` is a single global snapshot state; every `Am.*` colour getter reads it. `ThemeFadeHost` assigns a newly built `Palette` on every frame of a 400 ms tween (`Palette.from(...)` with 57 map lookups per frame). Any composable that reads any colour is invalidated each frame, so changing a theme recomposes essentially the whole app about two dozen times, regardless of what is visible.

**Fix:** Keep the palette in a `CompositionLocal` scoped to the screen being transitioned, and animate colours in the draw phase (`drawBehind`/`graphicsLayer`) instead of replacing a global state object. At minimum split the palette into independent home/editor/accent states and avoid animating while `ThemeFade.busy` reports preview/export activity.

**Impact:** High. Theme switching is one of the most expensive settings actions today; this removes a full-tree recomposition per frame. **Effort:** L.

---

## 19. Preview the theme-maker palette locally instead of globally

**File:** `shared/kotlin/app/absentmotion/ui/home/ThemeMaker.kt:129`, `197-199`

**Problem:** `show()` assigns `Am.palette = Palette.from(colors)` for every colour-picker callback. The picker callback fires on each drag sample, so a single colour drag rebuilds the 57-field palette and invalidates the entire app, including the theme maker's 60+ colour rows and its preview. The same global mutation is repeated when the user taps a starting theme.

**Fix:** Render the theme-maker preview from a local `CompositionLocal` palette (or draw the affected rectangles directly from the `colors` map), throttle palette construction to the display refresh rate, and commit `Am.palette` only on “Save”/dialog close. `ThemeMaker` already restores the saved look on dispose.

**Impact:** High. Removes the dominant cause of colour-picker drag jank and of frame drops while editing large palettes. **Effort:** M.

---

## 20. Preview the custom accent locally instead of recolouring the whole app per drag sample

**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:878-885`; `shared/kotlin/app/absentmotion/library/AppSettings.kt:52`, `69`

**Problem:** `AccentPicker` calls `settings.showAccent(v)` while dragging; `showAccent` rebuilds the palette via `Themes.palette` and `Accents.apply` and assigns the global `Am.palette`, invalidating every colour reader. A drag across the colour field therefore recomposes the entire settings screen and the home screen behind it for every sample. The final `settings.accent = v` write is correctly deferred, but the preview is not.

**Fix:** Hold the draft accent in local state and apply it only to the picker preview and the few swatches that need it (a scoped `CompositionLocal` accent colour). Commit `settings.accent` and the global palette once on dismiss/release.

**Impact:** Medium–high. Restores smooth dragging in the custom-accent picker, especially on lower-end devices. **Effort:** M.

---

## 21. Avoid reading palette colours in the activity's root content lambda

**File:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:313-320`

**Problem:** The root `setContent` lambda reads `Am.homeIsLight`/`Am.editorIsLight` and `Am.HomeBg` during composition to set the window background and system bars. Because `Am.palette` is global state, every theme-fade frame invalidates this root lambda, which re-evaluates the app branch and re-runs the `LaunchedEffect(homeBg)`/`LaunchedEffect(light)` calls (restarting them whenever the colour actually changes). This amplifies point 18: even screens that would otherwise skip recomposition are re-entered from the top.

**Fix:** Read the current colours in a `SideEffect`/`snapshotFlow { Am.palette }` collector that updates the window and system bars outside composition, or read `Am.HomeBg` only inside a `drawBehind` modifier. Keep the composition branch dependent only on navigation state (`editor`, `editingTemplate`).

**Impact:** Medium. Removes a root-level recomposition trigger from every palette frame and from any accent/theme assignment. **Effort:** M.

---

## 22. Derive the settings header line state outside composition

**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsPage.kt:164-176`

**Problem:** `Header` computes `animateFloatAsState(if (scroll.value > 4) 1f else 0f, ...)` in composition. `verticalScroll` updates `scroll.value` on every scroll delta, so the header (and its animated state) is recomposed for every pixel of scrolling even though only a threshold crossing changes the target.

**Fix:** Wrap the comparison in `remember { derivedStateOf { scroll.value > 4 } }` and animate the derived Boolean, or set the line alpha inside a `graphicsLayer { alpha = if (scroll.value > 4) 1f else 0f }` lambda so scrolling only invalidates the draw phase.

**Impact:** Medium. Eliminates per-frame header recomposition on the main settings page and each section page. **Effort:** S.

---

## 23. Do not replay the staggered entry animation on every return to settings

**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsPage.kt:188-192`, `212-227`, `330-338`

**Problem:** `Main` and `Page` use `Appear(index)`, whose `remember { Animatable(0f) }` plus `LaunchedEffect { delay(25L * index); animateTo(...) }` restarts whenever the composable re-enters composition. Navigating into a section removes `Main`; going back recreates it, so all 12 tiles replay their delays (the last starts after 275 ms) and allocate 12 new `Animatable`s. Section pages replay the second animation on every open as well.

**Fix:** Store a “played” flag in `rememberSaveable` at the settings-page level and make `Appear` render immediately after the first visit, or keep the main page composed under the section with alpha/offset animation. If the stagger is only decorative, use a single entrance animation for the whole column.

**Impact:** Medium. Removes repeated animation work and the delayed appearance of content on every back navigation. **Effort:** S.

---

## 24. Avoid composing two full settings pages during section transitions

**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsPage.kt:137-147`

**Problem:** `AnimatedContent(open)` keeps both the outgoing main page (12 tiles, support card, about row, report-link fetch) and the incoming section page composed for the 300 ms slide/fade. Opening AI or Backup therefore composes the heavy incoming rows (disk scans in point 30) while the full main page remains live and animating; closing does the reverse. The transition allocates two page trees and their scroll states.

**Fix:** Reduce the transition to a short crossfade or animate only the header/background; alternatively delay composition of the incoming page's heavy rows until after the transition, and dispose the outgoing page immediately. Keep the scroll state hoisted so the main page does not need to be composed during the slide.

**Impact:** Medium. Halves the composition and I/O peak when opening a section, which is most noticeable on the AI, Playback and Backup pages. **Effort:** M.

---

## 25. Guard choice/switch setters against unchanged values

**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:946-956`; `shared/kotlin/app/absentmotion/library/AppSettings.kt:217-243`, `262-264`

**Problem:** Every segment in `Choices` is clickable, including the already-selected one, and invokes `onPick(index)` unconditionally. The setters then persist unconditionally; `previewCopies`, `useProxies` and `proxySize` also call `VideoProxies.settingChanged()`, which clears settled proxy state and increments the revision. Re-tapping the selected preview-quality/proxy-size option therefore writes preferences and invalidates proxy previews for no value change.

**Fix:** In `Choices`, only call `onPick` when `!selected`. In the setters, compare with the current value before writing (and before calling `VideoProxies.settingChanged()`), or centralise this in a `setIfChanged(key, value)` helper.

**Impact:** Low–medium. Removes avoidable preference writes and proxy-cache invalidation from ordinary reselect clicks. **Effort:** S.

---

## 26. Resolve the language summary once per language, not once per tile

**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsPage.kt:202-203`; `android/src/main/kotlin/app/absentmotion/i18n/AppLanguage.kt:89-91`; `pc/src/standins/kotlin/app/absentmotion/i18n/I18n.kt:109`

**Problem:** `summary(section)` is called for the language tile (and every other tile) during layout. For Language it calls `currentLanguage(LocalContext.current)`, which on Android queries the `LocaleManager` application locales and falls back to `phoneLanguage()` reading the system configuration; on desktop it opens the `language` preference file. This runs again whenever the tile recomposes, including each palette frame during a theme fade.

**Fix:** Resolve the language name once in a `remember` keyed by the current language tag/state (preferably exposed as `State<AppLanguage>` from `AppSettings`), and pass the resulting string to `Tile`.

**Impact:** Low–medium. Avoids repeated system-service/preference lookups on a screen that already recomposes frequently. **Effort:** S.

---

## 27. Fetch report links on demand rather than when a settings surface composes

**File:** `shared/kotlin/app/absentmotion/ui/home/ReportSheet.kt:112-118`; call sites `shared/kotlin/app/absentmotion/ui/home/SettingsPage.kt:300-321`, `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:180-196`

**Problem:** `rememberReportLinks()` runs `ReportLinks.refresh` in a `LaunchedEffect(Unit)`. The refresh performs a network request to the GitHub readme with 5-second connect/read timeouts, and it is invoked by both the Support card and the drawer's report/discord rows. Failures are not cached, so every settings open retries the request; the always-composed drawer (point 28) can start it at app launch once update checks have been accepted.

**Fix:** Make link lookup lazy: fetch when the user opens the report dialog or taps “report issue”, cache the result with a timestamp (and negative-result backoff), and share one in-flight request across call sites.

**Impact:** Low–medium. Removes unnecessary network traffic and background timeout work from settings navigation and cold start. **Effort:** S.

---

## 28. Do not compose the closed navigation drawer and its side effects

**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:274-278`; `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:128-139`

**Problem:** `ModalNavigationDrawer` composes `drawerContent` even while the drawer is closed. `SettingsDrawer` then builds every quick item in `QuickDefault` — including `ThemeRow` (which installs a document-picker launcher and resolves theme labels), `AppCard`, `TutorialRows`, language lookup, and the report/discord rows that start `rememberReportLinks`. All of this runs at home-screen startup and after every recomposition, although the user may never open the drawer.

**Fix:** Compose the drawer body only when `drawer.isOpen || drawer.targetValue == DrawerValue.Open || drawer.isAnimationRunning` (the same condition already used for the scrim at line 337), keeping the sheet shell otherwise empty. Alternatively isolate the expensive quick items behind lazy composition.

**Impact:** Medium. Removes startup composition, launcher registration, preference reads and a potential network call from the closed-drawer state. **Effort:** M.

---

## 29. Cache folder labels and reachability across settings resumes

**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:512-524`; `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:609-636`

**Problem:** Each of the three `FolderRows` owns a `folderView` with a `LifecycleEventEffect(ON_RESUME)` that re-runs `folderLabel` and `folderReachable` on `Dispatchers.IO`. On Android this means a `DocumentsContract.getTreeDocumentId`, a `ContentResolver.query` for the display name and another query for `COLUMN_FLAGS` per folder on every resume — six provider calls for the page, even if nothing changed. `view` is reset to `null` on folder change, so the row shows no value until the queries complete.

**Fix:** Cache `FolderView` per folder string with a short TTL (e.g. 30 s) or invalidate only on folder selection and `ON_RESUME` after backgrounding beyond a threshold. Keep the previous label visible while refreshing and combine the three lookups into one `produceState`/IO pass.

**Impact:** Medium. Removes redundant content-provider round trips and the label flash when returning to the settings page. **Effort:** M.

---

## 30. Move AI model size scans off the composition thread

**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:450-466`, `531-554`, `556-583`

**Problem:** `CaptionModelRow` calls `CaptionModel.storedBytes(context)` in `remember { mutableLongStateOf(...) }` during composition; `AiModelRows` calls `deletable()` (which lists downloaded models and stats them) in a composition `remember`, then calls `model.onDisk(context)` for every row. `DownloaderRow` calls `installed(context)` synchronously. These are main-thread filesystem scans on a screen that is supposed to open instantly.

**Fix:** Initialise each row from a `produceState(initialValue = null)` that performs the listing/size work on `Dispatchers.IO`, show a placeholder while loading, and refresh the state after deletions. Cache on-disk sizes with the model revision.

**Impact:** Medium. Removes visible stalls and potential ANRs when opening the AI settings page on slow internal storage. **Effort:** S.

---

## 31. Load the font picker list on IO and refresh it on font changes

**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:889-903`; `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:42-46`

**Problem:** `FontRow` builds `UiFonts.bundled() + FontLibrary(context).importedFonts()` in a composition `remember` with no key. `FontLibrary`'s constructor creates directories and reads preferences, and `importedFonts()` lists files; `UiFonts.bundled()` filters the whole catalog. This runs on the main thread the first time the Customization/Editor page is composed, and the result never refreshes when a font is imported while the row is mounted.

**Fix:** Use `produceState` keyed by `FontLibrary.revision` (or a file timestamp) and perform the scan on `Dispatchers.IO`; render a loading state in the picker. Reuse a shared `FontLibrary` instance per point 1 of the font audit.

**Impact:** Medium. Removes a main-thread directory scan and fixes the stale font list after import. **Effort:** S.

---

## 32. Avoid synchronous `commit()` when changing the language

**File:** `android/src/main/kotlin/app/absentmotion/i18n/AppLanguage.kt:105-115`; `pc/src/standins/kotlin/app/absentmotion/i18n/I18n.kt:117-119`

**Problem:** Both implementations write the language tag with `SharedPreferences.Editor.commit()` on the UI thread. On desktop the stand-in `commit()` rewrites the `language.properties` file and performs an atomic move; on Android it performs a synchronous disk write. The activity then recreates, so the user waits for disk I/O before the UI even starts rebuilding.

**Fix:** Use `apply()` (which updates the in-memory map synchronously and persists asynchronously) before `recreate()`, or perform the blocking write on `Dispatchers.IO` and recreate on the main thread afterwards. The in-memory value is what the recreated activity reads.

**Impact:** Low–medium. Removes a synchronous disk write from the language-selection path, most visible on low-end Android devices and spinning disks. **Effort:** S.

---

## 33. Batch weekly-backup metadata writes and skip unchanged failures

**File:** `shared/kotlin/app/absentmotion/ui/home/BackupUi.kt:234-247`; `shared/kotlin/app/absentmotion/library/AppSettings.kt:338-348`

**Problem:** `autoBackupIfDue` performs three separate preference edits — `autoBackupUri`, `lastAutoBackup`, `autoBackupFailed` — so a successful backup causes three whole-file writes on desktop. On failure it sets `autoBackupFailed = true` again on every launch (the due check remains true because `lastAutoBackup` is not advanced), rewriting the same value.

**Fix:** Write the URI, timestamp and failure flag through one editor in a single commit. Only write `autoBackupFailed` when the value differs from the stored one; optionally advance a retry timestamp on failure so the app does not retry on every launch.

**Impact:** Low–medium. Reduces startup/backup disk writes and avoids a guaranteed write on every failed weekly-backup launch. **Effort:** S.

---

## 34. Only persist update-check results when they change

**File:** `shared/kotlin/app/absentmotion/ui/home/UpdateCheck.kt:113`; `shared/kotlin/app/absentmotion/library/AppSettings.kt:332-336`

**Problem:** Every successful update check calls `settings.rememberNewest(version, link)`, which writes both keys and updates the state even when the downloaded release is identical to the stored one. `Updates.atStart` runs on every cold start (after the user opts in), so the `settings` file is rewritten once per launch for unchanged data.

**Fix:** Compare the fetched version/link with `newestVersionState`/`newestLinkState` and return early when equal. Keep the state update and preference write in the same conditional.

**Impact:** Low. Removes one whole-file preference write per launch on desktop and one async disk write per launch on Android. **Effort:** S.

---

## 35. Cache the weak-computer probe instead of recomputing it in preview composition

**File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:113-123`; `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:156`; `pc/src/standins/kotlin/app/absentmotion/engine/GpuGuard.kt:29`

**Problem:** `lighterPreview` falls back to `weakComputer` when the preference is unset, and `quickerWhileMoving`/`previewQuality` consult it. `Preview` reads `state.settings.quickerWhileMoving` during composition on every preview update; for the default configuration (`previewQualityState == null`), this calls `GpuGuard.weak()`, which allocates an `ActivityManager.MemoryInfo`, queries `availableProcessors()` and reads `noGpu` each time. `GpuGuard.weak()` also allocates a fresh `MemoryInfo` rather than reusing one.

**Fix:** Compute the weak-computer flag once in `AppSettings` (or cache it in `GpuGuard` with a volatile `Boolean?`) and have `lighterPreview`, `quickerWhileMoving` and `previewQuality` read the cached value. Reuse a single `MemoryInfo` instance in `GpuGuard.weak()`.

**Impact:** Low–medium. Removes repeated probe/allocation work from the preview composition path, which runs during playback and scrubbing. **Effort:** S.
