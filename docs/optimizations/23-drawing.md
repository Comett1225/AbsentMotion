# Drawing and Brush Engine — Optimization Audit

Read-only review of `shared/cpp/drawing.cpp`, its callers in `shared/cpp`, and the stroke model/UI in `shared/kotlin`. Line numbers refer to the current working tree. Impact and effort are engineering estimates, not benchmark results. No source files were modified.

### 1. Cache parsed strokes across scene reloads
**File:** `shared/cpp/scene.cpp:630` (calls `shared/cpp/drawing.cpp:202`)
**Problem:** Every stroke commit replaces the scene (`EditorState.kt:398` → `NativeEngine.setScene`), so `ParseScene` reruns `ParseStrokes` for every drawing. `ParseStrokeList` reparses every point string and `BuildGeometry` rebuilds a `Band` path for every brush stroke, even though only one stroke changed. Committing a short stroke costs O(all points + all band contours).
**Fix:** Memoize the immutable parts of `FreehandStroke` (points, radius, alpha, geometry, filled, length) in a bounded process-wide LRU keyed by a 64-bit hash of the stroke attributes (`points`, `type`, `width`, `hardness`, `brush`, `minSize`, `curve`, `spacing`, `tip`, `texture`, ...). Reuse on a matching hash and cap the cache by total cached points. A stable per-stroke `rev` attribute is an alternative key.
**Impact:** High — removes the full-document stroke rebuild from each commit, making commit cost proportional to the new stroke.
**Effort:** Medium

### 2. Stop serializing the whole scene for one stroke
**File:** `shared/kotlin/app/absentmotion/engine/NativeEngine.kt:28`
**Problem:** `setScene` calls `XmlNode.smallSceneBytes()` (`SceneFile.kt:30`), which writes every layer and every stroke's complete `points` string to UTF-8 on each edit, then native parses it back. A 50k-point drawing is transported and re-tokenized for every pen lift, undo, or property change.
**Fix:** Add incremental native entry points (`addStroke(layerId, attrs)`, `removeStrokes`, `updateLayer`) so a commit sends one stroke; keep full `setScene` for loads. If that is too large a change, cache serialized bytes per unchanged `XmlNode` subtree and re-emit only the edited layer.
**Impact:** High — removes an O(scene size) serialization/parse pair from the stroke-commit path.
**Effort:** High

### 3. Fast-path fully visible drawings in EachPiece
**File:** `shared/cpp/drawing.cpp:300`
**Problem:** Each frame, `EachPiece` calls `RevealOf`, sums `Length()` for every stroke into a freshly allocated `lengths` vector, then takes the same full-geometry branch for every stroke even when neither `absent.drawingprogress` nor `absent.stroketaper` is present.
**Fix:** After `RevealOf`, if `start <= 0 && end >= 1 && !tapered`, iterate strokes and `draw(...)` the full geometry directly; skip the length pass, `seen` arithmetic, and `Slice` buffers entirely.
**Impact:** High — eliminates an O(total points) distance pass, one `sqrt` per segment, and a per-frame allocation in the common case.
**Effort:** Low

### 4. Store stroke length and cumulative arc lengths
**File:** `shared/cpp/drawing.cpp:255`
**Problem:** `Length()` re-sums segment distances for every stroke on every frame (line 303), and `Slice` walks the same segments again to recompute `d` (line 281). These values cannot change between edits.
**Fix:** Add `float length` and a lazily built `std::vector<float> cumulative` to `FreehandStroke`, filled in `BuildGeometry` (or on first reveal). `EachPiece` sums cached lengths; `Slice` binary-searches the cumulative array and interpolates only at the `lo`/`hi` boundaries.
**Impact:** High during progress/taper scrubbing; removes two O(points) passes per frame.
**Effort:** Medium

### 5. Evaluate stroke recolor once per frame
**File:** `shared/cpp/drawing.cpp:546`
**Problem:** `recolor->get()` is called four times inside the per-stroke lambda (lines 546–547), so an animated `absent.strokecolor` runs four `Anim::get` keyframe searches per stroke per frame.
**Fix:** Resolve the four channels into `float c[4]` once before `EachPiece` and pass them into `PaintStroke`; the value is constant for the layer at a given `t`.
**Impact:** High with many strokes and an animated recolor effect; 4N evaluations become 4.
**Effort:** Low

### 6. Cache whether a drawing contains an eraser
**File:** `shared/cpp/drawing.cpp:542`
**Problem:** `DrawDrawing` scans every stroke each frame just to decide whether to create an offscreen layer; the answer is fixed for the current scene.
**Fix:** Set `Layer::hasDrawingEraser` (and the all-stroke bounds) in `ParseStrokeList`/`ParseStrokes` and re-evaluate when the scene is reparsed; replace the per-frame scan with that flag.
**Impact:** Medium — removes an O(strokes) pass per drawing per frame and enables the bounded layer below.
**Effort:** Low

### 7. Bound the eraser layer to the drawing
**File:** `shared/cpp/drawing.cpp:543`
**Problem:** Any eraser forces `canvas->saveLayer(nullptr, nullptr)`, allocating a full-clip (often full 4K frame) layer even when the drawing occupies a small area.
**Fix:** Pass a bound from the cached all-stroke bbox (union of all drawing strokes, including erasers) expanded by softness. Include erasers in the union so `kClear` never escapes the layer, and skip the layer when the bbox is empty.
**Impact:** Medium–High — reduces offscreen memory and clear/filter bandwidth; largest with small ink on a large canvas.
**Effort:** Low

### 8. Tint dabs directly and remove the per-stroke layer
**File:** `shared/cpp/drawing.cpp:521`
**Problem:** Every dabbed stroke (airbrush, pencil, chalk, any tip brush) calls `saveLayer(&box, ...)` with a `kSrcIn` color filter only to tint the white tip sprite; a drawing with 100 airbrush strokes allocates 100 offscreens per frame.
**Fix:** Encode `c[0] * opacity`, `c[1..3]`, and the per-dab alpha as the per-sprite `SkColor` passed to `drawAtlas` (mode `kModulate`, drawn with `kSrcOver`) and drop the layer for non-grained strokes. Keep a layer only when `s.grain > 0`.
**Impact:** High — removes the dominant per-stroke allocation for the most expensive brushes.
**Effort:** Medium

### 9. Cache the grain shader
**File:** `shared/cpp/drawing.cpp:528`
**Problem:** `Grain()` builds a new `SkRuntimeEffectBuilder`, a child texture shader in a scaled matrix (or noise shader), and a shader object for every grained stroke on every frame.
**Fix:** Cache `sk_sp<SkShader>` per `(texture pointer, amount, grainSize)` in a small LRU, or build it lazily on `FreehandStroke` at parse since those fields are immutable, and reuse it in `PaintStroke`.
**Impact:** High for pencil, chalk, and grained custom brushes.
**Effort:** Medium

### 10. Do not build Band geometry for dabbed brushes
**File:** `shared/cpp/drawing.cpp:83`
**Problem:** `BuildGeometry` always builds a `Band` path (a circle per point plus a quad per segment) for brushed strokes, but `PaintStroke` ignores it when `spacing > 0 || tip` (line 498) except for `getBounds()` (line 515). Under reveal/taper the band is rebuilt every frame only to obtain a box.
**Fix:** For dabbed brushes store a cheap bbox from points + radius and skip `Band`; adjust `EachPiece`'s empty check to use `points` and make `PaintStroke` take the box from the bbox field. For non-dabbed brushes, reuse the already computed `s->radius` instead of recomputing `pow` in the local `radius` vector.
**Impact:** High — removes hundreds of redundant contours per airbrush/pencil stroke and the per-frame band rebuild during reveal.
**Effort:** Medium

### 11. Drop redundant interior circles from Band
**File:** `shared/cpp/drawing.cpp:47`
**Problem:** `Band` adds a full circle for every sample, although for smooth polylines the adjacent tangent quads already cover interior disks; a 500-point stroke produces 500 circles plus 499 quads, roughly doubling verbs and raster work.
**Fix:** Emit circles only at the first/last point and at joints whose turn angle exceeds a threshold, or where the frusta do not overlap (for example `d <= |r0 - r1|`). Interior smooth joints use quads only.
**Impact:** High — up to roughly 2× fewer path verbs for every brush stroke, improving bounds, storage, and rasterization.
**Effort:** Medium

### 12. Move the point vector instead of copying it
**File:** `shared/cpp/drawing.cpp:70`
**Problem:** `BuildGeometry` copies the caller's `pts` into `s->points` and then builds geometry from the original vector, so every stroke duplicates its full point array on parse.
**Fix:** Take `std::vector<SkPoint>&&`, move it into `s->points`, and build from `s->points`. Update the eraser-area branch at line 203 to read `s.points` (it currently reads `pts` after the call).
**Impact:** Medium — removes one allocation and memcpy per stroke, now on every commit because of the full-scene parse.
**Effort:** Low

### 13. Allocate radius/alpha only for strokes that need them
**File:** `shared/cpp/drawing.cpp:72`
**Problem:** `radius` is stored per point even for pen strokes where it is constant `width / 2`, and `alpha` is stored for every brushed stroke even when `spacing == 0 && !tip`, where `Dabs` never reads it. Dense drawings pay 4–8 bytes per point plus parse time for unused data.
**Fix:** Leave `radius` empty for constant-radius strokes and return `width / 2` from a `radiusAt(i)` helper used by `Slice` and `draw`; build `alpha` only when `spacing > 0 || tip`.
**Impact:** Medium — lower memory and faster parse/scene copies with no behavior change.
**Effort:** Low

### 14. Hit-test unfilled strokes by distance, not filled outlines
**File:** `shared/cpp/drawing.cpp:564`
**Problem:** `StrokedOutline` runs `FillPathWithPaint` for every unfilled stroke tested by `BrushMaskHides` and `DrawingContains` (line 607), allocating a paint and triangulating the full stroke on each pointer query.
**Fix:** For unfilled strokes test squared distance from the point to each polyline segment against `(width / 2)^2` after a bbox reject; round caps and joins match the stroked outline. For filled strokes keep `geometry.contains`. Remove `StrokedOutline`, or cache one path per stroke if a path is still needed elsewhere.
**Impact:** High — hit tests become arithmetic instead of path construction; no allocation.
**Effort:** Medium

### 15. Reject far strokes before DrawingContains
**File:** `shared/cpp/drawing.cpp:605`
**Problem:** `DrawingContains` scans strokes in reverse and calls `contains` on each until one covers the point; there is no bounding-box pruning, so a click in empty space touches every stroke.
**Fix:** Store a per-stroke bbox at parse (from points, radius, and softness) and skip on a four-comparison reject; for large drawings add a coarse grid or sort strokes by bbox and test only candidates. Reuse the same bbox for the eraser layer and `DrawingBounds`.
**Impact:** Medium — empty-area clicks stop walking every path.
**Effort:** Medium

### 16. Index mask strokes for BrushMaskHides
**File:** `shared/cpp/drawing.cpp:563`
**Problem:** Every hit test on a masked layer walks the mask strokes backwards, constructs an outline for each unresolved stroke, and repeats this on every pointer move; a paint-heavy mask can contain hundreds of long strokes.
**Fix:** Build a per-layer mask coverage structure once when the mask changes: either a coarse cell grid of stroke indices (bbox plus cached outline/distance test) or an A8 coverage raster sampled at the point. Invalidate on mask edit.
**Impact:** High for layers with dense brush masks.
**Effort:** Medium

### 17. Cache layer bounds and cull offscreen drawings
**File:** `shared/cpp/drawing.cpp:582`
**Problem:** `DrawingBounds` loops all strokes, calls `Softness` twice per stroke, and is recomputed for content icons/selection; meanwhile `DrawDrawing` never culls and replays every stroke even when the layer is entirely outside the current clip (common while zoomed in).
**Fix:** Compute two bounds once at parse: `inkBounds` (non-eraser drawing strokes, used by `DrawingBounds` and selection) and `allBounds` (all drawing strokes, used to bound the eraser layer and to cull `DrawDrawing` when `allBounds` does not intersect `canvas->getLocalClipBounds()`).
**Impact:** Medium–High — skips entire drawings while zoomed/off-canvas and removes repeated all-stroke scans.
**Effort:** Low–Medium

### 18. Reuse stroke geometry in DrawingStrokes
**File:** `shared/cpp/drawing.cpp:599`
**Problem:** When a drawing is used as a clip/path source (`styles.cpp:2097`), `DrawingStrokes` rebuilds an open/closed polygon from all points for every stroke, although pen and fill `geometry` already holds exactly that polygon; brush strokes are the only ones that need the centerline.
**Fix:** Add `s.geometry` for pen/fill strokes, rebuild only brush centerlines, and cache the combined path per layer revision.
**Impact:** Medium — avoids O(points) allocations on every frame that uses the drawing as a clipping path.
**Effort:** Low

### 19. Cache knot/handle geometry during point editing
**File:** `shared/cpp/drawing.cpp:725`
**Problem:** `DrawPointEdit` calls `Knots(c.path)` for every unkeyed contour on every frame; `Knots` calls `Pieces(path)`, allocating a `Piece` vector for every verb and then `Sub`/`Knot` vectors, even though the path only changes on edit.
**Fix:** Cache `std::vector<Sub>` per `PathContour` (or in a map keyed by a path generation counter) and invalidate on contour edits; iterate `path.iter()` directly to skip the intermediate `Pieces` vector.
**Impact:** High in point-edit mode on converted/freehand drawings.
**Effort:** Medium

### 20. Cull point handles outside the viewport
**File:** `shared/cpp/drawing.cpp:758`
**Problem:** The point editor draws a dot for every point of every contour and maps each through `mapPointToHomogeneous`, even when the contour or point is offscreen; a converted 10k-point drawing issues 10k circles per frame.
**Fix:** Map each contour's bounds (or a conservative quad) and skip contours outside the clip; inside, skip dots whose mapped position is outside the clip expanded by the handle radius. Build knots only for the selected contour and its immediate neighbors; other contours only need the point markers.
**Impact:** High — frame cost follows visible handles rather than total points.
**Effort:** Low–Medium

### 21. Cache dab atlas arrays per stroke
**File:** `shared/cpp/drawing.cpp:463`
**Problem:** `Dabs` rebuilds `xforms`, `cells`, and `colors` for every dabbed stroke every frame. An airbrush stroke can produce thousands of dabs, so this is thousands of `SkRSXform`/`SkRect`/`SkColor` writes plus vector growth per frame for content that rarely changes.
**Fix:** Cache the arrays on `FreehandStroke` keyed by `(points.size(), width, spacing, tip)`, rebuild only when alpha/tint or the reveal slice changes; reuse the `cells` vector and rebuild colors only when opacity or tint changes.
**Impact:** High for airbrush/soft brushes during playback and scrubbing.
**Effort:** Medium

### 22. Give drawAtlas a cull rect
**File:** `shared/cpp/drawing.cpp:492`
**Problem:** `drawAtlas(..., nullptr, ...)` passes no cull rect, so every sprite is transformed and submitted even when the stroke extends far outside the viewport.
**Fix:** Pass the intersection of the stroke bounds and `canvas->getLocalClipBounds()`; when the intersection is empty, skip the draw.
**Impact:** Medium — reduces vertex/clip work when zoomed into a long airbrush stroke.
**Effort:** Low

### 23. Decode brush PNGs once, outside the cache lock
**File:** `shared/cpp/drawing.cpp:114`
**Problem:** `BrushImage` holds a single global mutex for the entire operation: two base64 passes, PNG decode, `makeRasterImage`, and mipmap generation. Parallel layer parsing serializes on it, and the first use of a custom brush stalls every parsing thread.
**Fix:** Look up under the lock, release it, compute `strlen` once, decode base64 once into a `(len / 4) * 3 + 3` byte buffer, then insert under a second short lock (double-checked). Rasterize and mipmap outside the lock.
**Impact:** Medium — removes lock contention and first-use stalls on brush-heavy projects.
**Effort:** Low

### 24. Skip alpha interpolation when dabs are not used
**File:** `shared/cpp/drawing.cpp:321`
**Problem:** `EachPiece` interpolates an alpha value for every sliced point whenever `s.alpha` is non-empty, but `PaintStroke` reads alpha only from `Dabs` (`spacing > 0 || tip`); a soft-edged pen with no dabs pays per-point work for nothing during reveal.
**Fix:** Compute the alpha vector only when the stroke will be dabbed; otherwise pass an empty vector.
**Impact:** Medium during progress/taper reveal of non-dabbed brushes.
**Effort:** Low

### 25. Cache taper sampling per stroke
**File:** `shared/cpp/drawing.cpp:329`
**Problem:** While `absent.stroketaper` animates, each frame re-slices up to 200 samples per stroke (line 319), recomputes `std::pow` in `Taper` for every sample, and rebuilds a `Band` with hundreds of contours. Sample positions and base radii depend only on static geometry.
**Fix:** Precompute sample points, arc positions, and base radii once per stroke (store with the cumulative lengths) and only scale radii by the taper factor each frame; hoist the `1 + squeeze / 25` exponent out of the loop and reuse the band builder.
**Impact:** High while animating taper or progress.
**Effort:** Medium

### 26. Reserve and parse the points attribute in one pass
**File:** `shared/cpp/drawing.cpp:180`
**Problem:** The parser walks the attribute token by token with `strtof`, maintains a `count` for extra fields, and grows `pts`/`pressure` without reserve. Because every commit reparses all strokes, this cost repeats for unchanged ink.
**Fix:** Reserve from the number of `;` separators, parse exactly three floats per record with `from_chars`/`strtof` plus an explicit separator skip, and drop the `count > 3` special case.
**Impact:** Medium — faster scene loads/commits and fewer reallocations.
**Effort:** Medium

### 27. Copy interior slice points instead of resampling them
**File:** `shared/cpp/drawing.cpp:284`
**Problem:** In non-taper mode (`step == 0`), `Slice` still emits an interpolated point per segment (and recomputes radius) for segments wholly inside `[lo, hi]`, then grows four vectors without reserve.
**Fix:** For fully visible segments append the original points/radii/index (skipping the duplicate first point), interpolate only at the two clip boundaries, and reserve each output based on the covered point count.
**Impact:** Medium — fewer points fed to `Band`/`drawAtlas` during reveal.
**Effort:** Medium

### 28. Hoist invariant work out of the Dabs loop
**File:** `shared/cpp/drawing.cpp:476`
**Problem:** The dab loop checks `xforms.size() < 200000` in both loops, computes `done / d` twice, interpolates `r` twice per dab (line 480 for the step and line 489 for the transform), and calls `alphaAt` twice with bounds checks.
**Fix:** Per segment precompute `invD`, `r0/r1`, `a0/a1`, and a remaining-dab budget; compute `v` once; skip zero-length segments before the loop.
**Impact:** Medium — measurable on dense airbrush strokes with 10k+ dabs.
**Effort:** Low

### 29. Measure a progress path once
**File:** `shared/cpp/drawing.cpp:349`
**Problem:** `DrawingProgressPath` builds two `SkPathMeasure` walks: one to sum contour lengths and a second to extract segments. For text glyph outlines with hundreds of contours this walks the path twice per frame.
**Fix:** Record per-contour lengths in the first pass and reuse them in the second, or cache total/per-contour lengths keyed by a path generation.
**Impact:** Medium for text/shape layers with `absent.drawingprogress`.
**Effort:** Medium

### 30. Cache static drawing renders between frames
**File:** `shared/cpp/drawing.cpp:539`
**Problem:** There is no drawing-level cache: every preview/playback frame replays every stroke path, dab atlas, grain layer, and mask layer even when the drawing content is time-independent and the scene is unchanged.
**Fix:** When `RevealOf` is the default and there is no animated `absent.strokecolor`/grain parameter, render into an `SkImage` at the current layer-space scale once, keyed by layer content generation and scale; blit it with the current matrix and opacity, and invalidate on scene edit or scale change (LRU of 2–4). Fall back to the live path when any drawing effect animates.
**Impact:** High for playback/scrubbing of static drawings; converts per-frame path rasterization into one texture draw.
**Effort:** High

### 31. Append live stroke segments instead of rebuilding the band
**File:** `shared/kotlin/app/absentmotion/ui/editor/DrawingEditor.kt:491`
**Problem:** Every pointer sample increments `LiveStroke.version`, invalidating the Canvas; the draw lambda then calls `strokeShape(stroke.points, ...)`, which rebuilds a `DrawPath` containing a circle per point and a quad per segment for the whole stroke. This is O(n²) work over a stroke and allocates a new path per frame.
**Fix:** Keep an incremental `DrawPath` (and last point/radius) on `LiveStroke`; on each add, append the new segment quad plus a circle at the previous joint, and rebuild only after smoothing/undo changes. Cache doomed-stroke shapes by index instead of rebuilding them at lines 486–490.
**Impact:** High — removes the dominant live-ink cost for long strokes and reduces input latency.
**Effort:** Medium

### 32. Index existing strokes for whole-stroke erasing
**File:** `shared/kotlin/app/absentmotion/ui/editor/DrawingEditor.kt:300`
**Problem:** `refresh()` calls `existing.touchedBy(points.takeLast(2), width / 2)` for every added point, including every historical point. `touchedBy` samples the new segment and, for each sample, calls `Stroke.touches` on every stroke, which walks all its points and recomputes `look.size` (`pow`) per endpoint.
**Fix:** Build a per-gesture grid of stroke/segment bounding boxes; query only candidates near the new segment; precompute per-stroke radii. Batch historical additions and call `refresh()` once per pointer event.
**Impact:** High when erasing strokes in dense drawings.
**Effort:** Medium

### 33. Cache parsed strokes for the gesture
**File:** `shared/kotlin/app/absentmotion/ui/editor/DrawingEditor.kt:362`
**Problem:** `layer.strokesIn(mode.target)` runs at pen-down and parses every stroke's XML (`split(';')`, `split(',')`, float parsing, `StrokePoint` objects) just to find the shift anchor and, for whole-stroke eraser, the existing list. With tens of thousands of points this delays ink start.
**Fix:** Cache the parsed list per layer/node revision; parse lazily (last stroke only for the anchor, full list only when whole-stroke erase is active) and reuse it across gestures.
**Impact:** Medium — reduces pen-down latency on dense drawings.
**Effort:** Medium

### 34. Format stroke points without String.format
**File:** `shared/kotlin/app/absentmotion/model/DrawingModel.kt:49`
**Problem:** Committing a stroke runs `String.format(Locale.US, "%.2f,%.2f,%.2f", ...)` per point inside `joinToString`, allocating a `Formatter` and a `StringBuilder` per point on the UI thread; a 2k-point stroke pays ~2k formatter setups before the scene can be sent.
**Fix:** Use one reusable `StringBuilder` and a manual fixed-point formatter (round to hundredths, append integer/fraction digits and separators), or a single `NumberFormat` instance; write the separator and coordinates directly.
**Impact:** Medium — removes commit hitching for long strokes and undo snapshots.
**Effort:** Low

### 35. Store stroke points in packed arrays
**File:** `shared/kotlin/app/absentmotion/model/DrawingModel.kt:18`
**Problem:** `Stroke` stores `List<StrokePoint>` with one heap object per sample. Parsing and serialization allocate one object per point, and scene snapshots keep millions of tiny objects alive in dense drawings, driving GC and slowing every traversal in hit tests.
**Fix:** Store `FloatArray` x/y/pressure (or one interleaved `FloatArray`) in `Stroke`; provide indexed access and iterate arrays in `toNode`, `touches`, and the live overlay. Convert to `StrokePoint` only at UI boundaries.
**Impact:** High — large memory/GC reduction and faster parse/serialize/traversal.
**Effort:** High
