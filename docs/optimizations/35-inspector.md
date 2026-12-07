# Inspector Panels and Tool Sheets: 35 Optimization Points

Read-only audit of `shared/kotlin/app/absentmotion/ui/editor/panels/*.kt`. Line references are to the current working tree. No builds or tests were run; findings are from static inspection of composition, gesture, draw, and state paths.

## 1. Border rows reuse `remember` slots across items

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/BorderShadowPanel.kt:395`

**Problem:** Inside `borders.forEach`, `remember { MutableTransitionState(!isOpen) }` has no key. `forEach` identity is positional, so after adding or removing a border the state slot is reused by a different border; `targetState` is also assigned during composition. The wrong row can start expanded/collapsed, and the composition-phase state write schedules an extra pass.

**Fix:** Wrap each iteration in `key(b.index)` (or a stable border id) and use `remember(b.index) { MutableTransitionState(!isOpen) }`; move `targetState = ...` into `SideEffect(isOpen)` or `LaunchedEffect(isOpen)`.

**Impact:** Reorder/add/delete stops replaying expand/collapse on unrelated rows and removes a composition-phase state mutation.

**Effort:** S

## 2. Every border row runs three animations plus a Crossfade

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/BorderShadowPanel.kt:400`

**Problem:** Each border card creates `animateFloatAsState` for the chevron (400), `animateColorAsState` for the header (401), a `Crossfade` for header contents (404), and an `AnimatedVisibility` for the body (396). The Crossfade keeps both header branches composed during every expansion, and the header/chevron animations run even while the row is collapsed.

**Fix:** Drive chevron rotation and header colour from one `updateTransition(isOpen)`; replace the `Crossfade` with a plain `if (isOpen)` and let the existing `AnimatedVisibility` own the body transition.

**Impact:** Fewer animation clocks and one less subcomposition per border row; cheaper list rendering when many borders are present.

**Effort:** M

## 3. Color-fill palette grid recomposes on every picker drag

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/ColorFillPanel.kt:265`

**Problem:** `PaletteView(state, argb, onColor)` reads the changing `argb`, rebuilds `palettes.swatches(saved)`, and composes every swatch in a fixed 591×270 scroll box. Every drag sample recomposes the whole grid (potentially hundreds of swatches) even though only the header/readout depends on the live colour.

**Fix:** Split the header from a remembered `PaletteGrid(swatches, onPick)`. Have `onPick` read the current alpha through `rememberUpdatedState`, remember the swatch list on `(saved, chosen)`, and use `LazyVerticalGrid` for the grid.

**Impact:** Pointer-move work drops from O(swatches) composition to the header only; large palettes stay responsive.

**Effort:** M

## 4. Mini picker rebuilds 13 hue colours inside draw

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/ColorFillPanel.kt:385`

**Problem:** `drawPicker` builds `List(13) { Color(HSVToColor(...)) }` inside the `DrawScope` lambda on every draw. The mini picker redraws on each drag sample, so the same static ring colours are recreated and re-converted continuously.

**Fix:** Hoist the hue ring colours to a private top-level list (or a `remember`ed value) and reuse it; only the pure hue for the current `hsva.h` varies per frame.

**Impact:** Removes 13 native HSV conversions and a list allocation per picker frame.

**Effort:** S

## 5. Easing graph evaluates 201 native samples per drag event

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:184`

**Problem:** `remember(easing) { NativeEngine.ease(easing.toString(), FloatArray(201) { ... }) }` recomputes whenever the handle drag calls `setEasing`. Each pointer sample therefore formats the easing, evaluates 201 native samples, recomputes handles, and recomposes the full graph. 201 points are unnecessary while the handle is moving.

**Fix:** While a handle drag is active, sample ~65 points (or draw cubic beziers directly from control points); resample at 201 on gesture end. Keep the sample array and handles in one remember keyed by a settled easing value.

**Impact:** Roughly 3× less native curve work during the most interactive easing operation.

**Effort:** M

## 6. Shape parameter drags re-parse the layer property at least twice per event

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EditShapePanel.kt:116`

**Problem:** `ShapeEdit.change` calls `numbers(l, param)` (split, trim, `finiteFloat`, `FloatArray`) inside each `editSelected`. `RulerSpinner` also invokes `atLimit` before applying each delta, and `atLimit` calls `live` → `numbers` again. Each pointer sample parses the same prop string at least twice and allocates arrays.

**Fix:** Cache the live values in the existing `drag` array on `onStart`, mutate the active component per delta, and write the formatted pair directly. Base `atLimit` on the cached values rather than re-reading the layer.

**Impact:** Removes repeated string parsing and array allocation from every shape-panel drag sample.

**Effort:** M

## 7. Effect settings re-read every property and re-filter sections per recomposition

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectSettings.kt:135`

**Problem:** Every recomposition (each drag sample) runs `definition.shown` for all params, builds `visible` and `shown`, counts tall rows, allocates `drawn`, re-filters `visible` for every section, and calls `raw(param)`. `raw` resolves `effectProperty(param.id)` with a linear child scan per row, so a 50-parameter effect does O(P) property scans plus O(P×sections) filtering per frame.

**Fix:** Build one remembered snapshot keyed on `(definition, instance, layer.t, openSections)` that evaluates `shown` once, groups non-header params by section, and maps `param.id → current text`. Iterate that snapshot for drawing.

**Impact:** Complex effect editing becomes linear per frame instead of repeatedly rescanning params and effect children.

**Effort:** M

## 8. Numeric rows allocate BigDecimal just to derive decimals

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectSettings.kt:302`

**Problem:** `param.step.toBigDecimal().stripTrailingZeros().scale()` runs for every numeric row on every recomposition, followed by percent adjustment. This creates three BigDecimal objects per row per frame purely to count decimal places.

**Fix:** Precompute decimal places when the `EffectParam` is created, or `remember(param.step, percent)` the value once outside the row's hot path.

**Impact:** Removes BigDecimal churn from every effect slider drag and every visible numeric row.

**Effort:** S

## 9. Choice thumbnails are decoded eagerly for every choice row

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectSettings.kt:475`

**Problem:** `produceState` starts as soon as an `EffectChoice` with more than three options composes. It decodes every option thumbnail at full asset resolution and retains the whole `List<ImageBitmap>`, even if the dropdown/sheet is never opened. Many choice parameters retain many full-size bitmaps.

**Fix:** Start loading only when `open` becomes true (or the sheet is about to show), decode bounds then downsample to the tile size, and cache one thumbnail set per `(effect, param)` in an LruCache.

**Impact:** Cuts open-panel memory and latency that currently scale with the number of visible choice rows.

**Effort:** M

## 10. Each colour row subscribes to the effect catalog separately

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectSettings.kt:745`

**Problem:** Every `EffectColor` calls `state.engine.effects.collectAsState()`. With N colour parameters this creates N collectors, N recomposition scopes, and N catalogue-derived lambdas that all invalidate when the catalog changes.

**Fix:** Collect the catalog once in `EffectsPanel`/`EffectSettings` and pass it (or a resolved `pickingFrom` predicate) down to each colour row.

**Impact:** Removes duplicate flow subscriptions and fan-out recompositions in effects with several colour controls.

**Effort:** S

## 11. Numeric rows split strings for scalar values

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectSettings.kt:288`

**Problem:** `raw.split(',').map { ... }` allocates a list, substrings, and a Float list for every numeric row each recomposition. Scalar parameters almost never contain a comma, and `param.default.split` at 291 repeats the work.

**Fix:** Fast-path values without `','` through a single `finiteFloat()`, parse into a reusable `FloatArray`, and write one- or two-number results without `joinToString`.

**Impact:** Removes several allocations per visible numeric row per drag frame.

**Effort:** S

## 12. Each effect slider installs two competing pointer detectors

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectSettings.kt:412`

**Problem:** `EffectSlider` attaches one `pointerInput` for drag (412) and a second for double-tap-to-default (426). Both are gesture nodes over the same row, both observe every down/move, and the drag detector consumes input the double-tap detector is also tracking.

**Fix:** Use one `awaitEachGesture`: track down time/position, start dragging after touch slop, and if the pointer lifts before slop within the double-tap timeout, apply the default value.

**Impact:** Halves pointer nodes and event dispatch for every numeric effect control and removes detector contention.

**Effort:** M

## 13. Effect rows linearly search the catalog on every recomposition

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectsPanel.kt:182`

**Problem:** `catalog.find(effect["id"] ?: "")` scans the catalog for every effect row on every panel recomposition; the expanded card repeats the lookup at 202. With E effects and C catalog entries this is O(E×C) per frame during drags/reorders.

**Fix:** Build `val byId = remember(catalog) { catalog.associateBy { it.id } }` once and use `byId[id]` in both the list and card paths.

**Impact:** Removes repeated catalog scans from effect-panel recompositions.

**Effort:** S

## 14. Effects panel publishes a fresh `LayerPoints` on every recomposition

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectsPanel.kt:139`

**Problem:** The `SideEffect` assigns `pointAdjust` and `layerPoints` every recomposition. For puppet/text-path effects, lines 134–138 build a new identity-class `LayerPoints` with new lambdas each time; even unchanged geometry invalidates overlay consumers and rebuilds pin points.

**Fix:** Compute points in `remember(instance, layer.t, state.timeMs, pin, adding, ...)`, or compare fields before assigning. Keep `pick`/`move` callbacks stable with `rememberUpdatedState`.

**Impact:** Stops overlay invalidation and puppet-point rebuilding caused by unrelated sidebar recompositions.

**Effort:** M

## 15. Effect rows carry three graphics layers and a custom layout node

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectsPanel.kt:355`

**Problem:** Every row attaches `.graphicsLayer { clip = shrink > 0f }` (355), a custom `.layout` that measures and scales height (356–359), `.graphicsLayer { shape = RowShape; clip = offset > 0f }` (360), and `.graphicsLayer { translationX = offset * toStart }` (366). That is three render layers plus a custom measure node per row even at rest.

**Fix:** Merge translation and clipping into a single `graphicsLayer`; gate the shrink layout/clip behind `deleting` so idle rows have no custom measure or clip layer.

**Impact:** Roughly 3→1 render layers per effect row; lower memory and compositing cost with long effect stacks.

**Effort:** M

## 16. Frame panel recomposes on every millisecond instead of every shown frame

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/FramePanel.kt:35`

**Problem:** `state.sampleMs` is read in composition to compute `shown`. `sampleMs` derives from the current frame state, so the panel recomposes for every playback/scrub frame even though the displayed frame index changes only at nested-frame boundaries.

**Fix:** Use `derivedStateOf` keyed on the layer (and fps): `val shown by remember(layer) { derivedStateOf { layer.shownFrame(state.sampleMs.toDouble(), state.scene.fps) } }`, then derive the label from `shown`.

**Impact:** Recomposition drops from once per host frame to once per shown nested-frame change.

**Effort:** S

## 17. Full colour picker round-trips HSV→ARGB→HSV every frame

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/FullColorPicker.kt:110`

**Problem:** `held?.takeIf { it.toArgb() == argb } ?: Hsva.from(argb)` calls HSVToColor on every recomposition just to validate the held value, and colorToHSV when it does not match. During a drag this runs per pointer sample and can shift hue at low saturation through the round-trip.

**Fix:** Treat `held` as authoritative during a gesture; initialize/reset it only when `argb` changes externally. Store the last emitted Int for comparison instead of reconverting.

**Impact:** Removes one or two native colour conversions per frame and avoids hue drift while dragging.

**Effort:** S

## 18. Full colour picker's swatch grid recomposes on every colour change

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/FullColorPicker.kt:183`

**Problem:** The palette is composed inline under the sheet's changing `argb` state. Every drag sample recomposes the sheet and re-chunks up to `MAX_COLORS` (512) swatches into seven-wide rows, although the grid only needs the live colour in its click action.

**Fix:** Extract `PaletteGrid(swatches, onPick)` with a remembered list and a stable `onPick` that reads current `argb` via `rememberUpdatedState`; use `LazyVerticalGrid` and key the grid on palette identity, not `argb`.

**Impact:** Colour drags no longer walk hundreds of swatch composables; only the wheel, sliders, and readout update.

**Effort:** M

## 19. Colour wheel rebuilds its hue list inside draw

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/FullColorPicker.kt:225`

**Problem:** The `Wheel` Canvas creates `List(13) { Color(HSVToColor(...)) }` inside its draw lambda on every redraw, then builds a sweep-gradient brush from it. The wheel redraws on each drag sample.

**Fix:** Hoist the static hue list to a top-level/remembered value and build the brush outside the per-frame path (or cache it per size/centre).

**Impact:** Removes 13 native conversions plus list/brush allocations per wheel frame.

**Effort:** S

## 20. Keypad grouping rescans every registered value box per keystroke

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/InlineValue.kt:157`

**Problem:** `ValueBoxes.group` filters the global `slots` list twice (row and column) and sorts both on every `InlineValue` recomposition. Text editing recomposes per keystroke, and a complex panel can keep hundreds of numeric slots registered.

**Fix:** Compute group rectangles once per popup open/layout (remember keyed on anchor, field count, and a layout generation), and maintain row/column indexes instead of rescanning all slots. Invalidate on resize/scroll.

**Impact:** Removes O(N log N) scanning from every keystroke and keeps typing latency flat as panel complexity grows.

**Effort:** M

## 21. Inline keypad re-parses and re-formats every field per keystroke

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/InlineValue.kt:187`

**Problem:** `colour(i)` runs `keypadOutside` → `keypadNumber` (trim, filter, map, joinToString) for each field, and the condition at 188 calls `formatPlain(fields[i].value)` for every field on each recomposition. The text field also receives a new `UnitSuffix` at 215 each time.

**Fix:** Cache original formatted strings and parsed validity per field in `remember(request)`; update only `texts[active]` while editing. Remember `UnitSuffix` per unit.

**Impact:** Fewer parses/string formats per keystroke for multi-field keypads and no visual-transformation churn.

**Effort:** S

## 22. Pose panel queries native joints on every paused playhead change

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/ModelPosePanel.kt:82`

**Problem:** The `snapshotFlow` emits for every `timeMs` change while paused (scrub, undo, keyframe navigation). Each emission calls `engine.modelJoints` (a native engine query), writes `joints`, recomposes the whole panel, and rebuilds `LayerPoints` at 85–86.

**Fix:** Coalesce to frame changes and one in-flight query, skip when no bones/overlay are needed, and publish points through a stable holder instead of constructing a new `LayerPoints` per result.

**Impact:** Fewer native calls and full-panel recompositions while scrubbing rigged models.

**Effort:** M

## 23. Pose panel composes every bone in a non-lazy column

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/ModelPosePanel.kt:92`

**Problem:** `bones.forEachIndexed` composes a row per bone inside a `Column` with `deskVerticalScroll`. A 100+ bone rig composes and measures all rows at once, even though only a fraction is visible.

**Fix:** Use `LazyColumn` with `key(b.index)` and a remembered depth map; keep the selected-row controls outside the lazy list if they must stay pinned.

**Impact:** Composition/layout cost scales with visible bones instead of rig size.

**Effort:** M

## 24. Model facts fallback scans every known model

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/ModelTexturesPanel.kt:79`

**Problem:** `rememberModelFacts` falls back to `known.entries.lastOrNull { modelSource(it.key) == modelSource(key) && modelSkinned(it.key) == modelSkinned(key) }`. This scans the entire cache and parses source strings on every recomposition of the textures panel.

**Fix:** Maintain a `Map<Pair<source, skinned>, ModelFacts>` index when `known` changes, or cache the fallback per key; look up O(1).

**Impact:** Removes O(models × string parsing) work from every material edit and picture add.

**Effort:** M

## 25. Snap targets rescan the whole scene on every playhead change

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/MoveTransformPanel.kt:113`

**Problem:** For every paused time change, after a 120 ms delay, the effect filters all layers, batches `engine.layerBounds` for every active layer, then calls `scene.place` per layer. Snap targets are only needed when a move starts, but this full native+CPU pass runs on each scrub/seek.

**Fix:** Capture snap targets on drag start (or when a scene generation changes) and reuse them for the drag. Optionally limit candidates to layers whose bounds intersect the viewport or selection neighbourhood.

**Impact:** Large scenes stop paying O(active layers) per scrub with the transform panel open.

**Effort:** M

## 26. `layerBox` creates a duplicate measurement pipeline per call site

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/MoveTransformPanel.kt:390`

**Problem:** `layerBox` is a composable that starts its own `snapshotFlow` and `engine.layerQuad` query. It is called from `SizeTab` (432) and `TransformSummary` (407); compact layouts compose both at once, so each scrub issues duplicate native queries and allocations.

**Fix:** Hoist the measurement into `MoveTransformPanel`, key it on layer/frame, and pass the `BoxAt` down; let `TransformSummary` reuse it instead of measuring again.

**Impact:** Halves engine queries and per-tick allocations in the split transform layout.

**Effort:** M

## 27. Pivot tab publishes new `LayerPoints` on every recomposition

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/MoveTransformPanel.kt:643`

**Problem:** The `SideEffect` assigns a new identity-class `LayerPoints` with a new lambda on every recomposition. Since `layerPoints` uses identity equality, overlay readers are invalidated even when pivot and time are unchanged. The frame query at 634 also runs on every playhead tick.

**Fix:** Remember the points/lambdas keyed on pivot coordinates and selection, and reassign only when they change. Query matrix/quad on tab activation and drag start rather than every time change.

**Impact:** Removes unnecessary overlay invalidation and native matrix/quad queries from pivot-tab recompositions.

**Effort:** M

## 28. Palette editor composes up to 512 swatches on every rename keystroke

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PaletteSheet.kt:233`

**Problem:** The editor builds `palette.colors.chunked(8).forEachIndexed` inside a 172 dp scroll area. `MAX_COLORS` is 512, so up to 512 boxes and 64 rows are composed and measured on every keystroke of the name field (the sheet recomposes on `name`), although only about two rows are visible.

**Fix:** Use `LazyVerticalGrid(columns = GridCells.Fixed(8))` with keyed items. Keep the name field state out of the grid's recomposition scope, or read it only in the text field leaf.

**Impact:** Palette open/rename cost becomes proportional to visible swatches instead of the full palette.

**Effort:** M

## 29. `formatFixed` builds a Formatter on every label update

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:107`

**Problem:** `String.format(Locale.US, "%.${decimals}f", value)` constructs a format string and a `Formatter` for every call, then scans for leading zeros. It is used by row labels during drags and on every panel recomposition.

**Fix:** Implement fixed formatting with `round(value * 10^decimals)` and integer digit insertion into a reusable `StringBuilder`; cache the last `(value, decimals)` per cell where useful.

**Impact:** Removes Formatter, format-string, and boxing allocations from the inspector's hottest label path.

**Effort:** S

## 30. `formatPlain` allocates several BigDecimals per value

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:112`

**Problem:** Every call creates `BigDecimal(value.toDouble())`, a `MathContext`, calls `round`, `setScale`, `stripTrailingZeros`, and `toPlainString`. It runs for every keypad value display and comparison, so typing and dragging allocate multiple BigDecimals and strings per update.

**Fix:** Add a fast float formatter: handle non-finite, scale by 1e5, round, strip trailing zeros manually, and cap significant digits at six. Keep BigDecimal only as a rare fallback.

**Impact:** Cuts keypad/drag formatting cost and GC pressure.

**Effort:** S

## 31. `holdAndDoubleTap` keeps an Initial-pass pointer loop alive with no handler

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:300`

**Problem:** The modifier always installs `pointerInput` and enters `awaitEachGesture`. Even when `onDoubleTap` is null it loops every pointer event at the Initial pass to track movement and release. On full-panel drag surfaces (position/pivot/rotation) this adds a pre-pass distance check to every move and keeps tap timing state alive.

**Fix:** Return `this` when `onDoubleTap == null`; otherwise use `waitForUpOrCancellation` or another slop-gated path that stops tracking once a drag begins.

**Impact:** Less pointer dispatch work on the largest drag surfaces and no redundant listener when flipping is unavailable.

**Effort:** M

## 32. `typeOnDoubleTap` installs two gesture systems per value box

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:360`

**Problem:** Each value box gets a custom `pointerInput` (Initial pass) plus `clickable`. That is two gesture nodes and two semantics/indication paths per numeric field, with taps observed twice and double-tap coordinated through the global `handedDown`.

**Fix:** Decide single vs double tap inside one `pointerInput`, consume the tap there, and add role/onClick semantics plus optional indication through a shared modifier; drop `clickable`.

**Impact:** Halves gesture node count for every numeric box (dozens per effect/shape panel) and removes cross-node hand-off state.

**Effort:** M

## 33. Puppet overlay is rebuilt for every effect-panel recomposition

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PathPins.kt:127`

**Problem:** `puppetPoints` is called from `EffectsPanel` composition. It runs `renderPuppetPins`, calls `puppetNumber` for density/expansion/falloff (each scanning effect children and parsing text), builds source lambdas, and constructs a new `LayerPoints`, including for recompositions caused by unrelated sidebar state.

**Fix:** `remember(instance, layer.t, state.timeMs, pin, adding)` the pin list/mesh decision and points, with callbacks kept stable via `rememberUpdatedState`. Recompute only when the effect node or time changes.

**Impact:** Pin overlay no longer re-parses puppet properties or invalidates itself on every sidebar recomposition.

**Effort:** M

## 34. Speed panel reads `sampleMs` in composition and recomposes every playback frame

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/SpeedPanel.kt:179`

**Problem:** `NormalSpeed` reads `state.sampleMs` directly to compute `before/inside/past` (and `StretchRow` does the same at 291). Those booleans change only at layer boundaries, but the whole speed tab, including the ruler and chips, recomposes on every playback/scrub frame.

**Fix:** Wrap the boundary state in `derivedStateOf` keyed on layer start/end and the current frame, or pass frame-boundary booleans into `StretchRow`. Only the value that changes at boundaries should trigger recomposition.

**Impact:** Speed panel recomposes at boundary crossings instead of 60 times per second.

**Effort:** S

## 35. Turn drag allocates arrays and formats all three axes per pointer sample

**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/Turning.kt:64`

**Problem:** `withValues` allocates `old = values(layer)` (with per-axis `effectProperty` scans), a `BooleanArray(3)`, and formats each changed axis with `formatFloats`; `turned` adds two more `FloatArray`s. Every rotation drag event pays this cost even when only one axis moved.

**Fix:** Compute the drag delta and update only the affected axes through `withTilt`/`withRotation` or one `withEffectProperty` per changed axis; avoid `BooleanArray` and `formatFloats` for untouched axes.

**Impact:** Fewer allocations and string formats per drag sample, producing smoother long 3D-turn gestures.

**Effort:** M
