# Audio Editor Panels, Audio Effects UI & Keyframe Editing — Performance Audit

Read-only audit. Line references are against the current working tree. Impact estimates assume the panel is open during playback or a drag unless stated otherwise.

## Audio effects panel

1. **Cache the parsed audio-effect list per layer node.**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:101` (`val effects = layer.audioEffects`); the same getter is read again at `:111-115`, `:141`, and `:150-157`.
   - **Problem:** `Layer.audioEffects` (`shared/kotlin/app/absentmotion/audio/AudioFx.kt:139`) walks `node.child("audioEffects")`, filters the children, and maps each `fx` node to a new `AudioFx` wrapper on every access. The panel accesses it for the bypass button, delete button, list, add button, reorder callback, and rows, so a single recomposition rebuilds the same list several times; every effect edit invalidates the panel and repeats the allocations.
   - **Fix:** Hoist `remember(layer.node) { layer.audioEffects }` in `AudioEffectsPanel` and pass the immutable list to `EffectList`/`EffectDetail`; or cache the parsed list in `SceneCache` keyed by node identity.
   - **Impact:** Medium. **Effort:** S.

2. **Replace preset-list deep equality with a cheap signature.**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:141` (`preset.effects == effects`).
   - **Problem:** There are ten entries in `AudioPresets` (`AudioFx.kt:254-295`). Every list-card recomposition compares the layer's full `List<AudioFx>` against each preset; `AudioFx` wraps `XmlNode`, whose `equals` compares name, the complete attribute map, children, and text (`XmlNode.kt:45-46`). EQ and Voice effects carry 9–13 attributes, so the check performs ten structural XML comparisons just to decide which chips are highlighted.
   - **Fix:** Compare a cheap signature instead (`List<FxKind?>` plus a few normalized params), or store the tapped preset index in panel state and clear it on the first manual edit.
   - **Impact:** Low. **Effort:** S.

3. **Do not make `EffectDetail` observe the playhead.**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:212` (`val now = state.selected`), used at `:213-216` and `:226`.
   - **Problem:** `EditorState.selected` is `scene.layerAt(selectedId, sampleMs)` (`EditorState.kt:357`), and `sampleMs` reads the `frame` state that advances on every playback tick. Reading it unconditionally subscribes the whole detail column — every parameter row, the EQ curve, and all keyframe checks — to playback, so it recomposes at 60 fps while playing even for an effect with no keyframes. It also allocates a new `Layer` copy via `Layer.at` each time.
   - **Fix:** Use `state.selectedLayer` for static data, compute `val animated = fx.animated`, and read `state.sampleMs`/`layer.t` only inside a keyed-param or animated-curve scope. For example, derive `time` as `derivedStateOf { if (animated) state.sampleMs else 0 }`.
   - **Impact:** High. **Effort:** M.

4. **Stop recomputing the EQ curve every playback frame.**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:213` (`EqCurve(fx, now?.t ?: 0f)`) and `:240` (`remember(fx, t) { fx.eqCurve(96, t) }`).
   - **Problem:** `eqCurve(96, t)` calls `eqDb` for 96 log-spaced frequencies; each `eqDb` resolves 13 parameters through `at()` (low-frequency pair, three mid peaks, high pair), and `at()` calls `keyed()` plus `valueAt()` (`AudioFx.kt:200-227`). That is roughly 1,250 parameter lookups and a fresh 96-float array per frame, or about 75k lookups per second while playing. Non-keyed parameters still pay child scans in `keyed()`.
   - **Fix:** Evaluate non-keyed parameters once, interpolate only the keyed ones, cache the array by `fx.node` identity, and quantize time updates to 15–30 Hz while the detail is visible. Add a keyed parameter lookup map instead of scanning `node.children` for every `param.key`.
   - **Impact:** High. **Effort:** M.

5. **Evaluate per-parameter values once, not once per recomposition.**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:214-216` (`for (param in kind.params) { ... fx.at(param, now?.t ?: 0f) }`).
   - **Problem:** Every parameter calls `AudioFx.at`, which calls `keyed(param)` (a linear child lookup) and then `valueAt` (a linear keyframe scan plus string blending) even when the parameter has a static `value`. EQ has 13 params and Voice has 9, so a frame of playback re-evaluates all of them, then passes the result into formatting, sliders, and choice rows.
   - **Fix:** Build a per-effect parameter snapshot once per `fx.node` (`param.key -> Float`) for static params; recompute only params whose `keyed` node is non-null and only when `t` changes. Pass values into `EffectDetail` rows instead of re-reading them in each row.
   - **Impact:** High. **Effort:** M.

6. **Build `audioFxRef` only when the keyframe button is used.**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:215` (`val ref = app.absentmotion.audio.audioFxRef(index, param)`).
   - **Problem:** `audioFxRef` (`AudioFx.kt:235`) interpolates a new property path string (`"audioEffects/fx[$index]/${param.key}"`) for every parameter on every composition. That is 13 new strings per frame for EQ, even though the ref is only needed by the keyframe toggle at `:229`. It also allocates a `PropRef` per row.
   - **Fix:** Create the ref inside the keyframe-button callback, or cache a small `Map<Pair<Int,String>, PropRef>` per `EffectDetail` and reuse it.
   - **Impact:** Low. **Effort:** S.

7. **Cache formatted parameter text instead of formatting every frame.**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:227` (`display(param, shown)`) and `:330-340` (`percent`/`display` implementations).
   - **Problem:** `display` calls `String.format(Locale.US, ...)` (sometimes twice for Hz values) for every parameter on every recomposition; EQ therefore produces about 800 formatted strings per second at 60 fps, plus the mix percentage at line 209. Most values are unchanged between adjacent frames, especially for non-keyed parameters.
   - **Fix:** Use `remember(param.key, shown) { display(param, shown) }` or derive the text only when the rounded display value changes; keep one `Formatter` per unit instead of calling `String.format` repeatedly.
   - **Impact:** Medium. **Effort:** S.

8. **Parse the effect list once inside the parameter setter.**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:218-220`.
   - **Problem:** A drag event first calls `l.audioEffects.getOrNull(index)?.keyed(param)` and then, for the non-keyed path, `l.updateAudioEffect(index)`. `updateAudioEffect` (`AudioFx.kt:149-150`) calls `audioEffects` again and `withAudioEffects` rebuilds the child list; when keyed, the first path writes through `withValue` while the second list parse is avoided but the first still happened. Each pointer event therefore parses the effect container two or three times.
   - **Fix:** Snapshot `val fx = l.audioEffects.getOrNull(index)` once and add `Layer.updateAudioEffectNode(index) { node -> node.with(...) }` that rebuilds the child list a single time; or reuse the `fx` already displayed in the detail row.
   - **Impact:** Medium. **Effort:** S.

9. **Coalesce slider edits to one per frame.**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:275-289`; `move` runs on down (`:281`) and on every pressed pointer event (`:286`).
   - **Problem:** Each `update` invokes the parent `set` lambda, which calls `state.editSelected`. That clones the scene, runs `editFlags()`, deep-compares the scene, records history, and schedules a draft (`EditorState.kt:424-455,538-540`). A high-polling pointer delivers several events per display frame, and identical fractions are still applied because there is no value check. Dragging an EQ or compressor slider can therefore execute several full-scene edits before anything is painted.
   - **Fix:** Keep the latest fraction in a local field, compare it with the last applied value, and apply at most one edit per `withFrameNanos` tick; flush and call `state.endGesture()` on pointer-up/cancel.
   - **Impact:** High. **Effort:** M.

10. **Avoid calling `onKeyframe` for every keyed parameter every frame.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:226` (`fx.keyed(param)?.let { now?.onKeyframe(ref) == true }`).
    - **Problem:** `Layer.onKeyframe` (`Scene.kt:398`) resolves `element(ref)` and calls `keyframeAt`, which linearly scans the property's cached keyframe list. For each keyframed parameter this repeats on every playback frame; the `ref` was just allocated at line 215.
    - **Fix:** Compute a `Map<PropRef, Boolean>` once per `(fx.node, now.snap)` from the keyed nodes' cached `keyframes`, or call `onKeyframe` once per effect instead of once per param. Only evaluate this when `fx.animated` is true.
    - **Impact:** Medium. **Effort:** S.

11. **Cache the EQ grid and curve path.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:240-258`.
    - **Problem:** Each Canvas invalidation rebuilds a 96-point `Path`, recalculates `ln(1000f)` for three guides, and calls `Am.OnDarkDim.copy(...)` inside the draw loop. During scrubbing or parameter drags this happens at pointer rate; without point 4 it also happens every playback frame. The static grid never changes but is redrawn every time.
    - **Fix:** Hoist log constants and colors, build the curve path in `remember(fx.node)`/`drawWithCache` keyed by the actual curve array, and render the static grid once to a cached `Picture` or `ImageBitmap`.
    - **Impact:** Low–Medium. **Effort:** S.

12. **Resolve `fx.kind` once per row and cache the card key.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:172-178` (`known`, `cardBounds` key, label) and `:192-193` (detail).
    - **Problem:** `AudioFx.kind` is `FxKind.entries.firstOrNull { it.xml == node["type"] }` (`AudioFx.kt:110`); `EffectRow` calls it three times and `EffectDetail` again. Each call scans up to 16 enum entries and parses the attribute. The shared-transition key is rebuilt as `"$index:${fx.kind}"` per row per composition.
    - **Fix:** Compute `val kind = fx.kind` once per row/detail and pass it down; add a `FxKind.byXml` lookup map; remember the card key from `(index, kind)`.
    - **Impact:** Low. **Effort:** S.

## Audio library, metering, and audio timeline

13. **Filter the Audio tab library off the composition thread.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioTab.kt:111` (`remember(sorted, query) { sorted.filter { matchesSearch(...) } }`).
    - **Problem:** `sorted` comes from a background `produceState`, but the subsequent filter runs synchronously during composition on the main thread. It calls `matchesSearch` over title, artist, name, and album for every track; with thousands of tracks, changing a sort or opening the tab blocks the first frame. Every query change also filters the entire list again.
    - **Fix:** Fold the filter into the existing `produceState`/`withContext(Dispatchers.Default)` (or a `Flow`) so sort and filter publish one list; precompute lowercase search fields on `DeviceAudio` when it is loaded.
    - **Impact:** High. **Effort:** M.

14. **Keep the preview URI read out of each tile's composition.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioTab.kt:162` (`val playing = preview.uri == file.uri`) and `:167` (`border` decision).
    - **Problem:** Every visible grid tile reads `preview.uri` in composition. Auditioning any file changes that state, so all visible items recompose, re-running palette lookup, `WaveformArt`, titles, durations, and the border modifier. Only one tile's appearance actually changes.
    - **Fix:** Expose a per-URI `State<Boolean>` and read it inside `drawWithContent`/`graphicsLayer`, or split the static art from a small play badge so preview changes invalidate only the draw phase. The same pattern applies to `SoundRow` at `:347`.
    - **Impact:** Medium. **Effort:** S.

15. **Release audition players off the main thread and reuse one player.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioTab.kt:388-403` (`toggle`) and `:406-410` (`stop`).
    - **Problem:** `toggle` calls `stop()`, which synchronously calls `player?.release()` before creating the next `MediaPlayer`. Release waits for native audio teardown, so rapid audition taps, `ON_STOP`, and `DisposableEffect` disposal can block the UI thread; a new player is allocated and prepared for every tap.
    - **Fix:** Keep one prepared player and switch its data source asynchronously, or perform `release()` on `Dispatchers.IO` after clearing the field on the main thread; prepare the next source in the background.
    - **Impact:** Medium. **Effort:** M.

16. **Cache the procedural waveform art.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioTab.kt:370-380` (`WaveformArt`).
    - **Problem:** Every draw of every visible tile runs a `while` loop over the width in 3 dp steps, computes two `sin` calls per column, copies `Color.White`, and issues one `drawLine` per column. The art is static for a given seed and size, but scrolling and preview-state changes (point 14) redraw it.
    - **Fix:** Precompute the column heights once per `(seed, size)` in `drawWithCache`, or build a cached `Path`/`ImageBitmap` and draw it in one call.
    - **Impact:** Low. **Effort:** S.

17. **Format durations once per media item.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioTab.kt:172` (`duration(file.durationMs)`) and `:364-367` (`duration`).
    - **Problem:** Each tile calls `duration`, which allocates a `String.format` result with `Locale.ROOT` on every composition. All visible tiles do this whenever tab state changes (including every preview toggle via point 14), even though the duration is immutable for a `DeviceAudio`.
    - **Fix:** Store the formatted duration on `DeviceAudio` when the list is loaded, or wrap the call in `remember(file.durationMs)` and reuse the string in both grid and library rows.
    - **Impact:** Low. **Effort:** S.

18. **Compute audio-effect capacity once per browser page.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:465` (`effects.fits(kind)`), also `:473-474`.
    - **Problem:** `fits` (`AudioFx.kt:198`) sums `it.kind?.units` over every effect, and each `kind` performs the enum scan from point 12. The audio grid calls it once per tile (about 11) and the voice grid once per preset plus the voice check, so the same total is recomputed at every recomposition of the page.
    - **Fix:** Compute `usedUnits = effects.sumOf { it.kind?.units ?: 0 }` once per composition (and whether a Voice effect exists), then enable each tile with `usedUnits + kind.units <= MAX_AUDIO_FX`; pass the scalar into the tiles.
    - **Impact:** Medium. **Effort:** S.

19. **Reuse the node-identity timing cache for audio bars.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:37-44` (`timings`, `timingOf`).
    - **Problem:** `timingOf` keeps a process-global `HashMap<Long, WeakReference<XmlNode> to VideoTiming>`, separate from the existing identity-keyed LRU `Layer.videoTiming` (`VideoTiming.kt:116-118`). Any edit to an audio layer changes `layer.node`, so the next draw discards the cached timing and runs `VideoTiming(layer)`, which parses the speed map and rebuilds its point list (`VideoTiming.kt:43-67`). Audio-effect slider drags trigger this for every pointer event.
    - **Fix:** Use `layer.videoTiming` or key this cache by node identity, and invalidate only when `speedMap`, `timeRemap`, or the media window actually changes.
    - **Impact:** Medium. **Effort:** S.

20. **Derive the waveform URI set once and include nested audio.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:31-34` (`LoadWaveforms`), called from `Timeline.kt:345`.
    - **Problem:** Every call filters all scene layers, maps `src`, and allocates a new `Set`. `Timeline` calls it from its body, and `strips` is read in that body, so scroll, selection, and edits recompose the call even though audio sources rarely change. `LaunchedEffect(uris)` compares a freshly allocated set each time. The filter also only sees top-level `kind == "audio"` layers, while `AudioClip.of` includes nested `layerTracks()` audio, so nested clips never request peaks.
    - **Fix:** Produce a stable URI set with `remember`/`derivedStateOf` from the scene's media declarations or editor state, and include `layerTracks()` audio sources.
    - **Impact:** Low. **Effort:** S.

21. **Stop `VolumePanel` from observing the playhead.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/VolumePanel.kt:75` (`val layer = state.selected`).
    - **Problem:** `state.selected` resolves the layer at `sampleMs` (`EditorState.kt:357`), so the entire volume panel recomposes on every playback frame while open. `VolumeMain` then re-reads `layer.gain`, `layer.audioEffects.size` (`:100`), and the percent text, and the `Swap`/effects branch is re-evaluated each frame even when only the static layout changed 60 times.
    - **Fix:** Use `state.selectedLayer` for layout, then read `state.selected`/`gain` only inside a small gain readout or slider draw scope; if `GainRef` is not keyframed, use the static layer for the whole panel.
    - **Impact:** High. **Effort:** M.

22. **Coalesce and deduplicate volume slider updates.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/VolumePanel.kt:143-159`, especially `:149` (`state.setGain(...)`).
    - **Problem:** `update` runs on pointer-down and every pressed pointer event; each call rounds the percent and invokes `state.setGain`, which performs `editSelected` (scene copy, history, draft saver). There is no check that the rounded percent changed and no frame coalescing, so high-polling input emits several scene edits per display frame for the same 0.01 step.
    - **Fix:** Compare the rounded percent with the last applied value, keep the latest pending percent, and apply one `setGain` per frame; end the gesture on pointer-up.
    - **Impact:** Medium. **Effort:** S.

23. **Update the meter dB label at display rate, not frame rate.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Meters.kt:116-139` (`highest` at `:132`, `MeterBallistics.decibels(highest, decimals)` at `:138`).
    - **Problem:** The `withFrameNanos` loop writes `highest = mix.highest` every frame, and the composition reads it to format the dB text; `decibels` calls `String.format` (`Meters.kt:82`) and the `Digits` getter constructs a new `TextStyle` (`:54`). The text therefore recomposes and allocates at 60 Hz for a value that changes slowly, while the meter bars already draw from state in the draw phase.
    - **Fix:** Keep a formatted string in a `derivedStateOf` quantized to 0.1 dB (or update it at ~10 Hz), and hoist `Digits` to a remembered `TextStyle`; avoid reading `highest` in the text composition until it changes.
    - **Impact:** Low–Medium. **Effort:** S.

24. **Use decimated peak mips for audio waveform drawing.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:66-76` (`peaks.peak(a, max(a,b))`); `AudioPeaks.peak` at `shared/kotlin/app/absentmotion/audio/Waveform.kt:14-21`.
    - **Problem:** `drawAudioBar` walks the clip in 2 dp columns and calls `peaks.peak`, which loops over every 10 ms bin between the two media times. When zoomed out, one 2 dp column can cover seconds, so a single column scans hundreds or thousands of bins; each column also performs two `timing.mediaMs` calls. This runs for every visible audio row on every timeline redraw at 60 fps and is the dominant audio-bar cost.
    - **Fix:** Build min/max peak mips for each waveform (for example 100 ms, 1 s levels) and choose the level from `pxPerMs`; when the column span is narrower than one bin, sample the bin at the column center. Cache the chosen level per `(uri, level)`.
    - **Impact:** High. **Effort:** M.

## Keyframe editing

25. **Remove per-lookup `KeyScope`/`Pair` allocation from the keyframe cache.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1204-1226` (`keyFrames`, `HashMap<Pair<Long, KeyScope?>, ...>`); `EditorState.kt:367-368` (`keyScope` getter allocates `KeyScope(it.ref)`).
    - **Problem:** `keyFrames(layer)` calls `scopeOf(layer)`, which reads `state.keyScope`; when a `keyTarget` is present that getter creates a new `KeyScope`, and the cache then allocates a new `Pair(layer.id, scope)` for every lookup. The function is called per visible row in `drawRow` (`Timeline.kt:2185`) and from `keyNear` on every hover/press. At 60 fps with ~20 rows this produces thousands of throwaway objects per second in the draw path.
    - **Fix:** Keep a per-layer cache holder (`node`, `scopeRef`, `effectIndex`, `fps`, `frames`) and compare the scope fields without allocating; memoize `state.keyScope` in a derived state instead of rebuilding it per access.
    - **Impact:** Medium. **Effort:** S.

26. **Stop clearing the whole keyframe cache on a size threshold.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1213-1217`.
    - **Problem:** When the cache reaches `layers.size * 4 + 16`, both `keyFrames` and `keyFrameNodes` are cleared. The next draw re-walks every visible layer's XML through `keyframeTimes`, maps every time with `scene.frameAt`, and calls `distinct()` for each. Alternating `keyScope` values, adding layers, or editing several layers can cross the threshold repeatedly, causing periodic full rebuilds during interaction.
    - **Fix:** Use a bounded LRU keyed by `layer.id` and evict entries for deleted layers or stale scopes one at a time; keep at least the selected layer's current and previous scope.
    - **Impact:** Low–Medium. **Effort:** S.

27. **Rebuild only the path to the moved keyframe, not the whole layer subtree.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1394` (`state.edit(KEY_MOVE) { ... withKeyframesMoved(...) }`); `shared/kotlin/app/absentmotion/model/VideoTiming.kt:442-459`.
    - **Problem:** When `scope` is null (the common Timeline path when no key target is active), `withScopedKeys` calls `allKeysMoved` on the layer root; its `else` branch does `copy(children = children.map { it.allKeysMoved(...) })` for every node with children, then `keysMoved` filters all children to find `kf`. The scoped effect path still runs the same recursive copy over the effect subtree. Each moved frame therefore reallocates the entire layer XML tree even in branches that cannot contain the moved key, and `state.edit` copies the root again. A layer with many effect/transform children allocates heavily on every pointer event.
    - **Fix:** Resolve the scoped element/effect node first and rebuild only the ancestor path to the property containing the matching key; reuse the original child lists for untouched subtrees. For the `scope == null` case, return `this` immediately for subtrees containing neither `kf` nor `valueLink`.
    - **Impact:** High. **Effort:** M.

28. **Do not construct `VideoTiming` for ordinary keyframe moves.**
    - **Evidence:** `shared/kotlin/app/absentmotion/model/VideoTiming.kt:420` (`val timing = VideoTiming(this)`), inside `withKeyframesMoved` at `:416-440`.
    - **Problem:** The constructor runs before the speed-map check and always parses `speedMap`, evaluates easing samples (up to 250 per segment), and builds the media/item point list (`:43-67`), even for transform, opacity, or audio-effect keyframe moves that never use `timing`. This cost is paid on every drag increment.
    - **Fix:** Move the `VideoTiming` construction inside the `map != null && map.keyframes.any(speedMoves)` branch and reuse the identity-keyed `Layer.videoTiming` cache there.
    - **Impact:** Medium. **Effort:** S.

29. **Apply keyframe drags once per frame.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1385-1394` (`keyBy` calls `state.edit(KEY_MOVE)`).
    - **Problem:** Every pointer move that changes the target frame runs an edit: scene update, `editFlags()` traversal, deep `changed == before` comparison, history recording, and draft scheduling (`EditorState.kt:424-455`). A high-polling mouse can cross several frames per display frame, producing multiple full-scene edits and history work before one frame is painted.
    - **Fix:** Store the latest target frame in `TimelineView` and apply one edit per `withFrameNanos` tick; skip when the frame equals the last applied frame, and flush on pointer-up.
    - **Impact:** Medium. **Effort:** M.

30. **Binary-search the snap targets during keyframe drags.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1377` (`snapNear`) and `:658-660` (`TimelineMath.snapFrame`).
    - **Problem:** `snapFrame` runs `targets.minByOrNull { abs(frameTimeMs(it, fps) - wantedMs) }`. `snapTargets` is set in `grabKey` (`:1374`) from `sceneSnapTargets` plus all other keyframes of the dragged layer, so it contains the playhead, bookmarks, clip edges, and every keyframe of every non-skipped layer. Every pointer event converts every candidate frame to ms and scans the collection; large projects make the drag loop O(all keys).
    - **Fix:** Build a sorted `IntArray` of target frames plus a parallel ms array once per gesture, binary-search the insertion point for `wantedMs`, and test only the two neighboring candidates.
    - **Impact:** Medium. **Effort:** S.

31. **Use the held frame instead of rescanning for the grabbed keyframe.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2549` (`frames.minByOrNull { abs(it - h) }`).
    - **Problem:** `drawKeyframes` recomputes the nearest keyframe to the held frame on every row draw during a drag, even though the caller already passes the exact held frame (`view.keyFrame`, `Timeline.kt:2185`). The scan is O(keys) per draw and happens in addition to the per-key path drawing.
    - **Fix:** Use `held` directly for `grabbed`; if the held frame can be absent from the list, cache the nearest index when the drag starts or binary-search the sorted list.
    - **Impact:** Low. **Effort:** S.

32. **Coalesce easing-handle edits to the display frame rate.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:221` (`state.setEasing(live[grabbed].moved(u, v), HANDLE_KEY)`), inside the drag block `:211-222`.
    - **Problem:** The drag callback runs on every pointer event. Each call goes through `setEasing` → `editKeyValue`, cloning the scene and recording history (`EditorActions.kt:258-262`), while the graph also rebuilds its 201-sample curve and redraws. Pointer events can arrive several times per display frame, multiplying edits and JNI sampling.
    - **Fix:** Keep the latest handle position locally and call `setEasing` once per `withFrameNanos`; skip when the curve is unchanged, and flush on drag end.
    - **Impact:** Medium. **Effort:** S.

33. **Reduce curve sampling during an easing drag.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:184` (`remember(easing) { NativeEngine.ease(easing.toString(), FloatArray(SAMPLES) { ... }) }`; `SAMPLES = 201` at `:100`), and `:261-305` (`drawGraph`).
    - **Problem:** Every handle move creates a new `Easing`, converts it to a string, allocates a 201-float array, and calls the native evaluator before the redraw; `drawGraph` then builds a 201-point `Path`. For a cubic-bezier drag, the same curve can be reconstructed directly from the four control points without native sampling.
    - **Fix:** Render cubic-bezier curves directly from the control points, use a smaller sample count (for example 65) while a handle is held, and evaluate the curve at most once per frame; cache the path in `drawWithCache` keyed by sampled values.
    - **Impact:** Medium. **Effort:** M.

34. **Hoist easing-graph dash effects and static grid.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:283-287` (two `PathEffect.dashPathEffect(floatArrayOf(...))` allocations and the 33×2 grid loop) and `:297-302` (new `Path` per draw).
    - **Problem:** The Canvas is invalidated on every handle move and curve edit. Each draw allocates two dash effects, redraws a static 33-column/row grid, and rebuilds the 201-point curve `Path`, even though only the curve and handle positions changed.
    - **Fix:** Hoist both `PathEffect`s to top-level vals, draw the static grid into a `Picture`/`drawWithCache` keyed by size, and remember the curve path by the sampled array; draw only handles and the progress line per invalidation.
    - **Impact:** Low. **Effort:** S.

35. **Draw keyframe marks without allocating Paths.**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectSettings.kt:273-281` (`Modifier.keyframeMark`).
    - **Problem:** The modifier runs `drawWithContent` on every parameter label; for each of the two diamonds it allocates a new `Path`, builds it from four line operations, and draws it. Effects with many keyframed parameters allocate dozens of paths per draw, and the marks are only two 2.2 dp diamonds.
    - **Fix:** Draw the diamonds with four `drawLine` calls or `drawPoints`, or reuse one `Path` via `rewind()`; wrap the mark in `drawWithCache` per label size/state so it is not rebuilt on every invalidation.
    - **Impact:** Low. **Effort:** S.
