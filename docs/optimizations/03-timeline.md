# Timeline optimization audit

1. **Keep the strip window out of composition**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:325` (`strips` is read in the composable body), `Timeline.kt:1198-1201`, `Timeline.kt:909-913`.
   - **Problem:** `stripWindow()` reads the playhead through `nowMs`/`timeScale()`, plus scroll, zoom, row count and selection (via `rowsBottom`). On compact layouts `time.time(0f)` depends on `nowMs`, so `strips` changes on every playback/scrub frame; scrolling changes `rows`. Because `strips` is consumed during composition, the whole `Timeline` body — including `mediaPictures` and every row thumbnail — recomposes instead of only redrawing.
   - **Fix:** Compute the window only inside the `drawBehind` lambda (or expose it as a `State` read by the draw scope), keep rows in a separate `derivedStateOf` keyed by layer count/scroll, and quantize the time window to fixed buckets so playhead movement alone cannot invalidate composition.
   - **Impact:** high — **Effort:** M

2. **Do not rebuild the media-picture map during recomposition**
   - **Evidence:** `Timeline.kt:333-343`; `Timeline.kt:340`; `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:88-106`; `shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:84-86`.
   - **Problem:** Every recomposition executes the `buildMap` loop and invokes `mediaStripPicture` for each visible media row. Both implementations allocate a fresh `StripPicture` even when the bitmap is cached, and the map itself is recreated. This happens on scroll-row changes, selection changes, proxy updates, and every scene edit.
   - **Fix:** Keep per-layer strip pictures in a keyed cache outside the composable body (or a `DrawScope`-level cache) keyed by `(layer.node, fromMs, toMs, tileMs)`. Return the existing map/list when none of those keys changed, and avoid constructing a new `StripPicture` for a cache hit.
   - **Impact:** high — **Effort:** M

3. **Stop re-walking every layer for video lookup on each scene edit**
   - **Evidence:** `Timeline.kt:329-332`; `shared/kotlin/app/absentmotion/media/VideoProxies.kt:181` and `:413-414`.
   - **Problem:** `remember(state.scene.node)` changes on every timeline edit, including every keyframe or clip drag step, so `videoUris()` is re-run each time. That getter calls `layerTracks()` and evaluates `mediaFill`/`isMissing` for every layer, and each resulting set is a new object that is fed to `produceState`. When the set actually changes, `produceState` repeats a filesystem/`mediaVersion` query for every URI.
   - **Fix:** Derive a structurally-stable URI set (for example from `scene.media` plus layer fill attributes) with `derivedStateOf`/`distinctUntilChanged`, and key the effect on that set rather than on `scene.node`. Skip the effect entirely when the set equals the previous one.
   - **Impact:** medium — **Effort:** M

4. **Read proxy progress in the draw overlay, not in the Timeline body**
   - **Evidence:** `Timeline.kt:326-327`; `shared/kotlin/app/absentmotion/media/VideoProxies.kt:356`.
   - **Problem:** `VideoProxies.progress.collectAsState()` updates whenever a proxy advances by 1%, which recomposes the entire timeline and rebuilds the strip map even though only a small badge/progress bar changes.
   - **Fix:** Move the collection into a small per-row `ProxyBadge` composable or read the progress map inside the draw scope and draw the badge there. The main `Timeline` composable should not subscribe to proxy progress.
   - **Impact:** medium — **Effort:** S

5. **Hoist waveform URI derivation out of every recomposition**
   - **Evidence:** `Timeline.kt:345`; `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:31-34`.
   - **Problem:** `LoadWaveforms(state.scene)` is called unconditionally from the timeline body. Each call filters all layers, maps `src` attributes, and allocates a new `Set`; `LaunchedEffect(uris)` then compares it. During drags this runs once per edit even though audio sources rarely change.
   - **Fix:** Change `LoadWaveforms` to accept a stable `Set<String>` produced by `remember`/`derivedStateOf` from the scene's media declarations, or move the request into `EditorState` and trigger it only when the audio-source set changes.
   - **Impact:** low — **Effort:** S

6. **Avoid recomposing rows for the lock-reveal animation**
   - **Evidence:** `Timeline.kt:222` (global `lockReveal`), `Timeline.kt:399-403` (animation writes it), `Timeline.kt:590` (`if (lockReveal > 0.5f)` in `HeaderPictures`).
   - **Problem:** `lockReveal` changes on every animation frame. `HeaderPictures` reads it in composition, so all visible row composables are invalidated for the full 180 ms animation on every selection change, even though only a boolean threshold matters.
   - **Fix:** Introduce `val lockShown by remember { derivedStateOf { lockReveal > 0.5f } }` and read that boolean in composition, or move the lock affordance into the draw/layout phase and animate its alpha there. Scope `lockReveal` to `TimelineView` rather than a process-wide `mutableFloatStateOf`.
   - **Impact:** medium — **Effort:** S

7. **Cache `Layer` attribute parses once per row draw**
   - **Evidence:** `shared/kotlin/app/absentmotion/model/Scene.kt:279-300`; `Timeline.kt:2419-2447`; `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:58-63`.
   - **Problem:** `Layer.id`, `kind`, `startTime`, `endTime`, `hidden`, `locked`, `timingLocked`, `mediaFill`, `labelColour` and `shownName()` are computed getters that repeatedly read the attribute map and parse strings. `drawRow` and its callees request them several times per layer per frame, and playback redraws every visible row at 60 fps.
   - **Fix:** Build a `RowFacts` value once at the start of `drawRow` (id, start, end, kind, flags, media fill, label) and pass it to `drawBar`, `drawHeader`, `drawAudioBar`, and the proxy drawing functions. Longer term, make these `Layer` fields eager `val`s initialized when the `Layer` wrapper is constructed.
   - **Impact:** medium — **Effort:** M

8. **Measure clip labels only once**
   - **Evidence:** `Timeline.kt:2601-2609`, especially `Timeline.kt:2605-2606`.
   - **Problem:** `drawLabel` always performs an unconstrained `measurer.measure`, then performs a second constrained measure if the result is wider than `room`. Long or ellipsized labels therefore cost two text layouts per row per draw, and the unconstrained layout can be much wider than the visible bar.
   - **Fix:** Measure once with `Constraints(maxWidth = room)` and `TextOverflow.Ellipsis`; the ellipsis path already produces the same result for labels that fit. Cache the resulting `TextLayoutResult` by `(label, room, style)` if profiling shows `TextMeasurer` cache misses.
   - **Impact:** low — **Effort:** S

9. **Collapse the duplicated per-row layout trees**
   - **Evidence:** `Timeline.kt:545-572` (`RowSemantics`), `Timeline.kt:576-620` (`HeaderPictures`), duplicate `visibleRows` derived states at `:546` and `:577`; per-row tooltip wrappers at `:585-592` and `pc/src/standins/kotlin/app/absentmotion/platform/DesktopPlatform.kt:308-315`.
   - **Problem:** Every visible row is composed as a semantics `Box` in one tree and a separate offset `Box` with a thumbnail in another, and desktop rows additionally install two `TooltipArea` wrappers for the eye and lock hit zones. That doubles the row layout nodes and adds pointer-input/tooltip machinery that the timeline's own hit testing already handles.
   - **Fix:** Emit one row composable that owns the thumbnail, semantics and the eye/lock hit targets; attach `Modifier.semantics` to that same node. Replace the two per-row `TooltipArea`s with one timeline-level tooltip whose text is derived from `view.hoveredId`/hit result, or draw the hint without a pointer-input subtree.
   - **Impact:** medium — **Effort:** M

10. **Cache the timeline end time instead of rescanning layers while panning**
    - **Evidence:** `Timeline.kt:928-929` (`endMs`), `Timeline.kt:937-943` (`panMax`, `setViewStart`), `Timeline.kt:969-971` (`pan`), `Timeline.kt:998-1001` (`panTo`).
    - **Problem:** Every pan/zoom update goes through `setViewStart`, which evaluates `panMax`, which evaluates `endMs`. `endMs` runs `layers.maxOfOrNull { it.endTime + 1 }`, parsing `endTime` for every layer, and `panBar` also evaluates `panSpan`/`panMax`. This makes a simple drag O(number of layers) per pointer event.
    - **Fix:** Cache `endMs` in `TimelineView` whenever the layer list changes (or maintain it in `EditorState` alongside `lastFrame`), and use the cached value in `panMax`, `panSpan`, and `fitZoom`. Recompute only on scene structural changes or a layer end-time edit.
    - **Impact:** medium — **Effort:** S

11. **Patch the keyframe list instead of rebuilding it on every drag increment**
    - **Evidence:** `Timeline.kt:1211-1226`, especially `:1221-1222`; `Timeline.kt:1394` (`keyBy` calls `state.edit`).
    - **Problem:** The cache is invalidated by `keyFrameNodes[key] === layer.node`. Moving a keyframe replaces the selected layer's node on every edit, so the next draw re-walks the entire layer XML through `keyframeTimes(scope)`, maps every time through `scene.frameAt`, and calls `distinct()`. During a drag this happens once per pointer event or frame.
    - **Fix:** Keep the cached list while the only change is the keyframe time and patch the moved frame in place in `keyBy` (remove `keyFrom`, insert `keyFrame` if absent). Invalidate the full list only when non-keyframe layer attributes change, and consider recomputing once on gesture end for correctness.
    - **Impact:** high — **Effort:** S

12. **Precompute “other” keyframes once per gesture**
    - **Evidence:** `Timeline.kt:1233-1243`, especially `:1237-1238`; `shared/kotlin/app/absentmotion/model/Scene.kt:455`.
    - **Problem:** `otherKeyFrames` calls `otherKeyframeTimes`, which is implemented as `keyframeTimes() - keyframeTimes(scope).toSet()` — two complete tree walks plus set allocation. Its cache is keyed by the current layer node, so it is invalidated by every keyframe edit even though moving one key does not change the other key times.
    - **Fix:** Capture the “other” list once in `grabKey` from the original `keyLayer` and reuse it for the duration of the drag (clear on drop). For non-drag draws, compute it in one traversal by collecting the scope times and subtracting them from the already-cached full list.
    - **Impact:** high — **Effort:** M

13. **Iterate only visible keyframes**
    - **Evidence:** `Timeline.kt:2547-2553`, especially `:2551-2553`.
    - **Problem:** `drawKeyframes` loops over every keyframe in the layer and only rejects off-screen keys after computing each x. The surrounding `clipRect` clips drawing but does not skip iteration. A layer with hundreds of keys and a small viewport pays the full loop every frame.
    - **Fix:** The cached keyframe list is sorted; binary-search the first frame whose `scene.frameStart(frame)` maps at or after the left clip and the last before the right clip, then iterate only that sub-list. Apply the same range search to `drawOtherKeys`.
    - **Impact:** medium — **Effort:** S

14. **Replace per-tile linear frame lookup with a moving index**
    - **Evidence:** `Timeline.kt:2514-2545`, especially `Timeline.kt:2528-2535`.
    - **Problem:** For every thumbnail tile, `picture.frames.lastOrNull { it.first <= projectTime + 1 }` linearly scans the frame list. The tile loop is O(visible width / tile width), so a long video strip performs O(tiles × frames) comparisons per row per draw.
    - **Fix:** Because `x` and `projectTime` increase monotonically in the loop, keep a frame index and advance it while the next frame time is `<= projectTime`. Alternatively binary-search `picture.frames` for `projectTime`, which is sorted by construction in `thumbnailTimes`.
    - **Impact:** medium — **Effort:** M

15. **Cache the audio waveform path**
    - **Evidence:** `Timeline.kt:2424`; `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:64-76`.
    - **Problem:** `drawAudioBar` walks every 2 dp column of the clip, evaluates `timing.mediaMs` twice per column, calls `peaks.peak`, and issues one `drawLine` per column. A wide audio clip can produce hundreds or thousands of draw calls every frame, and the loop runs again for each audio row.
    - **Fix:** Build one `Path` of vertical waveform segments (or use `drawPoints` with a thick stroke) and cache it per `(layer.node, pxPerMs, in/out, visible time range)`. Translate the cached path on horizontal pan and rebuild only when the scale, trim, or viewport changes.
    - **Impact:** high — **Effort:** M

16. **Split static row drawing from transient overlays**
    - **Evidence:** `Timeline.kt:2170-2218`; snap line at `:2206-2209`; rubber band at `:2211-2214`; drop indicator at `:2215-2218`; row-level transient reads at `:2185`.
    - **Problem:** `drawTimeline` is one `drawBehind` block. `hoveredId`, `hoveredKey`, `snapAt`, `rubber`, drop position and playhead progress all participate in that block, so any hover or snap update re-executes every row's bars, labels, images, keyframes and waveform rendering.
    - **Fix:** Put the relatively stable row/clip rendering in one draw node and render the playhead, snap line, rubber rectangle and drop indicator in a second overlay draw node. If necessary, cache row rendering in a `Picture`/`ImageBitmap` keyed by scene, zoom, scroll and size, and invalidate only on those inputs.
    - **Impact:** high — **Effort:** L

17. **Batch keyframe diamond draw calls**
    - **Evidence:** `Timeline.kt:2547-2571`, especially `:2563-2569`.
    - **Problem:** Each keyframe is rendered with one `drawPath` for the fill and, on the selected layer, an additional stroke; the grabbed key adds a third accent stroke. Dozens of visible keys mean dozens to hundreds of separate path draws per frame for a single row.
    - **Fix:** Accumulate all non-grabbed diamonds into one reused fill `Path` and one reused stroke `Path`, then issue one `drawPath` per style. Draw the single grabbed/`here` diamond separately. This preserves the visual result while reducing per-key draw commands.
    - **Impact:** medium — **Effort:** M

18. **Cache bookmark frames for drawing and comparison**
    - **Evidence:** `Timeline.kt:2220-2227`; `shared/kotlin/app/absentmotion/model/Scene.kt:42`.
    - **Problem:** The `bookmarks` getter filters and sorts all scene children on every access. `drawTimeline` obtains it once per draw, performs `marks.any { frameAt(it) == frame }`, then loops the same list twice more (desktop and mobile paths). Playback repeats this at 60 fps.
    - **Fix:** Derive a sorted bookmark-frame list and a `Set<Int>` once per scene node in `TimelineView` (or reuse `TimelineMath.bookmarkFrames`), and use that cached structure for `onBookmark`, the two draw loops, and scrub targets.
    - **Impact:** low — **Effort:** S

19. **Coalesce hover hit-testing to frames**
    - **Evidence:** `Timeline.kt:1034-1040`; called from `Timeline.kt:1923` on every `Move` event while no button is down.
    - **Problem:** Every pointer move runs `hitAt`, which builds a `TimeScale`, resolves the row, scans nearby keyframes, allocates `Hit` objects, and then writes several Compose states. High-polling mice can deliver several hundred to a thousand moves per second, far more than the timeline can draw.
    - **Fix:** Record the latest pointer position and perform `hover` once per frame in a `withFrameNanos` loop, or cache the hit result keyed by rounded `(x, y)`, scroll, zoom and selection and skip the walk when the quantized position is unchanged. Assign the hover states only when the resulting hit differs.
    - **Impact:** high — **Effort:** M

20. **Make `hitAt` compute the scale once and binary-search keyframes**
    - **Evidence:** `Timeline.kt:1294-1325` (`timeScale()` at `:1297` and `:1303`); `Timeline.kt:1360-1364` (`keyNear`).
    - **Problem:** `hitAt` constructs `TimeScale` more than once, and `keyNear` uses `minByOrNull` over every keyframe of the layer with a lambda that computes `scene.frameStart` and `time.x` for each candidate. Selecting a layer with many keys makes every hover and press O(keys).
    - **Fix:** Build one `TimeScale` at the top of `hitAt` and pass it down. In `keyNear`, early-out when `x` is outside the clip plus `KeyGrab`, then binary-search the sorted keyframe list by `scene.frameStart(frame)` and compare the two neighbors.
    - **Impact:** high — **Effort:** S

21. **Remove per-target allocations from `moveTarget`**
    - **Evidence:** `Timeline.kt:683-688`; called from `Timeline.kt:1704-1718` via `moveApply`.
    - **Problem:** `moveTarget` maps every target once per offset (two offsets), producing `2 × targets` `Triple` objects, then filters and runs `minByOrNull`. `moveApply` is called on every pointer event and on every auto-scroll frame, so a timeline with hundreds of snap points allocates and scans thousands of objects per event.
    - **Fix:** Use a single loop over `targets`: for each hit compute `start = hit - offsetFrames` for both the start and end anchor, reject negatives, compute the gap, and track the best `(frame, gap)` in primitive locals. Return the same `MoveTarget` without intermediate collections.
    - **Impact:** high — **Effort:** M

22. **Avoid rebuilding the full snap index on gesture start**
    - **Evidence:** `Timeline.kt:695-703`; callers at `Timeline.kt:1374`, `:1470` and `:1700` through `sceneSnapTargets` (`:834-842`).
    - **Problem:** `snapTargets` builds a set containing the playhead, every bookmark, and both edges plus every keyframe of every non-skipped layer. Each keyframe requires a full `keyframeTimes()` walk and `scene.frameAt` conversion. On a large project the first press of a drag blocks the UI while the index is constructed.
    - **Fix:** Maintain per-layer snap-frame lists keyed by layer node identity (reuse the keyframe cache) and merge only layers whose nodes changed since the previous build. Compute the playhead/bookmark contributions separately. Optionally build the index off the UI thread and start the drag once it is ready.
    - **Impact:** medium — **Effort:** L

23. **Precompute row and locked-id lists for range selection**
    - **Evidence:** `Timeline.kt:1444-1451`, especially `Timeline.kt:1450`.
    - **Problem:** Every select-drag update allocates `layers.asReversed().map { it.id }` and separately filters/maps all layers to produce the locked-id set. Dragging a selection across many rows does this per pointer event, even though the layer order and lock state do not change during the gesture.
    - **Fix:** Build `rowIds` and `lockedIds` once in `longPress` (the layers cannot be reordered while range-selecting) and pass them to `RowDrag.slideSelection`; derive the result with index range operations rather than new lists per update.
    - **Impact:** medium — **Effort:** M

24. **Update only the shifted range in `liftUpdate`**
    - **Evidence:** `Timeline.kt:1822-1843`, especially `Timeline.kt:1833` and `:1836-1841`.
    - **Problem:** When a lifted row crosses a slot, the code builds a full `id → index` map, performs the reorder, then iterates every layer in the new scene to update slide animations. All of this is O(number of layers) per slot crossing during a drag.
    - **Fix:** Compute the `from`/`to` indices before the edit; only layers between those indices shift by one. Update `slides` for that range using the known `±1` shift, and avoid materializing the `before` map.
    - **Impact:** medium — **Effort:** S

25. **Replace repeated `rowOf` scans with an index map**
    - **Evidence:** `Timeline.kt:1743` (`layers.indexOfFirst`); callers include `Timeline.kt:956`, `:1329`, `:1762`, `:2199` and `:2294`.
    - **Problem:** `rowOf` performs a linear search over all layers. It is called on selection changes, lock-menu opening, lift start, and every frame of `drawLifted` while a row is lifted. With many layers this adds an O(n) scan to each of those paths.
    - **Fix:** Maintain an `id → row` map in `TimelineView`, rebuilt when the layer list changes (or derived alongside `layersState`), and use it in `rowOf`. For the lift path, store the row in the lift state and avoid the lookup entirely.
    - **Impact:** medium — **Effort:** M

26. **Carry the resolved layer into drag start**
    - **Evidence:** `Timeline.kt:1453-1470`, especially `:1458` and `:1462`.
    - **Problem:** `hitAt` has already resolved the row and layer when the gesture begins, but `beginDrag` re-finds the layer with `layers.firstOrNull { it.id == hit.id }`, filters all layers for `trimGroup`, and builds a set of group ids. This duplicates work at the start of every trim gesture.
    - **Fix:** Include the layer id/index in the `Hit.Grip` result, or look the layer up through the id→row map. Compute the trim group from `MultiSelect.ids` once; avoid the `map { it.id }.toSet()` allocation by passing the existing id set.
    - **Impact:** low — **Effort:** S

27. **Use one long-press timer instead of a timeout per pointer event**
    - **Evidence:** `Timeline.kt:2095-2097`.
    - **Problem:** While waiting for a long press, each loop iteration wraps `awaitPointerEvent()` in `withTimeoutOrNull`. Every incoming move event creates and cancels a timeout coroutine/job, which is pure overhead before the gesture even becomes a drag.
    - **Fix:** Launch a single long-press coroutine on `down` that delays the remaining time and sets a flag/triggers the action; cancel it when movement exceeds slop or the pointer is released. Keep the event loop on a plain `awaitPointerEvent()`.
    - **Impact:** medium — **Effort:** M

28. **Debounce wheel-settle jobs**
    - **Evidence:** `Timeline.kt:1582`; wheel invocation at `Timeline.kt:377-383`.
    - **Problem:** Each wheel event launches a new coroutine that delays 120 ms and calls `settle()`. The job is assigned to `motion` without cancelling the previous one, so a trackpad burst leaves many older jobs running and competing to settle the same scrub state.
    - **Fix:** Keep a dedicated `settleJob`, cancel it before launching the next, or apply `debounce(120)` to a wheel-settle flow. `stopMotion()` should also cancel the pending settle job.
    - **Impact:** medium — **Effort:** S

29. **Avoid constructing two scenes to decide a group reorder**
    - **Evidence:** `Timeline.kt:1733-1741`, especially `Timeline.kt:1739`.
    - **Problem:** For a multi-row reorder, the code calls `reorderBlock` to build a candidate scene, materializes both old and new layer-id lists for comparison, and then calls `state.edit { reorderBlock(...) }`, which builds the scene a second time. This runs on every pointer move that crosses a slot.
    - **Fix:** Compute whether the target slot changes the group's relative order directly from the group indices and target index; call `state.edit` only when the order actually changes, and let the edit build the scene once.
    - **Impact:** medium — **Effort:** S

30. **Stop recomputing every trimmed layer on every trim event**
    - **Evidence:** `Timeline.kt:1600-1615`, especially `:1607-1610`; `shared/kotlin/app/absentmotion/ai/ClipSmooth.kt:139-153`; `shared/kotlin/app/absentmotion/model/Motions.kt:272-281`.
    - **Problem:** `trimBy` calls `trimmedEdges` for the grabbed layer and every selected layer on each pointer event. Each `trimmedEdge` runs `withEdgeMotions` (which can construct a temporary `Scene` per motion slot) and `trimmedClip`; the subsequent `withClip` re-walks media URIs and folds every media record. A multi-select trim therefore performs O(group × scene media) work per event.
    - **Fix:** Apply the same frame delta directly to each selected layer's start/end where the group shares an edge, and recompute edge motions only for layers whose edge actually moved. Coalesce updates to one per frame. In `withClip`, add the media records referenced by the changed layer instead of filtering the entire media list each time.
    - **Impact:** high — **Effort:** M

31. **Cache the speed-map mapping during keyframe drags**
    - **Evidence:** `Timeline.kt:1385-1395`; `shared/kotlin/app/absentmotion/model/VideoTiming.kt:416-440`, especially the `repeat(40)` loop at `:431-439`.
    - **Problem:** On a layer with a speed map, `withKeyframesMoved` performs a 40-iteration binary search per pointer event. Each iteration constructs a new `VideoTiming`, copies the node with a shifted speed map, and evaluates a landing frame. This is tens of node rebuilds for every mouse move.
    - **Fix:** Compute the media→project mapping once when the key is grabbed (the source key frame is fixed for the gesture), cache the bracket/result, and translate the target using that mapping. Only re-run the search if the requested target moves beyond the cached bracket.
    - **Impact:** high — **Effort:** L

32. **Coalesce clip-move edits and update the group in one pass**
    - **Evidence:** `Timeline.kt:1704-1719` (`state.edit` at `:1718`); `Timeline.kt:712-717` (`movedClips`).
    - **Problem:** `moveApply` emits a scene edit on every pointer event, and `movedClips` folds over the grabbed layer plus the whole group, calling `Scene.update` for each. Every `update` maps all scene children and constructs `Layer` wrappers, making a group move O(group × layers) per event. High-polling input multiplies this further.
    - **Fix:** Store the latest `wanted` time and apply one edit per frame in a `withFrameNanos` loop. Replace the fold with `scene.updateAll(ids, timeMs = null) { ... }` so the children list is rebuilt once, or move all group layers with a single child-list map.
    - **Impact:** high — **Effort:** M

33. **Remove the two deep scene-equality checks per edit**
    - **Evidence:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:424-455`, especially `:448`; `EditorState.kt:660-671`, especially `:662`; `shared/kotlin/app/absentmotion/model/XmlNode.kt:45-46`.
    - **Problem:** `changed == before` and `next == scene` compare `Scene` value classes, which delegate to `XmlNode.equals` and structurally compare the entire XML tree. Every timeline drag step therefore deep-compares the whole scene twice, even though the operation already knows it changed the node.
    - **Fix:** Use identity checks for the no-op case (`changed.node === before.node`, `next.node === scene.node`). Keep structural equality only for callers that genuinely need it, or add an explicit “changed” flag to `EditorState.edit`/`EditHistory.edit` for hot gesture paths.
    - **Impact:** high — **Effort:** S

34. **Skip the full `editFlags` traversal for timing-only edits**
    - **Evidence:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:431`; `shared/kotlin/app/absentmotion/model/XmlNode.kt:52-64`.
    - **Problem:** Every edit calls `direct.node.editFlags()`. The newly created root has no cached flag value, so it recursively visits every direct child (and cached subtrees) to determine whether group/outline/face/stab propagation is needed. Clip moves and keyframe moves do not need those flags, but pay the traversal per pointer event.
    - **Fix:** Let callers pass the flags they require (or a `timingOnly`/`structureChanged` hint) into `edit`, and skip `editFlags()` when the operation only changes `startTime`, `endTime`, or `kf` attributes. Alternatively compute flags incrementally during the scene update.
    - **Impact:** medium — **Effort:** M

35. **Decouple header resizing from thumbnail tile size**
    - **Evidence:** `Timeline.kt:1155` (`resizeHeader` calls `refit()` per move); `Timeline.kt:340` (`tileMs` depends on `view.dpPerSecond`); `shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:70` and `:75-82`.
    - **Problem:** While dragging the header edge with fit-follow enabled, every pointer move changes `timelineZoom`, which changes `tileMs` for every media strip. Each visible video row then re-runs `thumbnailTimes`, restarts its `produceState`, and cancels in-flight frame extraction; the 120 ms spacing delay adds further stalls.
    - **Fix:** Update `headerDp` live but debounce `refit()` until pointer-up (or quantize it to a few steps). Make `tileMs` depend on a coarse zoom bucket rather than the continuous zoom value, so thumbnail requests survive small header/zoom changes.
    - **Impact:** medium — **Effort:** S
