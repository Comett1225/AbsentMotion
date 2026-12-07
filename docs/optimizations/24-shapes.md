# Shape Rendering and Shape Parameter Evaluation — Optimization Audit

Static, read-only review of `shared/cpp/shapes.cpp`, its callers in `shared/cpp`, and the shape model/UI in `shared/kotlin`. Line numbers refer to the current working tree. Impact and effort are engineering estimates, not benchmark results.

### 1. Replace per-parameter linear property lookup with a layer property index
**File:** `shared/cpp/shapes.cpp:32` (via `shared/cpp/scene.cpp:261`)
**Problem:** Every `Params::num` call goes through `Layer::value`, which calls `Layer::prop` and linearly scans `layer.props` comparing `std::string` names. A single shape evaluates roughly 5–20 parameters per path build, and every shape is rebuilt on every frame/copy/bounds query.
**Fix:** Build a property index once per layer during scene parsing (for example a shared `std::unordered_map<std::string, uint16_t>` or a sorted `vector<pair<string_view, uint16_t>>` with binary search), or move shape parameters into a fixed enum-indexed array resolved once in `ShapePath`. Expose `Layer::propAt(index)` so `Params` does O(1) access.
**Impact:** High — removes dozens of string comparisons from every shape draw.
**Effort:** Medium

### 2. Resolve point parameters with one property lookup for both components
**File:** `shared/cpp/shapes.cpp:36`
**Problem:** `Params::point` calls `num(name, x, 0)` and `num(name, y, 1)`. Each call repeats the full `Layer::value` property scan and independently evaluates `Anim::get`, even though both components come from the same `Property`.
**Fix:** Add `Layer::values(const char* name, float out[2])` (or `Params::point` resolving `const Property*` once) and call `anim.get(0, t, x)` and `anim.get(1, t, y)` on that property. For linked properties, keep the existing fallback path only when `Anim::links` is non-empty.
**Impact:** Medium — halves lookup/evaluation cost for `.triangle`, `.quad`, `.penta`, `.arrow`, `.callout`, and `size` on every shape.
**Effort:** Low

### 3. Replace the parametric shape string if-chain with a cached enum
**File:** `shared/cpp/shapes.cpp:896`
**Problem:** `Parametric` compares `p.layer.shape` against about twenty string literals on every call, and `.stamp` is compared three times at lines 897 and 947. The branch order means common shapes such as `.rect` scan the whole chain before falling through.
**Fix:** Store a `ShapeKind` enum on `Layer` during `ParseScene` (or intern shape ids to an integer), and dispatch with a `switch`. Keep the string only for XML serialization.
**Impact:** Medium — removes repeated string compares from every parametric shape build, including per-copy and bounds calls.
**Effort:** Medium

### 4. Replace the linear outline table scan with a hash lookup
**File:** `shared/cpp/shapes.cpp:816`
**Problem:** `FindOutline` linearly scans all 37 `kOutlines` entries and compares the full id string. It runs before every cached outline draw, including cache hits, because `ShapePath` needs the `Outline` pointer to reach `CachedOutline`.
**Fix:** Build a static `std::unordered_map<std::string_view, const Outline*>` once, or sort the table and use `std::lower_bound`. Better, store the outline index in `Layer` at parse time.
**Impact:** Low–Medium — one avoidable string compare chain per outline layer per frame.
**Effort:** Low

### 5. Build the outline cache key as a binary hash, not an allocated string
**File:** `shared/cpp/shapes.cpp:833`
**Problem:** `OutlineKey` constructs a `std::string` with `key += '\n' + p.name + '='`, which creates at least two temporary strings per property, then appends raw float bytes for two components. It also includes unrelated properties and does not reserve, so the key repeatedly reallocates. This runs on every `CachedOutline` call, including cache hits.
**Fix:** Hash the outline id/index and the relevant parameter values into a fixed 64-bit key (FNV-1a over the parameter enum ids and float bit patterns) with no string construction. If a string is kept for debugging, reserve expected size and use `append` without `char + string` temporaries.
**Impact:** High for animated/edited shapes — removes per-frame heap traffic and hashing of long byte strings.
**Effort:** Medium

### 6. Remove the single global mutex from the outline cache
**File:** `shared/cpp/shapes.cpp:844`
**Problem:** `CachedOutline` uses one function-local `std::mutex` for every layer and every render thread. Cache hits still acquire the mutex, and cache misses hold it while inserting. This serializes outline rendering across parallel jobs.
**Fix:** Make the cache thread-local, shard it (for example 16 buckets keyed by hash), or use a read/write lock so hits are shared. If paths are shared across threads, return `sk_sp<const SkPath>` or a copy of the ref-counted path outside the lock.
**Impact:** Medium–High on multi-threaded preview/export and when many outline layers are visible.
**Effort:** Medium

### 7. Stop caching every animated parameter frame in the 256-entry outline cache
**File:** `shared/cpp/shapes.cpp:847`
**Problem:** The key contains `t`-evaluated values for every property. An animated shape generates a distinct key each frame, fills the 256-entry map, and evicts entries continuously. Each frame still pays full key construction, lock, and path copy, while almost every lookup misses and rebuilds the path.
**Fix:** Check whether all path-affecting properties are steady over the frame/time range (`Anim::steady`) and skip the shared cache when they are not. Use a two-entry per-layer memo (last and current) for animated shapes, keyed by `(layer id, parameter bucket)`, so interpolation reuse still works without flooding the global cache.
**Impact:** High — eliminates cache thrash and turns a useless cache into a bounded, effective one.
**Effort:** Medium

### 8. Extend path memoization to parametric shapes
**File:** `shared/cpp/shapes.cpp:973`
**Problem:** `CachedOutline` only handles `outlineShape` templates. Parametric shapes (`.star`, `.gear`, `.cloud` equivalents, `.arrow`, `.stamp`) are rebuilt by `Parametric` and then `RoundCorners` on every call. A shape layer is commonly queried multiple times per frame (draw, bounds, effects, repeat copies).
**Fix:** Add a second cache branch for parametric shapes using the same key strategy, or a per-layer `mutable` path memo keyed by shape id, property generation, and `roundCorners`. Invalidate only when a path property changes.
**Impact:** High for complex parametric shapes with multiple evaluations per frame.
**Effort:** Medium

### 9. Add a fast path that skips RoundCorners when no corner can be cut
**File:** `shared/cpp/shapes.cpp:306`
**Problem:** `RoundCorners` converts the entire path to `Piece`/`Bend` arrays and samples every cubic even when all adjacent directions are already smooth (for example a circle made of four cubics) or when rounding is already baked into the shape generator (`phone`, `panel`). It runs for every `rounded=true` `ShapePath` call with a nonzero radius.
**Fix:** Before building `Bend` objects, stream the path once and check whether any join direction dot product is below `kSmooth`; if none, return the original path. Also skip the second rounding pass for `phone`/`panel`, whose corners are generated with the radius already.
**Impact:** Medium–High — avoids hundreds of cubic evaluations per draw for curved and baked-round shapes.
**Effort:** Medium

### 10. Compute bend lengths once in RoundContour
**File:** `shared/cpp/shapes.cpp:270`
**Problem:** `RoundContour` calls `bends[i].length()` inside `std::remove_if` to discard degenerate bends, then loops again at line 274 and calls `length()` for every surviving bend. Each cubic length call evaluates 16 cubic samples.
**Fix:** Compute all lengths first, mark/erase degenerate bends in the same pass, and reuse the stored lengths. Alternatively, erase using the already-known endpoint distance for lines and a cheap control-polygon estimate for cubics.
**Impact:** Medium — removes one full 16-sample integration pass per contour.
**Effort:** Low

### 11. Pass cached bend length into Bend::at(distance)
**File:** `shared/cpp/shapes.cpp:241`
**Problem:** `Bend::at(float distance, bool fromEnd)` calls `this->length()` (16 samples) and then walks 16 samples again. `RoundContour` calls it twice per cut bend (lines 283–284), after already computing lengths at line 274, so a cut cubic is integrated about five times per frame.
**Fix:** Add an overload that accepts the already-computed total length, and resolve both `from` and `to` cuts in a single walk when both are needed. Keep the existing API as a wrapper for other callers.
**Impact:** High for shapes with rounding — eliminates redundant cubic sampling in the hottest part of `RoundCorners`.
**Effort:** Low–Medium

### 12. Use a cheaper length estimate for bend clamping
**File:** `shared/cpp/shapes.cpp:230`
**Problem:** `Bend::length` always uses 16 fixed subdivisions, even when the result is only used to clamp `cut[i]` to half the segment. For small rounding radii the exact arc length is irrelevant, and for lines it already returns the exact distance.
**Fix:** Use the control-polygon length (`|p0-c1| + |c1-c2| + |c2-p3|`) as an upper bound for the clamp, or use 4 samples for the first pass and refine only when the cut is within the segment. Keep 16 samples only when the result feeds actual point placement.
**Impact:** Medium — cuts cubic evaluation cost in rounded-shape rendering.
**Effort:** Low

### 13. Remove per-contour heap vectors in RoundContour
**File:** `shared/cpp/shapes.cpp:273`
**Problem:** Every contour allocates `lengths`, `cut`, `from`, `to`, and `kept` vectors, plus the `bends` vector is passed by value. Small shapes still perform five heap allocations per contour per frame.
**Fix:** Fuse these into one `std::vector<BendInfo>` or use a stack-backed small vector. Pass `bends` by const reference and write rounded segments directly to the `SkPathBuilder`; reserve `bends` in `RoundCorners` using the path verb count.
**Impact:** Medium — reduces allocator churn and cache misses in per-frame path generation.
**Effort:** Medium

### 14. Avoid redundant trigonometry and OnEllipse calls in ArcTo
**File:** `shared/cpp/shapes.cpp:58`
**Problem:** Each quarter segment calls `OnEllipse` twice (each computes radians, `cosf`, and `sinf`) and then computes `sinf(a0)`, `cosf(a0)`, `sinf(a1)`, and `cosf(a1)` again for the Bezier handles. `ArcTo` is used by gear teeth (up to 64), rings, arcs, curved arrows, tickets, and droplets.
**Fix:** Use `sincosf` once per endpoint, reuse the endpoint sine/cosine values for the handles, and advance the angle incrementally with a precomputed sin/cos rotation instead of calling transcendental functions per segment. Hoist the `kPi/180` conversion.
**Impact:** Medium — meaningful for high-segment shapes such as gear, seal-burst, and ring.
**Effort:** Low–Medium

### 15. Replace Cloud's per-frame path union with a nonzero-winding join
**File:** `shared/cpp/shapes.cpp:411`
**Problem:** `Cloud` builds up to ten ovals plus a bottom box and calls `Unite(parts)`, which runs `SkOpBuilder` path operations on every frame. The ovals overlap heavily, so this is one of the most expensive shape constructors.
**Fix:** Emit the ovals and box as separate contours and set the fill type to `kNonZero` for this shape; overlapping same-direction ovals then fill as a union without path ops. Cache the result by `(bumps, flatBottom, size)` when parameters are steady.
**Impact:** High — removes a multi-contour boolean from every cloud draw.
**Effort:** Medium

### 16. Cache Crown as a whole instead of running a difference per jewel
**File:** `shared/cpp/shapes.cpp:644`
**Problem:** `Crown` calls `Unite(parts)` for the outline and balls, then loops `Combine(crown, Oval, kDifference)` once per crown point. With the maximum nine points that is ten path operations per draw, each allocating intermediate paths.
**Fix:** Build the crown outline and jewel holes as a single even-odd path (holes are non-overlapping circles), or cache the completed crown keyed by `(pointCount, depth, balls, jewels, size)`. Avoid running `Combine` in a loop.
**Impact:** High for crown layers and thumbnails.
**Effort:** Medium

### 17. Build CheckMark and XMark outlines without per-frame Unite
**File:** `shared/cpp/shapes.cpp:433`
**Problem:** `CheckMark` and `XMark` construct two or three polygons and call `Unite` on every evaluation. Both shapes have fixed topology; only the endpoint positions and thickness change.
**Fix:** Compute the outer silhouette analytically as one polygon (the bars meet at a known vertex), or cache the united path keyed by the few scalar parameters. For XMark, the two bars can be emitted with a nonzero winding fill and no boolean op.
**Impact:** Medium — removes two path unions from every check/x draw.
**Effort:** Medium

### 18. Build Phone borders and buttons as contours instead of boolean ops
**File:** `shared/cpp/shapes.cpp:761`
**Problem:** `Phone` may run `Unite` for side buttons, `Combine(..., kDifference)` for the screen, another difference for the notch, and a `Join` for the camera. That is up to four path operations per draw, and the shape is commonly used in UI mockups and thumbnails.
**Fix:** Represent the screen, notch, and button cutouts as inner contours with the appropriate winding/even-odd rule, and avoid `Unite`/`Combine` entirely. Cache the path by `(size, roundCorners, border, buttons, notch, camera)` when static.
**Impact:** High for phone layers; also improves geometry stability and render time in thumbnails.
**Effort:** High

### 19. Cache or analytically construct the Eye iris intersection
**File:** `shared/cpp/shapes.cpp:658`
**Problem:** `Eye` runs `Combine(Oval, almond, kIntersect)` on every draw to clip the iris to the almond, then `Join`s the result with the almond and pupil. The intersection is the expensive part and is recomputed even when iris/pupil values are unchanged.
**Fix:** Cache the clipped iris path keyed by `(size, iris, pupil)`, or build the lens-shaped intersection from the two arc boundaries directly. When the iris fully covers the almond, skip the intersection entirely.
**Impact:** Medium — removes one boolean intersection per eye draw.
**Effort:** Medium

### 20. Cache tight bounds for static design paths
**File:** `shared/cpp/shapes.cpp:363`
**Problem:** `Fitted` calls `design.computeTightBounds()` every time. `design` is a function-local static for LightningBolt, Shield, CrescentAndStar, Leaf, Umbrella, MusicNote, DropletPair, and Key, so the bounds are constant for the lifetime of the process but are recomputed for every layer, frame, and thumbnail.
**Fix:** Store each static design together with its precomputed tight bounds (a small `struct { SkPath path; SkRect bounds; }`), or compute and cache the bounds on first use. Use the cached bounds in `Fitted`.
**Impact:** Medium — avoids curve-bounds evaluation for all fixed outline templates.
**Effort:** Low

### 21. Cache mapped paths for repeated fixed sizes
**File:** `shared/cpp/shapes.cpp:367`
**Problem:** `Fitted` and `Mapped` call `design.makeTransform(m)` on every evaluation, copying and transforming every verb. Thumbnails, fixed-size layers, and repeated copies request the same `(design, w, h)` pair over and over.
**Fix:** Add a small memo keyed by `(design pointer, w, h)` or bake the scale into the canvas transform and draw the unit design directly. For shapes that are static in size, store the final transformed path on the layer.
**Impact:** Medium — reduces per-frame path copies for template shapes and icon rendering.
**Effort:** Low–Medium

### 22. Cache Flag geometry by quantized wave value
**File:** `shared/cpp/shapes.cpp:513`
**Problem:** `Flag` calls `FlagDesign(p.part("wave", ...))` every frame, rebuilding six segments and then running `Mapped`. The wave value is usually static or changes slowly.
**Fix:** Cache the last `(wave, path)` pair per layer or quantize wave to 0.5% buckets in a small map. Reuse the path when the quantized value is unchanged.
**Impact:** Low–Medium — removes a path rebuild from every flag draw.
**Effort:** Low

### 23. Pass existing shape bounds into CroppedBox instead of rebuilding the shape
**File:** `shared/cpp/shapes.cpp:865`
**Problem:** `CroppedBox` starts with `ShapePath(l, t).getBounds()`. `Cropped` is normally called by `EdgePath`/`styles.cpp` with an already-built path, but `CroppedBox` throws it away. With `k` crop effects this rebuilds the full shape up to `k` times per frame.
**Fix:** Add `CroppedBox(const Layer&, float, size_t, const SkRect& shapeBounds)` and have `Cropped` pass `path.getBounds()`. Only fall back to `ShapePath` when no path is available.
**Impact:** High — turns O(crops) full shape builds into O(1) per draw.
**Effort:** Low

### 24. Read crop effect values once and early-out when no crop is active
**File:** `shared/cpp/shapes.cpp:879`
**Problem:** `Cropped` copies the input path, then evaluates `left`, `top`, `right`, `bottom`, and `radius` once at line 884; `CroppedBox` evaluates four of them again. Each `LayerEffect::value` performs a linear property scan. Paths with no crop still pay the copy and checks.
**Fix:** First scan the effects for any visible `absent.crop` with a nonzero value; if none, return the input path unchanged. Otherwise read all five values into locals, compute the crop rectangle once, and pass it to both the bounds and intersection steps.
**Impact:** Medium — removes duplicate property scans and path copies in the common uncropped case.
**Effort:** Low

### 25. Avoid a path intersection per crop per frame
**File:** `shared/cpp/shapes.cpp:888`
**Problem:** Each crop calls `Op(out, RRect, kIntersect)` every frame. Multiple crops compound into repeated boolean path operations on already-large paths, even though the crop rectangle often changes only while dragging.
**Fix:** Cache the cropped path keyed by `(shape path generation, crop values)`. When the result is only used for drawing/hit-testing, apply a rounded-rect clip on the canvas and use the cheap rectangle intersection for bounds instead of rebuilding the path.
**Impact:** High for cropped shape layers, especially during animation and multi-crop effects.
**Effort:** Medium–High

### 26. Cache stroke outline geometry for static shapes
**File:** `shared/cpp/styles.cpp:393`
**Problem:** `DrawStroke` calls `skpathutils::FillPathWithPaint` for the whole shape on every frame and every repeat copy, even when the layer and stroke width are static. For complex shapes this expands every contour into a new stroked path.
**Fix:** Cache the stroked outline keyed by `(layer id, body path generation, stroke width, cap/join, taper parameters)`. Invalidate on path or stroke changes. If the outline is only drawn and never used for boolean composition, draw with a stroke `SkPaint` directly and skip expansion.
**Impact:** High for stroked shapes; the shape is currently re-stroked for draw, bounds, and hit-test paths.
**Effort:** Medium

### 27. Cache keyed-point contour builds in OutlineAt
**File:** `shared/cpp/shapes.cpp:845`
**Problem:** When `layer.keyedPoints` is true, `OutlineAt` calls `Combine(layer.contours, t, true)`, which rebuilds every contour with `KnotsPath` (two `Anim::get` calls per knot), then unions contours with `Op`. `ShapePath` may be called several times per frame for the same layer.
**Fix:** Cache the rebuilt contour path keyed by layer id and quantized time, or rebuild only the contour whose knots changed and reuse the rest. At minimum, memoize per `(layer, t)` for the duration of one render pass.
**Impact:** High for point-edited/vector layers, where knots can number in the hundreds.
**Effort:** Medium–High

### 28. Expose a direct layer outline API instead of parsing XML per bake
**File:** `shared/cpp/shapes.cpp:977`
**Problem:** `ShapeOutlineSvg` constructs a fresh `Scene` with `ParseScene` from XML, builds the shape, counts verbs with `Pieces`, optionally runs `Simplify`, and serializes SVG. The editor calls this on every shape-parameter change to refresh the baked outline.
**Fix:** Add an overload that takes an already-parsed `Layer` (or layer id plus the engine scene) and returns the SVG, so the editor does not serialize and reparse XML. Cache the result by `(outline id, parameter generation, rounded)`.
**Impact:** High — removes XML parsing and scene allocation from interactive shape editing.
**Effort:** Medium

### 29. Count path verbs without materializing a Piece vector
**File:** `shared/cpp/shapes.cpp:985`
**Problem:** `ShapeOutlineSvg` calls `Pieces(path)` only to count `kMove` and `kClose` verbs. `Pieces` allocates a `std::vector<Piece>` with three `SkPoint`s per verb and converts quads/conics to cubics first.
**Fix:** Iterate `SkPath::Iter` directly, or use `SkPath::countVerbs` plus `getVerbs`, and count the move/close verbs without allocating or converting.
**Impact:** Low–Medium — reduces per-bake allocations and work, especially for high-vertex outlines.
**Effort:** Low

### 30. Remove per-number allocations from OutlineSvg
**File:** `shared/cpp/drawing.cpp:765`
**Problem:** `OutlineSvg` formats each coordinate with `snprintf`, constructs a `std::string`, erases trailing zeros, concatenates `" "` and `", "` fragments, and grows `d` without reserve. A modest outline produces hundreds of temporary strings per bake.
**Fix:** Reserve an estimate based on verb count, append into one buffer with `std::to_chars` or a stack `snprintf` buffer, and strip zeros in place. Reuse a reusable formatting buffer per call.
**Impact:** Medium — directly reduces shape-parameter edit and shape-icon latency.
**Effort:** Low–Medium

### 31. Avoid the Kotlin-to-native XML round trip for outline baking
**File:** `shared/kotlin/app/absentmotion/model/ShapeCatalog.kt:60`
**Problem:** `ShapeOutlines.svg` builds a filtered `XmlNode`, serializes the whole scene to XML, and calls `NativeEngine.shapeOutline`, which immediately parses that XML back into a `Scene`. Every shape parameter change pays both directions of the conversion.
**Fix:** Pass the shape id, attributes, and property values directly to a native entry point (JNI struct/arrays or a persistent native scene handle), or let native resolve the layer from the already-loaded scene by id. If the current API must remain, cache the serialized string by `(layer.node, rounded)`.
**Impact:** High — removes serialization, allocation, and XML parsing from the outline-edit hot path.
**Effort:** Medium

### 32. Defer outline baking until the shape drag ends
**File:** `shared/kotlin/app/absentmotion/editor/EditorState.kt:434`
**Problem:** `EditorState.edit` calls `withOutlinesFollowing` on every edit, and `EditShapePanel` drag handlers call `editSelected` for each pointer delta. A shape parameter drag therefore rebuilds and serializes the baked outline on every delta, even though the engine can render the live parametric shape directly.
**Fix:** Skip `withOutlinesFollowing` while a gesture is open (or coalesce it to one bake per frame/end of gesture), and bake once in `endGesture`. Keep the live path generated by `ShapePath` for preview.
**Impact:** High — removes a native parse + shape build + SVG serialization from each drag frame.
**Effort:** Medium

### 33. Stop allocating filtered property lists in outlineInputs
**File:** `shared/kotlin/app/absentmotion/model/ShapeCatalog.kt:95`
**Problem:** `outlineInputs` creates `children.filter { it.name == "property" }` for both the old and new node on every `withOutlinesFollowing` check, then wraps them in a `Triple`. The scan runs for every shape layer in the scene on every edit.
**Fix:** Compare the shape id, outline mark, and a cheap property-list hash/version instead of allocating filtered lists. Since only the edited subtree changes, pass the changed layer id into `withOutlinesFollowing` and skip all other layers before comparing inputs.
**Impact:** Medium — reduces per-edit allocation and GC pressure in large scenes.
**Effort:** Low–Medium

### 34. Keep shape parameter values as floats during drag editing
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/EditShapePanel.kt:116`
**Problem:** `ShapeEdit.change` calls `numbers(l, param)` for every drag delta, and `numbers` at line 360 calls `layer.propText`, splits the string on commas, trims, parses floats, and builds `FloatArray`s. `ShapeEdit.values`, `isOn`, and `capped` also re-parse layer text on recomposition; `capped` splits the `size` string again at line 106.
**Fix:** Store the current `FloatArray` in `remember(layer.id, param.prop)` and update it directly from the drag delta, writing only the formatted property on each edit. Parse once when the layer or property changes; use `layer.prop(name)`/typed values instead of `propText` plus string splitting.
**Impact:** Medium–High — removes string parsing and allocations from the interactive shape drag loop.
**Effort:** Medium

### 35. Avoid full scene serialization and parsing per shape thumbnail
**File:** `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:74`
**Problem:** Each uncached `ShapeThumbnail` builds a one-layer `XmlNode` scene, serializes it with `scene.toXml()`, calls `engine.shapeIcon`, and native `shapeIcon` calls `ParseScene` before rendering a 96×96 offscreen bitmap. Opening the Add Shape popup can trigger this for dozens of templates, each with a scene parse and GPU readback.
**Fix:** Add a native icon entry point that accepts a shape id plus parameter array directly, or a batch call that renders all template icons in one scene/surface and returns a sprite sheet. Keep the existing XML path only for user-authored shapes.
**Impact:** Medium–High — removes first-open jank in the shape picker and desktop library.
**Effort:** Medium–High
