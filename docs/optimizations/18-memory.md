# AbsentMotion — Memory, Bitmap Pooling and Allocation Audit

Read-only findings for `shared/kotlin` and `shared/cpp`. Each item is an independent optimization; line references are to the current tree.

1. **Reuse the preview encoder's compressed-frame buffer** — `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:522-531`
   - **Problem:** Every encoded preview frame is written into a `ByteArrayOutputStream`, then `out.toByteArray()` allocates and copies a second full compressed buffer. The `FrameStore` immediately retains that copy, so a long auto-preview render produces hundreds of avoidable full-frame allocations.
   - **Fix:** Add an `encodeInto(OutputStream)` path that writes the JPEG directly into the `FrameStore`'s `RandomAccessFile`, or expose the `ByteArrayOutputStream` backing array/count through a small subclass and copy exactly once into a right-sized pooled array. Size the initial buffer from the previous frame's compressed length rather than `width * height / 4`.
   - **Impact:** High · **Effort:** M

2. **Recycle encoded frame bitmaps when the player drops its cache** — `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:291-296`
   - **Problem:** `drop()` clears the `decoded` map and calls `releaseFrameImage` only for `store.raw`. In the normal encoded path the `Decoded.bitmap` native pixels remain allocated until GC, and `drop()` runs on every cache seek/follow and memory trim.
   - **Fix:** Collect the removed `Decoded` values, null `shown` first, then recycle bitmaps that are not the currently displayed image, or push them to a small deferred recycle queue drained after the next `show()`. Keep the `ImageBitmap` wrapper alive only while it is the active `shown` image.
   - **Impact:** Medium · **Effort:** S

3. **Read disk-backed frames into a reusable buffer** — `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:173-179`
   - **Problem:** `FrameStore.get()` allocates a new `ByteArray(record.size)` for every disk-backed frame read. During playback or scrubbing every decoded frame costs another full compressed-frame allocation.
   - **Fix:** Add `getInto(frame, buffer): Int` and keep one or two reusable read buffers in `FramePlayer` (decode is single-threaded). If the required size grows, grow geometrically and keep the buffer; only fall back to a fresh array when the buffer is too small.
   - **Impact:** Medium · **Effort:** S

4. **Decode pictures once at target size instead of a two-pass decode plus `createScaledBitmap`** — `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:115-131`
   - **Problem:** The helper opens the stream for bounds, opens it again for the decode, decodes at the nearest power-of-two sample, then allocates a second full bitmap in `createScaledBitmap` while the sampled bitmap is still alive. Large photos therefore have a ~2× decode peak plus duplicated I/O.
   - **Fix:** On API 28+ use `ImageDecoder.createSource` with `setTargetSize(limit, scaledHeight)`. On older APIs use `BitmapFactory.Options.inScaled=true` with `inDensity`/`inTargetDensity` so scaling happens during decode, or reuse one `InputStream` with `mark/reset` and copy the source bitmap into a single destination bitmap before recycling the source.
   - **Impact:** High · **Effort:** M

5. **Downsample the home wallpaper and recycle the previous one** — `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:681-690`
   - **Problem:** `rememberHomePicture` decodes the selected wallpaper with `BitmapFactory.decodeFile` at full resolution and keeps it in a process-wide `homePictureCache`. A 4K photo costs ~32 MB for a background that is drawn scaled to the window, and switching images leaves the old bitmap for GC.
   - **Fix:** Decode with `inSampleSize`/`inDensity` to at most the window's pixel size (or expose a `decodeScaled` helper), recycle the previous cached bitmap when it is replaced and is not the currently displayed one, and clear the cache when the setting is removed.
   - **Impact:** Medium · **Effort:** S

6. **Bound `ModelFactsCache` in place and recycle evicted thumbnails** — `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:157-173`
   - **Problem:** `put` rebuilds the map with `(old - key + ...)`, then `entries.toList().takeLast(24).associate`, allocating several maps/lists per model. The evicted `ModelFacts.pictures` thumbnails are never recycled, and `loadModel` creates an additional 96 px thumbnail for every texture with `createScaledBitmap`/`copy`.
   - **Fix:** Use a synchronized, access-ordered `LinkedHashMap` with `removeEldestEntry` and an eviction hook that recycles removed thumbnails when they are not on screen. Mutate the existing map instead of rebuilding it, and reuse a single `Bitmap` copy path for same-size textures.
   - **Impact:** Medium · **Effort:** M

7. **Give the video thumbnail cache a byte budget and a recycle hook** — `shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:35-43` and `:111-127`
   - **Problem:** `BoundedCache<FrameKey, ImageBitmap>(256)` is limited by entry count only. At 160×96 ARGB each entry is ~61 KB, so the cache can hold ~15 MB, and version changes create new keys while old bitmaps stay until the count limit. Evicted bitmaps are never recycled.
   - **Fix:** Track `allocationByteCount`, cap the cache at e.g. 8 MB, and implement `entryRemoved` to recycle the underlying `Bitmap` when it is no longer displayed. When a source version changes or thumbnails are distrusted, remove all keys for that URI immediately.
   - **Impact:** Medium · **Effort:** M

8. **Bound shape-icon bitmaps by bytes instead of entry count** — `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:109` and `:70-81`
   - **Problem:** `icons` is a `BoundedCache<IconKey, ImageBitmap>(256)`. Each 96×96 ARGB icon is ~36 KB, so the cache can reach ~9 MB, and evicted bitmaps are not recycled. The 96 px render is also larger than the 40 dp tiles that use many of these icons.
   - **Fix:** Store `allocationByteCount`, use a byte-budgeted LRU (e.g. 6 MB), recycle removed bitmaps when they are not drawn, and request a density-appropriate size (64 px for 40 dp at 1.5–2×) from `engine.shapeIcon`.
   - **Impact:** Medium · **Effort:** S

9. **Stop retaining whole layer subtrees in the icon-shape cache** — `shared/kotlin/app/absentmotion/ui/editor/ShapeThumbnail.kt:45-52`
   - **Problem:** `iconShapes` maps `Long -> Pair<XmlNode, XmlNode>` and stores `layer.node` plus a filtered copy for up to 256 layers. The value retains the complete original layer subtree (effects, keyframes, text) even though only a handful of attributes are needed, and overflow does `clear()`, discarding all warm entries at once.
   - **Fix:** Cache only the filtered shape node, key the map by node identity (`IdentityHashMap` or a weak reference), and evict a single least-recently-used entry instead of clearing all. Build `children` with the same filter used for `attrs` so no unused subtree remains reachable.
   - **Impact:** Medium · **Effort:** S

10. **Cut the community thumbnail keeper to display size and bound it by bytes** — `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:1171-1186` and `:1199-1208`
   - **Problem:** `ThumbKeeper` keeps 60 entries decoded at up to 512 px (`decodeCommunityThumb`). A 512×512 ARGB bitmap is ~1 MB, so the idle set can hold ~60 MB; `hidden()` only removes map references, leaving the bitmaps for GC, and `files`/`live`/`idle` can drift from actual image memory.
   - **Fix:** Decode at the tile size (~160–220 px), replace the count cap with a 12–16 MB byte budget, recycle evicted bitmaps that are not live, and remove/cancel pending loads for evicted keys. Keep the file-version map separate from the bitmap budget.
   - **Impact:** High · **Effort:** M

11. **Sample project-card thumbnails when decoding** — `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:336` and `:455-463`
   - **Problem:** The projects pane keeps a 96-entry access-ordered map of `Thumb`, but `rememberProjectThumb` calls `BitmapFactory.decodeFile(file.path)` without a sample size. Project thumbnail files can be several hundred pixels wide; 96 of them can retain tens of MB for cards rendered at ~80–200 dp.
   - **Fix:** Use the existing `decodeThumbnail(file, limit = 256)` helper (or `inSampleSize`/`inTargetDensity`) and store an `allocationByteCount` alongside each `Thumb`. Evict by bytes and recycle entries when the card is no longer visible.
   - **Impact:** Medium · **Effort:** S

12. **Downsample face-detection input before allocating Bitmaps** — `shared/kotlin/app/absentmotion/ai/AiEnhance.kt:196-220`
   - **Problem:** `detect` creates a full-size `ARGB_8888` bitmap from the frame `IntArray`, then a scaled bitmap, then a rotated copy, then an `RGB_565` copy. For an 8 MP image the peak is roughly 32 MB (source array) + 32 MB (full bitmap) + 16 MB (scaled) + 16 MB (RGB_565), even though detection runs at 640 px.
   - **Fix:** Resample the `IntArray` directly to `w×h` with a small bilinear/nearest loop (or reuse the engine's existing downsampler), then create only the `RGB_565` bitmap that `FaceDetector` consumes. Apply orientation with the sampling matrix so no separate rotated bitmap is needed.
   - **Impact:** High · **Effort:** M

13. **Stream AI upscale output instead of materializing a full-scale `IntArray` and `Bitmap`** — `shared/kotlin/app/absentmotion/ai/AiEnhance.kt:246-249` and `:300`
   - **Problem:** `upscaleInStrips` allocates `IntArray(width * scale * height * scale)` for the whole output, and `Bitmap.createBitmap(output, ...)` then copies the entire array into a bitmap. A 4× upscale of a 1 MP image needs ~64 MB for the array plus ~64 MB for the bitmap, with the input array still live.
   - **Fix:** Keep the network's strip/tile output, write each finished band into a reusable `Bitmap` with `setPixels` (or into the PNG encoder row by row), and release each strip immediately. Only allocate a full bitmap if a downstream API truly requires random access.
   - **Impact:** High · **Effort:** L

14. **Build the removal overlay at preview resolution with one pixel buffer** — `shared/kotlin/app/absentmotion/ui/editor/effects/RemoveDialog.kt:113-123`
   - **Problem:** Each selection change allocates `IntArray(w*h)` for `readPixels`, additional full-frame buffers inside `selectionAlpha`/`growAndFeather`, a second `IntArray(w*h)` in the `Bitmap.createBitmap` lambda, and the resulting bitmap. For a 4K frame this is >100 MB of transient allocation per stroke update.
   - **Fix:** Render the overlay at 1/2 or 1/4 preview scale, reuse a single `IntArray` across recomputations, and write the alpha directly into an `ALPHA_8` bitmap or draw the mask with a `Canvas`/shader instead of building a full ARGB array. Keep the full-resolution mask only for the actual removal pass.
   - **Impact:** High · **Effort:** M

15. **Collapse `ImageConvert`'s ARGB → RGBA → ARGB → Bitmap round trip** — `shared/kotlin/app/absentmotion/tools/ImageConvert.kt:169-170` and `:223`
   - **Problem:** For JPEG conversion, `whiteBacked` allocates a full RGBA `ByteArray` (4 bytes/px), converts it back into an `IntArray` (4 bytes/px), and then `Bitmap.createBitmap` copies that array again (4 bytes/px). The original picture and its `argb()` copy are also live, so peak memory is roughly 12 bytes/px above baseline.
   - **Fix:** Flatten alpha directly into a single `IntArray` in one pass, then create the bitmap once. Better, draw the source bitmap onto an opaque white `Canvas`-backed bitmap (the approach already used by `Compressor.kt:197-199`) and encode that, avoiding both intermediate arrays.
   - **Impact:** Medium · **Effort:** S

16. **Budget undo history by bytes and release per-snapshot Scene caches** — `shared/kotlin/app/absentmotion/editor/EditorState.kt:648-649`, `:664-665`, `:718`
   - **Problem:** `MAX_UNDO` is 200 full `Scene` snapshots. Nodes are shared immutably, but each snapshot's root `XmlNode` lazily builds and retains its own `SceneCache` (`layers`, `ids`, `tracks`, `media`, see `XmlNode.kt:19-31`). After normal editing, hundreds of derived `Layer` lists and ID maps stay reachable, which can dominate memory on large projects.
   - **Fix:** Cap history by an estimated byte/node budget in addition to the entry count, clear the evicted root's `sceneCache` before dropping it, and store only the root node plus a lazily rebuilt cache. For gesture previews, share the previous snapshot until the gesture ends.
   - **Impact:** High · **Effort:** M

17. **Bound brush-preview bitmaps and recycle the 300 px source** — `shared/kotlin/app/absentmotion/ui/editor/BrushBrowser.kt:91-106`
   - **Problem:** `previews` retains up to 300 cropped 300×100 `ImageBitmap`s (~36 MB) and clears the entire map on overflow. `brushPreview` also creates a 300×300 `bitmap`, crops it with `Bitmap.createBitmap`, and never recycles the source, so every preview leaves a ~360 KB bitmap for GC.
   - **Fix:** Store `allocationByteCount`, use a byte-budgeted LRU (e.g. 8 MB), recycle the source bitmap after cropping, reuse the crop dimensions, and remove entries for a brush when it is deleted or edited.
   - **Impact:** Medium · **Effort:** S

18. **Reuse mask and distance buffers across selection edits** — `shared/kotlin/app/absentmotion/ai/ObjectRemoval.kt:102-112` and `:299-311`
   - **Problem:** `growAndFeather` allocates a full-frame output `ByteArray` and a window-sized `ShortArray` on every call; `selectionAlpha` chains `subjectMask`, `paintStrokes`, and `growAndFeather`, each producing another full or window-sized buffer. `CleanPlate` additionally holds `plate`, `seen`, `fill`, and `filled` full-frame arrays for the dialog lifetime.
   - **Fix:** Keep a reusable `MaskScratch` (output, distance, and crop buffers) in the removal session, run the distance transform only inside the hole bounding box, and release `CleanPlate` buffers when the dialog closes or the media changes. Avoid allocating a fresh `ByteArray(width * height)` for empty tap lists by reusing the session mask.
   - **Impact:** Medium · **Effort:** M

19. **Eliminate the intermediate `FloatArray` + `ShortArray` per audio block** — `shared/kotlin/app/absentmotion/audio/OfflineMix.kt:30-31`
   - **Problem:** `invoke(startUs, endUs)` first calls `floats()`, which allocates `FloatArray(frames * 2)`, then allocates and fills a second `ShortArray` of the same length. During export this happens for every block, doubling allocation and copy traffic.
   - **Fix:** Add `floatsInto(dst, startUs, endUs)`/`shortsInto(dst, ...)` and keep reusable conversion buffers in `OfflineMix`; read directly from the existing `block` when the requested range is block-aligned. Convert to shorts in place in the caller's buffer.
   - **Impact:** Medium · **Effort:** S

20. **Buffer export output once per stream, not once per frame** — `shared/kotlin/app/absentmotion/export/Exporter.kt:342-345`
   - **Problem:** `encode()` creates a new `BufferedOutputStream(1 shl 16)` around `out` inside the per-frame save coroutine and flushes it. That is a 64 KB allocation per frame, plus double buffering when the caller has already buffered (as the GIF path does), and thousands of wrapper allocations per export.
   - **Fix:** Wrap the output stream once when the export session opens and pass the buffered stream to `encode`; remove the per-frame wrapper/flush. If each frame must be independently flushed, use a single reusable direct buffer and write it to the already-buffered stream.
   - **Impact:** Medium · **Effort:** S

21. **Avoid deep-copying the whole `Scene` for solo preview** — `shared/cpp/preview.cpp:181-191`
   - **Problem:** In solo mode `RenderPreview` does `soloed = scene`, copying the `vector<Layer>` and every `Layer`'s properties, keyframes, effects, and shared containers on every preview draw. The copy exists only to flip `hidden`/`opacity` for a few layers.
   - **Fix:** Pass an optional solo mask to `DrawScene`/`DrawLayerList` instead of mutating a copy, or reuse a persistent `thread_local Scene` whose layer vector is updated only when the solo selection changes. If a copy is unavoidable, copy only the visible layer list into a lightweight view.
   - **Impact:** High · **Effort:** M

22. **Reuse a lightweight seen-layer list instead of copying every `Layer` per frame** — `shared/cpp/camera.cpp:382-429` and `:457-490`
   - **Problem:** `SeeLayers` builds `std::vector<Layer> copies`, `depth`, and `dropped`, and performs `Layer copy = l` for every layer, duplicating all vectors inside each layer. `SplitSeen` then allocates another `std::vector<Layer> out`, moves/copies the layers again, and swaps it into the input. This happens for each camera/world frame and for several hit-test queries.
   - **Fix:** Introduce a `SeenLayer` view containing `const Layer*` plus only the overrides (`placed`, `projected`, `sight`, `depth`). Keep `copies`/`out` in reusable thread-local storage and cache the resulting order by `(scene revision, timeMs, camera id)`. Avoid copying `Layer` unless a transform must genuinely be materialized.
   - **Impact:** High · **Effort:** L

23. **Stop probing and zero-filling the whole RGBA buffer on every `readSurface`** — `shared/cpp/engine.cpp:1632-1640`
   - **Problem:** `readSurface` calls `std::malloc(bytes)` and `std::free` as an allocation probe, then `rgba->resize(bytes)`, which value-initializes every byte of the frame before `readPixels` overwrites it. For 1080p that is an 8 MB zero-fill plus an 8 MB malloc/free per still/frame.
   - **Fix:** Remove the probe and keep a persistent `std::vector<uint8_t>` (or `SkAutoMalloc`) scratch buffer sized to the largest surface in `EngineImpl`. Track a valid byte count separately so no zero-initialization is needed; only grow when capacity is insufficient.
   - **Impact:** High · **Effort:** S

24. **Return still/preview pixels through a pooled direct buffer instead of a new `jbyteArray`** — `shared/cpp/jni.cpp:409-432`
   - **Problem:** Each `nativeStill`/`nativePreviewStill` call allocates a C++ `std::vector<uint8_t>`, renders into it, allocates a Java `jbyteArray`, and copies the whole frame with `SetByteArrayRegion`. Export and preview call these per frame, producing two full-frame allocations and a copy each time.
   - **Fix:** Add JNI entry points that accept a reusable direct `ByteBuffer` or a cached `jbyteArray`, obtain its address with `GetDirectBufferAddress`/`GetPrimitiveArrayCritical`, and have `Engine::still`/`previewStill` write straight into it. Pool 2–3 buffers for pipelined preview/export lanes and return the buffer index to Kotlin.
   - **Impact:** High · **Effort:** M

25. **Bound the glyph-atlas cache by bytes and use A8 atlases** — `shared/cpp/effects.cpp:988-1066`
   - **Problem:** `AtlasFor` keeps a global `std::map<std::string, std::shared_ptr<GlyphAtlas>>` and only clears it when it reaches 48 entries. Each atlas is `columns * w` by `rows * h` in N32; at a 96 px cell that is roughly 1536×1078×4 ≈ 6.6 MB, so the cache can exceed 300 MB before clearing.
   - **Fix:** Budget the cache by total bytes (16–32 MB), evict LRU entries, and render the atlas into an A8/R8 surface (4× smaller) since it only carries coverage. Cap the accepted `characters` length and reuse a single atlas for the common ramp sizes.
   - **Impact:** High · **Effort:** M

26. **Reuse one capture buffer for all effect passes** — `shared/cpp/effects.cpp:1976-1996` and `:2125-2155`
   - **Problem:** Both the 3D-piece loop and the diffusion loop declare `std::vector<uint8_t> pixels` inside the effect loop. `grab` or the raster fallback resizes it per effect, and `Rgba`/`Owned` then either copies or takes it. Multiple lifted effects on one layer therefore allocate several full-frame capture buffers per rendered frame.
   - **Fix:** Add a reusable `captureBuffer` to `EffectRuntime` or a `thread_local std::vector<uint8_t>` scratch, clear it per pass, and pass it to `grab`/`readPixels`. Move ownership only when an `SkImage` must retain the data (`Owned`); otherwise the next pass can overwrite the same buffer.
   - **Impact:** Medium · **Effort:** S

27. **Hand captured fracture pixels to Skia without an extra copy** — `shared/cpp/effects.cpp:2002`
   - **Problem:** The fracture path builds an image with `Rgba(width, height, pixels.data(), ...)`, and `Rgba` (`effects.cpp:859-862`) copies the entire frame into `SkData::MakeWithCopy`. The vector remains alive until the end of the pass, so the peak includes two full RGBA copies.
   - **Fix:** Use the existing `Owned(std::move(pixels), width, height)` helper (`effects.cpp:864`) to transfer the buffer into the image with no copy, exactly as the diffusion path does at line 2155.
   - **Impact:** Medium · **Effort:** S

28. **Reuse particle simulation scratch vectors and map** — `shared/cpp/particles.cpp:99-157` and `:235-236`
   - **Problem:** Every `Simulate` call allocates an `unordered_map<int64_t, Settings> made`, a `vector<pair<double, uint64_t>> births` (up to 1500 entries per layer), an optional beats vector, and stable-sorts the births. `Simulate` runs once per particle layer per frame, so this churn scales with particle count and fps.
   - **Fix:** Move `made`, `births`, and `beats` into a reusable `thread_local` scratch struct with `clear()` and `reserve(cap)`; skip `made` entirely when `f.animated` is false. Continuous emission already generates ordered births, so avoid the stable sort there.
   - **Impact:** Medium · **Effort:** M

29. **Reuse particle draw arrays across frames** — `shared/cpp/styles.cpp:1212-1237`
   - **Problem:** `DrawParticles` first allocates `std::vector<Particle> list` (up to 1500 × ~64 B), then four more vectors (`SkRSXform`, `SkRect`, `SkColor`, `float`) with `reserve(list.size())` for every layer/frame. None of these allocations survive the draw, so the same capacity is repeatedly allocated and freed.
   - **Fix:** Keep `list`, `xforms`, `cells`, `colors`, and `depths` in a `thread_local` scratch struct, `clear()` rather than reconstructing them, and have `particles::Simulate` write into the caller's vector. Reserve once at the layer's capped particle count.
   - **Impact:** Medium · **Effort:** S

30. **Cache text layout pieces/glyphs and reuse per-run buffers** — `shared/cpp/text.cpp:731-795`
   - **Problem:** Each text draw builds a `std::vector<Piece>`, then `Collect` builds a `std::vector<Glyph>` plus per-run `std::vector<SkRect>` and `std::vector<SkScalar>`, then `Units` builds `unit` and `ids` int vectors and sorts `ids`. The `TextLayout` already caches paragraphs by shown string, but these derived arrays are rebuilt every frame for animated text.
   - **Fix:** Cache the `Pieces`/`Glyph` result on `TextLayout` keyed by the resolved shown string, and keep the per-run bounds/widths and unit/id vectors in `thread_local` scratch. Skip the `ids` sort when the unit values are already monotonic.
   - **Impact:** Medium · **Effort:** M

31. **Cache static body paths and draw with matrices** — `shared/cpp/styles.cpp:754` and `:1271-1273`
   - **Problem:** `BodyPath` calls `ShapePath`/`DrawingProgressPath` for every layer draw, rebuilding an `SkPath` even when the shape's parameters do not animate, then `path.makeTransform(m)` allocates another path for the scene transform. Path construction and `SkPath` refcounting are per-layer per-frame costs.
   - **Fix:** Cache the local body path on the layer (or in a bounded LRU keyed by node identity and rounded `t`) when no shape property is keyframed, and draw with the canvas matrix instead of materializing `scenePath` where possible. Invalidate the cache when the node changes.
   - **Impact:** Medium · **Effort:** M

32. **Reuse the diffusion error buffer and shares vector** — `shared/cpp/effects.cpp:1147-1153`
   - **Problem:** `Diffuse` allocates a `std::vector<Share>` and `std::vector<float> error(3 * w * 3)` on every call. The error buffer is a full-width, 3-row float scratch (e.g. 144 KB at 4000 px) allocated per diffuse effect per frame, and the shares vector is usually tiny.
   - **Fix:** Keep both in a `thread_local` scratch, resize only when `w` grows, and reset the three active rows with `std::fill` as the function already does. Build the shares into a fixed `std::array<Share, 16>` since the kernel tap counts are bounded.
   - **Impact:** Medium · **Effort:** S

33. **Decode video packets into the ready queue and reuse the packet buffer** — `shared/cpp/ffamp_jni.cpp:183-193`
   - **Problem:** `videoFeed` allocates a local `std::vector<SoftPicture> out` on every call, then moves each picture into `d->ready`, and calls `d->packet.resize(s.size)` for every packet. `SoftPicture` owns decoded frame vectors, so the temporary vector and repeated packet resize add avoidable churn per decoded frame.
   - **Fix:** Add a reusable `out` member (or decode directly into `d->ready` after clearing consumed entries), and keep `packet` capacity across packets by comparing `s.size` to `packet.size()` and using `resize` only on growth. Bound `ready` and drain it on reset/close.
   - **Impact:** Low · **Effort:** S

34. **Bound the brush-tip image cache by bytes and decode at use size** — `shared/cpp/drawing.cpp:111-128`
   - **Problem:** `BrushImage` keeps a global `std::map<std::string, sk_sp<SkImage>> made` of up to 64 raster images. Each tip may be up to 1024×1024 and is promoted to a raster image with mipmaps, so the cache can retain hundreds of MB; overflow does `made.clear()`, producing a sharp allocation spike when tips are re-decoded.
   - **Fix:** Budget the cache by total bytes and evict individual LRU entries, decode tips at the largest size the brush actually uses, and skip `withDefaultMipmaps()` for small tips. Clear the cache when the brush library/project is closed.
   - **Impact:** Medium · **Effort:** S

35. **Cache parsed shape-icon scenes instead of re-parsing XML per icon** — `shared/cpp/engine.cpp:1557-1560`
   - **Problem:** `EngineImpl::shapeIcon` calls `ParseScene(xml, &scene, &error)` for every icon request. `ShapeThumbnail` and `BrushBrowser` invoke this for each new icon key/colour, and brush previews can generate hundreds of keys, each building a full Scene, layer vector, and paths before rendering a 96 px image.
   - **Fix:** Add a small bounded cache from `hash(xml, color)` to the parsed `Scene`/front `Layer`, or pass an already-parsed scene/shape id from Kotlin. Reuse `ContentIconBounds` and the layer lookup rather than re-parsing the XML on every icon.
   - **Impact:** Medium · **Effort:** M
