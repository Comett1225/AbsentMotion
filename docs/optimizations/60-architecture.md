# Architectural hotspots: state, scene model and UI entry points

Static, read-only audit of `3e5e78943`. No profiling or builds were run; line numbers refer to that revision. Effort is S (< 1 day), M (1–3 days), L (> 3 days). Impact is the expected effect on interactive editing (drag/scrub/playback), not export throughput.

The shared pattern behind most findings: the editor treats one immutable XML root as the source of truth for everything, and then re-derives typed data (layers, transforms, media indexes, engine XML) from that root on every interactive step. Structural sharing keeps the model correct, but the read and bridge paths are not incremental.

---

### 1. One root `Scene` state invalidates the whole editor on every edit

**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:96,101,106-114`

**Problem:** `private var root by mutableStateOf(...)` is the only document state. Every layer property write produces a new `XmlNode` root and writes `root`, so every composable that read `state.scene` or `state.project` is invalidated — Preview, Timeline, top bar, every panel, and the effects in `EditorScreen`. Compose can skip unaffected children, but each `state.scene` access is a dependency on the same state, and `scene` is a computed getter that re-reads `root` on each access. A 200-layer project therefore invalidates essentially the entire editor on each drag frame.

**Fix:** Split the document into a `SceneStore` with `root: State<Scene>` plus a stable map of per-layer `State<XmlNode>` (or one revision counter per layer). Make panels and Preview read `selectedNode`/`layerNode(id)` states, and let Timeline/Preview read a `sceneRevision` derived state only for structural changes. As an intermediate step, wrap per-layer reads in `derivedStateOf { state.project.node.layerNode(id) }` and keep full-scene reads (video URIs, camera detection) behind node-identity keys.

**Impact:** High — fans every edit out to all inspector/preview/timeline consumers; the dominant source of wasted recomposition on large projects.

**Effort:** L

---

### 2. Group focus rebuilds the scene and re-merges media on every edit

**File:** `shared/kotlin/app/absentmotion/editor/GroupActions.kt:40-47,57-70`; `EditorState.kt:106-114`

**Problem:** `EditorState.scene` calls `focused(path)` whenever `root.node` changes. `focused()` walks each group id, constructs `Layer` wrappers, and merges shared media with `node.children.filter { it.name == "media" && it["uri"] !in have }`. `withFocused()` runs on every edit while inside a group and calls `mediaUris()` on both the edited scene and the root (`inner.node.mediaUris().containsAll(...)`), then possibly `withoutOrphanMedia(node.mediaUris())` — two full-tree URI walks plus set operations per edit, even for a single transform value.

**Fix:** Cache the focused scene in `EditorState` by `(root.node identity, groupPath)` and invalidate only when the enclosing group node changes. Cache each group's own media URI set on the group `Layer`/`SceneCache`; pass the edited group node and the root media list into `withFocused` instead of rescanning. Replace the final `mediaUris()` check with the cached media declaration set and keep orphan GC on add/remove operations only.

**Impact:** High for nested projects; per grouped edit is currently O(total nodes) with multiple set/list allocations.

**Effort:** M

---

### 3. `state.selected` is rebuilt (parsed and sampled) on every read

**File:** `EditorState.kt:357`; `shared/kotlin/app/absentmotion/model/Scene.kt:68-70,326-331`

**Problem:** `val selected: Layer? get() = selectedId?.let { scene.layerAt(it, sampleMs) }`. `layerAt` resolves the node, wraps it in `Layer`, and `at()` parses `fps` and `startTime`/`endTime`, computes `frameOfMs` and allocates a new `Layer` with a new range. Panels (`LayerTools`, `EffectSettings`, `MoveTransformPanel`) and Preview read `state.selected` repeatedly during composition; after each edit the root changes and every read repeats the parse.

**Fix:** Add a cached `SelectedView(selectedId, node, t, snap)` in `EditorState`, keyed by `(selection, scene.node identity, frame)`. Expose `selectedNode`, `selectedT` and `selectedSnap` separately so panels can read primitives, and have `at()` accept the already-parsed `fps` from the scene header cache (see point 8). Panels should `remember` a facts record keyed by the selected node rather than calling `state.selected` per row.

**Impact:** Medium-High — removes dozens of string parses and Layer allocations per recomposition during drags.

**Effort:** S

---

### 4. History pins 200 full scenes and copies the redo deque per gesture

**File:** `EditorState.kt:646-720` (666,718)

**Problem:** `EditHistory` stores `Entry(scene, note)` up to `MAX_UNDO = 200`. Each entry pins its root; structural sharing helps only for untouched subtrees, and every drag frame creates a new path from the root to the edited layer, so 200 entries can pin 200 distinct root paths. `redoBeforeGesture = redoStack.toList()` also allocates and retains a list copy on every gesture start.

**Fix:** Store undo entries as the inverse edit (layer id + previous `XmlNode`, plus structural operations for add/remove/reorder) instead of full scene roots, with a node-count/byte cap in addition to the 200-entry cap. Keep the redo deque as a persistent immutable structure and snapshot it lazily only when `cancelGesture` actually restores entries.

**Impact:** Medium — memory growth on long sessions and GC pressure exactly when a gesture begins.

**Effort:** M

---

### 5. Every edit performs two full structural `Scene` comparisons

**File:** `EditorState.kt:448,662` (also `514`)

**Problem:** `EditorState.edit` does `if (changed == before) return`; immediately afterwards `EditHistory.edit` does `if (next == scene) return`. Both are `XmlNode.equals`, recursing through attribute maps and children lists. A drag frame therefore deep-compares the changed path twice, plus `forgetEdit`/`amend` compare again. The caller already knows `direct.node !== before.node`, so these comparisons add no information on the interactive path.

**Fix:** Make node identity the dirty check (`changed.node === before.node`), and carry an explicit `dirty` flag or monotonically increasing edit id from the mutation site. Keep structural equality for import/undo validation and for external scenes, not for gesture edits.

**Impact:** Medium-High — removes O(changed tree) comparisons from every drag/scrub step.

**Effort:** S

---

### 6. `frame` setter rebuilds recorded scenes per playback frame

**File:** `EditorState.kt:199-212,525-536`

**Problem:** While `liveRecording != null`, every forward `frame` write calls `recordFrames(old + 1, value)`. That loops each frame, calls `recording.hold(next, frame)`, then `record(next)`; `record` runs `withMattesFollowing` and `withOutlinesFollowing` over the root, calls `root.withFocused`, and pushes an `EditHistory` entry. Recording at 60 fps rebuilds the edited path and runs global maintenance passes once per frame although only one property's keyframe value changes.

**Fix:** Accumulate the recorded frame range and apply one `Scene` mutation per `withFrameNanos` tick (or per gesture end) that writes all sampled keyframes into the affected layer in one `withKeyframes` call. Suppress `withMattesFollowing`/`withOutlinesFollowing` for pure keyframe edits, and record a single history entry for the recording gesture.

**Impact:** High during motion recording/keyframe capture; low for normal edits.

**Effort:** M

---

### 7. Lock validation eagerly rebuilds every enclosing focused scene

**File:** `EditorState.kt:437`

**Problem:** `if (direct.node !== before.node) lockRefusal(before, direct, groupPath.indices.any { root.focused(groupPath.take(it))?.layer(groupPath[it])?.locked == true })`. Kotlin evaluates the `any` argument before calling `lockRefusal`. For each group-path prefix, `focused()` walks groups, merges media (point 2) and `layer()` builds an id map. A three-level group path does three such builds on every edit, including ordinary transforms where no lock exists.

**Fix:** Maintain a `groupLocked` boolean when entering/exiting groups (the group node is already resolved there) and pass that value into `lockRefusal`. Only run the lock walk when `editFlags()` or the changed child indicates a `lock`/`startTime`/`endTime` attribute is present. This removes the eager `groupPath.indices.any` construction entirely.

**Impact:** Medium-High for grouped projects; removes per-edit group-scene reconstruction.

**Effort:** S

---

### 8. Scalar attributes are parsed on every access (`fps`, layer times, id)

**File:** `Scene.kt:14-18,72-80,288,296-297`

**Problem:** `Scene.fps` runs `node["fps"]?.toIntOrNull()` on every access; `frameStart`, `frameAt` and `frameTime` call `fps` each time, so frame math reparses the same string. `Layer.id`, `startTime` and `endTime` do the same with `node["id"]`, `node["startTime"]` and `node["endTime"]`, and `endTime` calls `startTime` again. Timeline draw, playback, hit testing and `Scene.update` hit these getters hundreds of times per frame.

**Fix:** Parse the header and per-layer scalars once into `SceneCache` (fps, width, height, totalTime, lastFrame, layer id/start/end) when a node is created or parsed. Add internal overloads that take the parsed `fps` and reuse it inside frame loops; back `Layer`'s scalar accessors with the cached metadata rather than attribute lookups.

**Impact:** High — these accessors sit on nearly every hot path; string parsing dominates small-object allocation.

**Effort:** S

---

### 9. `update`/`updateAll` wrap every child and then rescan all layers

**File:** `Scene.kt:106-118,201-209`

**Problem:** `update` maps `node.children`; for every child it constructs `Layer(it)` just to compare `id`, including non-matching layers. The matching child is wrapped again with `.at(timeMs, fps)` (fps parse plus Layer copy). `withChildren` then builds another children list and runs `maxOfOrNull { Layer(it).endTime }` over all layers, parsing start/end for each, before writing `totalTime`. One attribute edit therefore costs O(layers) Layer wrappers and 3+ list copies.

**Fix:** Keep an id→index map in `SceneCache`; in `update`/`updateAll` copy `children` once and replace by index, avoiding `Layer` construction for non-targets. Store each child's end time in the cache and recompute `totalTime` only when the edit changes a layer's start/end or adds/removes layers.

**Impact:** High — O(layers) parses and list copies per drag step.

**Effort:** M

---

### 10. `withChildren` allocates identity sets and media walkers for every edit

**File:** `Scene.kt:201-211`

**Problem:** Even for an attribute-only edit, `withChildren` allocates two identity sets (`identitySet(node.children)`, `identitySet(children)`), filters the children twice, and — when anything looks dropped — allocates a `HashSet` for `flatMapTo { it.mediaUris() }` plus a `node.copy(children = children)` for the GC check. It also always rewrites the `totalTime` attribute.

**Fix:** Have `update`/`updateAll` pass explicit `removed`/`added` lists (empty for attribute edits) so `withChildren` can skip both identity sets and media scanning. Keep a reusable identity buffer in a thread-local `SceneEditContext` for structural edits, and run media GC only when a `LAYER_TAGS` child was actually removed.

**Impact:** Medium — several collections per edit; measurable GC reduction in continuous drags.

**Effort:** S/M

---

### 11. Layer transform getters split, parse and allocate arrays per call

**File:** `Scene.kt:304-318,467-470`

**Problem:** `location`, `scale`, `rotation`, `opacity`, `skew` and `tilt` call `transform()`, which does `node.child("transform")?.child(name)` (two linear scans), then `valueAt(t)`, then `floats()` — `split(',')`, `map`, `dropLastWhile`, and a fresh `FloatArray` plus default array. Preview reads these every composition; transform panels read several per row; `skew` additionally calls `Math.toDegrees` on each access. Animated properties rescan the keyframe list inside `valueAt`.

**Fix:** Cache parsed transform values per property and node identity in `SceneCache`, with a compact keyframe array for animated values so `valueAt` becomes a binary search over a reused array. In panels, read the values once into a `remember(node, frame)` facts object and pass primitives down to rows.

**Impact:** High on transform/rotation drags; Preview is the most frequent caller.

**Effort:** M

---

### 12. `layer(id)` builds a full ID map on the first lookup of every scene version

**File:** `XmlNode.kt:71-77`; `Scene.kt:68`

**Problem:** `layerNode(id)` lazily creates a `HashMap<Long, XmlNode>` containing all direct children and retains it in `SceneCache`. `Scene.layer` is called after every edit for selection validation, Timeline hit tests and panel reads, so every new root/focused node pays an N-entry map build; `Scene.layerAt` adds a Layer allocation on top of that.

**Fix:** Store `id → index` in the parsed scene/`SceneCache` and resolve by index instead of building a node map. Return a lightweight `Layer` referencing the child node and cached metadata. For single-layer attribute edits, reuse the previous index map and only rebuild it when the children list changes structurally.

**Impact:** Medium-High — removes one hash-map build per edit/selection read.

**Effort:** S

---

### 13. `XmlNode.with` copies the whole attrs map for each attribute

**File:** `XmlNode.kt:81-93`

**Problem:** `with` implements `attrs + (attr to value)` or `attrs - attr`, allocating a new linked map for every attribute. Layer edits chain `.with("startTime").with("endTime")`, keyframe writes build a map per key (`withKeyframes`), and `movedTo`/`withTimes`/`withTransform` chain several writes. `withChild` similarly creates a new children list for every child replacement.

**Fix:** Add `XmlNode.withAll(vararg pairs)` and `withAttributes(map)` that copy attributes once, then use them in `Layer.withTimes`, `movedTo`, `withTransform` and `withKeyframes`. Batch child replacement into a single list copy in `withChild`/`withElement`. For keyframes, reuse the `Keyframe.extra` map instead of allocating a new attrs map per key.

**Impact:** Medium — cuts map/string churn for multi-component property writes.

**Effort:** M

---

### 14. `mediaUris()`/`videoUris()` walk the whole tree uncached

**File:** `shared/kotlin/app/absentmotion/model/Media.kt:44-74`

**Problem:** `mediaUris`, `imageUris` and `videoUris` recursively visit every node on every call. They are called from UI composition (`Timeline.kt:329`, `EditorScreen.kt:85`), edit paths (`GroupActions.kt:68-69`, `Scene.kt:205-207`) and media checks. Because the call sites are keyed on `state.scene.node`, any attribute edit changes the key and triggers a fresh full-tree walk even when no media changed.

**Fix:** Cache the three URI sets per `XmlNode` in `SceneCache`, invalidated naturally by node identity. Update them incrementally in `withChildren` from the edited layer's cached set plus the add/remove delta, and expose the cached sets to UI call sites instead of recomputing.

**Impact:** High — full XML walks are one of the largest per-edit CPU costs on big projects.

**Effort:** M

---

### 15. `NestedClock` is rebuilt on every nested time conversion

**File:** `shared/kotlin/app/absentmotion/model/NestedScenes.kt:13-28,87-91`

**Problem:** `nestedTime` and `nestedHostTime` construct a `NestedClock`, which parses `retime`, `retimeIn`/`retimeOut`, `retimeLength`, `speedMap.valueAt` (keyframe scan), `scene.totalTime`, `fps` and start/end. `Layer.nested` also scans children for `scene`. Nested layers call these during timeline drawing, video/audio sampling and hit testing, so a group row can rebuild the same clock many times per frame.

**Fix:** Cache `NestedClock` per `(layer.node identity, hostFps)` on the scene's layer metadata; have `Layer.nested` return the cached Scene. The clock's constructor already computes everything needed, so this removes all repeated parsing after the first access per scene version.

**Impact:** Medium-High for nested/group-heavy timelines.

**Effort:** S

---

### 16. `layerTracks()` and `videoSamples` rescan the scene several times per rendered frame

**File:** `NestedScenes.kt:125-139`; `shared/kotlin/app/absentmotion/media/PreviewVideoStamp.kt:19-32`

**Problem:** `Scene.layerTracks()` is cached, but `videoSamples` filters the whole track list, calls `isMissing` (a linear media scan) per track, and builds `VideoSample` lists on every call. `renderNow` calls `previewReady` and `previewShown`, while `visible` calls `videoSamples` again — 3–4 full filters/maps per frame. `PreviewVideoStamp.matches` also compares the full `Scene` structurally.

**Fix:** Cache a `videoTracks` list in `SceneCache` and compute one `List<VideoSample>` per `(node, time, playing)`, reusing it for ready/shown/visible. Make `PreviewVideoStamp` compare `scene.node ===` before falling back to equality, and cache `isMissing` per URI in the media map.

**Impact:** Medium — per-frame CPU/allocation on video projects, with warm-up scans at 30–60 Hz.

**Effort:** S/M

---

### 17. Post-edit maintenance walks every group/outline for unrelated edits

**File:** `EditorState.kt:431-436`; `shared/kotlin/app/absentmotion/ai/VideoBackground.kt:230-242`; `shared/kotlin/app/absentmotion/model/ShapeCatalog.kt:74-93`

**Problem:** If the edited tree contains any group or outline shape, `edit()` runs `withMattesFollowing(before)` and/or `withOutlinesFollowing(before)`. `withMattesFollowing` maps all root children, recurses into every `embedScene`, compares each inner scene (`earlier == inner`, deep `XmlNode` equality) and inspects AI marks. `withOutlinesFollowing` builds `associateBy { it["id"] }` over all root children, maps all children, and allocates `outlineInputs` triples for changed shapes. These run for a simple location drag as soon as the flag exists anywhere in the project.

**Fix:** Scope both passes to the edited child: pass the changed layer/group node and its previous counterpart, recurse only into that group, and skip the pass entirely when the relevant edit flag did not change. Use node identity for the group-scene comparison and recompute outline SVG only when `outlineShape` or its input properties changed.

**Impact:** High for grouped/outline projects; can dominate per-frame edit cost.

**Effort:** M

---

### 18. Every edit serializes the entire scene to XML for the native engine

**File:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:442-475`; `shared/kotlin/app/absentmotion/engine/SceneFile.kt:24-36`; `android/src/main/kotlin/app/absentmotion/engine/NativeEngine.kt:27-32`

**Problem:** `EngineThread.setScene` stores the Scene and `applyPending` (engine thread) calls `setEngineScene` → `NativeEngine.setScene(node)` → `smallSceneBytes`: query `Runtime` memory, write the entire XML into `CappedBytes`, then `toByteArray()` (a second full copy). Scenes above the 8 MB cap are written to a temp file instead. This happens for each pushed scene, including drag intermediates, competing with rendering on the engine thread.

**Fix:** Add a native incremental edit entry point (`setLayerXml(id, xml)` or a scene patch) so a drag sends only the changed layer. Until that exists, throttle full pushes during gestures (e.g., one every 2–3 frames) and send a full push only at `endGesture`/commit. Reuse a `ByteArrayOutputStream`/direct buffer and avoid the second `toByteArray()` copy; keep full serialization for import/export.

**Impact:** High — O(scene bytes) serialization on every edit, on the thread that renders preview frames.

**Effort:** L

---

### 19. `walkForEngine` walks the full tree on every scene push

**File:** `shared/kotlin/app/absentmotion/model/Media.kt:95-108`; `EngineThread.kt:446-453`

**Problem:** On every changed root node, `setScene` runs `next.node.walkForEngine()`, building three `LinkedHashSet`s (fonts/images/models) and a media list over all nodes, then allocates `walkKey = listOf(images, models, media, budget)`. A rotation-only edit re-walks the whole scene and can trigger font/media job launches even though no text or media node changed.

**Fix:** Maintain the font/image/model/media indexes in `SceneCache` and update them from the edit delta. Only call `walkForEngine` when the edit flags indicate text/media/model changes, and compare the previous `EngineSceneWalk` by node identity before launching jobs.

**Impact:** Medium-High — removes a full-tree traversal per drag frame.

**Effort:** M

---

### 20. Video/audio update path compares whole scenes and runs synchronously

**File:** `EngineThread.kt:460-464`; `android/src/main/kotlin/app/absentmotion/media/VideoLibrary.kt:74-77,97-103`

**Problem:** `setScene` calls `audio?.setScene(next)` and `videos?.update(next, time, playing)` synchronously. `VideoLibrary.update` allocates a `Request` (including a default `Smoothing`) and runs `latest == next`; `Request` is a data class whose first field is `scene`, so a new scene node triggers a deep `XmlNode` comparison before `timeMs` is even checked. Non-media edits therefore pay a media comparison and dispatch.

**Fix:** Compare `latest.scene.node === next.node` and `latest.timeMs`/`playing` manually before allocating a `Request`; hoist one `Smoothing` instance. Skip both `audio.setScene` and `videos.update` when the edit flags show no audio/video change, and move audio scene application off the UI thread if it touches engine state.

**Impact:** Medium — removes per-edit deep compares and unnecessary dispatches; reduces drag jank.

**Effort:** S

---

### 21. Draft/commit saves serialize the whole project on gesture boundaries

**File:** `EditorState.kt:476-496`; `shared/kotlin/app/absentmotion/library/SaveQueue.kt:40-44,74-85`

**Problem:** `sendDraft` (posted at most once per frame) passes the full `Scene` to `saver.draft`; `endGesture` calls `saver.commit`/`draft` and then `saver.flush()`, which cancels the debounce and submits an immediate write. Every queued payload is a full Scene, and `ProjectStore.save`/`Recovery.write` serialize the whole XML; the queue retains the Scene while debouncing. A 30-second drag produces dozens of full-scene payloads for a handful of changed attributes.

**Fix:** Submit `(node, dirtyLayerIds)` instead of the root, keep the existing debounce, and serialize once from the accumulated dirty set. Avoid `flush()` on every gesture end (reserve it for lifecycle stop/export) or coalesce it with the next commit; reuse the previous serialized file when `node` identity and the dirty set are unchanged.

**Impact:** Medium — disk I/O and GC spikes at every gesture end, plus retained scene payloads.

**Effort:** M

---

### 22. `AutomaticPreview`'s snapshotFlow builds a `CacheKey` containing the whole Scene

**File:** `shared/kotlin/app/absentmotion/ui/editor/RenderPreview.kt:275,290-295`; `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:197,450-451`

**Problem:** `PreparationRequest(PreviewCache.keyOf(state), ...)` is constructed inside `snapshotFlow`; `keyOf` reads the scene/settings and creates `CacheKey(projectId, scene, divisor, ...)`. `snapshotFlow` compares each new output to the previous via `equals`, and `CacheKey`'s data-class equality compares the full `Scene` (an `XmlNode` tree) before scalar fields. Playback produces a new request every frame; edits produce one per edit, so the scene is deep-compared at frame rate.

**Fix:** Make the request hold `sceneNode: XmlNode` (or a version long) and compare by identity. Build a `CacheKey` only when a cache operation actually runs. Split `timeMs`/settings into a separate flow so playhead changes never touch the scene key.

**Impact:** High — removes deep XML comparisons from the per-frame snapshot flow.

**Effort:** S

---

### 23. `cacheMatches`, `hasCamera` and `blurred` rebuild keys and scan layers per edit

**File:** `RenderPreview.kt:118-121`; `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:173,207`

**Problem:** `cacheMatches` calls `PreviewCache.keyOf(state)` (a new `CacheKey` with Scene) and compares `PreviewCache.key == ...` (deep equality) on each invalidation; `Preview.cacheUsable` derives from it. `hasCamera` runs `state.scene.layers.any { it.kind == "camera" }` and `blurred` runs `node.hasEffect(setOf("absent.motionblur", "absent.shutterblur"))` inside `remember(state.scene)`, so each edit does a full layer/tree scan plus a structural key comparison in the preview composition path.

**Fix:** Cache `hasCamera` and `hasBlur` in `SceneCache` when the scene is parsed/updated. Compare cache ownership with `PreviewCache.key?.scene?.node === state.scene.node` plus scalar settings, and make `cacheMatches` a `derivedStateOf` over node identity and `mediaRevision` rather than rebuilding a key.

**Impact:** Medium — per-edit full scans and deep equality in the most frequently invalidated composable.

**Effort:** S

---

### 24. Preview restarts its selection effect on every scene edit and re-enters native quad/matrix calls

**File:** `Preview.kt:212-227,232-239`

**Problem:** `LaunchedEffect(state.selectedId, scene, mediaRevision, ...)` uses the whole `scene` as a key, so every edit cancels and restarts the effect and its `snapshotFlow { state.timeMs }` collector. Each restart calls `engine.layerQuad` and `engine.layerMatrix`, which take the engine `captureLock`; during a drag this issues repeated lock acquisitions between render frames. The multi-select effect follows the same pattern.

**Fix:** Key the effect on `selectedId` and the selected layer's node identity (or a `selectionRevision`), not the scene. Coalesce `layerQuad` and `layerMatrix` into one engine call per frame, and keep the existing `takeUnless { playing }` guard. Restart only when the selected node, crop mode or camera mode changes.

**Impact:** High during transform drags; reduces engine-lock contention and coroutine cancellation churn.

**Effort:** M

---

### 25. Per-frame `PreviewView`/`Triple`/list rebuilds on the preview path

**File:** `Preview.kt:154-185,195-201`; `EngineThread.kt:580-589`

**Problem:** `Preview` builds `PreviewView` and a `selection` list each composition. The effect then allocates `Triple(state.timeMs, state.frame, cachedPlaying.value)`, calls `baseView.copy(timeMs = ...)`, assigns `state.previewView`, and `engine.setView` allocates `view to serial` twice (`pendingView`, `requestedFlow`) while updating a `StateFlow` per frame. `soloIds` and `guides` are copied into the data class.

**Fix:** Reuse a mutable `PreviewView` scratch (or pass `timeMs` separately to `setView`), keep `soloIds`/`guides` as stable lists updated only on `MultiSelect.revision` or guide changes, and replace the `Triple` with a packed `Long` or two distinct `snapshotFlow`s. Have `setView` take the serial separately so the `Pair` allocations disappear.

**Impact:** Medium — removes per-frame allocations from the hottest 60 fps UI path.

**Effort:** S

---

### 26. Preview surface allocates a full-surface bitmap via PixelCopy after each render

**File:** `Preview.kt:322`; `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:86-99`; `EngineThread.kt:362-363`

**Problem:** `SceneSurface` is called with `stillKey = state` (always non-null). On every `rendered` change it waits 300 ms, then allocates `Bitmap.createBitmap(surfaceFrame.width, height, ARGB_8888)` and requests a `PixelCopy` into `engine.still`. `EngineThread.Still` is a plain `@Volatile var`; replacing it does not recycle the previous bitmap, so each pause after an edit can allocate and GC a full preview-resolution bitmap and force a GPU readback.

**Fix:** Capture stills only for explicit preview handoff/transition use, key the effect on a commit serial (`endGesture`/draft generation) rather than `rendered`, reuse one surface-sized bitmap buffer, and recycle the previous `Still.bitmap` when replacing it.

**Impact:** Medium — large bitmap allocations plus readback stalls after edits.

**Effort:** M

---

### 27. Timeline recomposes every playback frame because `strips` depends on the playhead

**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:325,333-343,906-913,1198-1202`

**Problem:** `remember(view) { derivedStateOf { view.stripWindow() } }` reads `timeScale()`, whose `nowMs` is `state.playheadFrame` via `frameTimeMs`. During playback the derived state changes every frame. `Timeline` reads `strips` to build `mediaPictures`, so the entire Timeline composable recomposes per frame, rebuilding the `buildMap` and calling `mediaStripPicture`/`videoStripPicture` composables for every visible row, restarting their `produceState` work. The draw phase already reads the frame in `drawBehind`.

**Fix:** Derive the strip window from scroll/zoom only (anchor `fromMs`/`toMs` to `viewStartMs` and viewport, or snap to a coarse bucket) and read it solely in the draw phase. Keep `mediaPictures` in a `remember` keyed by row range and zoom, updated only when those change; if the playhead must influence the window, use a frame bucket rather than the exact frame.

**Impact:** High — eliminates a full Timeline recomposition per playback frame.

**Effort:** M

---

### 28. `videoUris()` runs during Timeline composition on every scene change

**File:** `Timeline.kt:329-332`

**Problem:** `val videos = remember(state.scene.node) { state.scene.videoUris() }` walks the entire tree each time the node changes, then `produceState(emptySet(), videos, proxyRevision)` re-runs `VideoProxies.among` on IO. Any attribute edit changes `state.scene.node`, so every drag frame triggers a full video URI walk (and a new set) only to find the URI set unchanged.

**Fix:** Cache `videoUris` in `SceneCache` and return the same Set instance when unchanged; key the `produceState` on that set. Alternatively derive video URIs from `scene.media` declarations filtered by type, since that list is already cached.

**Impact:** Medium-High — removes O(nodes) walks from the composition phase during drags.

**Effort:** S

---

### 29. TextMeasurer measures ruler and row labels on every draw frame

**File:** `Timeline.kt:2280,2429-2430,2490`

**Problem:** `drawDeskRuler` measures `view.rulerLabel(frame)` for every major tick; `drawRow` measures `layer.shownName()` for each visible row; `drawDeskHeader` measures the header label with constraints. `drawTimeline` runs from `drawBehind` every frame, including playback and scroll, so each frame creates `TextLayoutResult`s for all visible text even when text, style and width are unchanged. `rulerLabels` caches strings only, not layouts.

**Fix:** Cache `TextLayoutResult` by `(text, style, maxWidth)` in `TimelineView` (LRU sized to visible rows × 2) and reuse it for unchanged widths; premeasure row labels in composition when the layer node/label/font changes. For the ruler, cache per `(frame, major, zoom bucket)`.

**Impact:** High — text layout is one of the most expensive per-frame draw operations.

**Effort:** M

---

### 30. Bookmarks and timecode strings allocate during every Timeline draw

**File:** `Timeline.kt:2220-2227,637-640`; `Scene.kt:42`

**Problem:** `drawTimeline` calls `state.scene.bookmarks` on every draw: it filters children, maps `t` values and sorts the list. It then runs `marks.any { state.scene.frameAt(it) == state.frame }` and builds a playhead timecode through `TimelineMath.timecode` (nested `toString`/`padStart` per component), plus bookmark labels. This repeats every frame while playing or scrubbing.

**Fix:** Cache the sorted bookmark list and its frame set in `SceneCache`, and cache `onBookmark` per frame. Replace `timecode` with a reusable formatter into a `StringBuilder`/char buffer, or memoize the playhead string for the current frame (one-entry cache).

**Impact:** Medium — small allocations, but they occur on every draw and are easy to remove.

**Effort:** S

---

### 31. Keyframe caches allocate Pair keys and rebuild key lists per row per draw

**File:** `Timeline.kt:1204-1243`

**Problem:** `keyFrames(layer)` builds `val key = layer.id to scope` (a new `Pair`) on every call, then hashes and looks up two `HashMap`s. `scopeOf` calls `state.keyScope`, which allocates a `KeyScope` for the selected layer. `keyFrames` is evaluated for every visible row when `drawTimeline` builds `drawRow` arguments, so each draw allocates a Pair per row and may rebuild lists after the `keyFrames.size > layers.size * 4 + 16` clear. `otherKeyFrames` repeats the pattern.

**Fix:** Use a packed `Long` key (layer id plus a scope revision) or per-layer fields in a `LayerKeyCache`; cache keyframe frames on the `SceneCache` keyed by node identity. Compute all visible rows' key lists once per draw and return immutable lists, evicting by layer id rather than clearing the whole map.

**Impact:** Medium — per-row allocation and map churn in the hottest draw loop.

**Effort:** S

---

### 32. `drawAudioBar` walks the waveform column-by-column twice per pixel

**File:** `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:66-76`

**Problem:** For every visible audio row the draw loop advances by `column = 2.dp`, calls `timing.mediaMs` twice per column (re-evaluating the timing map each time), computes `peaks.peak`, and allocates an `Offset` pair for each `drawLine`. At 1000 dp width that is about 500 iterations and 1000 Offsets per row per frame, repeated for every audio layer.

**Fix:** Precompute a peak polyline per `(layer.node, widthPx, zoom)` in a render cache (or on `SceneCache`), then draw one `Path`/polyline. When zoom changes, decimate to pixel columns once and reuse the array; use `drawPoints` with a reusable `FloatArray` to avoid per-segment Offsets.

**Impact:** Medium — CPU/GC cost in the timeline with several audio tracks.

**Effort:** M

---

### 33. `lockReveal` is process-global state that invalidates the whole timeline

**File:** `Timeline.kt:222-231`

**Problem:** `private var lockReveal by mutableFloatStateOf(0f)` is a file-level singleton animated on selection changes. `HeaderWidth`, `ThumbLeft`, `HeaderPictures`, row hit testing and draw code read it through getters. Each animation frame invalidates every reader, so a selection change recomposes/redraws the whole timeline for a 22 dp lock affordance, and two editor instances share the value.

**Fix:** Move the reveal into `TimelineView` as an `Animatable<Float>` or a draw-only `Float` state. Pass `headerWidth`/`thumbLeft` as parameters into draw and hit-test functions, reading the animation value only inside `drawBehind`; give each timeline its own state.

**Impact:** Medium — removes whole-timeline invalidation during the lock animation and cross-editor coupling.

**Effort:** S

---

### 34. EditorScreen walks the project for video proxies on every edit

**File:** `shared/kotlin/app/absentmotion/ui/editor/EditorScreen.kt:83-87`

**Problem:** `snapshotFlow { state.project }.collectLatest { project -> VideoProxies.inUse(state, withContext(Default) { project.videoUris() }) }` fires for every root change. `snapshotFlow` compares each new Scene with the previous via structural equality, then `videoUris()` walks the tree on `Dispatchers.Default` and `VideoProxies.inUse` diffs the set. A drag edit every frame repeatedly allocates and cancels this work.

**Fix:** Collect `state.project.node` identity or a media revision instead of the Scene, skip when the video URI set is unchanged (using the cached set from point 14), and debounce 200–300 ms. Call `VideoProxies.inUse` only when the set differs.

**Impact:** Medium-High — removes a per-edit full-tree scan and coroutine churn outside the editor core.

**Effort:** S

---

### 35. `LayerTools` rebuilds its whole tile grid and selected facts per edit

**File:** `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:156-200,214-296`

**Problem:** `LayerTools` reads `state.selectedId?.let { state.scene.layer(it) }` at the top, so every edit invalidates it. It then re-evaluates `drawn`, beat links, the `derivedStateOf` for gain/past/before, string resources, the `rows` lists and the pager `pages` (only the pager is keyed, and only by `selectedId`). `state.selected` is recomputed at lines 200, 216, 256, 267 and 289, and several `remember` keys include the mutable `Scene`/`state`.

**Fix:** Extract a `remember(selection, layer.node identity)` facts object (kind, label, links, timestamps, flags, gain) and read node identity instead of `state.scene` in the composable. Build `rows` behind that key, replace `remember(state, clipEnd)` derived values with fields from the facts object, and rebuild page lists only when facts change (not on transform edits).

**Impact:** Medium-High — the inspector recomposes on every drag frame although its content rarely depends on the changed transform.

**Effort:** M
