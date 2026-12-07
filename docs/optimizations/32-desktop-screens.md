# Desktop screens and window layout

Read-only performance audit of the desktop shell and screens. Scope: main window/chrome, home, settings, editor workspace, help, and media viewer. No source changes were made.

## 1. Scale the minimum window size with the UI zoom

- **File:** `pc/src/main/kotlin/app/absentmotion/pc/Main.kt:82,114`
- **Problem:** `DeskWindow.place(..., 800, 560)` and `minimumSize = Dimension(820, 560)` are fixed, while `DeskScale` can raise the Compose density to 150%. At that zoom the 820-unit window only has about 547 dp of layout room, so the home header and editor panels overflow almost immediately. The two constants also disagree (800 vs 820).
- **Fix:** Define one `MIN_WINDOW` constant, multiply it by `DeskScale.percent / 100f`, clamp it to the current work area, and update `window.minimumSize` whenever the zoom changes. Use the same scaled values in `DeskWindow.place`.
- **Impact:** high
- **Effort:** S

## 2. Debounce window geometry persistence

- **File:** `pc/src/main/kotlin/app/absentmotion/pc/Main.kt:119-127`
- **Problem:** `componentMoved` and `componentResized` call `prefs.putInt` four times for every AWT event. Dragging or resizing a window produces hundreds of events, and each batch can trigger a `java.util.prefs` background sync.
- **Fix:** Keep the latest rectangle in local fields and schedule one write after 300-500 ms of inactivity; also flush on `WINDOW_CLOSING`. Save the maximized flag on state change only.
- **Impact:** medium
- **Effort:** S

## 3. Stop decoding every ICO frame on the EDT

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskTitleBar.kt:101-107`
- **Problem:** `DeskWindow.icons` lazily reads the whole `.ico` and calls `ImageIO.read` for every embedded size. It is first touched by `decorate()` from window composition, so several PNG decodes run synchronously on the UI thread during startup and before every secondary window appears.
- **Fix:** Extract the two or three sizes the window manager actually uses into normal resources, or decode them on a background thread and publish the finished list. Memoize a single `Image` only for `window.iconImage`.
- **Impact:** medium
- **Effort:** M

## 4. Replace the permanent 2-second theme polling thread

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskTitleBar.kt:217-225`
- **Problem:** A daemon thread wakes every two seconds for the whole process lifetime, calls the JNI `nativeSystemDark()`, and crosses to the EDT only to discover that nothing changed. It also keeps running when no window is visible.
- **Fix:** Listen to the native theme-change signal (Windows `WM_SETTINGCHANGE`, macOS appearance notification, or a Skiko/`Toolkit` property listener) and repaint only on an actual change. As a minimum, suspend the loop while every themed window is hidden.
- **Impact:** low
- **Effort:** M

## 5. Call `forceHitTest(false)` once, not on every pointer event

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskTitleBar.kt:231-241`
- **Problem:** The full-width `dragArea` pointer loop runs for every move, press, and release over the title bar, setting `DeskWindow.hit` and invoking JBR `bar.forceHitTest(false)` each time. Moving the mouse across the bar repeatedly crosses into native title-bar code.
- **Fix:** Call `forceHitTest(false)` on `PointerEventType.Enter` (and after a system-menu release) only. Keep the release check for the secondary button, but skip all other event types.
- **Impact:** low
- **Effort:** S

## 6. Apply native title-bar chrome before the first frame

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskTitleBar.kt:251`
- **Problem:** `DeskWindow.apply(...)` runs in `LaunchedEffect(scale, light)`, after the first composition. The window is created with the default 40 px bar and `dark = true`, so a light-theme launch shows a dark bar for one frame and then jumps to the correct height/colour.
- **Fix:** Apply the initial chrome synchronously with `SideEffect` once the colour is known, or pass the correct height/dark values into `DeskWindow.attach` so the first native frame is already correct.
- **Impact:** low
- **Effort:** S

## 7. Pick the restore monitor by the whole window, not its top edge

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskTitleBar.kt:180-186`
- **Problem:** `place()` assigns a saved window to a monitor whose bounds contain `(saved.x + saved.width / 2, saved.y + BAR / 2)`. That tests the horizontal centre but only the top 20 px vertically. A window whose top edge crosses into the monitor above is assigned to that monitor and then clamped completely into it, so it jumps on restart.
- **Fix:** Choose the screen with the largest intersection area with the saved rectangle, or test the rectangle centre. Use the same helper for help and any future secondary windows.
- **Impact:** medium
- **Effort:** S

## 8. Avoid blocking the EDT on Linux window-button detection

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskTitleBar.kt:130-131` (callee `pc/src/standins/kotlin/app/absentmotion/desk/DeskOs.kt:59-63`)
- **Problem:** `attach()` starts a daemon thread to warm `DeskOs.windowButtons`, then immediately calls `apply()`, which reads the same `by lazy` value. If `apply()` wins the race, it blocks on `ProcessBuilder("gsettings", ...).waitFor(3, SECONDS)` during window creation, freezing startup for up to three seconds on Linux.
- **Fix:** Resolve the button layout once before `attach()` and pass it in, or make `apply()` skip drawn buttons until initialization completes and re-apply from the worker when ready. Never read a process-backed lazy from the EDT.
- **Impact:** high (Linux), medium overall
- **Effort:** M

## 9. Place the fallback help window inside the usable work area

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpWindow.kt:26-27,44-50`
- **Problem:** When no saved position is usable, the code falls back to `Rectangle(0, 0, width, height)`. On a primary monitor that is not at `(0,0)`, or with a top/left taskbar, the window opens under the taskbar or off-screen. `visibleOnAScreen` also uses full device bounds instead of the work area and is called twice for the same values.
- **Fix:** Reuse `DeskWindow.screens()`'s usable primary rectangle as the fallback origin, and use work-area bounds for the visibility test. Compute the visible check once in a `remember`.
- **Impact:** medium
- **Effort:** S

## 10. Debounce help-window geometry persistence

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpWindow.kt:60-68`
- **Problem:** Every move and resize writes four values through `Preferences.putInt` synchronously from the AWT listener. Dragging the help window can queue hundreds of preference writes.
- **Fix:** Mirror the main-window fix: cache the rectangle, write once after a short idle delay, and flush on close.
- **Impact:** low
- **Effort:** S

## 11. Do not keep the home grid composed under full-screen overlays

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:597-613`
- **Problem:** `DeskHome` stays composed while `TemplateEditor`, `ExportScreen`, or `PresetShareScreen` is shown on top. The hidden home keeps its `LazyVerticalGrid`, thumbnail decodes, store-list effects, and hover/animation state alive, even though none of it is visible or interactive.
- **Fix:** Gate the home branch on all three overlay states being null and compose exactly one screen at a time. If animation is needed, use `AnimatedContent` with the current screen as state.
- **Impact:** high
- **Effort:** M

## 12. Keep the export pill below modal scrims

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:647`
- **Problem:** `DeskExportPill` is composed after `DeskSettings`, recovery, What's New, save-failed, quit, and update dialogs. With an export running, opening Settings leaves the pill drawn above the modal scrim and still clickable, so a stray click can cancel an export while a dialog is open.
- **Fix:** Compose the pill before the modal block, or gate it on `DeskModals.open == 0 && !app.settingsOpen && ...`. Do the same for any future floating chrome.
- **Impact:** medium
- **Effort:** S

## 13. Replace `SizedBox`'s one-frame content gate

- **File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskChrome.kt:76-82`
- **Problem:** `SizedBox` stores `IntSize` from `onSizeChanged` and composes no content while `width <= 0`. It wraps the home header (`DeskHome.kt:255`), the project grid (`DeskHome.kt:393`), the settings body (`DeskSettings.kt:113`), and the editor root (`DeskWorkspace.kt:157`), so every one of those screens opens with a blank frame and an extra layout pass.
- **Fix:** Implement the size query with `SubcomposeLayout` (measure the container once, subcompose content with the resolved constraints) or replace call sites with `BoxWithConstraints` and use its `maxWidth`/`maxHeight` directly.
- **Impact:** high
- **Effort:** M

## 14. Accept only real file drags at the app root

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:581`
- **Problem:** The whole content area is registered with `shouldStartDragAndDrop = { true }`. Text, URL, and internal drags all enter the target, and the callback runs on every drag position even when `dropEnabled` is false (settings, dialogs, import-link screens).
- **Fix:** Return true only for external file transfers (inspect `DragAndDropEvent`/`dragEventData`) and only when the current screen allows a drop. Skip work during `onMoved` when `app.editor == null` or drop is disabled.
- **Impact:** low
- **Effort:** S

## 15. Compute grid columns without a `SideEffect` state write

- **File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:393-398,410-411`
- **Problem:** `across` is derived from measured width, then written to `columns` in `SideEffect`. The first composition uses `columns = 1`, composes the grid one column wide, and immediately re-lays it out at N columns. This causes a visible jump and duplicate item composition on every resize.
- **Fix:** Compute the column count inside the `SizedBox` scope and pass it directly to `GridCells.Fixed`, or use `GridCells.Adaptive(CardMin)` so the grid can resolve columns from constraints itself. Keep `columns` only for keyboard navigation.
- **Impact:** medium
- **Effort:** S

## 16. Do not stretch one or two projects across the whole window

- **File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:397`
- **Problem:** `across = cards.size.coerceIn(fewest, most)` makes the column count depend on the number of projects. One project becomes a single card up to 1920 dp wide with a 1.6 aspect-ratio thumbnail; three projects become three giant cards. The grid also changes shape as projects are added or deleted.
- **Fix:** Derive the column count from available width only (`room / (CardMin + TileGap)`), cap the resulting card width, and left-align or centre the row when there are fewer cards than columns.
- **Impact:** medium
- **Effort:** S

## 17. Replace the header's hand-summed fixed widths

- **File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:259-263`
- **Problem:** `fixed` adds literal widths for tabs, import, New, Settings, and changelog, then allocates the remainder to search. At the 820 px minimum window, `fixed` is about 780 dp and only 40 dp remain, while search is forced to 140 dp, so the row is already ~920 dp before padding. Localized labels make it worse and the right side clips.
- **Fix:** Give the tab row a measured width or weights, move excess actions into an overflow menu below a measured breakpoint, and let search take the remaining space with a smaller hard floor. Do not encode button widths as constants.
- **Impact:** high
- **Effort:** M

## 18. Coalesce project-list reloads

- **File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:169`
- **Problem:** Every `version` or `changes` increment launches `store.list(includeDamaged = true)`, which scans project directories and parses metadata. A single import can bump both keys, and rapid duplicate/delete actions start overlapping scans; coroutine cancellation does not interrupt the blocking file work promptly.
- **Fix:** Expose the project list as a single flow in the store, or debounce `snapshotFlow { version to changes }` by 150-250 ms and collectLatest. Cache the parsed `ProjectInfo` list and apply cheap local updates for rename/delete.
- **Impact:** medium
- **Effort:** M

## 19. Stop re-statting every thumbnail on each list revision

- **File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:455-462`
- **Problem:** `rememberProjectThumb` keys `produceState` on `version` and then calls `file.lastModified()` on `Dispatchers.IO` for every visible card. A delete or import restarts the effect for all visible cards even when their thumbnails did not change.
- **Fix:** Include the thumbnail stamp in `ProjectInfo` (or cache it per id) and key the effect by that value; only stat when the cache is missing or the project's `modified` changed.
- **Impact:** low
- **Effort:** S

## 20. Remove the animated 8 dp shadow and duplicate gesture handlers per card

- **File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:477-484`
- **Problem:** Each card animates a blurred shadow from 1 dp to 8 dp on hover/selection, which forces a large offscreen raster for the card on every hover. The card also has both a `pointerInput` selection handler and `combinedClickable`, so every press runs two gesture pipelines and may call `onSelect` twice.
- **Fix:** Use a static 1 dp shadow plus a border/background highlight for hover, or move elevation into `graphicsLayer` and keep it constant. Fold selection into the existing `combinedClickable` (or a single `pointerInput`) instead of stacking both.
- **Impact:** medium
- **Effort:** M

## 21. Decode the home wallpaper at window resolution

- **File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:681-699`
- **Problem:** `BitmapFactory.decodeFile` decodes the full-resolution home picture into a static cache and draws it full-window. A 4K/50 MP wallpaper consumes hundreds of MB and is resampled every frame; the cache is only replaced when the file path changes.
- **Fix:** Decode with `inSampleSize`/Skia codec target dimensions based on the window size (re-decode on significant resize), and release the bitmap when the setting is cleared or changed.
- **Impact:** high
- **Effort:** M

## 22. Remove the per-card `BoxWithConstraints` thumbnail math

- **File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:488-492`
- **Problem:** Every card opens a `BoxWithConstraints`, computes the thumbnail ratio against the box ratio, and builds a custom frame, then draws the image with `ContentScale.Fit`. The constraint query and nested layout are redundant because `Fit` already letterboxes inside the full box.
- **Fix:** Draw the checkerboard and `Image(..., Modifier.fillMaxSize(), contentScale = ContentScale.Fit)` directly. Only query constraints for special cases such as SVG or a minimum display size.
- **Impact:** medium
- **Effort:** S

## 23. Cap the About page text measure

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskPages.kt:84-99`
- **Problem:** `AboutBody` is a full-width `Column` inside the wide settings dialog. Paragraphs run the full ~1100 dp width, which makes very long lines, extra text layout, and a hard-to-scan page on large monitors.
- **Fix:** Wrap the body in `Modifier.widthIn(max = 720.dp)` and centre it; use the spare horizontal space for a second column of credits/links on wide dialogs.
- **Impact:** low
- **Effort:** S

## 24. Bound popup-menu height to the window

- **File:** `shared/kotlin/app/absentmotion/ui/home/DeskKit.kt:205-210` (used by `DeskPopupMenu` at 214-219)
- **Problem:** `DeskMenuSurface` has `verticalScroll` but no `heightIn(max = ...)`. A long context menu is measured at its full height; `BelowAnchor` flips it above the anchor but does not shrink it, so items near the bottom can be clipped by the window with no way to reach them.
- **Fix:** Read the window height from `LocalWindowInfo` and apply `heightIn(max = windowHeight - 48.dp)` before the scroll, or provide a custom `PopupPositionProvider` that returns available height and let the surface fill it.
- **Impact:** medium
- **Effort:** S

## 25. Move the GPU-flag file read out of composition

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskSettings.kt:154`
- **Problem:** Opening the Playback settings page runs `java.io.File(...).readText()` inside a `remember` initializer. That is a synchronous disk read on the UI thread, repeated whenever the page is first composed, and it is wrapped in `runCatching` so failures also cost an exception.
- **Fix:** Load the flag in a `LaunchedEffect` with `Dispatchers.IO` into a nullable state; show the switch once the value is known. Cache it per settings session.
- **Impact:** medium
- **Effort:** S

## 26. Make the settings sidebar adaptive

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskSettings.kt:114-115`
- **Problem:** The sidebar is always 224 or 236 dp (a 12 dp difference) regardless of dialog width. At a 600 dp dialog it leaves under 400 dp for content; at 1100 dp it wastes space that could show a wider settings pane.
- **Fix:** Below ~640 dp switch to an icon rail (~56 dp) with labels in a popup/tooltip; above that keep a fixed rail and let the content pane grow. Compute from `maxWidth`, not two nearly equal constants.
- **Impact:** medium
- **Effort:** M

## 27. Use a lazy list for the shortcuts page

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskSettings.kt:268-291`
- **Problem:** The shortcuts page builds every group and every `ShortcutRow` in a plain `Column` with `verticalScroll`. Each row contains multiple `DeskIconButton`s with tooltips, so opening the page composes all rows at once (typically dozens, more with custom bindings).
- **Fix:** Convert to `LazyColumn` with `stickyHeader` for group names and stable keys per action. Keep the capture/reset state outside the item scope so rows can be recycled.
- **Impact:** medium
- **Effort:** M

## 28. Stop recomposing the editor root on every hover

- **File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskWorkspace.kt:106` and `shared/kotlin/app/absentmotion/ui/editor/desk/DeskChrome.kt:67-68`
- **Problem:** `DeskCursorHost` wraps the whole workspace in `deskCursor()`, which reads the global `HoverTargets.count`. Every `PressIndication(hover = true)` in the editor increments that state on enter and decrements on exit, so hovering any button invalidates the editor root, recomposing the rail, preview, timeline, and inspector.
- **Fix:** Move the hand/default cursor decision into a small `Modifier.Node` or a leaf `pointerHoverIcon` whose state read is local to that node. Replace the global counter with a `MutableState<PointerIcon>` updated by hover nodes, or use Compose's built-in hand cursor on the interactive widgets instead of a root-wide policy.
- **Impact:** high
- **Effort:** M

## 29. Prevent side panels from overflowing narrow editor windows

- **File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskWorkspace.kt:166-168`
- **Problem:** `inspectorNow` is coerced at least to `InspectorMin` (384 dp) even when `room - inspectorNow` is negative, and `libraryNow` at least to `LibraryMin`. Near the minimum window width the preview column is squeezed to zero and panels clip off-screen.
- **Fix:** Compute a hard budget from actual rail/meter/divider widths, allow both panels to collapse into their rails when the budget is below `LibraryMin + InspectorMin + MinPreview`, and clamp panel widths to `room - MinPreview` rather than to their minimums.
- **Impact:** medium
- **Effort:** M

## 30. Suspend the preview under full-window editor overlays

- **File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskWorkspace.kt:208-219`
- **Problem:** Full-window overlays (`EffectBrowser` at 208, `EditorTools` at 217, `DrawingEditor` at 219) are composed on top while `Preview` and the render/playback loop stay active underneath. During playback this keeps decoding and uploading frames that are completely covered and cannot receive input.
- **Fix:** When a full-window overlay is open, skip composing `Preview` or pause engine playback/preview updates, and restore the previous playing state on close. A single `fullScreenOverlay` flag can drive both the composition and the engine.
- **Impact:** medium
- **Effort:** M

## 31. Decode help screenshots at their display width

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpPage.kt:219-222`
- **Problem:** `HelpPicture` loads the entire encoded file and decodes it at full resolution even though it is displayed at most 560 dp wide. A help page with several retina screenshots decodes many megapixels and keeps them alive in the lazy list.
- **Fix:** Decode with Skia `Codec`/`BitmapFactory` sample sizes targeting `560 * density`, and cache by `(file, targetWidth)`. Reuse the decoded bitmap for repeated visits to the same page.
- **Impact:** medium
- **Effort:** M

## 32. Precompute help asset paths outside composition

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpPage.kt:273-275,301`
- **Problem:** `fileFor(page)` performs filesystem lookups during composition, and `imageFile(block.src)` calls `resolve`, `canonicalFile`, and `isFile` for every visible picture item. Scrolling a help page repeats those checks and can hit the disk on the UI thread.
- **Fix:** Resolve the page file and image source map once when `helpBlocks` loads (already on `Dispatchers.IO`), store validated absolute paths in the block model, and have `HelpPicture` just read the cached file.
- **Impact:** low
- **Effort:** S

## 33. Prepare the video viewer asynchronously

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/export/DeskMediaViewer.kt:147`
- **Problem:** `MediaPlayer().apply { setDataSource(...); prepare() }` runs inside a `remember` during composition, so opening the viewer blocks the UI thread until the media is prepared. Large or network-backed files can stall for hundreds of milliseconds or longer.
- **Fix:** Create the player and call `prepareAsync()` on `Dispatchers.IO`, expose a loading/error state, and start playback when prepared. Release the player on `DisposableEffect`.
- **Impact:** high
- **Effort:** M

## 34. Stream/downscale images in the media viewer

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/export/DeskMediaViewer.kt:128`
- **Problem:** `file.readBytes()` loads the entire encoded image into a byte array, then `Image.makeFromEncoded` decodes it at full resolution for a viewer that is at most window-sized. A 50 MP photo holds both the encoded bytes and the full bitmap in memory.
- **Fix:** Use a Skia `Codec` over a file stream and `readPixels` at the target size, or `BitmapFactory` with `inSampleSize`; close the bitmap when the page changes. Reuse the 1280-side limit already used for video.
- **Impact:** high
- **Effort:** M

## 35. Load only the active template sub-tab

- **File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:585-586`
- **Problem:** Both `savedTemplates` and `savedPresets` start `produceState` loaders as soon as the Templates section opens, regardless of whether the Templates or Presets sub-tab is selected. Every `version`, `rev`, or `PresetSharing.revision` change re-reads both lists from disk.
- **Fix:** Key the loaders by the active `sub` value, or hoist a single cached repository snapshot that is refreshed only when its revision changes. The inactive list's count and delete-all state can be loaded lazily when its tab is opened.
- **Impact:** low
- **Effort:** S
