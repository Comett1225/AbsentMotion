# Preview and playback — 35 optimization points

1. **Stop recomposing SceneSurface on every engine frame**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:83-115`
   - **Problem:** `SceneSurface` collects `engine.presented`, `engine.rendered` and `engine.requested` as Compose state. `rendered` and `requested` change on every presented frame, so the wrapper, the `AndroidView` update lambda and the texture-fallback `Canvas` are recomposed at display rate even though only the fallback needs those values.
   - **Fix:** Keep only `presented` as collected state. Move the `rendered`/`requested` observation into `snapshotFlow` inside `LaunchedEffect` (no state read in composition) and let the fallback read the latest view through a non-Compose holder. Expose the fallback only when `presented !== mine`.
   - **Impact:** high · **Effort:** M

2. **Gate and pool the PixelCopy fallback snapshot**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:86-99`
   - **Problem:** `LaunchedEffect(rendered, mine, presented === mine)` restarts on every rendered frame and, 300 ms later, performs a full-surface PixelCopy and allocates a new `ARGB_8888` bitmap for `engine.still`. The previous `Still` bitmap is overwritten without recycling, so every edit pause and playback stop pays a GPU readback plus allocation.
   - **Fix:** Capture only when the fallback is actually needed (`presented !== mine` or the surface is being recreated). Keep one reusable bitmap sized to `surfaceFrame`, recycle the replaced bitmap, and cancel an in-flight PixelCopy when a newer render arrives.
   - **Impact:** medium · **Effort:** M

3. **Keep the SurfaceView buffer stable across preview-quality changes**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:156`; `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:79-81`
   - **Problem:** when `quickerWhileMoving` is enabled, `divisor` switches to `PreviewQuality.Quarter` as soon as playback or a handle gesture starts. `AndroidView.update` then calls `holder.setFixedSize`, reallocating the SurfaceView buffer/swapchain exactly at transport transitions, which produces a visible frame hitch.
   - **Fix:** Keep the SurfaceView at its layout size and implement the quality divisor as an engine-side render scale (or a preallocated smaller offscreen surface). Call `setFixedSize` only when the view's layout size changes.
   - **Impact:** medium · **Effort:** M

4. **Coalesce render posts without redrawing the same view**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:600-606`; `pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:446-449`
   - **Problem:** `renderPosted` is cleared before `renderNow()` runs. While a render is slow or blocked, every `setView` can post another runnable; each later runnable renders the current `view` again even when `pendingView` is empty, so identical frames are drawn repeatedly and queue latency grows.
   - **Fix:** Keep the posted flag set for the duration of the render, then at the end compare the applied serial with the last rendered serial and post exactly once more if it advanced. Apply the same serial check in the desktop `requestRender`.
   - **Impact:** high · **Effort:** S

5. **Bound the preview swapchain acquire and drop stale frames**
   - **Evidence:** `shared/cpp/engine.cpp:780,1717`
   - **Problem:** preview swapchains use `VK_PRESENT_MODE_FIFO_KHR`, and non-encoder targets call `vkAcquireNextImageKHR` with `UINT64_MAX`. If the compositor is behind, the engine thread parks inside the acquire and cannot consume newer scrub/playhead views, so input appears frozen and an old frame is presented when it finally unblocks.
   - **Fix:** Use a bounded timeout for non-encoder targets (one refresh interval, similar to `kEncoderWaitNs`), return and discard the stale request, and retry with the latest view. Prefer `VK_PRESENT_MODE_MAILBOX_KHR` when the surface supports it.
   - **Impact:** high · **Effort:** M

6. **Reclaim evicted bytes in the disk-backed FrameStore**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:109-138,149-157`
   - **Problem:** `FrameStore.put` always appends at `end`; `removeWhere` and `evictFarther` only delete `TreeMap` records and never truncate or reuse file space. Repeated edits and scrubs grow the backing file far beyond `diskBudget` even while live `bytes` stays within budget.
   - **Fix:** Track wasted bytes and compact/rewrite the file when they exceed a threshold, or use a preallocated ring of fixed-size slots so evicted records are reusable. Recompute `diskBudget` from the actual file size after compaction.
   - **Impact:** medium · **Effort:** M

7. **Move PreviewCache.evict work off the main thread**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:351-361,140-147`
   - **Problem:** `follow` computes dirty ranges on `Dispatchers.Default`, then immediately calls `store.removeWhere` on the composition/main dispatcher. `removeWhere` holds the store monitor and, for every cached frame, runs `dirty.any { frame in it }`; a large cache plus several dirty ranges turns one scene edit into a long main-thread scan.
   - **Fix:** Run the removal on `Dispatchers.Default` and update the store metadata in one locked pass. Precompute merged dirty ranges and subtract them from the store's run index instead of testing every frame against every range.
   - **Impact:** medium · **Effort:** S

8. **Keep a missing-frame cursor instead of rescanning the preview order**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:393-400`
   - **Problem:** every `prepare()` builds a full `previewOrder(lastFrame, at)` list and walks it from index 0, calling `frame in built` for every entry just to skip cached frames. Once the cache is mostly full, each idle trigger still pays an O(total frames) scan and lock-protected contains checks.
   - **Fix:** Store a persistent next-missing cursor (or a compact bitmap/interval set) in `FrameStore`, advance it as frames are stored, and resume preparation from the first missing frame. Rebuild the order only when the scene range changes.
   - **Impact:** medium · **Effort:** M

9. **Remove the fixed 30 ms throttle from cache preparation**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:417-424`
   - **Problem:** after each generated frame the loop waits `max(30 ms, renderTime)`, capping automatic cache generation at about 33 fps even when the engine captures the frame in a few milliseconds and the UI is idle. Warming a long timeline therefore takes far longer than the render cost requires.
   - **Fix:** Yield once to the main thread with `yield()` and use an adaptive delay only when measured main-thread frame time or jank exceeds a threshold; otherwise run back to back.
   - **Impact:** medium · **Effort:** S

10. **Build AutomaticPreview requests without playhead movement**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/RenderPreview.kt:285-307`
    - **Problem:** `snapshotFlow` includes `state.frame` in `PreparationRequest`. During playback it emits every frame, `collectLatest` cancels the 100 ms delay and rebuilds `PreviewCache.keyOf(state)` even though playback is ineligible and no preparation can run.
    - **Fix:** Build the request from scene/settings only; observe `state.frame` separately and only while `!state.playing && eligible`. Skip the collector entirely when the editor is not resumed.
    - **Impact:** medium · **Effort:** S

11. **Key preview cache entries by scene revision, not structural Scene equality**
    - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:197,445-451`; `shared/kotlin/app/absentmotion/ui/editor/RenderPreview.kt:118-121`
    - **Problem:** `CacheKey` stores a full `Scene` (a value class over the recursive `XmlNode` data class). `cacheMatches`, `preRender` and the pre-render badge compare `PreviewCache.key == keyOf(state)` structurally on every relevant state change, walking the scene XML just to answer whether the cache still matches.
    - **Fix:** Store the scene node identity (`node` reference) plus a monotonic scene revision in `CacheKey`; compare those in the hot cache-match path and use structural comparison only when the identity changes.
    - **Impact:** medium · **Effort:** S

12. **Stop deep-copying scene nodes for preview dirty ranges**
    - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewDependencies.kt:28-37,72-98`; `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:351-357`
    - **Problem:** `previewDirtyRanges` calls `XmlNode.visual()`—a recursive `copy` of every node—for the header, for every layer in the all-layers equality check, and again for each dirty layer. `sameVisual` invokes it on both sides each time, so one edit can allocate several full-scene copies just to decide which cached frames to drop.
    - **Fix:** Compare node identity/subtree revisions, or cache one stable visual hash per layer node and reuse it across `before`/`after`. Skip the copy entirely when the two nodes are reference-equal.
    - **Impact:** medium · **Effort:** M

13. **Publish LiveHandoff spans as one state**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/RenderPreview.kt:79-103,105-115`
    - **Problem:** `onCached` updates three separate Compose states (`cachedFrom`, `cachedTo`, `cached`) for every cached playback frame. `cachedTo` changes on each frame, invalidating readers multiple times per frame even though the draw only needs one span value.
    - **Fix:** Store the span in a single immutable `CachedSpan(from, to, active)` state (or plain volatile fields plus the already-changing `shown` state), and update it once per cached frame.
    - **Impact:** low · **Effort:** S

14. **Quantize pre-render progress reads**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/RenderPreview.kt:156-164,256-265`
    - **Problem:** `PreviewCache.progress` is updated after every generated frame, and both `PreRenderCell` and `RenderPreviewNotes` read the raw float in composition. Each update recomposes the progress text/bar subtree even though the visible percentage changes at most 100 times.
    - **Fix:** Expose a derived integer percentage (`(progress * 100).toInt()`) or draw the text/progress bar in a leaf `Canvas`/`drawBehind` scope that reads the float, keeping composition dependent only on the integer.
    - **Impact:** low · **Effort:** S

15. **Cache vector icon Paths in the preview mode panel**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/PreviewMode.kt:147,153-154,165,177-181`
    - **Problem:** `GridIcon` parses `GRID_GLYPH` inside the `Canvas` draw lambda, and `SoloIcon`, `CameraIcon` and `CanvasZoomIcon` call `svg(...)`/`PathParser` on each composition. Every preview-mode invalidation re-tokenizes the same SVG strings and allocates new `Path` objects.
    - **Fix:** Resolve each glyph with `remember { svg(...) }` outside the draw scope (or use `rememberVectorPainter`), and reuse the `Path` for every draw.
    - **Impact:** low · **Effort:** S

16. **Fetch selection quad and matrices in one engine call**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:220-225`; `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:725-746`
    - **Problem:** for every paused time change the overlay calls `engine.layerQuad(id, timeMs)` and then `engine.layerMatrix(id, timeMs)`. Each takes `captureLock`, dispatches to the engine handler and runs `applyPending`/`prepareTextTime`, so one scrub tick pays two round trips.
    - **Fix:** Add a native `layerQuadAndMatrix` returning the quad plus the 18 matrix floats in one JNI result and one suspend wrapper; use it whenever both overlays are needed.
    - **Impact:** high · **Effort:** M

17. **Use the existing batch layerBounds API for multi-select**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:232-238`; `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:748-762`
    - **Problem:** multi-selection calls `multiIds.mapNotNull { engine.layerBounds(it, timeMs) }`, issuing one locked engine round trip per selected layer per scrubbed frame. A 20-layer selection serializes 20 calls behind the render queue, even though `layerBounds(ids: LongArray, ...)` already exists for exactly this purpose.
    - **Fix:** Call `engine.layerBounds(multiIds.toLongArray(), timeMs)` once and compute the union from the returned list; also keep the id array stable across frames.
    - **Impact:** high · **Effort:** S

18. **Cache effect and camera probes per scene node**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:173-179,207,863-864`
    - **Problem:** `remember(state.scene) { state.scene.node.hasEffect(...) }` recursively walks the whole XML tree whenever the scene object changes, and `hasCamera` performs another all-layer scan under a `remember(state.scene)` key. During a drag every edit invalidates both keys and repeats the walks.
    - **Fix:** Compute flags such as `hasShutterBlur` and `hasCamera` once in `XmlNode.SceneCache` (or in one `remember(state.scene.node)` walk) and read the cached booleans in composition.
    - **Impact:** medium · **Effort:** S

19. **Do not schedule a second full render for blur settling after every scrub**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:172-185`
    - **Problem:** `blurSettled` is reset to false on every `state.timeMs` change, then set true after a 300 ms delay. Flipping it changes `baseView.accurateBlur`, restarts the `LaunchedEffect(baseView)` flow and issues a second full-quality render at the same playhead. Every scrub stop with a blur effect pays two renders.
    - **Fix:** Derive `accurateBlur` from `fullMotionBlur || (!playing && gesture == IDLE)` and render the frame once; or only run the settle timer when the frame actually contains a shutter-blur effect and reuse the already-rendered result when it does not.
    - **Impact:** medium · **Effort:** S

20. **Coalesce timeline scrub updates to display frames**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1557-1573,1999-2021`
    - **Problem:** `scrubBy` calls `state.stepTo(scrubFrame)` directly from the pointer-move loop. High-polling pointers deliver many more events than the display refresh, so every event writes frame state, starts a Preview `setView`, queues an engine render and redraws the timeline; many of those views are never presented.
    - **Fix:** Record only the latest requested frame/ms on `TimelineView` and apply it once per `withFrameNanos` tick (or expose it through a conflated flow) so one display frame produces one engine render.
    - **Impact:** high · **Effort:** S

21. **Drive playback from frame deadlines, not every display refresh**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/EditorScreen.kt:334-369`
    - **Problem:** the playback loop wakes on every `withFrameNanos` and calls `audio.positionMs()` each time. On 90/120 Hz screens it repeats the clock query and frame arithmetic several times for a frame that only changes at 24/30/60 fps, and writes `state.frame` every tick.
    - **Fix:** Schedule the next tick at `startNanos + frameIndex * frameNs`, skip computation until the deadline, and sample the audio clock at most once per output frame (interpolate between samples). Keep `withFrameNanos` only as the wakeup mechanism.
    - **Impact:** high · **Effort:** S

22. **Bind playback to the RESUMED lifecycle**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/EditorScreen.kt:321-375`
    - **Problem:** the playback `LaunchedEffect` is not tied to the lifecycle. Backgrounding the editor leaves the loop, the audio session and engine renders running, burning CPU/battery and building a backlog that is processed on return.
    - **Fix:** Wrap the coroutine in `LocalLifecycleOwner.current.lifecycle.repeatOnLifecycle(RESUMED)` and set `state.playing = false` on pause; resume only on an explicit user action.
    - **Impact:** medium · **Effort:** S

23. **Stop sorting 32k presentation samples at playback boundaries**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/EditorScreen.kt:324,373`; `shared/cpp/engine.cpp:1858-1886`
    - **Problem:** `state.engine.timing()` runs at playback start (before audio starts) and again in `finally`. Native `timing()` calls `collectTimings`, can grow the vector to 32768 entries, sorts the full present-time vector and a separate gaps vector on the engine thread. This stalls the first/last preview frame.
    - **Fix:** Collect timing samples only when a diagnostics/encoder session is active, keep a small ring (for example 256 entries), compute mean/median from the ring without sorting the full history, and make the stop-time report fire-and-forget off the playback coroutine.
    - **Impact:** medium · **Effort:** M

24. **Cache videoSamples per rendered frame**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/media/VideoLibrary.kt:139-143`; `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:671-672`; `shared/kotlin/app/absentmotion/media/PreviewVideoStamp.kt:19-32`
    - **Problem:** `renderNow` calls `videoSamples(...)` for `previewReady` and again through `previewShown` when not ready, while the VideoLibrary request worker calls `visible(request)` → `videoSamples(...)` for the same frame. Each call filters every layer track, maps active times and allocates `VideoSample`/warm lists.
    - **Fix:** Compute the sample list once per `(scene.node, timeMs, playing)` in `VideoLibrary` and pass/reuse it for the render gate and the session worker; invalidate only when the scene node or time changes.
    - **Impact:** high · **Effort:** S

25. **Avoid the warm-sample scan of every nearby video track each frame**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/media/VideoLibrary.kt:97-107`; `shared/kotlin/app/absentmotion/media/PreviewVideoStamp.kt:24-31`
    - **Problem:** preview updates construct `Request(..., warm = true)`, and `videoSamples(..., warm = true)` evaluates up to `fps` frame positions for every inactive track within the 1 s warm window on every request. With several video layers this is a large per-frame scan whose result is only needed when a track is about to become active.
    - **Fix:** Cache the warm candidates per scene node/interval boundary (or compute them on seek/idle), and use `warm = false` for the steady playback request path.
    - **Impact:** medium · **Effort:** S

26. **Skip desktop video re-sync when scene and time did not change**
    - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:472-530,556-576`
    - **Problem:** every `renderNow` calls `syncVideo`, which invokes `clearLayerFrames()`, walks `scene.layerTracks()` and calls `showVideoLayer` for each video even when `view.timeMs` and `mediaScene` are unchanged (for example selection or canvas-zoom-only renders). Native held frames are discarded and decoder/native work is repeated for an identical frame.
    - **Fix:** Cache `(mediaScene.node, timeMs, exact)` and return early when unchanged; call `clearLayerFrames()` only when the visible video set actually changes.
    - **Impact:** high · **Effort:** S

27. **Coalesce desktop frame publication and reuse ImageBitmap wrappers**
    - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:582-596`; `pc/src/standins/kotlin/app/absentmotion/platform/DesktopPlatform.kt:103-110`
    - **Problem:** `renderNow` creates `target.asComposeImageBitmap()` and posts `SwingUtilities.invokeLater { frame = shown }` for every rendered frame. If the EDT is busy, stale publications queue up, and a new Compose `ImageBitmap` wrapper is allocated even though the triple-buffer target is reused.
    - **Fix:** Keep one pending publication flag/`AtomicReference`, post at most one EDT task at a time, and reuse a wrapper per target buffer; have the draw read the latest completed target directly.
    - **Impact:** medium · **Effort:** M

28. **Draw the checkerboard from a cached tile or shader**
    - **Evidence:** `shared/cpp/preview.cpp:218-225`
    - **Problem:** for a transparent scene the background checkerboard is emitted as one `drawRect` per 25 px cell; at 1080p that is roughly 3300 draw commands per frame on the render thread before the scene is drawn.
    - **Fix:** Build one small checker `SkImage`/`SkShader` and fill the clipped background with a repeating shader, or draw a cached checker bitmap with `drawImageRect`. Rebuild only when the cell size or viewport changes.
    - **Impact:** high · **Effort:** S

29. **Reuse the pixel-art offscreen surface**
    - **Evidence:** `shared/cpp/preview.cpp:229-241`
    - **Problem:** when pixel mode is active and the divisor makes the buffer smaller, `canvas->makeSurface(...)` allocates a new offscreen surface and takes an image snapshot every frame. Surface creation, clearing and snapshotting add allocation churn to every preview frame.
    - **Fix:** Cache the buffer surface in `EngineImpl` keyed by `(bufferW, bufferH, imageInfo)` and reuse it across frames; clear it to transparent as today and release it when pixel mode or divisor changes.
    - **Impact:** medium · **Effort:** M

30. **Collect presentation timings only on demand**
    - **Evidence:** `shared/cpp/engine.cpp:1815,1858-1867`
    - **Problem:** `frame()` calls `collectTimings` on every fourth present even for preview targets (`presentTimeNs == 0`). That invokes `vkGetPastPresentationTimingGOOGLE`, grows/erases a 32k-entry vector and performs driver work on the render thread, although the data is only consumed by the optional `timing()` diagnostics.
    - **Fix:** Gate collection behind an explicit diagnostics/encoder flag, or only sample when `timing()` was requested recently; keep a small reused ring instead of a growing vector.
    - **Impact:** medium · **Effort:** S

31. **Cache motion-path geometry instead of rebuilding it per keyframe**
    - **Evidence:** `shared/cpp/preview.cpp:57-90,254-257`
    - **Problem:** when the selection overlay shows the location motion path (`handles == -2`), `DrawMotionPath` calls `PlaneMatrix` and `EffectivePlacement` for every location keyframe on every preview frame, even though the path geometry depends on the layer/scene, not the current playhead. A long keyframe list pays a full matrix evaluation per key per frame.
    - **Fix:** Cache the projected path points per `(scene revision, layer id, target matrix)` and reuse them; only recompute the `here` marker for the current time. Invalidate on layer/scene changes.
    - **Impact:** medium · **Effort:** M

32. **Write disk cache frames outside the FrameStore monitor**
    - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:124-138,173-180`
    - **Problem:** `put` writes the complete encoded frame to `RandomAccessFile` while holding the object monitor (`@Synchronized`). The decoder's `get` needs the same monitor, so a multi-millisecond disk append blocks frame reads and run/contains queries during cache extension.
    - **Fix:** Reserve the offset/size and update the record map under the lock, release it, then append through a buffered IO writer or `FileChannel`; use per-record offsets for reads. Serialize appends with a dedicated write lock rather than the metadata monitor.
    - **Impact:** medium · **Effort:** M

33. **Do not re-post FramePlayer work when the frame is already decoded**
    - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:220-231,242-252`
    - **Problem:** `want` removes and reposts `work` while playing even when `decoded[frame]` already exists, and `decodeWanted` reruns `decode(target + 1..AHEAD)` on every call. At 60 fps this creates handler churn and repeated synchronized probes for frames already present in the decode pool.
    - **Fix:** Track a prefetch watermark and only schedule work when `wanted` advances past it or a miss is recorded; skip the handler post when `shown?.frame == frame` and the ahead window is fully decoded.
    - **Impact:** medium · **Effort:** S

34. **Fold the locked-layer tap fallback into native hit testing**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:800-811`
    - **Problem:** after the native hit test returns a locked layer, `tapTarget` walks every layer above it and calls `engine.layerQuad` for each locked/non-active candidate until it finds an inside hit. A tap on a dense locked stack issues O(layers) suspend engine calls, each taking `captureLock` and waiting behind the preview queue.
    - **Fix:** Extend the native `hitTest` to receive the layer stack and return the topmost unlocked/hittable layer in one call, or cache layer quads for the current frame and test them in Kotlin.
    - **Impact:** low · **Effort:** S

35. **Raise the engine render thread priority**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:71-73`
    - **Problem:** the engine `HandlerThread` starts with the default thread priority and serves both rendering and media/query work. During GC, background compilation or heavy UI work the preview render can be descheduled, producing missed presentation deadlines even when the GPU has headroom.
    - **Fix:** Set `Process.THREAD_PRIORITY_DISPLAY` on the engine thread after it starts (or move render commands to a dedicated display-priority executor) and keep lower-priority media preparation on a separate handler.
    - **Impact:** medium · **Effort:** S
