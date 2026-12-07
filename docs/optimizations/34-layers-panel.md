# Layers Panel and Tree/Layer List — Optimization Audit

Static, read-only review of the layer panel (`LayerPanel`/`LayerTools`), the timeline's layer-header list, the drawing editor's layer popup, and the `Scene`/`Layer` accessors those surfaces depend on. Line numbers refer to the current working tree. Impact and effort are engineering estimates, not benchmark results.

### 1. Precompute missing-media layer IDs instead of walking each layer subtree every draw
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2185`, `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2494`, `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:609`
**Problem:** `drawTimeline` passes `layer.usesMissing(state.missingMedia)` for every visible row on every draw, and `usesMissing` calls `node.mediaUris()`, which recursively walks the whole layer subtree and allocates a `HashSet<String>`. `HeaderPictures` repeats the same call during composition. With missing media present, a 50-row list performs 50 tree walks and set allocations per frame and per recomposition.
**Fix:** When `EditorState.missingMedia` changes, compute `Set<Long>` of missing layer IDs once from the scene (or cache each node's `mediaUris()` in `SceneCache`). Pass a boolean or set membership test into `drawRow`/`HeaderPictures`; invalidate only when `missingMedia` changes.
**Impact:** Medium–High — removes per-row recursive walks while a project has unresolved media. **Effort:** S

### 2. Cache layer label layouts instead of re-measuring every label every frame
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2430`, `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2490`
**Problem:** Every visible row calls `drawLabel(layer.shownName(), measurer, …)` on each draw, and desktop rows additionally call `measurer.measure(layer.shownName(), …)` in `drawDeskHeader`. `TextMeasurer` is only a bounded cache; drawing the playhead invalidates the whole canvas, so the same names are measured again for every row even when nothing about the label changed.
**Fix:** Keep a per-row `TextLayoutResult` cache in `TimelineView`, keyed by layer node identity, label string, available width and style revision. Reuse it across frames; invalidate on rename, width/header resize, style change or locale change.
**Impact:** High — label measurement is one of the largest per-frame costs on desktop timelines with many long names. **Effort:** M

### 3. Measure row labels once with the final width constraint
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2605-2606`
**Problem:** `drawLabel` always measures the full label unconstrained first, compares its width with the available room, and then measures a second time with `Constraints(maxWidth = room)` when it does not fit. Long or ellipsized names — the common case in a layer list — pay two text layouts per row per frame; the first result is only used to decide whether to measure again.
**Fix:** Measure once with `Constraints(maxWidth = room)` and `TextOverflow.Ellipsis`. If the layout fits, its width already equals the unconstrained width; the separate whole-label measurement is unnecessary.
**Impact:** Medium — halves label layout work for truncated names. **Effort:** S

### 4. Replace nearest-keyframe scan on hover with binary search
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1360-1363`
**Problem:** `hitAt` calls `keyNear` for every pointer move over the selected row, and `keyNear` evaluates `keyFrames(layer).minByOrNull(::distance)` across every keyframe before checking the grab radius. On a densely keyframed layer this makes mouse movement O(number of keys), and `keyFrames` itself is sorted so the linear scan is avoidable.
**Fix:** Binary-search the sorted `keyFrames` list for the frame nearest the pointer's time, then test the two neighbours against `KeyGrab`. Keep a cursor around the last hovered frame to make horizontal movement O(1) in the common case.
**Impact:** High — eliminates O(k) work per pointer event on keyframe-heavy layers. **Effort:** S

### 5. Draw only the keyframes inside the visible time range
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2551-2553`
**Problem:** `drawKeyframes` iterates every keyframe of the selected layer, computes `time.x(scene.frameStart(keyFrame).toFloat())`, and only then checks whether the diamond lies offscreen. A layer with thousands of keys evaluates and rejects most of them on every frame, even at a zoom level that shows only a handful.
**Fix:** Since `keyFrames` is sorted by frame, find the first/last frame whose x coordinate overlaps the viewport with `lowerBound`/`upperBound` and loop only that slice. Apply the same treatment to `drawOtherKeys` at `Timeline.kt:2578-2580`.
**Impact:** High — keyframe painting becomes proportional to visible keys rather than total keys. **Effort:** M

### 6. Binary-search video-thumbnail strip frames instead of scanning per tile
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2530`
**Problem:** `drawBar` draws each thumbnail tile and calls `picture.frames.lastOrNull { it.first <= projectTime + 1 }` for every tile. `frames` is sorted by project time, but the lookup is a linear scan, making a video bar O(tiles × frames) per row per frame.
**Fix:** Because tiles are visited left to right, keep an advancing frame index for the whole strip, or binary-search `frames` for each tile. Skip the lookup entirely when the strip has one frame.
**Impact:** Medium–High — affects every visible video layer, especially long strips with many sampled frames. **Effort:** S

### 7. Replace `rowOf` linear scans with an ID-to-row map
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1743`
**Problem:** `rowOf(id)` does `layers.indexOfFirst { it.id == id }` and is called by `revealSelected` (`Timeline.kt:1279`), lock-menu positioning, lift start/update, and the desktop lifted-row draw. Each call is O(number of layers); during a drag or reveal it runs repeatedly per frame.
**Fix:** Maintain a `HashMap<Long, Int>` (or a derived immutable map) rebuilt when the `layers` list changes, and use it for `rowOf`, `revealSelected`, `liftUpdate` and `drawLifted`. Keep the reverse index formula only for row-to-layer conversion.
**Impact:** Medium — removes repeated O(n) scans from layer selection and drag paths. **Effort:** S

### 8. Avoid rebuilding the full order map and re-scanning all layers during lift drag
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1833-1841`
**Problem:** `liftUpdate` builds `before = layers.withIndex().associate { it.value.id to it.index }` over every layer, calls `state.edit { reorder/reorderBlock }` which rebuilds the scene, then iterates `state.scene.layers.withIndex()` again to update slide offsets. This happens on each pointer move that crosses a row, so a large list pays two O(n) scans plus a full edit per crossing.
**Fix:** Keep the current row order in a reusable map on `TimelineView`, and have the reorder path return the old/new slot of the moved block so only the affected index range needs slide updates. Avoid allocating a new map for every update.
**Impact:** Medium — reduces per-crossing allocations and scans during drag reordering. **Effort:** M

### 9. Do not compute a group reorder twice before applying it
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1739`
**Problem:** The multi-selection branch calls `state.scene.reorderBlock(group, id, index).layers.map { it.id }` only to compare the resulting order, then calls `state.edit("reorder") { it.reorderBlock(group, id, index) }`, which performs the whole reorder a second time. `reorderBlock` itself folds `Scene.update` per moved layer, so the duplicate is expensive for large selections.
**Fix:** Compare the requested destination with the group's current index range and apply a single reorder only when it changes order. If a preview is needed, derive the expected permutation from indices rather than building a full `Scene`.
**Impact:** High — halves the scene work for every multi-layer reorder step. **Effort:** S

### 10. Restrict rubber-band selection to visible rows and reuse row geometry
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1145-1149`
**Problem:** `rubberSelect` maps `layers.indices` on every pointer move, constructs a `Rect` for every layer, and allocates intermediate lists before producing the selected ID set. Most layers are outside the rubber rectangle and outside the visible row range; the work grows with total scene size rather than the visible viewport.
**Fix:** Iterate `visibleRows()` instead of all indices, reuse precomputed row tops and clip x coordinates, and add IDs to a mutable set directly. Keep a cached `rowTop` array that is invalidated on scroll or row-height change.
**Impact:** Medium — rubber-band dragging stays responsive in scenes with hundreds of layers. **Effort:** M

### 11. Remember the visible media-strip map instead of rebuilding it during composition
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:333-343`
**Problem:** `val mediaPictures = buildMap { … }` runs on every `Timeline` recomposition, even when only selection or lock reveal changed. For each visible row it calls `mediaStripPicture` during composition, constructs a synthetic shape node, and performs a `scene.media(uri)` lookup, then allocates a new map. Scroll/selection changes therefore repeat work for unchanged rows.
**Fix:** Compute the map in a `remember` keyed by scene node, visible row range, strip window, `dpPerSecond` and media revision, or move `mediaStripPicture` calls into `produceState`/`derivedStateOf` so they run only when their inputs change.
**Impact:** Medium — reduces composition-time allocations and avoids re-requesting unchanged strips. **Effort:** M

### 12. Use a lazy list for the drawing editor's layer popup
**File:** `shared/kotlin/app/absentmotion/ui/editor/DrawingEditor.kt:625-640`
**Problem:** `LayersPopup` uses `Column(Modifier.heightIn(max = 320.dp).verticalScroll(...))` and a `for` loop over every layer, composing a row plus two `BarButton`s for each. A project with hundreds of layers composes all of them when the popup opens, although only about eight 40 dp rows are visible.
**Fix:** Replace the column with a `LazyColumn` using reversed indices or `reverseLayout = true`, with `key = { index -> layers[index].id }`. Keep the current row content and reorder buttons inside `items`.
**Impact:** High — large reduction in popup open time, layout work and transient node count. **Effort:** S

### 13. Hoist engine source/font state collection out of every layer thumbnail
**File:** `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:65-66`
**Problem:** Every visible `LayerThumbnail` enters `rememberShapePicture`, which calls `engine.sources.collectAsState()` and, when fonts are present, `engine.fonts?.revision.collectAsState()` independently. N thumbnails create N collectors and N invalidation paths; a source or font revision change recomposes every row separately.
**Fix:** Collect `engine.sources` and the font revision once in `HeaderPictures`/`Timeline`, pass the values down through a composition local or parameters, and let `ShapeIcon` use them as cache keys without subscribing.
**Impact:** Medium — fewer collectors and fewer per-row recompositions on media/font changes. **Effort:** M

### 14. Key thumbnail caches by layer identity, not deep `XmlNode` equality
**File:** `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:61`, `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:69-70`
**Problem:** `IconKey` is a data class containing `XmlNode shape`. Every `remember(key)` comparison, `icons[it]` cache lookup and `key.copy(...)` calls `XmlNode.equals`/`hashCode`, which recurse over the node's attributes and children. A shape with hundreds of keyframes therefore gets deep-compared for every visible row on every recomposition.
**Fix:** Key by stable identity instead: layer ID plus `System.identityHashCode(shape)` (or a scene revision), plus the already-computed `sources`/`text` identity. Keep `XmlNode` out of `equals`/`hashCode` or cache the derived identity on the node.
**Impact:** Medium — removes deep tree comparisons from thumbnail composition. **Effort:** S

### 15. Cache each layer's thumbnail shape and fill colour per node
**File:** `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:42`, `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:47-52`
**Problem:** `LayerThumbnail` evaluates `layer.fillColor` on every recomposition; `fillColor` scans the layer's property children for `fillColor` and parses the value. `iconShape` then enters a synchronized `HashMap`, filters attributes and children on a miss. For a list of visible thumbnails, this repeats attribute scans and a monitor lock per row.
**Fix:** Cache the `(shape, colour)` pair by `layer.node` identity in a lock-free composition-local or a `SceneCache` entry; invalidate only when the node changes. Read the cached pair in `LayerThumbnail` without re-parsing.
**Impact:** Medium — cheaper per-row thumbnail recomposition and less lock contention on the UI thread. **Effort:** S

### 16. Stop recomposing the entire layer panel on every playhead tick
**File:** `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:480`, `shared/kotlin/app/absentmotion/editor/EditorState.kt:357`
**Problem:** `LayerPanel` begins with `val selected = state.selected`, and `EditorState.selected` calls `scene.layerAt(id, sampleMs)`, reading `frame`. The animated `Layer` is then used to build tabs, the back/keyframe/easing buttons, the panel switch and every child panel. Scrubbing or playing therefore recomposes the whole inspector, not just the values that actually depend on time.
**Fix:** Use `state.selectedLayer` (the base layer) for identity, panel choice, tabs and button enablement, and read `state.selected` only inside the value-displaying leaf composables (`MoveTransformPanel`, `ColorFillPanel`, etc.). Alternatively key the stable header separately from a time-dependent content slot.
**Impact:** High — removes full inspector recomposition at 60 fps during playback/scrubbing. **Effort:** L

### 17. Read the muted-gain state without subscribing the whole tool panel to time
**File:** `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:200-201`
**Problem:** `silent` is a derived state over `state.selected?.gain`. `state.selected` reads `sampleMs`, and `gain` evaluates at the animated `t`. The value is read by the top-level `LayerTools` composition to choose the speaker icon, so the entire tool grid — including `rememberToolButtons`, `rows`, `more` and the pager — is invalidated on every frame during playback even when the layer is not audio-related.
**Fix:** Move the muted indicator into a tiny leaf composable that owns the animated read, or use `still?.gain` when an animated gain is not required for the icon. Do not read `state.selected` in the parent that builds the tile lists.
**Impact:** High — eliminates per-frame recomposition of the tool grid. **Effort:** S

### 18. Remember the static tool-tile model instead of rebuilding it each recomposition
**File:** `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:208-290`
**Problem:** `rows` is assembled with fresh `listOf`/`listOfNotNull` calls and new `Tile` objects for every recomposition, and `more` rebuilds its conditional list as well. The lambdas and `Tile` wrappers are reallocated even when the selected layer and its relevant flags have not changed, adding churn on top of the recomposition issue in point 17.
**Fix:** Wrap the tile construction in `remember` keyed by the layer's kind, selected ID, and the small set of node-derived flags that affect membership (`sound`, beat links, `reverseMark`, `canCrop`, `paintable`, keyframed refs). Keep actions as stable lambdas that read current state when invoked.
**Impact:** Medium — fewer allocations per recomposition and fewer invalidations of the pager page list. **Effort:** M

### 19. Remember the user-tool buttons returned by `rememberToolButtons`
**File:** `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:290`, `shared/kotlin/app/absentmotion/ui/editor/ToolEditor.kt:68-96`
**Problem:** `rememberToolButtons(state, still)` is called unconditionally in the composition and is not remembered. It calls `rememberUserTools()`, filters usable tools, rebuilds the logo map, flat-maps every matching button, and allocates a `ToolButtonUi` plus a coroutine-launching lambda for each one on every recomposition. The function's name implies memoization that does not exist.
**Fix:** Remember the descriptor list by the installed-tools list and layer kind, and keep only the button action lambdas stable. Read the mutable `busy` map inside the tile composition (or expose a per-button state) so busy updates do not force a full rebuild.
**Impact:** Medium — avoids rebuilding user-tool UI on every selection or time change. **Effort:** S

### 20. Cache `keyframedRefs()` per layer node
**File:** `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:289`, `shared/kotlin/app/absentmotion/editor/CycleLoop.kt:23-37`
**Problem:** `still.keyframedRefs()` is evaluated on every `LayerTools` recomposition just to decide whether to show the Loop tile. The function walks transform children, every property child, and every property child of every effect, checking `isKeyframed` and allocating a list of `PropRef`s. For effect-heavy layers this is a significant scan repeated for a UI decision that changes only when the layer node changes.
**Fix:** Cache the result by `layer.node` identity in `SceneCache` (or `remember(still?.node)` in the panel). Also expose a cheap `hasKeyframedRefs()` that short-circuits on the first match.
**Impact:** Medium — removes repeated keyframe scans from the tool panel. **Effort:** S

### 21. Cache `hasTilt()` and keyframe-presence checks used by the panel buttons
**File:** `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:502`, `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:527`, `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:656-657`
**Problem:** `layer.hasTilt()` re-parses the tilt transform and scans for a `tilt` keyframe child on every recomposition while the rotate tab is shown. `layer.onKeyframe(target.ref)` separately resolves the target element and scans its keyframes to choose the add/remove icon. Both are node-derived facts but are recomputed per frame.
**Fix:** Cache tilt/keyframed state by layer node (and `snap` where appropriate), or wrap each in `remember(layer.node, target)` so the icon and menu decisions reuse the previous result until the node or playhead changes.
**Impact:** Medium — smaller recomposition cost on transform-heavy layers. **Effort:** S

### 22. Memoize the panel's `known` key target and formatted defaults
**File:** `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:506-514`
**Problem:** The `known` block recomputes on every recomposition: `borderShadowTarget(layer)` reads global tab/field state plus stroke/border/shadow definitions, `formatColor` allocates a formatted string, and the frame branch calls `shownFrame` over the frame element. These values change only with the node, panel, tab or field selection, not with every frame tick.
**Fix:** Derive `known` with `remember(layer.node, panel, shown, fillMedia, border state, state.sampleMs if needed)` and keep the `KeyTarget` data stable. For the frame branch, key the remembered value by the displayed frame rather than the raw millisecond sample.
**Impact:** Medium — removes repeated target resolution and string formatting from panel recomposition. **Effort:** S

### 23. Compare layer IDs directly in `Scene.update`/`updateAll`
**File:** `shared/kotlin/app/absentmotion/model/Scene.kt:106-118`
**Problem:** `Scene.update` constructs a `Layer(it)` for every root layer just to compare `id`, then constructs another for the matching layer. `Scene.updateAll` constructs a `Layer` in the membership check and again inside the change lambda for each match. Every eye toggle, lock toggle, rename and property edit pays N wrapper allocations plus `id` string parsing.
**Fix:** Compare `it["id"]?.toLongOrNull()` directly in the filter, and construct `Layer(it)` only for the matching child. Add a private `updateNode(id, change: (XmlNode) -> XmlNode)` that avoids a second wrapper; let `updateAll` accept a set of IDs.
**Impact:** Medium — removes an allocation and parse per layer from every scene edit. **Effort:** S

### 24. Cache base `Layer` wrappers for `Scene.layer(id)`
**File:** `shared/kotlin/app/absentmotion/model/Scene.kt:68`, `shared/kotlin/app/absentmotion/model/XmlNode.kt:71-77`
**Problem:** `layerNode(id)` returns the cached `XmlNode`, but `Scene.layer(id)` always allocates a fresh `Layer(it)`. The layer list, inspector, top bar, timeline hit testing and menu code call `scene.layer(...)` repeatedly; each call performs the lookup plus a wrapper allocation even when the same base layer is requested many times in one frame.
**Fix:** Add a `layerById: MutableMap<Long, Layer>` to `SceneCache`, populated lazily during the same pass that builds `ids` or `layerList`, and have `Scene.layer` return the cached base wrapper. `Scene.layerAt` can still call `.at(timeMs, fps)` to create the time-adjusted copy.
**Impact:** High — removes a wrapper allocation from every repeated layer lookup. **Effort:** M

### 25. Reuse unchanged `Layer` wrappers when an edit replaces the scene node
**File:** `shared/kotlin/app/absentmotion/model/XmlNode.kt:66-69`, `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:901-903`
**Problem:** Every scene edit creates a new root `XmlNode` and a new `SceneCache`; `layerList()` therefore constructs a fresh `Layer` for every child, even though `Scene.withChildren` shares the unchanged child node references. `TimelineView.layersState` then replaces the whole list, invalidating per-layer derivations for rows whose nodes did not change. During a drag this allocates N wrappers per pointer move.
**Fix:** When producing the new scene in `withChildren`, seed the new cache's layer list from the old cache by matching child node identity (`===`), creating new wrappers only for changed children. At the UI level, `TimelineView` can also map `oldNode -> Layer` and reuse wrappers when the delegate list changes.
**Impact:** High — substantially less allocation and invalidation during dragging, recording and frequent edits. **Effort:** M

### 26. Parse hot `Layer` fields once instead of re-reading attributes on every access
**File:** `shared/kotlin/app/absentmotion/model/Scene.kt:288-303`, `shared/kotlin/app/absentmotion/model/Scene.kt:337`
**Problem:** `id`, `startTime`, `endTime`, `hidden`, `locked`, `timingLocked` and `labelColour` each perform an attribute-map lookup and parse or linear enum scan on every access. Row drawing, hit testing, thumbnails and the inspector access these properties many times per frame; `endTime` alone re-parses `startTime` and `endTime` on each call.
**Fix:** Parse these fields once into an immutable `LayerInfo` (id, times, flags, label colour, kind) cached per layer node in `SceneCache`, and have the `Layer` accessors read the cached values. Time-adjusted copies from `.at()` can share the same info object.
**Impact:** High — removes the most frequent string parsing and map lookups from layer-list rendering. **Effort:** M

### 27. Cache `Layer.mediaFill`
**File:** `shared/kotlin/app/absentmotion/model/Scene.kt:279-286`
**Problem:** `mediaFill` allocates a new `MediaFill` and parses `fillImage`/`fillVideo`, `mediaFillMode`, `inTime`, `outTime` and `speed` on every access. It is called by `LayerThumbnail` (`ShapeThumbnail.kt:37`), row drawing (`Timeline.kt:2186`), the tool panel (`LayerTools.kt:199`, `256`) and `nameResource` (`LayerNames.kt:19`), often for every visible row per frame.
**Fix:** Cache the nullable `MediaFill` in the layer's cached `LayerInfo`, invalidated with the node. `Layer.withMediaFill` and attribute writes create a new node, which naturally drops the cache.
**Impact:** High — removes object allocation and several parses from every media row draw. **Effort:** S

### 28. Cache resolved `shownName()` strings
**File:** `shared/kotlin/app/absentmotion/model/LayerNames.kt:19`, `shared/kotlin/app/absentmotion/model/LayerNames.kt:23`
**Problem:** For unlabeled layers, `shownName()` calls `nameResource()` — which for shapes calls `mediaFill` — and then `AppText.get`, i.e. `Context.getString`, on every invocation. Row drawing calls it for every visible row on every frame, and semantics/inspector code calls it again. Localized resource lookups and string creation are not free at 60 fps.
**Fix:** Cache the resolved shown name per layer node and language revision in `LayerInfo`/`SceneCache`. Keep the custom-label fast path, and invalidate the cache when the app language changes or the layer node is replaced.
**Impact:** Medium — removes resource lookup and media fill parsing from every row label draw. **Effort:** S

### 29. Index media declarations by URI
**File:** `shared/kotlin/app/absentmotion/model/Scene.kt:39`, `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:336`, `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:94`
**Problem:** `Scene.media(uri)` scans the entire `media` list with `firstOrNull`. `Timeline` calls it for every visible media row while building `mediaPictures`, and `mediaStripPicture` calls it again; each lookup is O(number of media declarations), with string comparisons. Media-heavy projects repeat this for every row and recomposition.
**Fix:** Build a `Map<String, MediaDeclaration>` in `SceneCache` when `media` is first materialized, and implement `media(uri)`, `isMissing(uri)` and `mediaName(uri)` with O(1) lookup. Invalidate with the scene node.
**Impact:** High — removes linear media scans from layer-row composition. **Effort:** S

### 30. Add a parent/children index for group and layer-list queries
**File:** `shared/kotlin/app/absentmotion/model/Effects.kt:52`
**Problem:** `Scene.hasChildren(layer)` scans every layer and parses each `parent` attribute on every call. The layer panel's group/effect UI and any future expandable layer tree need this relationship repeatedly, so each query is O(n) and allocates nothing reusable.
**Fix:** While building `layerList()`, also build `parentOf: Map<Long, Long?>` and `childCount`/`childrenByParent` in `SceneCache`. Implement `hasChildren` with a constant-time count check and use the same index for group-expansion and parent-menu ordering.
**Impact:** Medium — removes a full layer scan from group-related layer-panel queries. **Effort:** S

### 31. Cache parsed scene header values
**File:** `shared/kotlin/app/absentmotion/model/Scene.kt:14-19`, `shared/kotlin/app/absentmotion/model/Scene.kt:80`, `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:904`
**Problem:** `fps`, `width`, `height`, `totalTime` and `lastFrame` parse root attributes each time they are read. `TimelineView.fps` is read in frame math many times per draw, `state.scene.lastFrame` is read in every visible-row calculation, and these getters allocate/parse strings on each call.
**Fix:** Parse header fields once into a `SceneHeader` cached on `SceneCache`, and have `Scene.fps`/`width`/`height`/`totalTime`/`lastFrame` read those fields. Keep a fast path for create/parse so the header is built once rather than per edit.
**Impact:** Medium — removes repeated root attribute parsing from layer-list frame math. **Effort:** S

### 32. Batch multi-layer trims and moves into a single scene update
**File:** `shared/kotlin/app/absentmotion/ui/editor/EditorActions.kt:169-176`, `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:712-717`
**Problem:** `Scene.withTrims` folds `acc.update(id, …)` for every selected layer, and `TimelineMath.movedClips` folds `acc.update(layer.id, …)` for the grabbed layer plus every other selected layer. Each `update` maps all root children and runs `withChildren` (identity sets and media scan), so an N-layer multi-selection does N full scene rebuilds per trim or pointer tick.
**Fix:** Add `Scene.updateMany(ids: Set<Long>, timeMs, change: (Layer) -> Layer)` that maps the children once and runs `withChildren` once. Pass a per-layer transform map from the trim/move code rather than folding.
**Impact:** High — multi-select trim and clip dragging become O(scene), not O(k × scene). **Effort:** M

### 33. Clear `pathLayer` in one pass during block reorder
**File:** `shared/kotlin/app/absentmotion/model/Scene.kt:148-157`
**Problem:** After constructing the moved order, `reorderBlock` folds `scene.update(layer.id) { it.copy(node = it.node.with("pathLayer", null)) }` over every moved layer. Each `update` rescans all root children and runs `withChildren`; moving a large multi-selection therefore performs one full scene rebuild per moved layer.
**Fix:** When building the final layer list in `withLayers`, clear `pathLayer` for IDs in the moved block in the same map that writes the new children list. This keeps the operation to one scene construction.
**Impact:** High — removes O(k × n) rebuilds from multi-layer reorder. **Effort:** M

### 34. Add a metadata-only update path for hide, lock and rename
**File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:145-151`, `shared/kotlin/app/absentmotion/model/Scene.kt:201-208`
**Problem:** `toggleHidden`, `toggleLock` and `renameLayer` all call `Scene.update`, which rebuilds every root child and runs `withChildren`. `withChildren` recomputes the maximum layer end time and performs identity-set creation plus `mediaUris()` scans to drop orphan media, even though changing `hidden`, `lock` or `label` cannot change timing or media references. Toggling an eye icon in a large project is therefore O(scene).
**Fix:** Add `Scene.updateMeta(id, change: (XmlNode) -> XmlNode)` for attribute-only changes: map the children once, skip the media/orphan scan, and update the cached maximum end time only when the changed attributes can affect it. Route hide/lock/rename through it.
**Impact:** High — makes the most frequent row-header actions cheaper than a full scene rewrite. **Effort:** M

### 35. Reuse synthetic scene/shape nodes used for thumbnails
**File:** `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:97-99`, `shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:60-61`
**Problem:** `mediaStripPicture` constructs a new `XmlNode("shape", …)` with a child `property` node on every call, and `VideoLayerThumbnail` constructs a new dummy `Scene`/`XmlNode` on every recomposition. Those synthetic nodes are then fed into `rememberShapePicture`, where `IconKey` deep-compares them, so the allocation and equality cost is paid even when the resulting icon is a cache hit.
**Fix:** Build the synthetic shape/scene once with `remember(layer.id, fill.uri, width, height)` or a cached helper keyed by layer node identity; use it as a stable key for the icon cache instead of reconstructing and comparing it.
**Impact:** Medium — fewer per-row allocations and deep comparisons during thumbnail composition. **Effort:** S
