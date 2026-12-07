# Render Graph and Filter Chain Optimizations

1. **Index effect properties instead of scanning them for every uniform component**  
   - Evidence: `shared/cpp/effects.cpp:393-403`, `shared/cpp/effects.cpp:1691-1696`, `shared/cpp/scene.cpp:249-254`  
   - Problem: `Value()` linearly scans `LayerEffect::props` for every requested component, and `fill()` calls it once per uniform component. A shader with 30 four-component uniforms performs 120 full property-list scans per frame, and color uniforms perform four scans for the same property (`effects.cpp:1691-1692`).  
   - Fix: Build a property index (`std::unordered_map<std::string_view, const Property*>`) once when the layer is parsed, or lazily guard it with `props.data()`/`props.size()`. Resolve each uniform's `Property` once and read its components directly instead of calling `Value()` per component.  
   - Impact: **High** · Effort: **M**

2. **Reuse uniform scratch storage instead of allocating per uniform**  
   - Evidence: `shared/cpp/effects.cpp:1648-1651`, `shared/cpp/effects.cpp:1698-1702`  
   - Problem: Every uniform allocates a `std::string` copy of its name and a heap `std::vector<float>` of size `n`; integer uniforms allocate an additional `std::vector<int>`. With dozens of uniforms across many effects this produces hundreds of allocations per frame on the render thread.  
   - Fix: Keep a single reusable `SkSTArray<16, float>` or fixed `float[16]` scratch buffer in the fill closure, compare `u.name` as a `std::string_view`, and write integers directly through a small stack array or `SkRuntimeShaderBuilder::uniform(...).set(int*...)` with a stack buffer.  
   - Impact: **Medium** · Effort: **S**

3. **Replace the linear string dispatch for automatic uniforms**  
   - Evidence: `shared/cpp/effects.cpp:1652-1696`  
   - Problem: For every uniform, the code walks an `if/else` chain of about twenty `name == "..."` comparisons. With 20-50 uniforms per effect and several effects per frame this is thousands of string comparisons that are known at shader-load time.  
   - Fix: Classify each `SkRuntimeEffect::Uniform` once when the `Definition` is loaded (store an enum alongside the uniform name in the definition), then `switch` on that enum in `fill()`. The dynamic checks such as `glyphs`/`palette` can remain as a small follow-up switch.  
   - Impact: **Medium** · Effort: **S**

4. **Compute the `cycles` uniform without 64 property evaluations**  
   - Evidence: `shared/cpp/effects.cpp:1663-1668`  
   - Problem: The `cycles` uniform performs 64 `Value(e, defaults, "frequency", 0, ...)` calls per effect per frame, inside the already hot per-uniform loop. Each call scans the property list; a single animated frequency property makes this 64 scans per frame for one uniform.  
   - Fix: Integrate the frequency animation analytically from its keyframes, or sample at a small fixed number of points (for example 8) and scale; if sampling is retained, fetch the `Property` once outside the loop and evaluate its `Anim` directly.  
   - Impact: **High** · Effort: **S**

5. **Precompute the crop prefix instead of rescanning effects for `cropped`**  
   - Evidence: `shared/cpp/effects.cpp:61-67`, `shared/cpp/effects.cpp:1656`  
   - Problem: `CroppedBefore(layer, t, at)` walks every effect before `at` and calls `e.value()` up to four times per crop effect. It is invoked for each effect that has an automatic `cropped` uniform, making crop detection O(n²) in the number of effects and repeating property lookups.  
   - Fix: Build a `std::vector<uint8_t> croppedPrefix` once at the start of `chain()`: iterate effects forward, set the flag when a visible `absent.crop` has any non-zero edge, and store the running value. `fill()` then reads `croppedPrefix[at]` in O(1).  
   - Impact: **Medium** · Effort: **S**

6. **Hoist `layer.localTime()` out of the sharp-effect scan**  
   - Evidence: `shared/cpp/effects.cpp:1882-1885`  
   - Problem: The sharp/reduced-resolution detection loop recomputes `layer.localTime(timeMs)` for every effect. `localTime()` calls `steppedMs()` and `stepRate()`, which evaluates the layer's `steps` animation each time; a layer with twenty effects evaluates the same stepped time twenty times per frame.  
   - Fix: Compute `const float lt = layer.localTime(timeMs);` once before the loop and reuse it for all `Value` calls in that block.  
   - Impact: **Low** · Effort: **S**

7. **Stop doing a `std::map` string lookup for every effect in every chain pass**  
   - Evidence: `shared/cpp/effects.cpp:1292-1295`, `shared/cpp/effects.cpp:1597`, `shared/cpp/effects.cpp:2040`, `shared/cpp/effects.cpp:2098`  
   - Problem: `find(e.id)` performs an ordered-map lookup with string comparison for every effect, and `chain()` is called several times per layer per frame (normal chain, prefix chains, diffusion steps, 3D decomposition). The same definition is looked up repeatedly for the same effect.  
   - Fix: Resolve the `Definition*` once per `LayerEffect` when the layer/effect list is built (or build a per-layer `std::vector<const Definition*>` at the start of `draw()`), and pass that resolved pointer into `chain()`. If the map must remain, use `std::unordered_map` with a reserved bucket count.  
   - Impact: **High** · Effort: **M**

8. **Cache built-in and wrapping classifications in `LayerEffect`**  
   - Evidence: `shared/cpp/effects.cpp:50-59`, `shared/cpp/effects.cpp:1347-1352`, `shared/cpp/effects.cpp:1596`, `shared/cpp/effects.cpp:1917`, `shared/cpp/effects.cpp:2038-2041`  
   - Problem: `BuiltIn()`, `TilesLayer()`, and `WrapsLayer()` compare the effect ID against long string chains, and these predicates are called repeatedly for every effect in `active()`, `reaches()`, `wraps()`, `chain()`, and `draw()`.  
   - Fix: Add bit flags (`builtin`, `tiles`, `wraps`, `pieces3d`, `diffuseCandidate`) to `LayerEffect` and set them once when effects are parsed. Replace the string predicates in hot paths with flag tests.  
   - Impact: **Medium** · Effort: **M**

9. **Build cropped bounds once per chain instead of calling `CroppedBox` for every effect**  
   - Evidence: `shared/cpp/effects.cpp:1556-1560`, `shared/cpp/shapes.cpp:864-876`  
   - Problem: The `own()` lambda calls `CroppedBox(layer, t, at)` whenever the effect index changes. `CroppedBox` rebuilds `ShapePath(layer, t)` and then loops over all crops before `at`; for a parametric shape or text layer with N effects this constructs the path N times and re-applies crops O(N²) times per chain.  
   - Fix: At the top of `chain()`, compute the base shape bounds once and build a small `std::vector<SkRect>` of cumulative crop rectangles in one forward pass. `own()` then returns `cropBounds[at]` with no path construction or crop rescan.  
   - Impact: **High** · Effort: **S**

10. **Precompute the pointwise suffix instead of rescanning it for every wrap**  
    - Evidence: `shared/cpp/effects.cpp:1568-1577`, `shared/cpp/effects.cpp:1587`  
    - Problem: `pointwiseAfter(k + 1)` scans every remaining effect and performs `find()`/`Definition` checks each time. It is called from `kept()` for each effect after a wrapping effect, making suffix analysis O(N²) per chain.  
    - Fix: Build `std::vector<uint8_t> pointwiseSuffix(end + 1)` in a single reverse pass before the effect loop. `kept()` then reads `pointwiseSuffix[k + 1]` in O(1); recompute only when the effect list changes.  
    - Impact: **Medium** · Effort: **S**

11. **Cache the per-effect filter windows (`Budgeted`/`wrapReach`) during the forward pass**  
    - Evidence: `shared/cpp/effects.cpp:1550-1554`, `shared/cpp/effects.cpp:1579-1592`  
    - Problem: `kept()` recomputes `Budgeted(...)` with fresh matrix scale and rect arithmetic for each effect after the last wrap, and `wrapReach` itself is recomputed from four scene/area values for every chain call. The same window is recalculated for multiple effects and for each chain invocation.  
    - Fix: Precompute the base `around`, `wide`, and `bounds` rectangles once per `chain()` call, then compute the window for each `k` in one forward pass and store it in a small vector indexed by effect. Pass `wrapReach`/`reach` in from the caller rather than recomputing them.  
    - Impact: **Medium** · Effort: **S**

12. **Do not expand prefix-chain bounds by a full scene dimension**  
    - Evidence: `shared/cpp/effects.cpp:1546-1548`  
    - Problem: When `before >= 0`, `bounds` is `copied.makeOutset(reach, reach)`, where `reach` is `max(scene.width, scene.height, seen...)`. That expands the filter surface by roughly one full frame on each side, quadrupling the area or worse. This path is used for 3D decomposition prefixes, diffusion steps, and lift prepasses, so these intermediate surfaces become much larger than the content.  
    - Fix: Use the accumulated actual bounds of the current filter chain (`f->computeFastBounds(copied)`) or the sum of per-effect reaches, and cap the result to `seen` expanded by that real reach. Reserve the scene-sized outset only for effects that genuinely need a full-frame backdrop.  
    - Impact: **High** · Effort: **M**

13. **Use per-definition sample reach instead of scene-sized `reach` for runtime shaders**  
    - Evidence: `shared/cpp/effects.cpp:1852-1854`, `shared/cpp/effects.cpp:1546`  
    - Problem: Every non-pointwise effect is wrapped in `SkImageFilters::RuntimeShader(..., radius, ...)` with `radius` equal to `reach` (max scene dimension) or `wrapReach`. Skia expands the filter's input bounds by that radius, so each effect allocates an intermediate surface roughly the size of the whole frame even when its shader samples only a few pixels away.  
    - Fix: Store a conservative per-definition sample radius when loading the SkSL (or annotate it in the effect XML) and use that value in the runtime-shader call. Only backdrop/tile effects should receive a scene-scale radius, and pointwise effects should remain at zero.  
    - Impact: **High** · Effort: **M**

14. **Elide redundant `Crop` nodes around pointwise runtime shaders**  
    - Evidence: `shared/cpp/effects.cpp:1864`, `shared/cpp/effects.cpp:1708`, `shared/cpp/effects.cpp:1527`  
    - Problem: After every effect, `chain()` appends `SkImageFilters::Crop(kept(k), f)`, and `staged()` also crops every pass to `bounds`. For a pointwise shader with radius 0, the output bounds are exactly the input bounds; the extra crop node still propagates bounds, can force an intermediate surface, and prevents later nodes from being merged.  
    - Fix: Skip the crop when `d->pointwise` and the current filter's fast bounds already lie inside `kept(k)`. Keep crops only at effect boundaries where the output can genuinely exceed the layer window, and avoid the inner `staged()` crop when its pass output is already bounded.  
    - Impact: **Medium** · Effort: **S**

15. **Branch to `staged()` before doing palette, matrix, glyph, and builder setup**  
    - Evidence: `shared/cpp/effects.cpp:1622-1642`, `shared/cpp/effects.cpp:1706-1711`  
    - Problem: The code constructs an `SkRuntimeShaderBuilder`, resolves and uploads the palette, builds the threshold matrix, computes glyph zoom, may build a glyph atlas, and creates the beat closure before checking whether the effect has passes/images/repeat/when. For those effects the branch at 1706 discards the builder and all that work, then `staged()` builds its own builders.  
    - Fix: Move the `if (!d->passes.empty() || !d->images.empty() || !d->repeat.empty() || !d->when.empty())` test before the builder and child setup at line 1622. Only the `staged()` path should run when it is selected; the direct-shader path should do its setup afterward.  
    - Impact: **High** · Effort: **S**

16. **Group consecutive same-downsample passes into one scale pair**  
    - Evidence: `shared/cpp/effects.cpp:1499-1520`, `shared/cpp/effects.cpp:1527`  
    - Problem: Every pass with `downsample > 1` gets its own `MatrixTransform` downscale before the runtime shader and its own upscale afterward. A multi-pass effect at the same downsample factor therefore performs multiple down/up resamples, and each pass is additionally wrapped in a crop.  
    - Fix: In `staged()`, partition the pass list into runs with the same `downsample`, wrap each run in one downscale/upscale pair, and run all shaders in the run at the low resolution. Apply one crop per run instead of one per pass.  
    - Impact: **Medium** · Effort: **M**

17. **Reduce the `BoxPass` tap count or use a separable blur for large reaches**  
    - Evidence: `shared/cpp/effects.cpp:719-727`, `shared/cpp/effects.cpp:831`  
    - Problem: `BoxPass` loops up to 129 iterations and performs two `image.eval` calls per iteration, so a single pass is up to 258 texture samples per output pixel. The shader is used in chains (box blur and feather), multiplying this cost by the number of passes.  
    - Fix: For reaches above a small threshold, use `SkImageFilters::Blur` (which has an optimized separable implementation) or a precomputed weighted kernel. For small reaches, use bilinear pair sampling so two taps are fetched with one `eval`. Keep the current shader only for the small-reach, exact-box case.  
    - Impact: **High** · Effort: **M**

18. **Cap the number of box-blur iterations**  
    - Evidence: `shared/cpp/effects.cpp:816-833`  
    - Problem: `absent.blur` with the box style accepts `iterations` up to 20 and creates two `BoxPass` nodes per iteration, producing up to 40 runtime-shader passes per effect per frame. Each pass is itself a 258-sample shader, so a single blurred layer can cost tens of thousands of samples per pixel.  
    - Fix: Clamp the visual pass count to a small number (for example 4) and compensate with a larger per-pass reach derived from the variance equation already used for shape 2. Alternatively, map the whole style to one `SkImageFilters::Blur` with the equivalent sigma.  
    - Impact: **High** · Effort: **M**

19. **Bound `TapPass` sample counts and avoid the 1024-iteration loop**  
    - Evidence: `shared/cpp/effects.cpp:750-755`, `shared/cpp/effects.cpp:819-822`  
    - Problem: `TapPass` has a constant loop bound of 1024 and breaks only when `k >= count`; the motion-blur path can set `count` to `2 * n` with `n` up to 500, producing up to 1000 taps per pixel. Runtime-shader loops with dynamic breaks are also poorly unrolled on many GPUs.  
    - Fix: Clamp the tap count based on output resolution and blur length, and use a lower-resolution blur or `SkImageFilters::Blur` for long streaks. If taps remain, compile a small set of fixed-count variants (for example 8/16/32) and select the nearest variant rather than a 1024-bound loop.  
    - Impact: **High** · Effort: **M**

20. **Make the distance-field loops respect their `n` uniform**  
    - Evidence: `shared/cpp/effects.cpp:415`, `shared/cpp/effects.cpp:428`, `shared/cpp/effects.cpp:576-589`  
    - Problem: `DistanceTo()` sets the `n` uniform to the number of cells, but both shaders still loop from -24 to 24. When a small radius produces only 4-8 cells, the shader performs 49 taps per pixel per direction instead of 9-17, wasting most of the work.  
    - Fix: Keep a constant upper bound for SkSL but break when `abs(float(i)) > n` (rows), and in the columns pass break when `dy > n`. This preserves shader compatibility while reducing taps for small glow/outline radii.  
    - Impact: **High** · Effort: **S**

21. **Evaluate the glow distance field at reduced resolution**  
    - Evidence: `shared/cpp/effects.cpp:573-590`, `shared/cpp/effects.cpp:661`  
    - Problem: `DistanceTo()` runs the 49-tap row and column passes at full input resolution, then the glow mix samples the resulting field. Glow and outline distance fields are low-frequency, so full-resolution scanning is unnecessary and dominates the cost of every glow/outline.  
    - Fix: Wrap the distance-field input in a `MatrixTransform` downscale (for example 0.5x or 0.25x), increase the cell size and `reach`/`shift` mapping accordingly, and upscale the field before `GlowFilter`/`OutlineFilter` use it. This reduces the distance passes by 4x-16x with little visible difference after the glow blur.  
    - Impact: **High** · Effort: **M**

22. **Add early exits to the distance-field scan shaders**  
    - Evidence: `shared/cpp/effects.cpp:415-418`, `shared/cpp/effects.cpp:428-435`  
    - Problem: Both shaders continue scanning all 49 taps even after finding a zero-distance sample or after the current best distance is smaller than the remaining vertical offset. For opaque interiors and thin outlines, most of the scan is provably unable to improve the result.  
    - Fix: In the rows pass, `if (best <= 0.0) break;`. In the columns pass, after updating `best`, `if (best <= dy) break;` because subsequent `dy` values only increase. This is a small shader edit with a large reduction on solid regions.  
    - Impact: **Medium** · Effort: **S**

23. **Compute the inside/outside outline field once for banded outlines**  
    - Evidence: `shared/cpp/effects.cpp:636-650`  
    - Problem: For `style == 2`, `OutlineFilter` calls `DistanceTo()` twice: once on the original input and once on a color-matrix-inverted input. Each `DistanceTo()` builds its own dilate/transform/runtime-shader chain, so banded outlines pay roughly double the distance-field cost plus an extra color filter.  
    - Fix: Build one signed distance field and derive both inside and outside thresholds from it using different shifts and a flip of the alpha interpretation. Pass the single field as both `outside` and `inside` (or as one child) and compute the band in the mix shader.  
    - Impact: **Medium** · Effort: **M**

24. **Replace the 48x48-per-pixel `ExtentFilter` scan with a reduction**  
    - Evidence: `shared/cpp/effects.cpp:326-329`, `shared/cpp/effects.cpp:348`, `shared/cpp/effects.cpp:1847-1850`  
    - Problem: `ExtentFilter` evaluates `image.eval()` 48x48 = 2304 times for every output pixel, and its output is cropped to only 32x4 pixels. That is about 295k texture evaluations per use, all to compute a global min/max that is constant across the output.  
    - Fix: Implement the extent as a two-stage reduction: a small shader that reduces the input to a 16x16 or 8x8 grid, then a 1x1 pass (or a CPU readback once per frame) that computes the min/max. Alternatively cache the result per effect/time bucket and reuse it across the 32x4 crop.  
    - Impact: **Medium** · Effort: **M**

25. **Reduce and cache the `PuppetReach` probe grid**  
    - Evidence: `shared/cpp/effects.cpp:183-195`  
    - Problem: `PuppetReach` allocates two `std::vector<SkPoint>` of 625 elements and maps every point through `toLocal`, `warp::Source`, and `fromLocal` for each puppet filter per frame. Most of that resolution is unnecessary for a conservative reach estimate, and the result is recomputed even when the pins are unchanged.  
    - Fix: Use a 9x9 or 13x13 grid with stack arrays, and refine only if the measured spread is near the fallback. Cache the reach keyed by a hash of the pin positions, falloff, and matrix so a static puppet does not rescan every frame.  
    - Impact: **Medium** · Effort: **M**

26. **Evaluate `grabs()` against the current frame, not every keyframe**  
    - Evidence: `shared/cpp/effects.cpp:1328-1336`, `shared/cpp/effects.cpp:1338-1345`, `shared/cpp/engine.cpp:1732-1733`  
    - Problem: `mayDiffuse()` returns true if any keyframe of the `pattern` animation is at or above the diffusion threshold, regardless of the current time. A single diffusion keyframe therefore makes `grabs()` return true forever, causing the engine to allocate a full-frame offscreen surface and take the slow grab path on every subsequent frame.  
    - Fix: Pass `timeMs` into `grabs()` and check `method(e, d, layer.localTime(timeMs)) >= kDiffuse` at the current time, or cache a time-bucketed result. Keep the keyframe scan only as an invalidation hint, not as a permanent true.  
    - Impact: **High** · Effort: **M**

27. **Cache palette and threshold shaders instead of calling `makeShader()` every frame**  
    - Evidence: `shared/cpp/effects.cpp:1627-1630`, `shared/cpp/effects.cpp:900-903`, `shared/cpp/effects.cpp:1095-1125`  
    - Problem: Every frame, each palette effect calls `lut->makeShader(...)` and each thresholded effect calls `tile->makeShader(...)`, creating new `SkShader` objects even though the underlying LUT/matrix images are immutable. `MatrixFor()` also returns a fresh shared pointer through a locked map on each call.  
    - Fix: Cache `sk_sp<SkShader>` inside `Palette` and in a static per-method array for `MatrixFor`; rebuild only when the image/unique ID changes (for example after GPU context loss). Reuse the same shader object for every layer that uses the same palette or threshold matrix.  
    - Impact: **High** · Effort: **S**

28. **Remove the global lock and O(n²) spread computation from `PaletteFor`**  
    - Evidence: `shared/cpp/effects.cpp:951-980`, `shared/cpp/effects.cpp:1301-1317`, `shared/cpp/effects.cpp:1623`  
    - Problem: `palette()` calls `PaletteFor()` for every palette effect every frame. `PaletteFor` takes a static mutex even on cache hits, and `MakePalette` computes the minimum channel gap for every pair of colors, which is O(n²) and rebuilds a `Palette` whenever the resolved color vector changes.  
    - Fix: Make the read path lock-free for stable entries (thread-local cache or an atomic shared pointer), key the cache by the property text/color vector, and compute the spread from sorted per-channel values in O(n log n) instead of the pairwise loop.  
    - Impact: **Medium** · Effort: **M**

29. **Build the 32³ palette LUT off the render thread**  
    - Evidence: `shared/cpp/effects.cpp:913-929`  
    - Problem: The first diffusion for a palette executes `Palette::build()` inside `call_once`, filling 32x32x32 = 32768 table entries and running `Closest()` over up to 512 colors for each entry, plus allocating a 256x128 LUT image. This happens synchronously in the middle of a frame and can cause a visible hitch.  
    - Fix: Precompute the table when the effect/palette is loaded, or dispatch the build to a worker and have the render path fall back to the direct `Closest()` path until the table is ready. A 16³ table with a nearest-color refinement is also sufficient for most palettes and cuts initialization by 8x.  
    - Impact: **Medium** · Effort: **M**

30. **Cache glyph atlases per effect and avoid the global lookup lock**  
    - Evidence: `shared/cpp/effects.cpp:992-998`, `shared/cpp/effects.cpp:1037-1066`, `shared/cpp/effects.cpp:1638`  
    - Problem: `AtlasFor()` locks a global mutex on every glyph-effect evaluation, releases it, and on a miss rasterizes every glyph into A8 surfaces, computes coverage, sorts, and builds an N32 sheet. A miss during playback stalls the render thread, and the cache is cleared wholesale at 48 entries.  
    - Fix: Cache the atlas on the effect/layer state keyed by the resolved character string and quantized cell size, use a shared-future or prewarm at load, and replace the global mutex with a read-mostly cache. Invalidate only the affected entries instead of clearing the whole map.  
    - Impact: **Medium** · Effort: **M**

31. **Store the `oriented` shader flag in `Definition`**  
    - Evidence: `shared/cpp/effects.cpp:1281-1282`, `shared/cpp/effects.cpp:2040`  
    - Problem: `load()` already computes whether a shader has an `orient` uniform (`oriented`) and reports it globally, but does not store it in `Definition`. `draw()` then calls `d->shader->findUniform("orient")` for every effect every frame in the `capture` predicate.  
    - Fix: Add a `bool oriented` field to `Definition`, set it next to the other load-time flags, and use `d->oriented` in the capture check. The same treatment can be applied to other load-time child/uniform queries that are currently re-run per frame.  
    - Impact: **Medium** · Effort: **S**

32. **Fuse the diffusion loop into one render/readback instead of re-rendering prefixes**  
    - Evidence: `shared/cpp/effects.cpp:2109-2159`, `shared/cpp/effects.cpp:2128`, `shared/cpp/engine.cpp:1621-1629`, `shared/cpp/engine.cpp:1671`  
    - Problem: For each diffusing effect, the loop calls `chained(..., k, done + 1)` to rebuild the entire prefix filter chain, renders it through `grab()`, and performs a synchronous GPU readback (`SyncToCpu::kYes`). With multiple diffusion effects this re-renders the same prefix repeatedly and stalls the GPU per step.  
    - Fix: Build the prefix chain incrementally once and capture only the newly changed range, or fuse the diffusion steps into a single shader that quantizes in place. If CPU diffusion remains, issue all grabs before a single submit/readback and use asynchronous readback rather than `SyncToCpu::kYes` per step.  
    - Impact: **High** · Effort: **L**

33. **Replace the CPU raster fallback for 3D effects with a GPU snapshot**  
    - Evidence: `shared/cpp/effects.cpp:1988-2002`, `shared/cpp/effects.cpp:2020`, `shared/cpp/effects.cpp:859-861`  
    - Problem: When `grab` is unavailable (for example while already inside another grab), the 3D path creates a `SkSurfaces::Raster` surface, renders into it, calls `readPixels` into a vector, and then `Rgba()` copies that vector again into an `SkImage`. That is a full CPU render plus two copies per 3D effect per frame.  
    - Fix: Make the fallback render into a GPU-backed `SkSurface` and use `makeImageSnapshot()`/`SkSurfaces::AsImage()`; pass the resulting image directly to `pieces3d::Draw`. If CPU pixels are truly required, wrap the existing buffer with `SkImages::RasterFromPixmap` or `Owned(std::move(pixels), ...)` to avoid the second copy.  
    - Impact: **High** · Effort: **M**

34. **Render the shaped layer once for both the punch hole and the final composite**  
    - Evidence: `shared/cpp/effects.cpp:2060-2073`, `shared/cpp/effects.cpp:2163`, `shared/cpp/effects.cpp:2274`  
    - Problem: `hole()` calls `shaped()`, which re-runs `source` (or draws `early` through a saveLayer) to punch transparency; the following fill path draws the same shaped content again, and `adjust()` can invoke `shaped()` a third time for masks. A masked/spilled layer can therefore rasterize its source two or three times per frame.  
    - Fix: Record the shaped result once into an `SkPicture` or `SkImage` at the start of the lift path, then reuse that picture for the `kDstOut` hole, the `saveLayerAlphaf` adjustment, and the final composite. Invalidate the cached result only when the layer time/step or effect parameters change.  
    - Impact: **High** · Effort: **L**

35. **Replace the wholesale `fHeld` clear and forced snapshots with an LRU cache**  
    - Evidence: `shared/cpp/effects.cpp:1391-1408`, `shared/cpp/effects.cpp:1401`, `shared/cpp/effects.cpp:1404`  
    - Problem: `held()` stores stepped-layer snapshots in a global map and calls `fHeld.clear()` as soon as the map exceeds 16 entries, so one extra stepped layer invalidates every cached snapshot. It also takes a global mutex per layer and calls `snapSpecial(*taken, true)`, forcing a fresh copy on every stepped frame.  
    - Fix: Use an LRU cache of 64+ entries keyed by `(layer.id, device size, step)`, evict only the oldest entry, and invalidate a single layer when its picture changes. Pass `forceCopy = false` when the device contents are already stable, and use a per-thread cache because drawing is single-threaded.  
    - Impact: **Medium** · Effort: **S**
