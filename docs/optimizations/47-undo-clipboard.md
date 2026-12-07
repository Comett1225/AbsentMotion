# Undo/Redo, Clipboard and Selection Snapshots — Optimization Audit

Static, read-only review of `shared/kotlin/app/absentmotion/editor` and its callers in `shared/kotlin/app/absentmotion/ui`, `model`, and `library`. Line numbers refer to the current working tree. Impact and effort are engineering estimates, not benchmark results.

### 1. Remove the duplicate whole-scene equality test on every edit
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:448` (and `:662`)
**Problem:** `EditorState.edit` runs `changed == before`, then `EditHistory.edit` runs `next == scene` on the same trees when the group path is empty. `XmlNode.equals` is structural, so every pointer event in a drag pays two traversals of the root attributes and the full top-level child list (each child check short-circuits only when the node reference is shared).
**Fix:** Pass a "known changed" flag from `EditorState.edit` into `EditHistory.edit`, or keep the structural check in only one place. For top-level edits an identity check (`next.node === scene.node`) is sufficient because `changed == before` already covered this case.
**Impact:** High — halves the per-frame comparison work in the hottest edit path.
**Effort:** Low

### 2. Avoid two IdentityHashMap allocations and three list scans in `Scene.withChildren`
**File:** `shared/kotlin/app/absentmotion/model/Scene.kt:203`
**Problem:** Every mutation builds identity sets of the old and new child lists, filters old children against the new set, filters new children against the old set, and flat-maps dropped nodes through `mediaUris`, even when a value edit replaced exactly one layer and no child was added or removed. At 60 Hz on a 500-layer scene this creates roughly 120k map insertions and several list allocations per second.
**Fix:** Add a fast path for equal child counts where a single indexed pass verifies every position is either the same reference or the same layer id; only build identity sets when the size changed or a child node disappeared. Gate the media-drop checks on `children.any { it.name == "media" }` or a cached media presence flag.
**Impact:** High — removes per-frame garbage and multiple O(n) scans from every edit.
**Effort:** Medium

### 3. Stop rescanning every layer to recompute `totalTime` on every edit
**File:** `shared/kotlin/app/absentmotion/model/Scene.kt:202`
**Problem:** `withChildren` computes the scene end with `children.filter { it.name in LAYER_TAGS }.maxOfOrNull { Layer(it).endTime }`. This constructs a `Layer` wrapper and parses `endTime` for every layer on every edit, including transform/opacity/keyframe edits that cannot change timing, and allocates an intermediate filtered list.
**Fix:** Pass a timing-changed hint into `withChildren` (or compare only the changed child's `startTime`/`endTime` attributes) and reuse `node["totalTime"]` when timing did not change. For batch operations compute the end once at the end of the batch.
**Impact:** High — removes an O(layers) scan from every drag frame and undo-producing edit.
**Effort:** Medium

### 4. Scope edit flags to the edited subtree instead of the whole project
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:431`
**Problem:** `direct.node.editFlags()` runs on every edit. The new root always has an empty flag cache, so it walks all top-level children (and any newly created nested nodes) to OR flags. Because the flags are project-global, a single AI matte, outline shape, face path, or stab path anywhere in the project makes every later edit eligible for the follow-up passes at lines 433–436.
**Fix:** Compute flags only for the changed layer/subtree, or store per-layer flags in `SceneCache` and merge them incrementally when a child is replaced. Run `withMattesFollowing`/`withOutlinesFollowing` only when the changed subtree can actually affect them.
**Impact:** Medium–High on projects containing groups, mattes, or outline templates.
**Effort:** Medium

### 5. Reuse the old-layer index in `withOutlinesFollowing` instead of `associateBy` on every edit
**File:** `shared/kotlin/app/absentmotion/model/ShapeCatalog.kt:75`
**Problem:** When any outline template exists, `EditorState.edit` calls `withOutlinesFollowing` on every edit. It builds a new `Map<String, XmlNode>` over all top-level children and recursively compares whole group scenes, even when the edit moved an unrelated layer or changed a slider value.
**Fix:** Keep the id→node map in `SceneCache` (or pass the changed path and diff only that branch), short-circuit when `before.node === after.node`, and avoid rebuilding the map when only a child's inner attributes changed.
**Impact:** Medium — removes a full map build and recursive comparison from each edit in outline-heavy projects.
**Effort:** Medium

### 6. Cache the locked-layer check instead of scanning all layers per edit
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:437`
**Problem:** `lockRefusal` iterates every `before.layers` and, for each locked layer, compares the old and new node trees. It runs before the no-op equality check, so even a gesture step that ends up discarding its result pays the scan. Locks only change when a lock toggle or layer mutation occurs, not on every transform edit.
**Fix:** Keep a `lockedIds` set or a `hasLocks` flag in `SceneCache` (invalidated when a `lock` attribute changes), early-return when the set is empty, and validate only the ids touched by the edit.
**Impact:** Medium — removes an O(layers) loop plus subtree comparisons from every edit.
**Effort:** Low

### 7. Prune `MultiSelect` only when the selection or layer set changes
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:591`
**Problem:** When `MultiSelect.active` is true, `apply` allocates `now.layers.filterNot { it.locked }.mapTo(HashSet())` and a new `LinkedHashSet` on every step. During a multi-selection drag that is every pointer event, although the layer membership did not change; only the transform values did.
**Fix:** Compare the new root's layer-id index with the previous root (or carry a layer-set revision) and skip pruning when the set is unchanged. Clear `MultiSelect.active` when the filtered set becomes empty so the branch stops running after undo removes all selected layers.
**Impact:** Medium — removes an all-layer filter and two set allocations per drag event.
**Effort:** Low

### 8. Defer the undo toast diff until the note is actually needed
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:548`
**Problem:** Every successful undo/redo calls `summarizeEdit(before, after, …)` synchronously on the UI thread before `undo()` returns. `summarizeEdit` builds a full `SceneDiff` (see point 9) and can walk nested groups and keyframe lists, so a key-repeat undo burst does this work dozens of times per second and delays the frame that should show the restored scene.
**Fix:** Set the note immediately from the stored `Entry.note`/`lastActionNote`, and compute the `EditSpot` lazily when the note is tapped or expanded. Alternatively run the diff off the main thread and update the note when it completes; suppress note creation while undo repeats are being coalesced (point 15).
**Impact:** High — removes a full scene diff from the critical undo latency path.
**Effort:** Medium

### 9. Replace `SceneDiff`'s per-level id sets and maps with a single indexed diff
**File:** `shared/kotlin/app/absentmotion/editor/EditDescription.kt:125`
**Problem:** `SceneDiff.walk` allocates two `HashSet<Long>` (`oldIds`, `newIds`), two filtered/mapped lists for additions and removals, and an `associateBy` map for every group level. It does this before discovering that only one layer node changed, and `area()` then rescans that layer's children by name.
**Fix:** Walk both scenes in one pass using the cached layer-id index, compare node identity first, and recurse only into changed groups. Collect the changed layer's child groups once for `area()` instead of filtering by every distinct child name. Apply point 8's deferral as well.
**Impact:** Medium–High — reduces undo note cost from several maps per group level to one branch walk.
**Effort:** Medium

### 10. Compute keyframe diffs once instead of in both `changedKey` and `keyframeVerb`
**File:** `shared/kotlin/app/absentmotion/editor/EditDescription.kt:189`
**Problem:** For a single changed layer, `summarizeEdit` may call `keyframeVerb` (two full keyframe walks) and then `spotOf` → `changedKey` (two more walks). Each walk allocates an `ArrayList<Pair<String, XmlNode>>` and builds a string path per keyframe, producing thousands of temporary strings per undo on a heavily animated layer.
**Fix:** Build the old/new keyframe lists once, pass them into both helpers, and compute `keyT` only when `goTo` needs it. A single tree walk that indexes keyframes by path also lets `keyframeVerb` compare sizes and `t` values without rebuilding the path strings.
**Impact:** Medium for keyframe-heavy layers.
**Effort:** Low

### 11. Bound undo history by retained bytes and drop caches from evicted snapshots
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:648`
**Problem:** `undoStack` keeps 200 full `Scene` roots. Each root owns a `SceneCache` that may contain the full `layers` list, a `HashMap` of every layer id, and a `LayerTrack` list; `EditorScreen` calls `videoUris()` on each new root, which populates `tracks`. The persistent tree shares unchanged nodes, but these per-root caches do not, so 200 snapshots can pin hundreds of thousands of map entries and track objects even though most nodes are shared.
**Fix:** Cap history by an estimated retained-node/byte budget (keep `MAX_UNDO` as a hard count ceiling), clear `sceneCache()` on entries when they are evicted or moved to redo, and avoid populating `tracks`/`ids` for non-current snapshots. If memory is still too high, store per-entry layer diffs instead of whole roots.
**Impact:** High — directly reduces editor memory on large projects.
**Effort:** High

### 12. Release `redoBeforeGesture` when the gesture ends
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:666`
**Problem:** On the first step of a new gesture, `redoBeforeGesture = redoStack.toList()` copies and retains every discarded redo snapshot so `cancelGesture` can restore it. `endGesture` only clears `lastEditKey`; it never clears `redoBeforeGesture`. After undoing a long session and making one edit, up to 200 extra scenes stay reachable until another edit starts.
**Fix:** Clear `redoBeforeGesture` and `droppedBeforeGesture` in `endGesture`/after a successful gesture, since cancellation is no longer possible, or materialize the redo backup lazily only when `cancelGesture` is actually invoked.
**Impact:** Medium–High — releases an entire redo stack of scenes after each completed gesture.
**Effort:** Low

### 13. Do not bypass the save debounce on every gesture end
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:486`
**Problem:** `endGesture` unconditionally calls `saver.flush()`. `SaveQueue.flush` cancels the scheduled task and submits `run` immediately, so the disk thread serializes the whole scene, writes a temporary file, and calls `fd.sync()` right away instead of after the 400 ms debounce. Slider drags that end frequently produce a full project write plus fsync for each gesture.
**Fix:** Let `commit` stay debounced and flush only on lifecycle stop, export, or an explicit save. If recovery drafts need a fast flush, flush only when a draft is pending rather than unconditionally.
**Impact:** Medium–High — removes redundant full-project writes and fsyncs from routine editing.
**Effort:** Low

### 14. Skip version snapshots for undo/redo commits
**File:** `shared/kotlin/app/absentmotion/library/SaveQueue.kt:82`
**Problem:** Every `ProjectSaver` write calls `versions.snapshot(id, scene, SNAPSHOT_GAP_MS)`. When the 120 s gap has elapsed, `ProjectVersions.snapshot` (line 30) computes a SHA-256 digest of the entire scene XML and, if it differs, serializes and fsyncs a second full copy under `versions/`. Undo and redo are the cases where the previous state is already in the undo stack, so versioning their intermediate states adds I/O without adding recoverable information.
**Fix:** Add a `reason`/`version: Boolean` flag to `commit` and pass `false` from `EditHistory.undo`/`redo` and `cancelGesture`; keep versioning for ordinary edits and explicit saves. Alternatively require a larger gap for undo-originated commits.
**Impact:** Medium — avoids duplicate full-scene serialization and fsync during undo bursts.
**Effort:** Low

### 15. Throttle key-repeat undo/redo
**File:** `shared/kotlin/app/absentmotion/desk/DeskShortcuts.kt:73`
**Problem:** `Undo` and `Redo` are registered with `repeats = true`, and the desktop key handler runs them for every OS repeat event. Each call performs a full apply (root state write, engine scene push, toast diff, save commit) with no coalescing, so holding Ctrl+Z queues many whole-scene operations on the main thread.
**Fix:** Accumulate repeated undo/redo requests and apply at most one per Choreographer frame or a short interval, and suppress toast notes during the repeat burst. The same throttle should apply to the menu-driven action in `DeskMenu.kt`.
**Impact:** High perceived jank for a common shortcut on large projects.
**Effort:** Medium

### 16. Coalesce repeated history-note mutations
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:565`
**Problem:** `showNote` appends a new `HistoryNote` and evicts the oldest while `MAX_NOTES` is only 2. Every undo therefore mutates the `mutableStateListOf`, and each surviving `HistoryNoteRow` owns an `AnimatedVisibility`, a `LaunchedEffect`, pointer input, and a draggable modifier (`HistoryNotes.kt:79`). A key-repeat burst churns both slots and restarts enter/exit animations continuously.
**Fix:** If the last note has the same text and is still visible, bump its id or leave it in place instead of adding a new entry; suppress note additions while undo/redo repeats are being coalesced (point 15), and keep the list at one item during a burst.
**Impact:** Medium — removes repeated composition and animation work during undo bursts.
**Effort:** Low

### 17. Cache the layer-id and timing signature in `LiveRecording.capture`
**File:** `shared/kotlin/app/absentmotion/editor/LiveRecording.kt:129`
**Problem:** `capture` runs for every edit made during playback. It builds two lists of every layer id and compares them, then loops all layers comparing `startTime`/`endTime`, before the deeper node walk. A 500-layer project does roughly 1500 list/set operations per recorded pointer event, almost always with an unchanged result.
**Fix:** Store the previous id list and timing signature (or a layer-set/timing revision) in the recording and compare only when the edit can affect membership or timing; pass the changed layer ids from the edit closure so the check can start from them.
**Impact:** High during live recording and motion capture.
**Effort:** Medium

### 18. Reuse changed layer ids instead of building the `fresh` set for every recorded edit
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:440`
**Problem:** While playing, every keyed edit builds `before.layers.associateBy { it.id }`, filters all `direct.layers`, and tests `old !== it.node && old != it.node` for each candidate to derive `fresh`. This duplicates work that `capture` performs immediately afterwards and allocates a `HashMap` plus a filtered list per pointer event.
**Fix:** Have the edit closure report the ids it changed (or diff only the layer updated by `editSelected`), and pass that set to `LiveRecording`; remove the full `associateBy` scan from the playback branch.
**Impact:** High during recording/motion capture.
**Effort:** Medium

### 19. Render live-recording samples once per scrub instead of once per frame
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:528`
**Problem:** Moving the playhead forward while recording calls `recordFrames(first, last)`, which loops every frame, calls `LiveRecording.hold` (which re-renders keyframes into the whole scene), and then `record`, which builds a new root and calls `history.edit`/`apply` per frame. Scrubbing 120 frames performs 120 full scene renders and 120 apply calls for one user gesture.
**Fix:** Append samples for all frames without rendering, then merge/render the affected tracks once at the end of the scrub or once per animation frame; call `history.edit`/`apply` once for the batch.
**Impact:** High when recording or scrubbing while live recording is active.
**Effort:** High

### 20. Batch track updates in `LiveRecording.render`
**File:** `shared/kotlin/app/absentmotion/editor/LiveRecording.kt:196`
**Problem:** `render` iterates `tracks` and calls `next.update(address.layer) { … }` per track. Each `update` rebuilds the top-level children list, recomputes `totalTime`, and runs the `withChildren` identity/media passes, so recording many properties costs O(tracks × layers) per render.
**Fix:** Group tracks by layer id, build each modified layer node once, then apply all layer changes with a single `updateAll`/`withLayers` pass and one `totalTime` computation.
**Impact:** High for multi-property recordings.
**Effort:** Medium

### 21. Avoid two `mediaUris` walks per in-group edit
**File:** `shared/kotlin/app/absentmotion/editor/GroupActions.kt:68`
**Problem:** `withFocused` calls `inner.node.mediaUris()` and `original.node.mediaUris()` on every edit performed inside a nested scene. Each call recursively walks the whole edited subtree and builds a set. `Scene.focused` (lines 44–46) also rebuilds the media URI set and copies the child list whenever an edit invalidates the focused scene.
**Fix:** Compare media node identity or count first and skip the walk when no `media` child changed; cache the media-URI set in `SceneCache` keyed by node identity. `withFocused` can then reuse that cached set instead of walking both trees.
**Impact:** Medium for editing inside groups.
**Effort:** Medium

### 22. Avoid rebuilding the layer-id `HashMap` for every new scene root
**File:** `shared/kotlin/app/absentmotion/model/XmlNode.kt:71`
**Problem:** `layerNode` lazily builds a `HashMap<Long, XmlNode>` over all top-level children. Every edit creates a new root, so the first `scene.layer(id)` after each edit (for example `apply`'s selected-layer check at `EditorState.kt:596`, or an inspector read) rebuilds the whole map. During drags this becomes a map construction per pointer event.
**Fix:** Keep an id→node index on the scene root and update it structurally when children change, or store a parallel `LongArray`/sorted index with the cached layer list. At minimum, avoid the selected-layer lookup in `apply` when the root's child list is structurally unchanged apart from one layer.
**Impact:** Medium — removes a full map build from the post-edit path.
**Effort:** Medium

### 23. Cache `chosenLayers` per scene node and selection revision
**File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:365`
**Problem:** `chosenLayers` filters `scene.layers` and allocates a new list on every access. It is read from composition (`EditorMenus.kt:353`, `StructureUi.kt:315`, `DeskMulti.kt:95`) and repeatedly inside operations (`deleteChosen`, `copySelected`, `pasteEffectsOnChosen`), so a multi-selection toolbar recomputes the same filtered list many times per recomposition and per edit.
**Fix:** Memoize the result by `scene.node` identity plus `MultiSelect.revision` and `selectedId`, or expose a cached list that is only rebuilt when the selection changes.
**Impact:** Medium with multi-selection and large layer counts.
**Effort:** Low

### 24. Collect copy ids in one pass and store only referenced media
**File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:369`
**Problem:** `copySelected` calls `chosenLayers` (filtering all layers), maps it to a `HashSet`, then `layersToCopy` filters `layers` again and rebuilds parent and stray-mask information. It also snapshots `scene.media` — every media declaration in the project — although paste and style paste only use URIs referenced by the copied nodes.
**Fix:** Resolve the chosen layers once and pass the list to `layersToCopy`, then compute `copiedMedia` as `scene.media.filter { it.uri in uris }` using the copied-node URI set (reuse the cached `clipboardUris` from point 28).
**Impact:** Medium for large projects and media libraries.
**Effort:** Low

### 25. Precompute the previous non-mask index in `layersToCopy`
**File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:380`
**Problem:** For each copied layer the mapping runs `(i - 1 downTo 0).firstOrNull { !list.isMask(it) }` to find its base layer. Copying k layers out of n scans backwards up to n positions each time, giving worst-case O(n × k) string comparisons on `clippingMask` and repeated list indexing when long mask runs are present.
**Fix:** Compute a `previousBase: IntArray` in one forward pass over `list` (tracking the last non-mask index) and index it in the map. Apply the same approach to any other backward mask scans in this file.
**Impact:** Medium when copying large multi-selections or mask-heavy groups.
**Effort:** Low

### 26. Batch `pasteLayer` instead of folding `add` per layer
**File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:407`
**Problem:** `pasteLayer` folds `Scene.add` over every copied layer. Each `add` calls `withMedia` per URI (a linear scan of media children), `unique` which runs `node.layerIds().toHashSet()` over the whole scene, and `withChildren` which recomputes `totalTime` and builds identity sets. Pasting k layers is O(k × n) with k full scene scans.
**Fix:** Allocate the needed ids once with `freeLayerIds`, remap/copy layers with that allocator, append all layer nodes in one `withLayers` call, merge referenced media in one pass, and compute `totalTime` once.
**Impact:** High for multi-layer pastes, a primary clipboard action.
**Effort:** Medium

### 27. Preserve structural sharing in `copyLayers`' `remap`
**File:** `shared/kotlin/app/absentmotion/model/LayerCopies.kt:21`
**Problem:** `remap` unconditionally returns `result.copy(children = node.children.map(::remap))` for every node, even when the node is not a layer, has no remapped attributes, and all children are unchanged. Copying or pasting a group therefore deep-clones every keyframe, effect, and property node, inflating paste time and the undo snapshots that retain the pasted tree.
**Fix:** Build the child list only when needed and return `node` when no id/parent/sibling ref changed and every remapped child is reference-identical. Allocate new nodes only along paths that actually changed.
**Impact:** High for pasting or duplicating complex groups.
**Effort:** Medium

### 28. Memoize `clipboardUris` and walk each copied node once
**File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:359`
**Problem:** `clipboardUris` maps every copied layer and effect through `keptUris`, which first calls `mediaUris` (a full recursive walk) and then walks the same tree again for `ai` nodes. There is no cache, and both storage cleanup (`StorageSweep.kt:37`) and project deletion (`ProjectStore.kt:264`) call it, sometimes back to back.
**Fix:** Compute and cache the set on copy/effect-copy behind a clipboard revision counter, and implement a single walk that collects media and AI URIs together. Return the cached immutable set from subsequent calls.
**Impact:** Medium on large clipboards and frequent cleanup passes.
**Effort:** Low

### 29. Limit what the process-wide clipboard retains
**File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:352`
**Problem:** `copiedLayers`, `copiedMedia`, and `copiedFrame` are top-level globals with no size bound or lifecycle hook. They intentionally survive project close for cross-project paste, but that means an arbitrarily large copied group and the entire media list of the old project stay reachable, and their URIs keep files pinned against storage cleanup until the next copy or process death.
**Fix:** Estimate copied node/byte size and cap it (fall back to a compact serialized form or refuse very large copies), filter `copiedMedia` to referenced URIs, and clear the layer clipboard on an explicit app-level reset or low-memory callback while preserving the cross-project paste behavior.
**Impact:** Medium — reduces memory retention and stale-media pinning.
**Effort:** Medium

### 30. Resolve effect paste targets once
**File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:346`
**Problem:** `pasteEffectsOnChosen` calls `scene.effectTargets(ids)` to count targets, then `withEffectsPasted` calls `effectTargets(ids)` again (`Effects.kt:17`) and folds `addEffect` per effect per target, copying each layer's child list for every effect. The second all-layer scan is pure duplicate work.
**Fix:** Compute the target list once and pass it to an internal `withEffectsPasted(targets, effects)`, and build the effect children in one `copy(children = children + effects)` per target instead of repeated `addEffect` copies.
**Impact:** Low–Medium on effect-heavy multi-selections.
**Effort:** Low

### 31. Compute pasted layer bounds in one pass
**File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:418`
**Problem:** `pastedCopies` calls `placed.map { it.location[0] }` and `placed.map { it.location[1] }`, then uses `minOf`/`maxOf` on `location` again for both axes (lines 422–423). Each `location` getter reparses transform properties and allocates a `FloatArray`, so a large paste parses each layer's location up to six times just to center the block.
**Fix:** Iterate `placed` once, accumulate min/max for x and y in locals, and reuse the totals for the centering math and the final offset pass.
**Impact:** Low–Medium for large pastes.
**Effort:** Low

### 32. Precompute movable ids for multi-drag instead of filtering the whole scene per event
**File:** `shared/kotlin/app/absentmotion/editor/StructureActions.kt:543`
**Problem:** `movedTogether` runs for every pointer event of a multi-selection drag. It calls `layers.filter` over all layers and, for each candidate, `chain(l)` (which can allocate a list of up to 17 parent layers) to exclude children whose parent is also selected, then builds a `HashSet`; `updateAll` immediately scans all layers again. The selection snapshot already exists at drag start in `Preview.kt:336`.
**Fix:** Compute the eligible id set and the "selected ancestor" mask once when the gesture starts (cache by `MultiSelect.revision` and scene node) and pass it into `movedTogether`; keep `updateAll` only for the actual scene edit.
**Impact:** High for multi-selection drags in large projects.
**Effort:** Medium

### 33. Precompute row ids and locked ids for timeline selection drag
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1450`
**Problem:** `selectUpdate` runs on every pointer move while dragging a selection in the timeline. It rebuilds `layers.asReversed().map { it.id }` and `layers.filter { it.locked }.map { it.id }.toSet()` each time, allocating two lists and a set over all layers; `slideSelection` then works over the full reversed list. A 1000-layer timeline does this thousands of times per drag.
**Fix:** Cache the reversed id array and locked-id set when the drag begins in `longPress`, where `selectBase` and `selectAnchor` are captured, and have `slideSelection` operate on indices into that array. Invalidate only if the layer list changes during the drag.
**Impact:** Medium for long timelines and range selections.
**Effort:** Low

### 34. Update the multi-selection bounding box incrementally during drags
**File:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:236`
**Problem:** The multi-box effect is keyed on `scene` (`Preview.kt:232`), so every edit during a multi-drag restarts the effect and asks the engine for `layerBounds` for every selected layer. The drag already knows the applied factor and offset, yet the box is recomputed through the engine at pointer rate.
**Fix:** While `multiMoving` is true, transform the box captured at drag start by the gesture delta/zoom locally; query the engine only when the selection changes or the scene changes outside a gesture. Alternatively key the effect on `MultiSelect.ids` plus a structural/media revision instead of the whole scene.
**Impact:** High for multi-selection transforms with many layers.
**Effort:** Medium

### 35. Key the multi-selection cut list on timing/motion state, not the whole scene
**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskMulti.kt:100`
**Problem:** `remember(state.scene, ids) { state.scene.selectedCuts(...) }` treats every edit as a new key because `state.scene` changes on every drag frame. While a multi-selection is being transformed, the panel refilters and sorts all chosen layers and calls `cutBetween` for each adjacent pair, although only transform values changed. `StructureUi.kt:317` repeats the same pattern.
**Fix:** Key the memo on `MultiSelect.ids` plus a structural/timing revision (layer ids and start/end times), or skip recomputation while a gesture is open; use a `derivedStateOf` that reads only the timing and motion attributes that can change the cut list.
**Impact:** Medium for multi-selection editing with the toolbar visible.
**Effort:** Low
