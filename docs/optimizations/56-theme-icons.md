# Theme, colour system and icon/vector loading

Read-only performance audit of the theme/palette code, the `*Icons` vector objects and the bitmap/vector assets used by them. Line numbers refer to the current working tree.

1. **One global `Palette` state makes every colour write an app-wide recomposition**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/Am.kt:493` (`Am.palette` is a single `mutableStateOf(Palette)`), `Am.kt:504-572` (all 64 colour getters read it), `shared/kotlin/app/absentmotion/ui/theme/Motion.kt:374` (a new palette is assigned for every fade frame).
   - **Problem:** every composable, `drawBehind`, `Canvas` and `remember` key that reads any `Am.*` value observes the same state object. Replacing the whole palette invalidates the complete UI tree, not just the colours that changed. A 400 ms theme fade therefore recomposes the editor, timeline, home screen and every visible panel about 25 times.
   - **Fix:** store colours in an indexed array/list of `mutableStateOf` values and give each UI area a `CompositionLocal` over the palette; during a theme transition cross-fade two prebuilt palette layers with `graphicsLayer` instead of mutating 64 states. At minimum, give `Palette` a revision id and expose per-field states so `Am.TopBar` does not invalidate readers of `Am.HomeBg`.
   - **Impact:** high. **Effort:** L.

2. **Theme fade allocates two palette maps, a third map and a full `Palette` on every frame**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/Motion.kt:370-374` (`from.toMap()`, `to.toMap()`, `start.mapValues { ... }`, `Palette.from(...)` inside `Animatable.animateTo`).
   - **Problem:** each frame builds two 64-entry `LinkedHashMap`s, a 64-entry intermediate map, 64 `Color` lerps and another 64-field `Palette`. That is several KB of short-lived objects per frame during the transition, on the UI thread, in addition to the recomposition cost.
   - **Fix:** add `fun lerp(from: Palette, to: Palette, t: Float): Palette` that assigns the 64 fields directly, or keep a parallel `LongArray`/`ColorArray` and lerp the array in place. Do not round-trip through string-keyed maps for animation.
   - **Impact:** high. **Effort:** M.

3. **`Palette.from` performs 64 string-keyed map lookups on every build**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/Am.kt:211-276`; called from `Motion.kt:374`, `Themes.kt:72`, `AppSettings.kt:54`, `ThemeMaker.kt:129`.
   - **Problem:** each palette construction looks up every colour by name and applies a nullable fallback (`colours["TopBar"] ?: base.TopBar`, etc.), plus two extra comparisons for `SelectionBorder`/`SelectionHandle` at lines 274-275. This runs on every fade frame, every accent drag and every theme change, although palettes are fixed-shape records.
   - **Fix:** back `Palette` with an indexed `Color` array and expose named getters over indices; add `fun fromArray(colours: Array<Color>, base: Palette)` and a `lerp` path that never touches `Map<String, Color>`. Keep the string map only for theme-file import/export.
   - **Impact:** high. **Effort:** M.

4. **Every theme frame recreates the shared `PressIndication` and resets clickable nodes**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:325-326`; `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:559-560`; `shared/kotlin/app/absentmotion/ui/editor/desk/DeskWorkspace.kt:104`; `shared/kotlin/app/absentmotion/ui/theme/Motion.kt:374`.
   - **Problem:** `remember(Am.PressEditor, softPress)` and `remember(Am.PressHome)` create a new `PressIndication` whenever the palette frame changes and then replace `LocalIndication`. Every clickable's indication node detaches and reattaches, losing press/hover state and re-registering with `HoverTargets`. During a fade this happens to every interactive control on screen, roughly 25 times.
   - **Fix:** keep one `PressIndication` instance whose tint is read from a state inside `PressNode.draw`, or add a `update(tint)` method to the node. Key the `remember` on a stable id (light/dark flag or palette revision) and update the colour in place rather than replacing the indication.
   - **Impact:** high. **Effort:** M.

5. **The window background is replaced on every palette frame**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:318-319` (`LaunchedEffect(homeBg) { window.setBackgroundDrawable(ColorDrawable(homeBg.toArgb())) }`).
   - **Problem:** `homeBg` changes continuously during `ThemeFade`, so `LaunchedEffect` cancels and restarts every frame, allocates a new `ColorDrawable` and calls `setBackgroundDrawable`. That can invalidate the whole window surface while the Compose tree is already recomposing.
   - **Fix:** update the window background only when the fade completes, or install one background drawable that reads a colour state during draw. Key the effect on a stable palette revision/finished flag instead of the animated colour value.
   - **Impact:** medium. **Effort:** S.

6. **`TimelineStyles` is rebuilt on every palette frame**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:320` (`remember(Am.palette, font)`), styles at `Timeline.kt:294-302`.
   - **Problem:** a new `Palette` changes the key every fade frame, recreating seven `TextStyle`s and their colour/font copies, then recomposing the timeline (one of the heaviest screens) for colour-only changes. The timeline also holds 64 `Am` reads and multiple `rememberVectorPainter`s.
   - **Fix:** key the style object on the actual colours used, or split static typography (font, size, weight) from animated colour and pass colours into the draw scope. A `TimelineStyles` with stable text layout and per-field colour updates avoids rebuilding the whole object.
   - **Impact:** high. **Effort:** M.

7. **Desk folder tiles build a new gradient `ImageVector` per tile and per palette frame**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskFolderIcon.kt:20-39`; call sites `shared/kotlin/app/absentmotion/ui/editor/desk/DeskFolders.kt:68`, `109`, `130`.
   - **Problem:** each folder row/tile calls `deskFolderIcon`, parsing four base path strings (seven when pinned) and creating two gradient brushes. `remember(accent, lit, deep, badge, pinned)` is keyed by colours, so every palette frame rebuilds a separate vector for every visible folder even though all folders share the same colours. A grid of N folders multiplies the parse/gradient work by N.
   - **Fix:** cache the folder vector once per `(accent, lit, deep, badge, pinned)` at screen level, or draw one static folder geometry and pass the colours/gradient to the draw call. During a palette transition, keep the previous vector until the fade settles.
   - **Impact:** medium-high. **Effort:** M.

8. **`Accents.apply` recomputes the accent hue/saturation for every derived colour**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/Themes.kt:111-123`; `hueAndSaturation` at `Themes.kt:94-107`.
   - **Problem:** `apply` calls `shade` four times (lines 121-122). Each `shade` recomputes `hueAndSaturation(accent)` and the target lightness, so the same accent HSL conversion is repeated four times on every accent change and every palette rebuild.
   - **Fix:** compute `(h, s)` once in `apply`, compute each target lightness once, and call `Color.hsl` four times; or cache the four derived accent variants in a small map keyed by accent ARGB.
   - **Impact:** low-medium. **Effort:** S.

9. **`Palette` equality walks all 64 colours on theme and timeline paths**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/Am.kt:10` (`data class Palette`); `shared/kotlin/app/absentmotion/ui/theme/Motion.kt:368-369` (`from == to`); `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:320` (palette used as a `remember` key).
   - **Problem:** generated `equals`/`hashCode` compare up to 64 `Color` fields. `ThemeFade` compares the full palette once per change and `remember(Am.palette, font)` compares it every time the timeline recomposes, including every frame of a fade.
   - **Fix:** add a monotonically increasing `revision`/`id` to `Palette` and use it for identity in `remember` keys and fade short-circuits; keep structural equality only for tests/theme comparison.
   - **Impact:** low-medium. **Effort:** S.

10. **Luminance-derived palette getters recompute gamma math on every read**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/Am.kt:495-502`; hot caller `shared/kotlin/app/absentmotion/ui/export/ExportPreview.kt:405-406`; `shared/kotlin/app/absentmotion/ui/export/ExportDone.kt:36-49`.
    - **Problem:** `editorIsLight`, `homeIsLight` and `navyIsLight` call `Color.luminance()` (three channel gamma conversions) on every access. `OnScrimAccent` calls `homeIsLight`; `DoneBg`, `OnDone`, `OnDoneAccent` and `DoneButton` each call `navyIsLight`. `ExportPreview` reads `Am.OnScrimAccent` twice inside a `Canvas` draw, so scrubbing computes the same luminance repeatedly.
    - **Fix:** compute the light/dark booleans once when a `Palette` is built and store them (or a small derived `PaletteFacts` on the palette); store `Done*`/`OnScrimAccent` as resolved colours instead of derived getters. Never call `luminance()` from a draw scope.
    - **Impact:** medium. **Effort:** S.

11. **`Accents.on` computes the candidate contrast twice**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/Themes.kt:86-92`.
    - **Problem:** `on(colour)` calls `contrast(colour, Dark)` and `contrast(colour, White)`. Each `contrast` calls `luminance()` on `colour` and on the comparison colour, so the accent's luminance is calculated twice and the constants `Dark`/`White` are recalculated every call. `on` runs for every accent application.
    - **Fix:** compute `val l = colour.luminance()` once, precompute the luminance of `Dark`/`White` as constants, and add a `contrast(lumaA, lumaB)` overload; keep the existing public function for callers that only have colours.
    - **Impact:** low. **Effort:** S.

12. **Accent drag mutates the global palette, and a custom theme is re-read from disk per pointer move**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:878-886` (line 880 calls `settings.showAccent(v)` while dragging); `shared/kotlin/app/absentmotion/library/AppSettings.kt:61-73`; `shared/kotlin/app/absentmotion/ui/theme/Themes.kt:60-72`.
    - **Problem:** `showAccent` calls `look(value)`, which calls `Themes.palette(context, themeState, systemDarkState)`. For `Themes.CUSTOM`, `Themes.palette` calls `Themes.custom(context)`, which reads and parses `files/themes/custom.json` (up to 64 KB) every time. The same pointer event then builds a new `Palette` and replaces the global state, recomposing the entire app. Dragging on a custom theme therefore does disk I/O, JSON parsing, palette construction and full-tree recomposition per move.
    - **Fix:** cache the parsed custom theme (see point 14); preview the accent locally inside the picker using a local `Palette`/`CompositionLocal`, and commit to `AppSettings` once on drag end. If live preview is required, update only the accent-dependent drawables at frame rate, not the global palette.
    - **Impact:** high. **Effort:** M.

13. **Theme Maker applies every colour-wheel move to the whole app**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/ThemeMaker.kt:120-129` (initial map and `show()`); `ThemeMaker.kt:196-200` (`FullColorPicker` callback calls `show()` on every change).
    - **Problem:** each pointer move assigns `Am.palette = Palette.from(colors)` (line 129), constructing a 64-field palette and invalidating every screen behind the dialog. The picker also redraws itself, so one drag produces a full app recomposition per event and fights the palette-wide theme fade mechanism.
    - **Fix:** keep a local preview palette inside `ThemeMaker` (provided through a local `CompositionLocal` or a preview composable) and update it at most once per frame; write `Am.palette` only when the picker closes or the user saves. Alternatively debounce the callback until `onValueChangeFinished`.
    - **Impact:** high. **Effort:** M.

14. **The custom theme file is read and parsed on every `Themes.palette(CUSTOM)` call**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/Themes.kt:60-72` (`custom` reads `themes/custom.json`; `palette` calls it for `CUSTOM`); callers include `AppSettings.kt:54`, `AppSettings.kt:73`, `ThemeMaker.kt:124`, `Themes.kt:71`.
    - **Problem:** there is no cache or file-stamp check. Every theme/accent resolution, startup, settings accent swatch refresh and Theme Maker open re-reads the file and runs `ThemeFile.parse`/`JSONObject` again on the caller thread (usually the UI thread). A 64 KB theme with many device overrides is parsed repeatedly for an unchanged file.
    - **Fix:** add a process-wide `ThemeCache` keyed by `(file.length, file.lastModified)` and return the parsed `Theme`; invalidate it in `Themes.import` and after deleting the custom theme. Parse on `Dispatchers.IO` for the first load and keep the name/palette together.
    - **Impact:** high. **Effort:** S.

15. **`AppSettings` loads and parses the custom theme twice at construction**
    - **Evidence:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:46-59` (line 48 `Themes.custom` for the name, line 58 `show(look())`); `AppSettings.kt:73` (`themeAccent` calls `Themes.palette` again).
    - **Problem:** with a custom theme, the constructor calls `Themes.custom` once for `customThemeState`, then `look()` resolves `Themes.CUSTOM` and calls `Themes.custom` a second time. Any later `themeAccent` read parses it a third time. Startup pays multiple file reads and JSON parses on the main thread.
    - **Fix:** load one `Theme` instance in the constructor, derive `customThemeState` from it and pass its palette (and per-device palette) to `show()`. Store it in a field until the theme is re-imported.
    - **Impact:** medium. **Effort:** S.

16. **Importing a theme parses it twice and rereads the file it just wrote**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/Themes.kt:74-79` (`ThemeFile.parse`, then `writeAtomically`); `shared/kotlin/app/absentmotion/library/AppSettings.kt:379-383` and `350-357` (`importTheme` sets `theme = CUSTOM`, whose setter calls `show(look())`).
    - **Problem:** `Themes.import` already has the parsed `Theme`, but `AppSettings.importTheme` uses only its name. Setting the theme then resolves `CUSTOM` by reading and parsing the file that was just written, so an import does two JSON parses plus a write and read.
    - **Fix:** have `Themes.import` return/accept the parsed `Theme` and seed the theme cache with it before setting `theme`; make the `theme` setter resolve from the cache. If the theme is imported from text, no disk read is needed at all.
    - **Impact:** medium. **Effort:** S.

17. **Built-in device overrides are merged into a full palette on every resolve**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/Themes.kt:70-72`; override table `shared/kotlin/app/absentmotion/ui/theme/Am.kt:486-488`.
    - **Problem:** `BuiltInDevices` stores only the two changed colours for LightGreen/tablet, but every resolution calls `Palette.from(it, base)`, which runs the full 64-lookup merge. This repeats on each theme change and accent change for tablet users.
    - **Fix:** precompute a complete `Palette` per `(theme, device)` at initialization (or use `base.copy(Panel = ..., PanelInset = ...)` for the two overrides); resolve by direct map lookup.
    - **Impact:** low. **Effort:** S.

18. **Theme settings rebuild the theme list and labels on every read**
    - **Evidence:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:366-370` (`themes` builds a new list with `txt`/`builtInThemeName`); `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:768-769` (`themeLabel.text()` and then `settings.themes`).
    - **Problem:** opening the theme picker calls `themes` twice per composition: once inside `themeLabel` and once for the loop. Each call allocates a five-element list, four `UiText` wrappers and localized names; the custom entry is also rebuilt.
    - **Fix:** cache the list by `(customThemeState, language)` and expose `themeLabel` from the same cached list; in the picker, iterate one `remember`ed value.
    - **Impact:** low. **Effort:** S.

19. **`ChromeIcons` parses all 48 vectors on the first top-bar icon**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/ChromeIcons.kt:68-150` (48 `val`s), helper `ChromeIcons.kt:155-164`; first access `shared/kotlin/app/absentmotion/ui/editor/EditorTopBar.kt:111`.
    - **Problem:** `ChromeIcons` is a Kotlin `object`, so initializing `Exit` runs every initializer in the object: 48 `ImageVector.Builder` chains and `addPathNodes` calls for all top-bar, add-menu, tab and editing icons. The top bar only draws a handful at once, yet the first editor frame pays for icons such as `Model3d`, `ImportSvg` and `PasteStyle`.
    - **Fix:** change each icon to `val X by lazy { icon(...) }` (or split the object into `TopBarIcons`, `AddMenuIcons`, `EditIcons`) so only icons actually drawn are parsed; optionally prewarm the visible set on `Dispatchers.Default` after the first frame.
    - **Impact:** medium-high. **Effort:** M.

20. **`PanelIcons` builds 58 vectors when any panel icon is shown**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/PanelIcons.kt:12-95` (58 `val`s), helper `PanelIcons.kt:102-113`; first access e.g. `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:39`.
    - **Problem:** the first layer thumbnail or panel tab initializes the whole object, parsing every animal/speed icon, colour tool, fill type and transform tab icon. Most panels never display most of these, but the entire path data (about 12.8 KB of source) is parsed and retained on first use.
    - **Fix:** make each property lazy, or split speed/colour/fill/transform sets into separate objects. A panel should parse only its own tab icons; speed icons should load when the speed sheet opens.
    - **Impact:** high. **Effort:** M.

21. **`HomeIcons` parses all 45 vectors on the first home-screen icon**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/HomeIcons.kt:12-76` (45 `val`s), helper `HomeIcons.kt:84-95`; first access `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:389`.
    - **Problem:** the first `HomeIcons.Menu` initializes every home, tab, tool, crop and project icon, including icons for menus and screens that are not visible yet. Home is the first screen after launch, so this work lands on the startup/first-frame path.
    - **Fix:** lazy per icon and group the three tab on/off variants so only the active tab set is parsed. Prefetch the remaining home icons on a background dispatcher after the first frame.
    - **Impact:** high. **Effort:** M.

22. **The secondary icon objects eagerly parse about 90 vectors on first use**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/SelectionIcons.kt:11-44`; `shared/kotlin/app/absentmotion/ui/editor/TextIcons.kt:11-45`; `shared/kotlin/app/absentmotion/ui/editor/DrawingIcons.kt:12-140`; `shared/kotlin/app/absentmotion/ui/editor/effects/EffectIcons.kt:11-32`; `shared/kotlin/app/absentmotion/ui/camera/CameraIcons.kt:11-26`; `shared/kotlin/app/absentmotion/ui/export/ExportIcons.kt:11-53`; `shared/kotlin/app/absentmotion/ui/editor/AudioIcons.kt:13-31`.
    - **Problem:** each object has the same eager `object` initialization. Opening the drawing editor parses all 21 `DrawingIcons`; entering multi-select parses 11 align/group icons; opening export parses all 19 export icons. These events are user-driven and often happen while an editor frame is already under load.
    - **Fix:** use per-property lazy initialization in all these objects, or a shared `IconSet` with lazy entries. Split lists such as `SelectionIcons.Align` so the first selected layer does not parse every align/distribute icon.
    - **Impact:** medium. **Effort:** M.

23. **The Discord brand path is parsed on every home start even when no Discord link is shown**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/home/HomeIcons.kt:18` (a 1,451-character path in the same object).
    - **Problem:** because `HomeIcons` is an eager object, the large Discord logo path is parsed and its `PathNode` list retained whenever any home icon is used. Discord is only needed by the community/about link, not by the project list.
    - **Fix:** move brand/social logos to a separate `BrandIcons` object (or a lazy property) that is initialized only when the Discord row is composed; keep the home icon object to UI glyphs.
    - **Impact:** low-medium. **Effort:** S.

24. **The same icon geometry is defined and parsed in two or three objects**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/ChromeIcons.kt:70,76,130,132,149`; `shared/kotlin/app/absentmotion/ui/editor/PanelIcons.kt:48,54`; `shared/kotlin/app/absentmotion/ui/home/HomeIcons.kt:15-16,21,27,44,46`; `shared/kotlin/app/absentmotion/ui/export/ExportIcons.kt:12-15`; `shared/kotlin/app/absentmotion/ui/editor/TextIcons.kt:19`; `shared/kotlin/app/absentmotion/ui/editor/effects/EffectIcons.kt:13`; `shared/kotlin/app/absentmotion/ui/editor/TimelineIcons.kt:21-23`.
    - **Problem:** `Back`, `More`, `ChevronDown`, `ChevronRight`, `Close`, `Pencil`, `Link`, `Search`, `Eye`/`EyeOff`, `Trash`/`Delete` and `Duplicate` are redefined in multiple icon objects. Each copy is parsed into separate `ImageVector`/`PathNode` graphs, each copy can drift in stroke width/fill rule, and all copies increase code size and runtime icon memory.
    - **Fix:** create one internal `AppIcons` registry with a single definition per geometry and let screen objects expose aliases with the required size/stroke parameters. Share the `ImageVector` instance wherever the visual parameters are identical.
    - **Impact:** medium. **Effort:** M.

25. **Icons that need a fill and a stroke parse the same path string twice**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/ChromeIcons.kt:83` (`Play`), `ChromeIcons.kt:85-87` (`Pause`); `shared/kotlin/app/absentmotion/ui/editor/PanelIcons.kt:32` (`StarFilled`); `shared/kotlin/app/absentmotion/ui/editor/TextIcons.kt:28-35` (`ViewAll`), `TextIcons.kt:36-45` (`FilledStar`); `shared/kotlin/app/absentmotion/ui/home/HomeIcons.kt:49` (`CropFill`).
    - **Problem:** the builder receives the identical `d` string once for `fill` and once for `stroke`, so `addPathNodes` parses it twice and stores two duplicated path-node lists. `ViewAll` and `FilledStar` literally repeat the same long literal in two `addPath` calls. This doubles parse work and retained node objects for those icons.
    - **Fix:** parse the path once into `val nodes = addPathNodes(d)` and call `addPath(nodes, fill = ...)` and `addPath(nodes, stroke = ...)`, or use one `addPath` with both fill and stroke when the geometry is closed. For the duplicated literals, hoist a private `const val`/`val nodes`.
    - **Impact:** low-medium. **Effort:** S.

26. **`TimelineIcons` keeps an unbounded colour-keyed vector cache that grows during fades**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/TimelineIcons.kt:19-34` (`HashMap<Pair<String, Color>, ImageVector>`, `getOrPut("Eye" to c)`); callers `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:321-323`.
    - **Problem:** the key includes the exact `Color` value. `ThemeFade` produces a new `Color` for every frame, and the timeline asks for five icons on every recomposition, so a visible timeline accumulates a new `ImageVector`, five new `Pair`s and a new tint per frame. The map is never bounded or cleared, so old palette colours stay for the process lifetime.
    - **Fix:** key the cache by a stable tint role plus `Palette` revision, or cache one vector per icon and rebuild it when the effective palette changes; clear the old entries on palette swap. Prefer pre-tinting in the draw path with a bounded one-entry cache for the current palette.
    - **Impact:** medium. **Effort:** S.

27. **`EasingIcons` parses path data inside `Canvas` draw lambdas**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingIcons.kt:28` (`svg()` creates `PathParser`), used at `EasingIcons.kt:39` (`ReverseIcon`) and `EasingIcons.kt:49` (`ChevronIcon`); usage `EasingPanel.kt:147,255`.
    - **Problem:** `svg(REVERSE_ARROWS)` and `svg(CHEVRON_*)` run inside the `DrawScope` block, so every redraw re-parses the path string and allocates a new `Path`/`PathNode` list. Redraws happen when the easing sheet recomposes, when the user steps presets, and on every theme-fade frame while the sheet is open.
    - **Fix:** hoist the parsed `Path` to a top-level `private val` (or `remember` it per composable) and reuse it in `drawPath`; `Path` is immutable for drawing after construction. Do the same for any other `svg()` calls in draw code.
    - **Impact:** medium. **Effort:** S.

28. **`PreviewMode` parses glyphs during composition and draws, and runs `Path.combine` per recomposition**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/PreviewMode.kt:121` (`svg()` helper), `147` (`GridIcon` draw), `153-154` (`SoloIcon` parses two paths and `Path.combine`), `165` (`CameraIcon` composition), `180` (`CanvasZoomIcon` draw); usage `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:624`.
    - **Problem:** `SoloIcon` rebuilds two paths and performs a boolean `Path.combine` every time the panel recomposes; `CameraIcon` parses the selected video glyph on composition; `GridIcon` and `CanvasZoomIcon` parse inside `DrawScope`. A theme fade or any preview-mode state change repeats this work; `Path.combine` is especially expensive relative to the tiny 25 dp icon.
    - **Fix:** define top-level `Path` constants for `GRID_GLYPH`, `VIDEO_GLYPH`, `VIDEO_OFF_GLYPH` and `ZOOM_GLYPH`; in `SoloIcon`, `remember` the combined path (keyed by nothing, since the geometry is constant) or precompute it at class load. Draw only cached paths.
    - **Impact:** medium-high. **Effort:** S.

29. **`MediaIcons` allocates a new `Path` on every draw**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/MediaIcons.kt:24-35` (`MediaAlbumArrow`, `MediaPlayIcon`).
    - **Problem:** both canvas icons construct a `Path` and issue `moveTo/lineTo` inside the draw lambda. Media grids redraw while scrolling and while selection changes, so these allocations repeat for every visible cell on every invalidation.
    - **Fix:** build the path once with `remember` (or use a top-level path scaled in the draw scope) and only recompute if the size-dependent coordinates require it; alternatively use `drawLine`/`drawPath` with a cached path per size bucket.
    - **Impact:** low-medium. **Effort:** S.

30. **`LayerParentIcon` recreates a dashed `PathEffect` on every draw**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/ChromeIcons.kt:167-181`, especially `ChromeIcons.kt:173` (`PathEffect.dashPathEffect(floatArrayOf(...))`).
    - **Problem:** the dash interval array and native `PathEffect` are allocated inside the `Canvas` draw block. Selection/parent controls redraw during drags and palette fades, causing repeated native effect creation for a static 40 dp badge.
    - **Fix:** `remember(density)` the `PathEffect` and dash array outside the draw, or draw the dashes with precomputed line segments. Keep the rest of the canvas drawing colour-only.
    - **Impact:** low. **Effort:** S.

31. **`PanelIcon` creates a separate colour animation for every icon**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:115-117` (`animatedColor(tint)`); helper `shared/kotlin/app/absentmotion/ui/theme/Motion.kt:75` (`animateColorAsState`).
    - **Problem:** every `PanelIcon` owns an `animateColorAsState` state and frame callback. A panel with dozens of icons creates dozens of independent animations; when a tint changes (selection, enable state, theme fade), each icon starts its own 150 ms tween. During a fade the target changes every frame, so each icon continuously restarts a tween and trails the palette.
    - **Fix:** animate one tint at the panel/row root and pass the resulting `Color` into `Icon`; keep `PanelIcon` as a plain tinted icon. During a palette transition, use the final colour (or a single shared animated value) instead of per-icon animations.
    - **Impact:** medium-high. **Effort:** M.

32. **`BarButton` applies an alpha draw node even when the button is enabled**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/ChromeIcons.kt:48-64`, specifically `ChromeIcons.kt:49` (`modifier.tutorialGuard().alpha(if (enabled) 1f else DimAlpha)`).
    - **Problem:** `Modifier.alpha` adds an alpha element/draw-layer node to every bar button, including the enabled ones that are the common case. The editor top bar, home top bar and desk chrome instantiate many `BarButton`s; enabled buttons pay for a layer node and alpha draw routing for a constant 1.0 value.
    - **Fix:** apply `.alpha(DimAlpha)` only in the disabled branch (`if (enabled) Modifier else Modifier.alpha(DimAlpha)`) and keep the enabled path as plain `Icon`/`Modifier`. This also avoids an unnecessary layer when the icon is already opaque.
    - **Impact:** low. **Effort:** S.

33. **Tool logos are re-read from disk on every `ProjectToolsPreview` recomposition**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AddPopup.kt:355-359` (line 359 calls `toolLogo(it)` inside the composable); `shared/kotlin/app/absentmotion/ui/home/UserTools.kt:113-115` (`logo()` reads `logo.svg` and decodes it); `shared/kotlin/app/absentmotion/tools/custom/ToolLogo.kt:21-25`.
    - **Problem:** `ProjectToolsPreview` maps over user tools on every recomposition and calls `toolLogo`, which reads the whole `logo.svg` and converts it to a string before `ToolLogo.parse` can hit its cache. The preview is shown in the Add popup and can recompose while the popup is measured or its parent updates, so the same small files are read and UTF-8 decoded repeatedly.
    - **Fix:** cache the parsed `ImageVector` per tool hash (as `AddPopup.kt:265` already does) and build a `remember(userTools)` map in `ProjectToolsPreview`; in `InstalledTool.logo`, check a `(path, size, mtime)` cache before reading bytes. Persist the icon vector on the installed-tool record if it is immutable.
    - **Impact:** medium. **Effort:** S.

34. **The effect thumbnail cache is an 8 MB decoded-bitmap LRU over hundreds of 128–512 px images**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:485-496` (`LruCache<String, BitmapDrawable>(8 shl 20)`, `allocationByteCount`); loader `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:91-97` (`readBytes()` then `ImageDecoder`/`BitmapFactory`); asset folder `shared/assets/effects/thumb` (hundreds of WebP/AVIF files).
    - **Problem:** every cache miss reads the complete compressed asset and decodes it at full resolution; the LRU stores only `BitmapDrawable`s and is limited to 8 MB. A single effect grid can show dozens of tiles, so scrolling a category evicts most of the cache and forces repeated decode/GC. Animated images are not stored in this cache at all and are re-created when the tile is recomposed.
    - **Fix:** cache decoded thumbnails at the tile size (use `ImageDecoder.setTargetSize`/`BitmapFactory.Options.inSampleSize`), raise the budget to the measured working set, and keep compressed bytes as a small secondary cache. For animated assets, keep one `AnimatedImageDrawable` per visible tile and stop it off-screen.
    - **Impact:** medium-high. **Effort:** M.

35. **`EffectHero` keys its decode on the whole `EffectCatalog` object**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:899-905` (`produceState(..., catalog, effect.key)` and `catalog.bytes(effect.hero)`).
    - **Problem:** `EffectCatalog` is a large data class containing definitions, maps and sets; any `copy` that changes runtime status, added-effect placement or a loaded flag makes the key unequal and restarts the hero decode. `catalog.bytes` then reopens and reads the full hero asset. The effect browser copies the catalog for status/placement changes, so an unchanged hero can be decoded multiple times.
    - **Fix:** key the `produceState` on `effect.hero` plus a lightweight catalog revision (or the hero byte stamp), not the whole catalog; cache the decoded hero in the same bitmap LRU and read bytes once on IO. Keep catalog mutations from invalidating unrelated heroes.
    - **Impact:** medium. **Effort:** S.
