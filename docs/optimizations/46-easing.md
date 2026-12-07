# Easing Presets, Curve Editor and Evaluated Easing — Optimization Audit

Static, read-only review of `shared/cpp/easing.cpp`, its evaluators in `shared/cpp/scene.cpp`, the JNI/desktop bridges, the Kotlin easing model and preset catalog in `shared/kotlin/app/absentmotion/model/Keyframes.kt`, and the curve editor in `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt` / `EasingIcons.kt`. Line numbers refer to the current working tree. Impact and effort are engineering estimates, not benchmark results.

### 1. Hoist cubic-bezier coefficients out of the Newton loop
**File:** `shared/cpp/easing.cpp:32` (helpers at `shared/cpp/easing.cpp:15` and `shared/cpp/easing.cpp:20`)
**Problem:** `BezierAt` and `BezierSlope` each rebuild the same `c1`, `c2`, `c3` coefficients on every call, and the Newton loop calls both up to eight times per sample. Every cubic-bezier keyframe therefore performs up to sixteen redundant coefficient setups.
**Fix:** Compute `c1`, `c2`, `c3` once inside `CubicBezier`, then evaluate position and slope with inlined Horner steps. Keep the helper functions for other callers only.
**Impact:** High — cubic bezier is the default easing and the hot path for every animated property.
**Effort:** Low

### 2. Stop bisection at float precision instead of 60 iterations
**File:** `shared/cpp/easing.cpp:41`
**Problem:** The fallback always runs 60 bisection iterations, narrowing the interval to 2^-60 even though the result is returned as `float` (about 2^-24). Each iteration calls `BezierAt` again. Curves that trigger the fallback pay roughly 2.5× the work needed.
**Fix:** Stop when `hi - lo < 1e-7` (about 24 iterations) or after 24 iterations, and return the interval midpoint. Optionally refine only if the caller requests double output.
**Impact:** High — removes dozens of polynomial evaluations from every non-converged sample in preview, export and the curve editor.
**Effort:** Low

### 3. Use safeguarded Newton instead of falling back to bisection on flat slopes
**File:** `shared/cpp/easing.cpp:34`
**Problem:** Newton only counts as converged when `|f(s) - u| < 1e-5`; the range check on `s` happens afterwards. For endpoint-flat curves (`x1 == 0` or `x2 == 1`, common when a user drags a bezier handle to the edge), the slope can be near zero while `s` is still valid, so the full 60-step bisection fallback runs.
**Fix:** Safeguard Newton with a maintained `[lo, hi]` bracket, accept a step when the new `s` stays inside the bracket and the residual decreases, and allow a looser residual with a monotone bracket check. Use bisection only to close the bracket, not as a full 60-step solve.
**Impact:** Medium–High — frequent for hand-edited and overshoot curves, and removes the worst-case editor stall.
**Effort:** Medium

### 4. Warm-start the x-to-s solve for sequential samples
**File:** `shared/cpp/easing.cpp:30`
**Problem:** `CubicBezier` always starts Newton from `s = u`. The 201 samples drawn by the curve editor and the successive times used by playback/motion-blur sampling are close together, so the previous solution is an excellent initial guess but is thrown away on every call.
**Fix:** Add a hint parameter or a small per-curve cache (last `u`/`s`, keyed by the four control points) and use the previous `s` as the initial value when the new `u` is nearby. Fall back to `s = u` on a cache miss or when the curve identity changes.
**Impact:** Medium–High — typically reduces Newton from 4–6 iterations to 1–2 for graph sampling and shutter-blur time sweeps.
**Effort:** Low–Medium

### 5. Precompute the bounce segment table once per easing
**File:** `shared/cpp/easing.cpp:57`
**Problem:** `Bounce` reconstructs the chain (`start`, `length`, `height`) from the first segment for every sample. At the UI minimum step length of 0.02 with bounciness near 1 the walk runs about 70 iterations per sample; a smaller imported length pushes it into the hundreds, and every component and preview sample repeats the walk.
**Fix:** Resolve the segment boundaries once into a small fixed table (the bounce count is bounded by the loop conditions) when the easing is parsed or the handle is moved, then locate a sample with a linear/binary search over that table.
**Impact:** Medium — bounce presets and hand-dragged bounce curves are evaluated dozens of times per frame; the table removes the repeated chain walk.
**Effort:** Medium

### 6. Hoist easing-type dispatch out of the per-sample loop
**File:** `shared/cpp/easing.cpp:125`
**Problem:** `Curve` switches on `e.type` for every value. The batch entry points (`nativeEase`, graph sampling, speed-curve outlines) already know the type once per call, but still dispatch 201 times and pay the indirect branch in the scalar `Ease` path.
**Fix:** Resolve a `CurveFn` or enum once in a compiled-easing view, then run the loop inside the selected function. Keep `Ease` as the scalar wrapper for one-off calls.
**Impact:** Low–Medium — removes a branch per sample from batch evaluation and makes the hot loops friendlier to inlining.
**Effort:** Low

### 7. Precompute the constants inside Elastic
**File:** `shared/cpp/easing.cpp:69`
**Problem:** Every Elastic sample recomputes `power = 1 + 15c²` and evaluates `ring(a)` with `pow` and `cos`, even though `a`, `c`, `d` are fixed for the curve and `cos(pi * a / a)` is always `-1`. That is two extra transcendental calls per sample that never change.
**Fix:** Compile `power`, `1/a`, and the constant `ring(a) = 1 + d * |1 - a|^power` once per easing (or once per batch), then evaluate only `ring(u)` per sample.
**Impact:** Medium — elastic and elastic-step presets are used in previews and thumbnails; removes one `pow` and one `cos` per sample.
**Effort:** Low

### 8. Remove repeated pow calls and cache the random waveform
**File:** `shared/cpp/easing.cpp:92` (noise at `shared/cpp/easing.cpp:97`)
**Problem:** `Random` evaluates `pow(u, k)`, `pow(1-u, k)`, `pow(|1-2u|, 3)` and two `SimplexNoise2` calls for every sample. The cubic term can be a multiplication, `k` and the trend constants are fixed per easing, and the noise is sampled twice with related coordinates.
**Fix:** Replace the cubic `pow` with `v*v*v`, precompute `k` and the seed offsets once per easing, and generate a small (for example 128-point) noise table per curve that the editor and playback can interpolate. Alternatively use one octave when the second only contributes a half-amplitude detail.
**Impact:** Medium — random curves are the most expensive preset; this removes most of the per-sample transcendental and noise work.
**Effort:** Medium

### 9. Replace the Simplex perm modulo and branch with a 256-entry mask
**File:** `shared/cpp/easing.cpp:197`
**Problem:** The `perm` lambda performs a ternary on `standard` and an integer modulo by 255 for every lookup, and there are nine lookups per noise call. The table has 256 entries, so `% 255` also aliases index 255 to 0 and makes the permutation non-uniform.
**Fix:** Use `i & 255` against the full 256-entry table, and split the standard/non-standard variants into separate functions or templates so the branch disappears. Keep the signed-char gradient table unchanged.
**Impact:** Low–Medium — removes nine branch-plus-modulo operations from each of the two noise evaluations per random sample.
**Effort:** Low

### 10. Parse easing strings with a scanner instead of istringstream
**File:** `shared/cpp/easing.cpp:142`
**Problem:** `ParseEasing` constructs a `std::istringstream`, imbues a locale, extracts words with formatted `operator>>`, then extracts floats with formatted extraction. This runs once per keyframe at scene load and again on every scalar JNI ease call on desktop. Stream construction and locale machinery dominate the actual parse.
**Fix:** Write a small scanner over `const char*`: skip whitespace, read prefix/type tokens as `std::string_view`, compare them, and parse parameters with `strtof`/`strtod` while validating the end pointer. Return the same `Easing` struct.
**Impact:** High — multi-thousand-key scenes pay this cost at load, and the desktop scalar bridge pays it per sampled value.
**Effort:** Medium

### 11. Read only the parameters the easing type needs
**File:** `shared/cpp/easing.cpp:157`
**Problem:** The type table is scanned without breaking on a match, and the parameter loop always reads up to eight formatted floats regardless of type. A two-parameter `step` or `bounce` still attempts six extra extractions, and trailing junk is silently accepted.
**Fix:** Resolve the type with a direct comparison chain or a perfect-hash table, break on the first match, and use a per-type expected count table (`bounce`/`step`/`elasticStep` = 2, `cubicBezier`/`elastic` = 4, `cyclic` = 5, `random` = 3 or 6). Read exactly that many values and reject trailing non-space input.
**Impact:** Low–Medium — reduces parse work for the common short presets and prevents malformed strings from being accepted.
**Effort:** Low

### 12. Intern repeated easing strings during scene parsing
**File:** `shared/cpp/scene.cpp:333`
**Problem:** Every keyframe calls `ParseEasing(c->attr("e"))` independently. Scenes commonly reuse the same handful of preset strings across hundreds of keys and layers, so the same curve is parsed and stored repeatedly.
**Fix:** Keep a parse-local `std::unordered_map<std::string, Easing>` (or a small LRU) in `ParseAnim`/`ParseScene` and copy from it on a hit. The stored `Easing` is inline in `Keyframe`, so the map only needs to live during parsing.
**Impact:** Medium–High — cuts scene load time and temporary allocations for animation-heavy projects.
**Effort:** Low

### 13. Evaluate one easing factor per keyframe segment for all components
**File:** `shared/cpp/scene.cpp:191`
**Problem:** `Anim::get` is called separately for x, y, z and colour components. Each call repeats the `upper_bound` segment search and, at `shared/cpp/scene.cpp:195`, calls `Ease(b.easing, u)` with the same `u`. A location animation therefore evaluates the same cubic curve two or three times per frame, and a colour animation four times.
**Fix:** Add `Anim::getN(int first, int count, float t, const float* fallbacks, float* out)` that resolves links, looping, lead and the keyframe segment once, computes the easing factor once, and applies it to every requested component. Use it from placement, matrix, colour and effect evaluation.
**Impact:** High — removes 2–4× redundant easing work from every animated transform and colour, which is the largest evaluator win in this audit.
**Effort:** Medium

### 14. Add a linear fast path in Anim::get
**File:** `shared/cpp/scene.cpp:195`
**Problem:** Even when the keyframe has no easing string (or an explicit linear curve), `Anim::get` calls `Ease`, which runs the reversal check, the `Curve` switch, the finite check and the `fmin`/`fmax` clamp per component and per sample.
**Fix:** Before the `Ease` call, check `b.easing.type == Easing::kLinear && !(b.easing.reversals & 1)` and interpolate directly from the computed `u`. Also make `Curve` handle `kLinear` with an immediate return so the scalar path stays cheap.
**Impact:** Medium — most static and hand-keyed properties are linear; the fast path removes the full easing pipeline from those frames.
**Effort:** Low

### 15. Cache the parsed curve across desktop scalar JNI calls
**File:** `pc/native/desktop_jni.cpp:768`
**Problem:** `JNI(ease)` converts the `jstring` to a `std::string`, then calls `ParseEasing` immediately, for every scalar value. The Kotlin graph and timeline paths call this per sample, so a 201-point graph redraw parses the identical easing string 201 times through the stream parser.
**Fix:** Add a native-side cache of the last handful of `(string, Easing)` pairs (thread-local or a small mutex-protected LRU), or expose a compiled-curve handle created once from Kotlin and pass that to the evaluator. Keep the string entry point for compatibility.
**Impact:** High on desktop — removes the parse cost from curve dragging, speed-curve outlines and per-frame property evaluation.
**Effort:** Medium

### 16. Add a bulk ease JNI method on desktop
**File:** `pc/src/standins/kotlin/app/absentmotion/engine/DeskNativeEngine.kt:98`
**Problem:** `NativeEngine.ease(String, FloatArray)` is implemented as `FloatArray(us.size) { ease(easing, us[it]) }`, so a batch of 201 samples becomes 201 JNI transitions and 201 parses. Android already has a single-call batch implementation in `shared/cpp/jni.cpp`.
**Fix:** Add `nativeEaseArray(String, FloatArray)` to `DesktopNative` and the desktop JNI library, mirroring the Android batch signature, and call it from `DeskNativeEngine`. Keep the scalar method for one-off calls.
**Impact:** High on desktop — one JNI call and one parse instead of 201 for every curve graph and speed-curve outline.
**Effort:** Low

### 17. Add a scalar native ease on Android
**File:** `android/src/main/kotlin/app/absentmotion/engine/NativeEngine.kt:128`
**Problem:** `ease(easing, u)` calls `nativeEase(easing, floatArrayOf(u))[0]`, allocating a one-element input array, a one-element output array and a native `std::vector` for every single value. `Easing.at` and `valueAt` use this path during UI evaluation.
**Fix:** Add a `nativeEase1(String, float): float` JNI method that parses once and returns `jfloat`, or evaluate the common types in Kotlin. Use the batch method only when there really are many samples.
**Impact:** Medium–High — removes two Kotlin arrays plus a native vector from every scalar easing evaluation on Android.
**Effort:** Low

### 18. Reuse the float array in nativeEase
**File:** `shared/cpp/jni.cpp:299`
**Problem:** The batch method gets a UTF string, allocates a `std::vector<float>` of `n`, copies the input with `GetFloatArrayRegion`, writes it, allocates a new `jfloatArray` and copies back. It also reparses the curve on every call.
**Fix:** Use `GetFloatArrayElements`/`ReleaseFloatArrayElements` in place (or a direct `ByteBuffer` for repeated use), evaluate into the pinned array, and return the same `jfloatArray`. For repeated sampling, accept a compiled-easing handle rather than a string.
**Impact:** Medium — removes two copies and one allocation per batch call, which matters for 201-sample graphs and export loops.
**Effort:** Low–Medium

### 19. Keep linear and preset easing evaluation out of JNI
**File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:38`
**Problem:** `Easing.at` special-cases only `cubicBezier`; everything else, including `Easing.Linear`, calls `NativeEngine.ease(toString(), u)`. The identity curve therefore crosses JNI, allocates a string and re-parses instead of returning `u`. `step`, `bounce`, `elasticStep` and `cyclic` also cross JNI despite having short closed forms, so any caller that samples those presets (for example the motion-sheet transition preview) pays bridge overhead per value.
**Fix:** Return `u` immediately for linear, and implement `step`, `bounce`, `elasticStep` and `cyclic` in Kotlin (or call a compiled native handle). Reserve the JNI path for `random`, where the noise table genuinely helps.
**Impact:** Medium — removes a JNI round trip and string allocation from linear and short-preset sampling, and gives the UI one cheap evaluator for all deterministic types.
**Effort:** Medium

### 20. Cache the serialized easing string
**File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:36`
**Problem:** `toString()` builds a new list from `prefixes + type + p.map { it.toString() }` and joins it on every call. It is called by `Easing.at` for every non-bezier sample and by `Scene.withEasing` on every curve drag event.
**Fix:** Store the serialized text in a transient field initialized once per instance (excluding it from `data class` equality), or retain the exact string that was parsed and return it unchanged. Keep `toString()` as the accessor.
**Impact:** Medium — removes a list allocation and several string allocations from the hot evaluation and edit paths.
**Effort:** Low

### 21. Remove the list allocation from isLinear
**File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:53`
**Problem:** `isLinear` builds `listOf(0f, 0f, 1f, 1f)` and compares it to `p` on every access. It is read by `EasingCatalog.matches`, speed-curve evaluation, `VideoTiming`, and the curve editor's compatibility checks.
**Fix:** Compare the four components directly, for example `p.size == 4 && p[0] == 0f && p[1] == 0f && p[2] == 1f && p[3] == 1f`, and keep the `type == "linear"` check first.
**Impact:** Low–Medium — removes an allocation from a surprising number of UI and model checks.
**Effort:** Low

### 22. Stop the drag round-trip from thrashing the parse cache
**File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:58` (write at `shared/kotlin/app/absentmotion/model/Scene.kt:431`)
**Problem:** Each pointer move writes the curve to XML via `easing.toString()` and the next read calls `Easing.parse` on that exact, newly formatted string. Unquantized floats produce a different string for nearly every event, so each drag event is a cache miss. At 512 entries the entire map is cleared, and the live curve is reparsed from text on every recomposition.
**Fix:** Quantize curve parameters when serializing a drag (for example four decimal places), keep the live `Easing` object in `EditorState` during the gesture instead of reading it back from XML, and replace `parsed.clear()` with a bounded LRU (or a plain map guarded by a lock if parsing is confined to one thread).
**Impact:** Medium — removes per-event parsing and cache churn from the curve editor, and prevents unrelated cached curves from being evicted mid-drag.
**Effort:** Medium

### 23. Parse only the needed tokens without building two lists
**File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:83`
**Problem:** `parseText` splits the string into a list, drops the prefix and type, maps every remaining token through `finiteFloat()`, and then truncates. A six-parameter random string allocates at least two lists and several substrings; `toFloatOrNull` also runs the JVM's float-screening path per token.
**Fix:** Walk the string by index, parse exactly the expected number of floats for the resolved type, and return `Linear` on the first invalid token. Avoid `map`/`drop` and avoid parsing trailing parameters that the type ignores.
**Impact:** Low–Medium — reduces allocation and CPU per parse; amplified whenever the cache misses during a curve drag.
**Effort:** Low

### 24. Binary-search keyframes in valueAt
**File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:128`
**Problem:** `valueAt` finds the next key with `keys.indexOfFirst { it.t > t }`, a linear scan of an already sorted list, on every UI property evaluation. It repeats the same pattern at `shared/kotlin/app/absentmotion/model/Keyframes.kt:213` and in speed-curve interpolation.
**Fix:** Use the standard binary search over `t` (`binarySearchBy` or a small lower-bound helper) and reuse the returned insertion index. Keep the existing first/last bounds checks.
**Impact:** Medium — matters for layers with many keyframes scrubbed in the timeline; removes an O(k) scan per property per frame.
**Effort:** Low

### 25. Cache the parsed easing on each keyframe
**File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:134`
**Problem:** `valueAt` calls `Easing.parse(easing)` for every sample, then for non-bezier types passes the original string to `NativeEngine.ease`, which parses it again. The `Easing` object is already available from the cache but the raw string is used for the native path.
**Fix:** Store a lazily parsed `Easing` on the `Keyframe` (or in a parallel array on the keyframed `XmlNode`) so evaluation uses the object directly. Call `parsed.at(u)` uniformly once the linear/preset fast path from point 19 exists.
**Impact:** Medium–High — removes a map lookup, string handling and a second native parse from every evaluated keyframe.
**Effort:** Low

### 26. Remove allocations from catalog matching and preset lookup
**File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:303` (`presetOf` at `shared/kotlin/app/absentmotion/model/Keyframes.kt:297`)
**Problem:** `matches` calls `a.isLinear`/`b.isLinear` (each currently allocates a list, see point 21) and compares parameters with `zip`, which allocates a `Pair` per component. `presetOf` copies the easing, then calls `matches` for each preset. These run for every preset tile and for the graph footer label on every curve change.
**Fix:** Compare the parameter lists with an index loop and an epsilon, avoid the intermediate `copy` by passing the base curve components, and build a `type -> family` lookup once. Cache the selected preset by `(type, quantized parameters)`.
**Impact:** Low–Medium — removes several short-lived lists and pairs per recomposition during dragging.
**Effort:** Low

### 27. Cache handle descriptions instead of rebuilding closures
**File:** `shared/kotlin/app/absentmotion/model/Keyframes.kt:331`
**Problem:** `handles()` allocates two to five `EasingHandle` objects plus a closure per handle, and the reversed branch recursively builds the inner list and maps it into another list. It is called on every curve change in the editor and again inside `drawThumb` for bounce thumbnails (`shared/kotlin/app/absentmotion/ui/editor/panels/EasingIcons.kt:96`).
**Fix:** Split the immutable draw data (`x`, `y`, `fromX`, `fromY`, styling flags) from the move function, cache the draw data lazily on the `Easing` instance or in the panel's `remember`, and look up the move operation by handle index/type instead of storing a closure per handle.
**Impact:** Medium — reduces allocations in the editor's drag path and in every bounce thumbnail draw.
**Effort:** Medium

### 28. Compute the reverse button state once per easing
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:144`
**Problem:** `val reversed = easing.reversed()` runs on every `LeftColumn` recomposition. For cubic curves `reversed()` builds a four-element list copy and calls `EasingCatalog.matches`, which allocates `zip` pairs, only to decide whether one button is enabled.
**Fix:** Wrap it in `remember(easing) { easing.reversed() }`, or replace it with a cheap `canReverse` predicate (type/parameters and prefix count) that does not allocate. Keep the actual reversal for the click handler.
**Impact:** Low–Medium — removes allocations from every frame of a handle drag, where the panel recomposes continuously.
**Effort:** Low

### 29. Cache the live easing in EditorState
**File:** `shared/kotlin/app/absentmotion/editor/EditorActions.kt:256` (getter chain at `shared/kotlin/app/absentmotion/model/Scene.kt:405`)
**Problem:** `state.easing` calls `keyLayer.easing(ref)`, which does a linear `element(ref)` child lookup, `stretchAt(snap)`, then `Easing.parse` of the stored XML string. The graph and footer read this on every recomposition and during every pointer event, so the live curve is repeatedly reconstructed from text.
**Fix:** Keep the current `Easing` in `EditorState`, updated by `setEasing` and invalidated when `keyTarget` or the layer changes; or add a single-entry memo in `Layer.easing` keyed by the keyframe node identity. Make `element(ref)` hit a cached child map for transform properties.
**Impact:** Medium — removes repeated child scans and string parses from the curve editor's recomposition path.
**Effort:** Medium

### 30. Do not evaluate 201 JNI samples in composition on every pointer event
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:184`
**Problem:** `remember(easing) { NativeEngine.ease(easing.toString(), FloatArray(201) { ... }) }` runs synchronously while composing, once for every easing value produced by a pointer move. On desktop that is 201 JNI calls and 201 parses; on Android it allocates the sample array and native buffers each time. The graph only needs enough points for its pixel width.
**Fix:** Use the existing Kotlin cubic-bezier evaluator (or a compiled native handle) and sample 64 points while a drag is active, refining to 201 on gesture end. Move sampling into a `derivedStateOf`/`produceState` or the draw phase so it is not part of composition. Cache the last samples by quantized curve parameters.
**Impact:** High — directly reduces the latency of every handle drag, especially on desktop where the batch path is 201 calls.
**Effort:** Medium

### 31. Stop rebuilding and deep-comparing the whole scene for each drag delta
**File:** `shared/kotlin/app/absentmotion/model/Scene.kt:427` (comparisons at `shared/kotlin/app/absentmotion/editor/EditorState.kt:448` and `shared/kotlin/app/absentmotion/editor/EditorState.kt:662`)
**Problem:** `withEasing` calls `withKeyframes`, which re-sorts all keys, reformats every `t` with `String.format`, rebuilds the attribute map and creates new `XmlNode`s. Then `edit` performs `changed == before` and `history.edit` performs `next == scene`; `XmlNode.equals` walks the whole document. All of this happens per pointer move, although a curve drag only changes one `e` attribute.
**Fix:** Add a fast path that replaces only the target keyframe's `e` attribute (no sort, no time formatting), and during an open gesture compare node identity/version instead of deep equality, or trust the known-changed branch. Coalesce pointer samples to one edit per frame if input events outpace the display.
**Impact:** High — removes whole-scene comparisons, key sorting and float formatting from the drag loop, which is the main source of editor jank.
**Effort:** Medium

### 32. Cache the graph path, dash effects and grid across draws
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:283`
**Problem:** `drawGraph` allocates a new dashed `PathEffect`, a `listOf(top, bottom)`, a 201-segment `Path`, a `Stroke`, and two more dash effects on every draw, and recomputes the grid lines and `Am.OnDark.copy(alpha = ...)` colors. A playhead move or any panel recomposition redraws all of it even though the samples and handles are unchanged.
**Fix:** Wrap the static graph in `drawWithCache`, keyed by samples, handles, `Geo` and size, and remember the curve `Path`, grid path and dash effects. Draw only the progress line and handle circles in the dynamic layer.
**Impact:** Medium — reduces per-frame allocation and path building while scrubbing the timeline with the panel open.
**Effort:** Low–Medium

### 33. Hoist preset copies and icon construction out of the tile loop
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:311`
**Problem:** For every preset tile on every recomposition, the code calls `easing.copy(prefixes = emptyList())`, tests types, and for the linear tile constructs `Easing("cubicBezier", listOf(0.25f, 0.25f, 0.75f, 0.75f))` plus a new list. The footer separately calls `EasingCatalog.presetOf(easing)` at `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:232`.
**Fix:** Compute the prefix-free base once per composition, promote the linear thumbnail easing to a top-level `val`, and precompute each tile's lit state in a single indexed loop. Memoize the footer label by `(family, preset)`.
**Impact:** Low–Medium — removes repeated small allocations from a panel that recomposes on every drag event.
**Effort:** Low

### 34. Reuse SVG paths and thumbnail geometry instead of rebuilding them per draw
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingIcons.kt:39` (chevron at `shared/kotlin/app/absentmotion/ui/editor/panels/EasingIcons.kt:49`; thumbnails at `shared/kotlin/app/absentmotion/ui/editor/panels/EasingIcons.kt:96`)
**Problem:** `svg()` runs `PathParser().parsePathString` inside the Canvas draw lambda for the back and chevron icons, so the constant path data is parsed every frame. `drawThumb` calls `easing.handles()` inside the draw for bounce curves and builds a new `Path` in `polyline`/the step branch on every draw of every preset and family tile.
**Fix:** Parse the static SVG strings once into top-level `Path` values. Cache the generated thumbnail path in `remember(easing)` (or a small map keyed by type and parameters), and derive bounce handle dots from static fractions or the cached handle data instead of calling `handles()` during draw.
**Impact:** Low–Medium — the preset and family columns redraw with the panel; removes path parsing and path construction from that loop.
**Effort:** Low

### 35. Narrow the panel's recomposition scope
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:104`
**Problem:** `EasingPanel` reads `state.easing`, `state.panel`, and `state.overshoot` at the top, then passes derived values into all four columns and the Canvas; the graph also reads the playhead-dependent `keyLayer` at `shared/kotlin/app/absentmotion/ui/editor/panels/EasingPanel.kt:186`. Selection, keyframe and panel changes therefore invalidate the entire panel, including the sample array and every preset tile, even when the edited curve itself did not change.
**Fix:** Split the panel into small composables that read only the state they need, use `derivedStateOf` for `easing`/`basic`/`overshoot`, pass stable lambdas instead of whole state objects, and read the playhead/progress inside the draw or pointer lambda. Keep the graph subtree keyed by the easing value so unrelated state changes skip it.
**Impact:** Medium — removes unnecessary recomposition and redraw of the curve editor during ordinary timeline and selection interaction.
**Effort:** Medium
