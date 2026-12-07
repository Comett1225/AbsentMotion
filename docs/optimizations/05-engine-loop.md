# Native engine frame loop and scene evaluation — optimization audit

1. **Cache the `LayerEffects` dispatch table instead of rebuilding it on every paint**
    - **Evidence:** `shared/cpp/engine.cpp:292-313` constructs a `LayerEffects` with twelve `std::function` lambdas; `renderScene` (`engine.cpp:1314`), `renderFrame` (`1328`), `renderBuffer` (`1390`), `still` (`1538`) and `previewStill` (`1548`) each call `layerEffects()` per frame.
    - **Problem:** Every frame rebuilds twelve `std::function` objects and then dispatches every layer/effect callback through type-erased indirect calls. The table also performs the `fDraws` increment and the `fUploads` sweep (`engine.cpp:302`) as a side effect, so the cost is paid even when uploads are not used.
    - **Fix:** Build the table once as an `EngineImpl` member (or replace it with a small vtable/interface pointer). Increment `fDraws` and sweep `fUploads` explicitly once at the start of each render, not inside the table factory.
    - **Impact:** medium · **Effort:** M

2. **Stop copying media URI strings for every picture/mask lookup**
    - **Evidence:** `shared/cpp/engine.cpp:264-274` (`masks()`), `engine.cpp:990-994` (`picture()`) and the cache declarations `engine.cpp:362-363` use `std::map<std::pair<std::string, int64_t>, sk_sp<SkImage>>`; lookups are `fPictures.find({uri, layerId})` and a second `find({uri, 0})`.
    - **Problem:** Each lookup constructs a temporary `std::pair<std::string, int64_t>`, copying the URI, then performs an O(log n) tree walk with string comparisons. `picture()` is called for every media layer on every draw (for example `scene.cpp:896`), and `masks()` is used by hit-testing.
    - **Fix:** Resolve each layer's image once per scene generation and cache the `sk_sp<SkImage>` in the layer or in an engine-side `unordered_map` keyed by a stable numeric media/layer ID. Invalidate that cache in `setPicture()`. Heterogeneous lookup alone cannot avoid the key copy for a `pair<string, int64_t>`.
    - **Impact:** high · **Effort:** M

3. **Recycle the acquired Vulkan semaphore on the Ganesh present path**
    - **Evidence:** `shared/cpp/engine.cpp:1708-1715` reuses `fSpareSemaphores` only when `fBackend == Backend::kGraphite`; the Ganesh path therefore calls `vkCreateSemaphore` every frame. `engine.cpp:1783-1797` consumes that semaphore via `GrBackendSemaphore` and never destroys or returns it. The destructor only drains `fFailedSemaphores`/`fSpareSemaphores` (`engine.cpp:647-648`).
    - **Problem:** One Vulkan semaphore leaks per rendered frame on the Ganesh backend. At 60 fps this is 216,000 leaked handles per hour and eventually stalls or fails semaphore creation.
    - **Fix:** Recycle acquire semaphores per target using a ring sized to the swapchain image count (as is already done for `renderDone`), or return the semaphore from a Ganesh flush completion callback. Destroy the ring in `detach()`.
    - **Impact:** high · **Effort:** S

4. **Keep the GL window surface and EGL context current across frames**
    - **Evidence:** `shared/cpp/engine.cpp:1819-1849`: `eglMakeCurrent` on the window (`1820`), `eglQuerySurface` for width/height (`1825-1826`), `fGanesh->resetContext(...)` (`1827`), a new `SkSurface` wrapped from a freshly built `GrBackendRenderTarget` (`1831-1834`), then `eglMakeCurrent` back to the pbuffer (`1849`).
    - **Problem:** The GL backend pays two context switches, two surface queries, a Gr context reset, and a render-target wrap every frame. `resetContext` discards cached GL state, forcing Skia to rebind everything; the pbuffer switch is only needed for teardown.
    - **Fix:** Cache the window dimensions and the wrapped `SkSurface` per `EGLSurface` in `Target`, recreating only when the size changes. Leave the window context current between frames and switch to the pbuffer only in `detach()`/destruction. Call `resetContext` only after an actual context change.
    - **Impact:** high · **Effort:** M

5. **Reuse the full-size offscreen layer surface instead of allocating one per encoder frame**
    - **Evidence:** `shared/cpp/engine.cpp:1732-1741`: when `target->encoder || grabbing || fAccurateBlur`, every frame creates `SkSurfaces::RenderTarget(fRecorder.get(), surface->imageInfo())`, paints into it, then copies the whole image to the swapchain with `drawImage`.
    - **Problem:** The encoder path allocates a full-resolution GPU render target every frame, paints the scene, and then performs an additional full-screen blit. This adds allocation, extra bandwidth, and an extra render pass to every encoded frame.
    - **Fix:** Store a reusable `sk_sp<SkSurface>` on `Target`, keyed by `imageInfo()`; recreate only on size/format change. When no effect actually needs a grab and accurate blur is off, paint directly into the swapchain surface and skip the layer entirely.
    - **Impact:** high · **Effort:** M

6. **Remove the duplicate full-screen background fill**
    - **Evidence:** `shared/cpp/engine.cpp:1326` (`renderFrame`) and `engine.cpp:1388` (`renderBuffer`) call `canvas->clear(background)` before drawing; `DrawScene` then performs `canvas->drawColor(scene.bgColor)` at `shared/cpp/scene.cpp:948-949`.
    - **Problem:** Every frame fills the entire render target twice. The second fill also ignores the `background` argument passed into `renderFrame`/`renderBuffer`, so the first fill is not only redundant but semantically misleading.
    - **Fix:** Let `DrawScene` own the background fill and pass the desired color through it, or remove the `drawColor` call when the caller has already cleared. Keep one clear for swapchain initialization if required by the platform.
    - **Impact:** medium · **Effort:** S

7. **Compile out per-frame Android logging and the O(cache) memory scan**
    - **Evidence:** `shared/cpp/engine.cpp:1091-1092` logs every imported video frame; `1158-1162` logs every flow estimate; `1209-1210` logs every interpolation; `1305-1307` logs every mosh step. The flow/mosh logs also call `heldMegabytes()` (`engine.cpp:1134-1145`), which walks every cached video frame, flow, picture and mosh mark.
    - **Problem:** `__android_log_print` can block on logd and is far too expensive for a 60 Hz render/import path. `heldMegabytes()` is O(total cached images) and is invoked on every one of those log calls, adding cache-line traffic even when logcat is disabled.
    - **Fix:** Put these logs behind a compile-time `AM_FRAME_TRACE` flag (off by default), or rate-limit them to once per second. Maintain incremental byte counters for held media instead of recomputing them from the maps.
    - **Impact:** high · **Effort:** S

8. **Remove the malloc/free probe from `readSurface`**
    - **Evidence:** `shared/cpp/engine.cpp:1634-1639` computes `bytes`, does `void* probe = std::malloc(bytes)`, immediately frees it, and then calls `rgba->resize(bytes)`.
    - **Problem:** Every still/screenshot readback allocates the full output size twice in succession. For a 4K RGBA readback this probes 33 MB with `malloc`/`free`, then allocates 33 MB again in the vector, increasing peak memory and allocator pressure for no benefit.
    - **Fix:** Resize the destination directly and handle `std::bad_alloc`, or reserve the vector once and reuse it across readbacks. If an allocation check is desired, use `rgba->reserve(bytes)` and check `capacity()`.
    - **Impact:** medium · **Effort:** S

9. **Defer video crop/YUV conversion instead of synchronously copying every decoded frame**
    - **Evidence:** `shared/cpp/engine.cpp:996-1054` (`copyFrame`): when the imported buffer is raw YUV (the common decoder output) or needs crop/downscale, it creates a render target (`1015`), draws through a color matrix, then for Graphite does `insertRecording` plus `submit(SyncToCpu::kYes)` (`1042-1043`); the Ganesh path does `flushAndSubmit(..., GrSyncCpu::kYes)` (`1052`). `setVideoFrame` calls this for every decoded frame (`engine.cpp:1089`).
    - **Problem:** Each video frame forces a full-resolution GPU render pass and a CPU/GPU synchronization before the frame is even cached. Decode and upload are serialized with rendering, which is a direct frame-pacing cost for video layers.
    - **Fix:** Keep the imported `SkImage` and apply the YUV color matrix/crop lazily where it is drawn, using a cached `SkShader`/local matrix. If a converted copy is truly required, batch conversions on a worker or cache by buffer ID, and use sampling for `maxSide` downscales rather than an eager render target.
    - **Impact:** high · **Effort:** L

10. **Invalidate per-scene media caches when the scene is replaced**
    - **Evidence:** `shared/cpp/engine.cpp:205-212` only calls `ParseScene` on `setScene`; `fPictures`, `fMasks`, `fVideoFrames` and `fMosh` are declared at `engine.cpp:362-371` and are not cleared there. `trim()` (`engine.cpp:1450-1465`) clears trails/effects/uploads/flows/imports but leaves pictures, video frames and mosh state intact.
    - **Problem:** Loading or editing scenes repeatedly leaves every previously imported picture, video frame and mosh mark resident for the lifetime of the engine. Memory grows with editing history, and stale GPU textures stay alive long after their layers are gone.
    - **Fix:** Clear the media caches in `setScene` (and optionally in `trim()`), or key them by a scene generation counter and evict old generations. Add a byte budget/LRU for `fPictures` and `fVideoFrames` rather than relying on explicit per-key deletion.
    - **Impact:** medium · **Effort:** M

11. **Batch encoder layer-break flushes instead of submitting one recording per layer**
    - **Evidence:** `shared/cpp/engine.cpp:1391-1394` installs a `SetLayerBreak` callback for `renderBuffer`; every layer boundary calls `flushPartial` (`engine.cpp:1428-1441`), which snaps a Graphite recording and calls `insertRecording`/`submit`, with a synchronous submit every fourth call.
    - **Problem:** On Graphite, a 200-layer encoder scene produces roughly 200 recordings and submissions per frame. Each submission has driver overhead and fragments the command stream; the periodic `SyncToCpu::kYes` also stalls the render thread.
    - **Fix:** Flush on an accumulated command/byte budget or elapsed-time threshold (for example every 4–8 MB or 1–2 ms), not on every layer. Coalesce consecutive layers into one recording and perform the sync only at frame end or when the budget is exceeded.
    - **Impact:** medium · **Effort:** M

12. **Bound dead-texture deletion work per frame**
    - **Evidence:** `shared/cpp/engine.cpp:668-675` (`deleteDeadTextures`) loops over the entire `fDeadTextures` vector and calls `deleteBackendTexture` plus `AHardwareBuffer_release` for each entry. `frame()` calls it at the start of every Graphite frame (`engine.cpp:1704`); imports append to the vector on eviction (`931`, `947`, `984`).
    - **Problem:** After a burst of video-frame imports, one frame can reap hundreds of textures synchronously. The loop has no budget and directly drives frame-time spikes; it also mixes cleanup work into the render thread.
    - **Fix:** Reap at most N textures per frame (for example 4–8), track a pending count, and drain the remainder on idle/`trim()`. Batch backend deletions through one recorder where possible, and release hardware buffers after the GPU is known to be done.
    - **Impact:** medium · **Effort:** S

13. **Avoid copying the full position and normal arrays for every skinned model draw**
    - **Evidence:** `shared/cpp/model.cpp:291-302` (`Posed`) returns a `Shape` containing `std::vector<float> posed, turned`; when the model is skinned it assigns `shape.posed = m.positions` and `shape.turned = m.normals` (`model.cpp:301-302`), copying both full vertex arrays.
    - **Problem:** Every skinned model draw copies 24 bytes per vertex before blending. For a 50k-vertex model this is 1.2 MB of allocation and memcpy per frame, even though most vertices may be influenced by few joints or left unweighted.
    - **Fix:** Reuse thread-local or per-model scratch buffers and copy only the vertices that are actually weighted. Precompute a compact list of weighted vertex indices at `SetModelParts` time so unweighted vertices can keep pointing at the original arrays.
    - **Impact:** high · **Effort:** M

14. **Short-circuit bone evaluation when no bone is animated**
    - **Evidence:** `shared/cpp/model.cpp:246-252` (`BoneWorlds`) falls back to `ExactBoneWorlds` when there is no `liveBones`; `ExactBoneWorlds` allocates `turn` and `worlds` vectors and computes the full hierarchy (`model.cpp:96-113`). `Posed` then discards the result when `moved` is false (`model.cpp:291-297`).
    - **Problem:** Static skinned models pay for a full bone-hierarchy evaluation and two heap allocations every frame, then throw the result away because no bone property changed. The result is identical on every frame.
    - **Fix:** Compute and cache a `boneAnimated` flag (any bone property with keys/value, or `liveBones` enabled) at parse/first draw. Return an empty shape before allocating `turn`/`worlds` when the flag is false, so `Posed` keeps the original arrays.
    - **Impact:** medium · **Effort:** S

15. **Blend skin matrices as 3×4 affine transforms instead of 4×4 with zero initialization**
    - **Evidence:** `shared/cpp/model.cpp:304-320`: each vertex zero-initializes `float k[16]`, accumulates up to four 16-element joint matrices, and then uses only the 3×3 rotation/scale plus translation columns.
    - **Problem:** The fourth row/column is accumulated but never used for the affine transform, and zeroing 64 bytes per vertex adds memory traffic. This is 25% wasted arithmetic in the hottest vertex loop of skinned models.
    - **Fix:** Precompute each joint as a 12-float 3×4 matrix, accumulate only those twelve values, and read the three rows directly. The normal transform can use the same 3×3 block. Skip the loop entirely for vertices with no positive weights.
    - **Impact:** medium · **Effort:** S

16. **Transform and light each vertex once, not once per triangle corner**
    - **Evidence:** `shared/cpp/model.cpp:466-483`: for every corner of every face, `DrawModel` calls `turn.map(...)`, computes length/dot, optionally calls `worldTurn.map(...)`, `worldPlace.map(...)` and `Illuminate(...)`.
    - **Problem:** Vertices are shared by several faces, so the same normal/position transform and lighting are recomputed roughly three to six times per vertex. Lighting math, including world-space transforms, runs per corner rather than per vertex.
    - **Fix:** Precompute per-vertex front-facing and back-facing colors in one pass before the face loop; for two-sided materials flip the normal sign to derive the back color. Then each face only selects the precomputed color. Cache the light set outside the per-vertex loop as described below.
    - **Impact:** high · **Effort:** M

17. **Reuse scratch buffers for model draw temporaries**
    - **Evidence:** `shared/cpp/model.cpp:417` (`tints`), `424` (`clip(count)`), `428-429` (`faces`), `442` (`images` map), `451` (`sources` map), and `457` (`SkVertices::Builder`) allocate per model draw.
    - **Problem:** A scene with several models allocates and frees multiple vectors/maps per model per frame. `clip` is 16 bytes per vertex and `faces` is 12+ bytes per triangle, so allocator churn and page faults become visible in frame time.
    - **Fix:** Keep per-model or thread-local scratch vectors sized to the model's vertex/face count, cleared with `clear()` rather than destroyed. Replace the small `images`/`sources` maps with a `std::vector` indexed by material slot, or a fixed-capacity small-vector.
    - **Impact:** medium · **Effort:** S

18. **Avoid re-sorting every model's faces on every frame**
    - **Evidence:** `shared/cpp/model.cpp:428-440` rebuilds `faces` and calls `std::sort` with a depth comparator for every draw; `faces.reserve(m.triangles.size() / 3)` shows the full face count is expected.
    - **Problem:** The sort is O(F log F) per model per frame and performs a full depth recomputation even when the model and camera transforms are unchanged. Dense models make this one of the larger CPU costs in the draw path.
    - **Fix:** Cache the sorted face order keyed by the model and a quantized camera/body matrix; re-sort only when the transform changes materially. Alternatively use a bucket/radix sort on quantized depth, which avoids comparison-sort overhead.
    - **Impact:** medium · **Effort:** M

19. **Precompute material images instead of rebuilding URI strings inside the face loop**
    - **Evidence:** `shared/cpp/model.cpp:442-456`: `imageOf` builds `l.mediaUri + "#" + std::to_string(slot)` for each new slot and calls `pictures`; the grouping loop calls `imageOf(faces[end])` again in its condition (`455-456`).
    - **Problem:** Material lookup repeats string concatenation and map lookup for every face-group boundary. The URI suffix is static for a model, and the resulting image is static per draw, yet both are reconstructed each frame.
    - **Fix:** Resolve each material slot to an image once at model load or at the start of `DrawModel`, store the results in a small vector indexed by slot, and group faces by that index before the draw loop. Avoid calling `imageOf` from the loop condition.
    - **Impact:** medium · **Effort:** S

20. **Stop deep-copying a `Layer` in `ModelJoints`**
    - **Evidence:** `shared/cpp/model.cpp:372-380`: `const Layer l = Sighted(layers, layer, width, height, timeMs, depthOrder);` and `Sighted` returns a `Layer` by value (`scene.h:394`). `ModelJoints` then reads only `projected`, placement and time from it.
    - **Problem:** `Layer` contains strings, property/effect vectors, strokes, paths, text and shared children. Copying it for every joint query duplicates all of that storage and can invalidate caches, even though the function needs only a few fields.
    - **Fix:** Change `Sighted` to return a lightweight view (pointer to the original layer plus the computed placement/visibility fields), or add a `SightedView` overload used by `ModelJoints`. Keep the full copy only for call sites that actually mutate the layer.
    - **Impact:** high · **Effort:** M

21. **Cap spring catch-up simulation after seeks**
    - **Evidence:** `shared/cpp/model.cpp:115-118` defines `kSpringHz = 120` and `kMaxSpringSteps = 180 * kSpringHz` (21,600 steps); `model.cpp:269-272` loops from `state.step + 1` to the target tick, advancing every spring bone at every step.
    - **Problem:** A seek or a long frame can require tens of thousands of spring iterations in one call, each performing matrix math for every simulated bone. Scrubbing a live-bone model can stall the render thread for a long time.
    - **Fix:** Cap the number of catch-up steps per call (for example 240) and, when the remaining delta exceeds a threshold, settle the springs directly toward the target with zero velocity instead of simulating the entire gap. Use a fixed maximum time delta per frame for interactive playback.
    - **Impact:** high · **Effort:** M

22. **Reuse the simulated pose instead of recomputing non-spring bone matrices**
    - **Evidence:** `shared/cpp/model.cpp:225-243` (`advance`) computes `worlds[b]` for every bone during simulation. `model.cpp:274-281` then loops over all bones again and recomputes local/world matrices for every bone with `springIndex[b] < 0`.
    - **Problem:** Non-spring bones are transformed twice per frame, once inside `advance` and once after it. On models with many rigid bones and only a few springs, this is a significant duplicate matrix-chain cost.
    - **Fix:** Treat `state.worlds` as the final pose for non-spring bones at the target tick, or make `advance` skip non-spring bones and compute them only once after simulation. If the target time differs from the last simulated tick, update only the affected subtree.
    - **Impact:** medium · **Effort:** S

23. **Compute the scene light set once per frame instead of per model**
    - **Evidence:** `shared/cpp/model.cpp:408` calls `SceneLights(*l.sight.layers, timeMs)` for each model draw; `SceneLights` (`camera.cpp:199-214`) scans all layers and computes a `Placement` for each light.
    - **Problem:** Every model independently rescans the full layer list and re-evaluates light transforms. A scene with several models repeats identical work, and the resulting `LightSet` is frame-global rather than model-specific.
    - **Fix:** Compute `LightSet` once in `DrawScene` (or in the frame context) and pass it through `Sight`/`LayerEffects` to `DrawModel`. Cache it per `timeMs` if multiple draw passes occur in one frame.
    - **Impact:** medium · **Effort:** M

24. **Cache image shaders instead of creating one per material group per frame**
    - **Evidence:** `shared/cpp/model.cpp:486-488`: each face group creates a new `SkPaint` and calls `image->makeShader(SkTileMode::kRepeat, ..., SkSamplingOptions(...))`.
    - **Problem:** `makeShader` allocates a new shader object and sampling state for every material group on every draw. Models with many material slots pay this repeatedly even though the image and sampling mode are unchanged.
    - **Fix:** Create one shader per distinct image/sampling mode before the group loop, or cache `sk_sp<SkShader>` on the resolved material image record. Reuse the same `SkPaint` where the blend/alpha is unchanged.
    - **Impact:** medium · **Effort:** S

25. **Resolve property and effect names once instead of linearly scanning strings per frame**
    - **Evidence:** `shared/cpp/scene.cpp:235-240` (`Layer::prop`), `242-247` (`Layer::effect`), `249-254` (`LayerEffect::prop`), and `261-264` (`Layer::value`); `LayerEffect::value` also routes through `prop` (`scene.cpp:256-259`).
    - **Problem:** Every animated property read walks a vector of `Property` objects comparing `std::string`; every effect lookup walks the effect vector comparing IDs. `DrawModel` alone calls `Layer::value` for `spin`, `size`, `lightAngle`, `ambient` and `intensity` per frame (`model.cpp:333`, `337`, `398`, `410`, `412`), and effect code performs many more lookups per effect per frame.
    - **Fix:** Intern property/effect names at parse time into numeric IDs and store a small `unordered_map<uint32_t, uint16_t>` or a compact index array on each layer/effect. Alternatively resolve the required `Property*` pointers once per layer per frame and reuse them during evaluation.
    - **Impact:** high · **Effort:** M

26. **Replace the linear scene-layer search with an ID index**
    - **Evidence:** `shared/cpp/scene.cpp:266-271` (`Scene::layer`) scans the top-level `layers` vector comparing `int64_t` IDs.
    - **Problem:** Engine queries such as `layerQuad`, `layerMatrix`, `layerBounds`, `modelJoints` and `layerOutline` (`engine.cpp:1470`, `1492`, `1502`, `1513`, `1525`) all perform this linear scan. In large scenes or editor interactions this is repeated unnecessarily.
    - **Fix:** Build an `unordered_map<int64_t, size_t>` (or a sorted index vector) in `FinishScene` and use it from `Scene::layer`. Keep the map in sync if layers are ever added or removed.
    - **Impact:** medium · **Effort:** S

27. **Cache key-order validation and motion runs for `Anim::steady`**
    - **Evidence:** `shared/cpp/scene.cpp:212-233`: every call validates that all key times are ordered (`220-222`), locates the first/last key, and compares every key value with `memcmp` (`229-231`).
    - **Problem:** `steady` is used to decide whether a layer can skip motion-blur/echo work, but it scans the entire key list each time. Animated layers with hundreds of keys pay this on every frame, opposing the optimization it is meant to enable.
    - **Fix:** Validate and sort keys once at parse time, and store a per-key `sameAsPrevious` bit or prefix count in `Anim`. `steady(from, to)` then becomes a binary search plus a range-constant check, while preserving the existing empty-keys fast path.
    - **Impact:** medium · **Effort:** M

28. **Cache linked-value source resolution instead of using `context->ids.find` on every evaluation**
    - **Evidence:** `shared/cpp/scene.cpp:76-111` (`LinkedValue`): each access looks up `context->ids.find(link->layer)` (`89-90`), calls `LinkAnim(source, *link)` (`92`), and then evaluates `source.localTime` and the source animation (`104-111`).
    - **Problem:** Link targets are static after `BindLinks`, but every linked property evaluation performs an unordered-map lookup and re-resolves the source slot. Scenes with many linked transforms/effects repeat this for every property of every frame.
    - **Fix:** During `BindLinks`, resolve each `ValueLink` to a stable source index (and optionally a source `Anim*`) inside `LinkContext`. Store that index in `ValueLink` and use direct vector indexing in `LinkedValue`. Keep the existing cycle/depth guards.
    - **Impact:** high · **Effort:** M

29. **Avoid deep-copying the entire layer list in each `LinkContext`**
    - **Evidence:** `shared/cpp/scene.cpp:483-498` (`BindLinks`): when any link exists, it creates a `LinkContext`, assigns `context->layers = layers` (`495`), and builds an ID map (`496`). `BindLinks` recurses into every group (`486`), so each group with links gets its own full copy.
    - **Problem:** `Layer` is a large object with vectors, strings and paths. Copying the whole sibling vector for every linked group multiplies scene memory and parse time, and the copies are immutable after binding.
    - **Fix:** Make the layer storage shared (or move `next` into `*scene` before `BindLinks`, then bind against the scene-owned vector) so `LinkContext` can hold a stable reference instead of a copy. Build the ID map once per scene rather than per group.
    - **Impact:** medium · **Effort:** M

30. **Reserve layer and child vectors before parsing**
    - **Evidence:** `shared/cpp/scene.cpp:718-719` pushes parsed layers into `scene.layers`; `541-545` pushes into `group->children`; `681-684` pushes effects/properties into per-layer vectors. `ParseScene` knows `root->children.size()` at `754-756` but does not reserve.
    - **Problem:** `Layer` and `Property` are large objects, so repeated `push_back` growth reallocates and moves the whole vector several times per scene parse. For scenes with many layers/effects this adds parse latency and peak memory.
    - **Fix:** Reserve `scene.layers` with `root->children.size()` and each `children` vector with `scene.children.size()` before the parse loop. For per-layer props/effects, count matching children first or reserve a small expected capacity.
    - **Impact:** medium · **Effort:** S

31. **Avoid rebuilding and boolean-combining every contour for keyed outlines**
    - **Evidence:** `shared/cpp/scene.cpp:845-847` (`OutlineAt`) calls `Combine(layer.contours, t, true)` whenever `layer.keyedPoints` is set. `Combine` (`371-391`) rebuilds `KnotsPath` for each contour with knots (`376`) and runs `Op(result, part, ...)` per contour (`383`).
    - **Problem:** Keyed outlines rebuild every knotted contour and run SkPathOps boolean operations every frame, even for contours that are static or for a single contour where no boolean is needed. SkPathOps is allocation-heavy and scales poorly with path complexity.
    - **Fix:** Split static and keyed contours, combine the static set once and cache it, then rebuild only keyed contours. Skip `Op` when there is a single contour or when the contours do not overlap, and preserve fill rules via `SkPath` fill type instead of boolean union.
    - **Impact:** high · **Effort:** L

32. **Evaluate `LayerMatrix` inputs once and cache the matrix per frame**
    - **Evidence:** `shared/cpp/scene.cpp:849-856`: `LayerMatrix` calls `location.get` twice, `rotation.get` once, `skew.get` twice with `tanf`, `scale.get` twice, and `pivot.get` twice — nine animation evaluations and two trig calls per invocation.
    - **Problem:** Placement and drawing code calls `LayerMatrix` for each layer, and the same layer/time may be evaluated more than once per frame. Repeated `Anim::get` calls and `tanf` add up in scenes with many layers.
    - **Fix:** Evaluate the local time once, fetch each animated value once, skip `tanf` when skew is zero, and cache the resulting matrix keyed by layer ID plus frame time/generation. Share the cache with world-matrix evaluation.
    - **Impact:** medium · **Effort:** M

33. **Cache the active camera instead of scanning all layers per query**
    - **Evidence:** `shared/cpp/scene.cpp:775-784` (`ActiveCamera`) walks every layer, tests `kind == "camera"` and `activeAt(timeMs)`, and keeps the last active/lowest camera. Callers include `camera.cpp:173`, `442`, `560` and `preview.cpp:114`, `196`, often multiple times per frame.
    - **Problem:** Every camera/placement query rescans the full top-level layer list. Scenes with many layers repeat the same scan several times per frame, and the result changes only at layer time boundaries.
    - **Fix:** Precompute the camera layer indices in `Scene` during parse and cache the active result per `timeMs` in the frame context. At minimum, store a `cameraCount`/index list so the scan visits only cameras.
    - **Impact:** medium · **Effort:** S

34. **Compute layer local/stepped time once per layer per frame**
    - **Evidence:** `shared/cpp/scene.h:217-228`: `localTime()` calls `steppedMs()`, which calls `stepRate()` and `steps.get(...)`, then applies `HeldMs`/`MiddleMs` and a division. Call sites repeat it: `model.cpp:332-333`, `337`, `356`, `380`, `397`; `scene.cpp:105`, `796`, `801`; and many more in motion/camera/effect code.
    - **Problem:** Frame-local time is recomputed from scratch for every property, every model field and every placement query. `steps.get` and the floating-point floor/divide chain are not free, and they are repeated dozens of times for the same layer and timestamp.
    - **Fix:** Compute a `LayerTime` record (step rate, stepped milliseconds, local time, seconds) once per layer when entering the layer's draw/evaluation, and pass it through the property/placement helpers. If that is too invasive, memoize by `(layer.id, timeMs, steps generation)` in a thread-local cache.
    - **Impact:** high · **Effort:** M

35. **Store keyframe times separately for cache-friendly binary search**
    - **Evidence:** `shared/cpp/scene.h:31-35` defines `Keyframe` as `{ float t; std::vector<float> v; Easing easing; }`, and `scene.h:47-48` stores `std::vector<Keyframe> keys`. `Anim::get` searches it with `std::upper_bound` at `scene.cpp:191-196`.
    - **Problem:** Each keyframe carries a heap-allocated value vector and a large `Easing` payload, so binary-search probes stride through ~80-byte objects and touch unrelated cache lines. The comparator also loads the `Keyframe` object rather than a compact time value.
    - **Fix:** Add a parallel `std::vector<float> keyTimes` (or convert `keys` to a structure-of-arrays layout) and binary-search that array, then index into the value/easing arrays. Build it once at parse after sorting and keep both views in sync.
    - **Impact:** medium · **Effort:** M
