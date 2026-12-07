# 45 — Keyframe editing, selection and interpolation

Scope: `Keyframes.kt`, the timeline keyframe hit-test/drag/render path, shape-key editing, easing UI, live keyframe recording, and the scene/engine apply path that every keyframe edit traverses. Effort is rough implementation time for one engineer: S ≈ 2–4 h, M ≈ 1–2 d, L ≈ 3–5 d.

## 1. Binary-search the keyframe segment in `valueAt`

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:128`
- **Problem:** `keys.indexOfFirst { it.t > t }` linearly scans a sorted list on every interpolation. `valueAt` is called for every animated property of every layer while scrubbing, playing, and while panels resolve their current values.
- **Fix:** Replace the scan with a binary search over the sorted key times (`FloatArray` plus a custom lower-bound, or `java.util.Collections.binarySearch`). Return the segment index so callers can reuse it.
- **Impact:** O(n) → O(log n) per evaluation. With 100–500 keys on a property this removes a repeated linear scan from the hottest interpolation path.
- **Effort:** S.

## 2. Blend typed values instead of splitting strings per sample

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:248-270`
- **Problem:** The vector branch of `blend` does `a.split(',').map { trim().finiteFloat() }` and the same for `b` on every evaluation, validates both lists, allocates an output `FloatArray`, and calls `formatFloats` (which uses `String.format` per component). This is the common path for location/scale/pivot/color interpolation.
- **Fix:** Parse each keyframe value once into a small numeric representation when the key is loaded, keep it alongside the XML (or in a node-local cache), and blend two `FloatArray`s without intermediate strings. Serialize only when writing a key back to XML.
- **Impact:** Removes several allocations and float parses per animated component per frame; especially visible on text- or transform-heavy scenes at 60 fps.
- **Effort:** M.

## 3. Stop crossing JNI for every non-cubic easing sample

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:48` and `:135`
- **Problem:** Bounce, elastic, cyclic, random and step easings are evaluated through `NativeEngine.ease(...)`. In `Easing.at` the string is regenerated with `toString()`; in `valueAt` the raw attribute is passed. Android's `NativeEngine.ease(String, Float)` also allocates a one-element `FloatArray` (`android/src/main/kotlin/app/absentmotion/engine/NativeEngine.kt:128`), and the native side parses the easing text again for each sample.
- **Fix:** Cache a sampled LUT (64–128 samples plus linear interpolation) per `Easing`, evaluated in Kotlin, or add a native curve object that accepts sequential samples without re-parsing. Use the existing batch `ease(String, FloatArray)` only to fill the LUT.
- **Impact:** Eliminates a JNI transition, a `FloatArray` allocation and a text parse for every non-cubic interpolation. Large win during playback and while dragging handles.
- **Effort:** M.

## 4. Cache cubic-bezier solves instead of re-solving per sample

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:169-195`
- **Problem:** `cubicBezier` runs up to 8 Newton iterations and falls back to 60 bisection steps whenever Newton does not meet `1e-5`. The same curve is solved from scratch for each successive `u` during playback; `Easing.at` and `valueAt` both reach this code.
- **Fix:** Precompute a monotonic x→s table (33 or 65 entries) per `Easing` and interpolate it, or warm-start the Newton solve from the previous sample and cap the fallback. Cache the table on the `Easing` value.
- **Impact:** Removes the worst-case 60-step loop and reduces cubic interpolation to a lookup plus a few multiplies.
- **Effort:** M.

## 5. Stop rebuilding/sorting the keyframe list after every node copy

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:104-107`
- **Problem:** `keyframes` is cached per `XmlNode` in `keyCache`, but every edit creates a new node, so the first read after a drag tick filters all children, builds a `Keyframe` with `attrs - KnownKeyAttributes` per `kf`, and sorts the result again. During a keyframe drag this happens repeatedly for drawing, hit-testing and easing queries.
- **Fix:** Keep keyframe data in an immutable sidecar shared across structurally unchanged nodes, or update the cached list incrementally when one key changes. Avoid sorting when the inserted key is already in time order.
- **Impact:** Removes O(n) parsing/sorting/boxing from every frame of a keyframe drag and from every panel query after an edit.
- **Effort:** L.

## 6. Cache `isKeyframed` instead of rescanning children

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:109`
- **Problem:** `isKeyframed` scans all children and parses each candidate `t` via `keyTime()` on every call. It is used by `Layer.moves()`, cycle-loop checks, preset logic and UI state that runs repeatedly during selection and panel composition.
- **Fix:** Derive the flag from `keyCache`/keyframe metadata (set it when the list is built) and store it on the node, invalidated with the rest of the keyframe cache.
- **Impact:** Turns a repeated child scan into a cached boolean; modest but frequent in selection/panel paths.
- **Effort:** S.

## 7. Bound `Easing.parse` without clearing the whole cache

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:58-67`
- **Problem:** The global `ConcurrentHashMap` is cleared wholesale once it exceeds 512 entries. A scene with many distinct curves (or imported projects) repeatedly fills the map, clears the active curves, and reparses them on the next frame. Lookups also allocate through `trim()` when the key is not already interned.
- **Fix:** Use an access-ordered LRU (e.g. `LinkedHashMap` with `removeEldestEntry`, 2–4k entries) or attach the parsed `Easing` to the owning keyframe/node so it is collected with the scene. Keep a small intern table for the common presets.
- **Impact:** Avoids parse spikes and cache thrash during playback and easing editing.
- **Effort:** S–M.

## 8. Do not re-sort and reformat every keyframe per value edit

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:111-120`
- **Problem:** `withKeyframes` filters out all existing `kf` children, sorts the full list, and runs `String.format(Locale.US, "%.6f", k.t)` for every key on each call. A single-key value or easing change therefore rebuilds and formats the whole property.
- **Fix:** Keep the caller's list sorted and replace one entry in place; skip the sort unless an insertion changes order. Parse/format only the changed key, and defer full XML serialization to gesture end where possible.
- **Impact:** Each keyframe drag/value edit becomes O(1) formatting plus one list copy instead of O(n) `String.format` calls.
- **Effort:** M.

## 9. Pass the linked-component set into `fullyLinked`

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:202-208`
- **Problem:** `withValueAt` computes `linkedComponents` at line 203, then calls `fullyLinked(parts.size)` which computes `linkedComponents` again at line 200/206. It also filters the children list twice (lines 208–209) and re-splits the current value.
- **Fix:** Compute the linked set once, pass it into a private `isFullyLinked(count, linked)` helper, and perform a single `children.partition`/filter. Reuse the already-split component array for the linked merge.
- **Impact:** Removes duplicate child scans and set allocations for linked scale/location keyframes, a common transform path.
- **Effort:** S.

## 10. Query the easing segment once per panel/navigation action

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:230-236`; `shared/kotlin/app/absentmotion/editor/EditorActions.kt:284-285`
- **Problem:** `stretchAt` calls `keyframes` and scans the list with `indexOfFirst`; `stretchFrame` calls `stretchAt` twice (lines 284–285), while `Scene.easing` and `Scene.stretchProgress` query the same segment separately in `Scene.kt:405-425`. Opening the easing panel or stepping between stretches repeats the work.
- **Fix:** Add one `keyframeSegment(snap)` result carrying index, previous key, next key and progress; pass it to `openEasing`, `stretchFrame` and `EasingPanel`. Cache the last query per node/playhead.
- **Impact:** Fewer list scans and consistency between the easing graph's progress line and the actual segment being edited.
- **Effort:** S–M.

## 11. Cache loop mode and pause instead of parsing `loopPause` per frame

- **File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:140-145`
- **Problem:** For looping layers, `loopTime` reads and parses `"loop"` and `"loopPause"` strings on every `valueAt` call, then recomputes the cycle. This is inside the interpolation path for every looping property.
- **Fix:** Parse loop mode and pause into a small cached record on the node/scene, store the pause as a float, and return early when loop mode is off.
- **Impact:** Removes string parsing and attribute map lookups from every interpolated looping property per frame.
- **Effort:** S.

## 12. Build keyframe times as primitive arrays in one pass

- **File:** `shared/kotlin/app/absentmotion/model/Scene.kt:441-455`
- **Problem:** `keyframeTimes` uses `sortedSetOf<Int>` (boxing every time), recursively walks the selected node, and for speed maps constructs a `VideoTiming`. `otherKeyframeTimes` calls it twice and does a list-to-set subtraction. Callers include snap-target construction, navigation stops and `Timeline.otherKeyFrames`.
- **Fix:** Accumulate into an `IntArray` (or `IntArrayList`), sort/dedupe primitives, and collect scoped + other times in one traversal. Cache the result per node and scope.
- **Impact:** Reduces per-layer allocations and duplicate walks on drag start, J/K navigation and selected-row rendering.
- **Effort:** M.

## 13. Patch the moved key directly in `withKeyframesMoved`

- **File:** `shared/kotlin/app/absentmotion/model/VideoTiming.kt:424-426` and `:450-460`
- **Problem:** In the common non-speed case, `allKeysMoved` recursively maps every child of the scoped node (or the entire layer when `scope == null`), and `keysMoved` filters the key list twice plus sorts on every pointer event. Dragging one key therefore touches the whole property/effect subtree.
- **Fix:** Resolve the source key index at grab time, remove/copy/insert that single `kf` child, and use binary search for the destination position. Only walk children when the scope is genuinely unknown.
- **Impact:** O(tree) work per drag tick becomes O(n) on one key list; much lower allocation and GC pressure.
- **Effort:** M.

## 14. Replace the 40-iteration speed-key search with a cached monotonic solve

- **File:** `shared/kotlin/app/absentmotion/model/VideoTiming.kt:429-439`
- **Problem:** Dragging a speed keyframe enters a 40-step bisection. Every iteration calls `shifted(mid)`, which copies the `speedMap` and constructs a new `VideoTiming`; that constructor samples every speed segment (up to 250 points each, with native easing). A single drag tick can therefore rebuild the speed curve dozens of times.
- **Fix:** Build the media→local mapping once at `grabKey` time, then solve the target position with a secant/binary search against cached samples, or invert the simple linear/constant ramps analytically. Reuse the same timing for all frames of the drag.
- **Impact:** Removes an O(40 × segments × samples) burst per pointer move when editing speed keyframes; this is the most expensive keyframe drag in the model.
- **Effort:** M–L.

## 15. Build `VideoTiming` lazily and share its integration samples

- **File:** `shared/kotlin/app/absentmotion/model/VideoTiming.kt:43-67`
- **Problem:** The constructor eagerly samples every speed segment into up to 250 integration points and calls `NativeEngine.ease(..., FloatArray(count))` per non-linear segment. `VideoTiming(this)` is created by `curveSpan`, `speedCurve`, `withKeyframesMoved`, `atVideoTime`, and UI code, often repeatedly for the same node.
- **Fix:** Cache the integral table per speed-map node identity, size the sample count by segment duration (lower minimum, adaptive refinement), and share sample arrays across consumers. Invalidate only when `speedMap` changes.
- **Impact:** Reduces speed-editing and export setup cost, and prevents repeated sampling during a speed-key drag.
- **Effort:** M.

## 16. Remove per-access lock and allocation from the `videoTiming` cache

- **File:** `shared/kotlin/app/absentmotion/model/VideoTiming.kt:116-121`
- **Problem:** Every `Layer.videoTiming` access allocates a `NodeKey` and enters `synchronized(timings)` twice (lookup and insert). The cache is a 64-entry access-ordered map, so export or playback over many video layers also evicts and rebuilds timings frequently.
- **Fix:** Store the timing on the layer/scene cache (invalidated by node identity), use a non-blocking identity map, or use `computeIfAbsent` under one short critical section. Size the cache from the active layer count.
- **Impact:** Removes a lock and allocation from a property read that occurs per video layer per frame/render.
- **Effort:** S–M.

## 17. Index shape keys instead of rescanning every knot per key

- **File:** `shared/kotlin/app/absentmotion/model/VectorPaths.kt:111-116`
- **Problem:** `shapeKeys` collects every knot keyframe time, then calls `shapeAt(path, time, exact = true)` for each time. `shapeAt` loops every contour and knot, and each knot's `vec()` linearly searches that part's keyframe list at the requested time (with a `valueAt` fallback). With K key times and N knots this is O(K² × N), with no cache.
- **Fix:** Transpose the key data once: build a `time → per-knot value` table by walking each knot's sorted keyframes, then materialize `ShapeKey` entries from it. Cache the result on the path node and invalidate on shape edits.
- **Impact:** Point-editor entry, key navigation and `withContoursAt` currently pay this cost; caching makes them linear in K×N.
- **Effort:** M.

## 18. Update only the edited shape key during point drags

- **File:** `shared/kotlin/app/absentmotion/model/VectorPaths.kt:146-151` and `:118-142`
- **Problem:** `withContoursAt` calls `shapeKeys` (the O(K²×N) path above) and then `withShapeKeys`, which rebuilds every contour, every knot and every animated component into new XML. Point dragging calls this on every pointer move.
- **Fix:** Keep the `ShapeKey` list in the point-editing session/editor state; update the affected knots in the current key only, and write back a single `kf` value per changed component. Reserve full `withShapeKeys` for add/remove-key operations.
- **Impact:** Point drags on an animated shape stop scaling with total key count × knot count.
- **Effort:** M–L.

## 19. Use a node-keyed primitive cache for Timeline keyframes

- **File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1204-1226`
- **Problem:** The cache is `HashMap<Pair<Long, KeyScope?>, List<Int>>`, so every row paint allocates a `Pair` for lookup. The computed list is boxed and passed through `distinct()`. When `size > layers.size * 4 + 16`, the code clears the entire map, dropping every layer's cache; `keyFrameNodes` also retains old `XmlNode` references.
- **Fix:** Use a per-layer cache entry keyed by node identity, storing an `IntArray` of frames (and optionally x positions for the current scale). Invalidate or replace one entry per layer edit; keep a weak reference to the old node. Avoid `distinct()` by deduping during conversion.
- **Impact:** Lower allocation and fewer full cache rebuilds while scrubbing/dragging on projects with many rows and scopes.
- **Effort:** M.

## 20. Binary-search keyframe hit testing using precomputed x positions

- **File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1360-1363`
- **Problem:** `keyNear` runs `minByOrNull(::distance)` over all visible keys; each `distance` call invokes `scene.frameStart(frame)` and `time.x(...)`, then `takeIf` calls `distance` again. This runs on every desktop pointer move through `hitAt`/`hover`.
- **Fix:** Cache a sorted array of key x positions for the current `TimeScale`, binary-search the nearest entry, and compare squared pixel distance against `KeyGrab²`. Rebuild only when the scale, node or scope changes.
- **Impact:** Hover and selection latency becomes O(log n) instead of O(n), and avoids repeated frame/time conversions.
- **Effort:** S–M.

## 21. Compute `otherKeyframeTimes` in one traversal

- **File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1233-1243`; `shared/kotlin/app/absentmotion/model/Scene.kt:455`
- **Problem:** On every cache miss, `otherKeyFrames` builds `keyFrames(layer).toSet()` and then calls `layer.otherKeyframeTimes(scope)`, which itself runs `keyframeTimes()` and `keyframeTimes(scope)`—two full recursive walks—followed by set subtraction, then maps every time to a frame and calls `distinct()`. The cache miss happens whenever `layer.node` changes, i.e. every drag tick.
- **Fix:** Collect scoped and unscoped times in a single walk, subtract while collecting, and cache the resulting `IntArray` keyed by node + scope. Reuse the already-computed scoped key list.
- **Impact:** Removes two full keyframe walks plus set/list allocations per frame for the selected layer during a key drag.
- **Effort:** S–M.

## 22. Cache scene snap targets and exclude far-away keys

- **File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:695-703`
- **Problem:** `snapTargets` builds a set containing the playhead, bookmarks, every layer's start/end, and every keyframe (`layer.keyframeTimes()`) on every grab. There is no time-range filter and no scene-level cache; on a large project this is thousands of entries and boxed set insertions before the drag starts.
- **Fix:** Cache a sorted `IntArray` of snap times per scene node, rebuilt only when the scene changes. During a drag, query only the window around the dragged key; for keyframe drags restrict to the selected layer's time range and nearby rows.
- **Impact:** Reduces press-to-drag latency and allocation on large timelines, especially keyframe and trim drags.
- **Effort:** M.

## 23. Avoid duplicate snap work in `grabKey`

- **File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1366-1375`
- **Problem:** `grabKey` calls `sceneSnapTargets` (which already includes every layer's keyframes) and then immediately calls `otherKeyFrames`, which calls `keyFrames` and performs another full scan to add non-scoped keys. All of this happens synchronously on pointer down.
- **Fix:** Build one prepared snap index during hover/idle and reuse it for press; derive "other keys" from that index. Defer the snap target computation until movement exceeds touch slop if the drag never starts.
- **Impact:** Cuts keyframe drag start latency and avoids duplicated scans on every key press.
- **Effort:** S–M.

## 24. Preview keyframe drags without a full scene edit per tick

- **File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1385-1394`
- **Problem:** Each frame delta calls `state.edit(KEY_MOVE)`, which runs `Scene.update` over all layer nodes, `withChildren` media scans, history equality, and `engine.setScene`. For a single key moving on a single property, this is a lot of whole-project work per pointer/frame.
- **Fix:** Keep the grabbed layer and original key in `TimelineView`, draw the key at `keyFrame` as a ghost, and commit one scene edit on release. If live preview is required, apply a direct property-node patch and skip media/engine structural scans during the gesture.
- **Impact:** The main scalability fix for keyframe drag smoothness: drag cost becomes independent of project size.
- **Effort:** L.

## 25. Batch diamond drawing for non-highlighted keyframes

- **File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2547-2571`
- **Problem:** `drawKeyframes` rewinds the path and rebuilds a four-point diamond for every key, then issues up to three `drawPath` calls per key (accent stroke, black stroke, fill) on the selected row. A row with 50 keys produces 150+ draw operations every frame.
- **Fix:** Append all faint/other diamonds into one `Path` and draw once per style. Keep only the current/grabbed key separate for the accent stroke. Reuse cached x positions from the key cache.
- **Impact:** Cuts draw-call count and path churn on dense keyframe rows at 60 fps.
- **Effort:** S–M.

## 26. Batch other-key diamonds

- **File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2574-2589`
- **Problem:** `drawOtherKeys` repeats the same per-key path construction and `drawPath` call for every non-scoped property key on the selected layer, and its list is rebuilt on each node change.
- **Fix:** Append all diamonds into a single `Path` and issue one draw; cache the list in the same node-keyed entry used by `keyFrames`. Share the batching helper with `drawKeyframes`.
- **Impact:** Dense selected layers with many animated properties stop paying one draw call per dim key.
- **Effort:** S.

## 27. Skip media URI rescans for keyframe-only edits

- **File:** `shared/kotlin/app/absentmotion/model/Scene.kt:201-208`
- **Problem:** Every `Scene.update`/`withChildren` builds two identity sets and calls `mediaUris()` on the dropped old children. The changed layer is always "dropped", so its entire subtree is walked; if it contains media, `node.copy(children = children).mediaUris()` walks the whole scene again. Keyframe edits never change media declarations.
- **Fix:** Compute media changes from the media declaration list/attributes only, skip `mediaUris()` when the edited layer contains no media-bearing attributes, and cache a URI set per node identity for the cases that do need it.
- **Impact:** Removes one to two full subtree walks from every keyframe drag tick.
- **Effort:** M.

## 28. Avoid full `walkForEngine` scans on keyframe-only `setScene`

- **File:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:442-453`
- **Problem:** `fresh` is based solely on `next.node !== walkNode`. Every keyframe edit creates a new root, so `setScene` calls `walkForEngine()` over the entire scene to collect fonts, images, models and media declarations for every preview update.
- **Fix:** Keep a structural revision that only changes when text/font, model, image or media nodes change, or memoize `walkForEngine` per node identity and reuse child scans. A keyframe-only edit should reuse the previous `EngineSceneWalk` wholesale.
- **Impact:** Removes an O(scene nodes) traversal from every frame of a keyframe drag and from scrubbing edits.
- **Effort:** M–L.

## 29. Patch one keyframe when the easing handle moves

- **File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:258-262`; `shared/kotlin/app/absentmotion/model/Scene.kt:427-438`
- **Problem:** Each easing-handle move calls `setEasing` → `withEasing`, which runs `stretchAt` and `keyframes`, copies the key list, rebuilds it through `withKeyframes` (sort + `String.format` for all keys), then reconstructs the transform/element chain. This happens on every pointer event during a graph drag.
- **Fix:** Add `withKeyframeEasing(index, Easing)` that replaces only `attrs["e"]` on the target `kf`, caches the serialized easing string, and leaves surrounding nodes structurally shared. Coalesce to one update per frame and commit history on release.
- **Impact:** Easing editing on properties with many keys becomes a single-attribute update instead of a full property rebuild.
- **Effort:** M.

## 30. Isolate the easing graph from panel recomposition and JNI resampling

- **File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:104-127` and `:184`
- **Problem:** `EasingPanel` reads `state.easing`, so every handle move recomposes the whole four-column panel. `Graph` then resamples all 201 points through `NativeEngine.ease(easing.toString(), ...)`, and `Presets` calls `easing.copy(prefixes = emptyList())` plus `EasingCatalog.matches` for each preset on every composition.
- **Fix:** Keep drag position in local `Canvas` state and draw the curve from a cached LUT; move preset/family columns behind `derivedStateOf` or `key(easing.type)` so they do not recompose per pixel. Compute the prefix-free easing once per frame.
- **Impact:** Smooth 60 fps handle dragging, fewer JNI calls, and much less Compose work per event.
- **Effort:** M.

## 31. Stop recomputing the key target from interpolated values per composition

- **File:** `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:506-535`
- **Problem:** `known` is built during every composition; for fill, border/shadow and frame panels it calls `valueAt`-backed getters (`fillColor`, `shownFrame`, border target), and `onKeyframe(target.ref)` calls `keyframeAt` → `keyframes`. `LayerTools` recomposes as `sampleMs` changes, so this repeats every frame even though the target reference is unchanged.
- **Fix:** `remember` the `KeyTarget` by panel/tab/layer id and only resolve the interpolated default when the keyframe icon state or value actually changes. Derive keyframe presence from the cached segment metadata instead of re-parsing the property.
- **Impact:** Removes per-frame panel interpolation/key parsing during playback and scrubbing.
- **Effort:** S–M.

## 32. Cache keyframe navigation stops for J/K

- **File:** `shared/kotlin/app/absentmotion/desk/DeskJump.kt:25-37` (called from `shared/kotlin/app/absentmotion/desk/DeskShortcuts.kt:101-102`)
- **Problem:** Every `previousKey`/`nextKey` call rebuilds `keyFrames`: it takes `chosenLayers` (or all layers when nothing is selected), flattens `keyframeTimes` for each, filters, maps to frames and then filters/max/min. The shortcut declares `repeats = true`, so holding J/K repeats the whole scan.
- **Fix:** Cache a sorted `IntArray` of navigation stops keyed by scene node + selection + key scope, invalidated on edit, and binary-search next/previous. Reuse `EditorActions.navigationStops` instead of maintaining a second implementation.
- **Impact:** Key-repeat navigation on large projects stops scaling with layers × keys per repeat.
- **Effort:** S–M.

## 33. Reduce per-frame keyframe comparisons in `LiveRecording.capture`

- **File:** `shared/kotlin/app/absentmotion/editor/LiveRecording.kt:143-146`
- **Problem:** For each changed node, capture materializes `old.keyframes.map { it.t to it.v }` and `keys.map { ... }`, then filters each list again to build `away`. This runs for every recorded frame, allocating O(keys) pairs per keyframed property even when only the current value changed.
- **Fix:** Compare the two key lists in a single index walk (times and values), or mark the edited property from the initiating gesture and record its current value directly. Only fall back to a structural diff when the node shape changed.
- **Impact:** Cuts allocation and comparisons during 60 fps recording of keyframed transforms.
- **Effort:** M.

## 34. Append live-recording samples instead of re-sorting all keys per frame

- **File:** `shared/kotlin/app/absentmotion/editor/LiveRecording.kt:60-69` and `:190-198`
- **Problem:** During recording, `render(scene, simplify = false)` runs every frame and calls `mergeRecording`, which filters the original keys against every kept sample (`kept.none`) and then `sortedBy` the growing sample list. Recording n frames costs roughly O(n² log n) and repeatedly rebuilds every track's XML.
- **Fix:** Maintain each track's key list in frame order and append the new sample at the end while the frame index is monotonic. Run `simplifyRecording` once when recording stops or the lap ends; batch the per-track `withRecordedProperty` updates into one tree rewrite.
- **Impact:** Long recordings scale linearly instead of quadratically, keeping the recording UI responsive on long takes.
- **Effort:** M.

## 35. Use a keyframe-specific edit path in `EditorState.edit`

- **File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:424-455`
- **Problem:** A keyframe drag tick goes through the generic edit pipeline: `direct.node.editFlags()` recursively inspects the new tree, `changed == before` deep-compares scenes, `history.edit` deep-compares again at line 662, and `lockRefusal` loops all layers. All of this for a known single-property change on an unlocked layer.
- **Fix:** Add an `editKeyframe(layerId, elementPath, from, to)` entry point that skips edit-flag discovery and deep equality, updates the affected node directly, and marks only the changed layer dirty for history. Fall back to the generic path for speed/effect/linked-keyframe cases.
- **Impact:** Removes repeated whole-tree checks from every keyframe drag and makes the remaining per-tick work proportional to the edited property, not the project.
- **Effort:** M.
