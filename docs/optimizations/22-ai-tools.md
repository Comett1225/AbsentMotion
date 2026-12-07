# AI tools, model loading and preprocessing — optimization audit

Scope: `shared/kotlin/app/absentmotion/ai`, the Android/desktop AI JNI glue (`shared/cpp/ai_jni.cpp`, `pc/native/ai_desktop.cpp`, `denoise_jni.cpp`, `whisper_jni.cpp`, `absent_bg_jni.cpp`) and the cutout/inpaint preprocessing in `shared/cpp`. Read-only review; no code was changed or built.

---

## 1. Cache loaded `AiNet` models across operations

**File:** `shared/kotlin/app/absentmotion/ai/AiNative.kt:111`

**Problem:** `AiNet.open()` calls `model.verify()`, resolves paths, and calls `nativeOpen()` (param parse plus full weight load and Vulkan pipeline creation) for every `AiEnhance`, `BestCutout`, `AiSmooth`, `ObjectRemoval` and `BackgroundRemoval` operation. Every caller uses `use { }`, so the native handle is destroyed at the end. Preview, compare, retry, and a second click on the same tool all pay the load again; the models are 2.4 MB to 102 MB.

**Fix:** Add a process-wide `ModelCache` keyed by `(AiModel, blend, weight, paramName, gpu)` that retains idle `AiNet` handles with reference-counted acquire/release. Evict on model `revision` change, `onTrimMemory`, or `-3` GPU failure; create one `ncnn::Extractor` per concurrent call as today.

**Impact:** Removes disk read, weight decode, and Vulkan pipeline creation from repeat runs; largest for the 65 MB cutout and 102 MB LaMa models.

**Effort:** M

---

## 2. Write the verification stamp on successful download

**File:** `shared/kotlin/app/absentmotion/ai/AiModels.kt:103`

**Problem:** `verify()` skips hashing only when the `ai_models` preference matches `"length:lastModified"`. `download()` finishes with `revision++` at line 134 but never writes that stamp, so the first `AiNet.open()` after a download immediately re-reads and SHA-256 hashes the file that was just verified while streaming. `CaptionModel` has the same gap for the 874 MB precise Whisper model.

**Fix:** After the `Files.move` in `CaptionModel.receive` (or in `AiModel.download`), write `target.path -> "${target.length()}:${target.lastModified()}"` to the same preference file. Do the same in `CaptionModel.download()`.

**Impact:** Removes one full model read/hash from first use; for the 874 MB caption model this is seconds of I/O and CPU on a phone.

**Effort:** S

---

## 3. Enable Vulkan in the desktop ncnn build

**File:** `pc/native/CMakeLists.txt:76`

**Problem:** The option loop forces `NCNN_VULKAN` (and `NCNN_SIMPLEVK`) OFF for the desktop build. Consequently every `#if NCNN_VULKAN` block in `ai_desktop.cpp` is compiled out, `nativeOpen()` always sets `use_vulkan_compute=false`, and desktop detail/upscale, smooth, and object removal run on the CPU even on a machine with a discrete GPU.

**Fix:** Turn on `NCNN_VULKAN`/`NCNN_SIMPLEVK` for desktop, load the Vulkan runtime at startup, and let `AiNative.nativeGpu()`/`AiDevice` probe and use the desktop GPU with the existing CPU fallback.

**Impact:** Unlocks the GPU path for RIFE, Real-ESRGAN, MiGAN, and LaMa on desktop; the single largest available speedup for those tools.

**Effort:** L

---

## 4. Use fp16 arithmetic on GPUs that report support

**File:** `shared/cpp/ai_jni.cpp:268`

**Problem:** `opt.use_fp16_arithmetic = false` is unconditional. `nativeOpen()` already queries `info.support_fp16_arithmetic()` but only uses the storage flags (lines 273-274), and `AiGpu.known` even requires fp16 in its device allow-list.

**Fix:** When Vulkan is active and `info.support_fp16_arithmetic()` is true, set `use_fp16_arithmetic=true` for models validated in fp16 (RIFE, Real-ESRGAN, MiGAN). Make it a per-model flag so cutout/LaMa can stay fp32 if quality tests require it; mirror in `pc/native/ai_desktop.cpp:319`.

**Impact:** Half-width arithmetic reduces register pressure and memory bandwidth in convolution-heavy networks; typically a double-digit percentage on mobile GPUs.

**Effort:** M

---

## 5. Stream blended model weights instead of loading both files

**File:** `shared/cpp/ai_jni.cpp:290`

**Problem:** For a blended model, `BlendReader` is constructed with `readFile(binPath)` and `readFile(otherPath)`, so both complete `.bin` files are resident in two `std::vector<unsigned char>` buffers before ncnn starts reading. Peak native memory is two model sizes plus ncnn's decoded weights, and the files are copied serially.

**Fix:** Implement `BlendReader` over two open `FILE*`/memory-mapped handles and blend in fixed-size chunks (e.g. 1 MB) while ncnn reads sequentially. Keep the fp16 tag state across chunk boundaries. Alternatively pre-blend once into a cached `.bin` keyed by model pair and weight. Apply the same change in `pc/native/ai_desktop.cpp:343`.

**Impact:** Removes one full model size from peak RAM and one full-file copy during open; important for Detail+Grain and the 33 MB variants.

**Effort:** M

---

## 6. Hand the GPU probe's model to the real operation

**File:** `shared/kotlin/app/absentmotion/ai/AiDevice.kt:218`

**Problem:** `probeGpu()` opens the model with `AiNet.open(...).use { ... }`, runs one tiny inference, and closes it. The calling operation (`AiEnhance.image` line 273/282, `AiEnhance.run` 318-319, `AiSmooth.open` 47-48, `BestCutout.run` 92/100) then calls `AiNet.open()` again. The first GPU use per model therefore loads weights and builds pipelines twice.

**Fix:** Return the open probe `AiNet` from `probeGpu()` (or put it in a one-shot per-model slot) and let the caller lease it for the real work. If the probe exceeds `PROBE_MS`, keep the async result and hand the finished net to the next caller instead of discarding it.

**Impact:** Eliminates one full model load per model per device on first GPU use; combined with point 1 it disappears entirely.

**Effort:** M

---

## 7. Stop re-hashing installed model files in `download()`

**File:** `shared/kotlin/app/absentmotion/ai/AiModels.kt:123`

**Problem:** Every `download()` call hashes each already-present file (`target.inputStream().use(CaptionModel::sha256)`) before deciding it is complete. Download is called by `BestCutout.install`, `AiSmooth.download`, and the enhancement path on retries or quality changes, so a 65–102 MB file can be fully read just to confirm it exists.

**Fix:** Trust `length() == bytes` plus the verification stamp written on download (point 2). Only hash when the length differs, the stamp is missing, or an explicit repair is requested.

**Impact:** Removes full-file hashes from retry/quality-switch paths; keeps resume responsive on slow storage.

**Effort:** S

---

## 8. Remove the 8-thread cap on desktop ncnn

**File:** `pc/native/ai_desktop.cpp:318`

**Problem:** Desktop `nativeOpen()` sets `opt.num_threads = std::clamp(ncnn::get_big_cpu_count(), 1, 8)`. On 12–32 thread desktops this leaves half or more of the CPU idle during upscale/inpaint/interpolation, while the Android path (`ai_jni.cpp:267`) uses all big cores.

**Fix:** On desktop use `ncnn::get_cpu_count()` or `std::thread::hardware_concurrency()` (optionally minus one for UI responsiveness) and allow an override. Keep the 8-core cap only where thermal limits justify it on mobile.

**Impact:** Near-linear scaling of CPU inference until memory bandwidth saturates; substantial for DetailMax and LaMa on desktop.

**Effort:** S

---

## 9. Skip or fuse the full-image unpremultiply pass

**File:** `shared/cpp/cutout.cpp:178`

**Problem:** `unpremultiply()` walks every pixel of every cutout input before `netInput()`. Video frames are constructed with `0xFF......` alpha, so `if (a == 255) continue` still reads all pixels and writes nothing; for images it modifies the bitmap in place. `netInput()` then resamples the RGB immediately, so the pass is mostly redundant.

**Fix:** Skip the pass when the source is known opaque (video frames, opaque bitmaps). For transparent images, avoid a separate full pass: either unpremultiply only edge pixels later, or do the `p[c] * 255 / a` correction inside `refine()` at `cutout.cpp:350` where the pixel is actually consumed.

**Impact:** Removes one full-image read/write per cutout frame; at 720p matte that is ~0.5 M pixels and 2 MB of traffic per frame.

**Effort:** S

---

## 10. Replace the O(n·reach) matte growth in `clean()`

**File:** `shared/cpp/cutout.cpp:244`

**Problem:** The two growth passes scan a horizontal and then a vertical window of radius `reach` for every pixel (`for k in lo..hi`), so cost is O(w·h·reach). At 768×768 with `reach ≈ 6` that is roughly 75 M byte tests per processed frame, in addition to the BFS labeling.

**Fix:** Replace the directional window scans with a separable dilation: a sliding-window maximum per row followed by the same per column (monotonic deque or two prefix passes). Alternatively compute one chamfer distance transform and threshold it at `reach`, as `growAndFeather` already does in `ObjectRemoval.kt`.

**Impact:** Reduces the growth stage to O(n); a direct per-frame win in every video background removal.

**Effort:** M

---

## 11. Reuse `refine()` scratch buffers across frames

**File:** `shared/cpp/cutout.cpp:306`

**Problem:** `refine()` allocates `fore`, `back`, and `al` for the whole low-resolution matte, then allocates `Taps rows`, `sums` (`Channels * n * span` floats), and `prod` for every 256-row band on every frame. At 768p each band's `sums` alone is hundreds of KB; the allocator and page faults repeat for every video frame.

**Fix:** Introduce a `Refiner` owned by the model/`runCutout` path that owns `fore`, `back`, `al`, a band `Taps`, `sums`, `prod`, and the `shrink` image buffer. Resize only when width/height change and pass the scratch object into `refine()`.

**Impact:** Removes most per-frame native allocations and page-fault churn in video matte and cutout; smoother frame pacing.

**Effort:** M

---

## 12. Cache the `shrink()` filter weights

**File:** `shared/cpp/cutout.cpp:90`

**Problem:** `shrink()` constructs `Weights across(width, w)` and `Weights down(height, h)` on every call. Each constructor allocates `start`, `count`, and `k` and recomputes the filter table for every output pixel. Video mattes call `shrink()` at a fixed resolution every frame, so identical tables are rebuilt thousands of times.

**Fix:** Cache both `Weights` objects and the `rows` scratch buffer in the per-model refiner keyed by `(width, height, w, h)`. Rebuild only when the source or matte dimensions change.

**Impact:** Removes a per-frame O(w+h) table build and several allocations; small but constant in long video jobs.

**Effort:** S

---

## 13. Reuse the ARGB frame buffer for matte input

**File:** `shared/kotlin/app/absentmotion/ai/VideoBackground.kt:403`

**Problem:** `yuv.argb(w, h, ...)` allocates a fresh `IntArray(w*h)` for every frame even though `Yuv.argbInto()` already exists in the same file (line 101). `uprightMatte()` can then allocate another permuted `IntArray` plus a `ByteArray`, so a 960×960 matte creates several megabyte-sized arrays per frame.

**Fix:** Allocate one `IntArray` and one `ByteArray` per run outside the `reader.read` callback, call `argbInto(reuse, w, h, ...)`, and add an `uprightMatteInto()` variant that writes the rotated ARGB and alpha into caller-provided buffers.

**Impact:** Removes two full-frame allocations per processed frame; less GC and fewer large-object copies over a multi-minute matte.

**Effort:** S

---

## 14. Reuse `encodeMatte` output and distance buffers

**File:** `shared/kotlin/app/absentmotion/ai/MatteRefine.kt:192`

**Problem:** `edgeMap()` allocates `out` and `d` (`ByteArray(n)` each) and calls `spread()` twice. `VideoBackground` calls `encodeMatte(m, w, h)` for every emitted frame (lines 405/410), so at 720p this allocates more than 1 MB of new arrays per frame.

**Fix:** Keep two scratch `ByteArray`s in `MatteSmoother`/`VideoBackground` and add `encodeMatteInto(src, dst, scratch, w, h)`. `spread()` already accepts a destination `d`; only `out` needs to be plumbed through.

**Impact:** Drops per-frame matte-encoding allocations from two full arrays to zero after warm-up.

**Effort:** S

---

## 15. Bulk-read pixels and convert to RGB for background removal

**File:** `android/src/foss/kotlin/app/absentmotion/ai/BackgroundRemoval.kt:107`

**Problem:** `matte()` reads the bitmap one row at a time with `bitmap.getPixels(row, ...)` (height JNI calls) and converts ARGB to RGB with a per-pixel Kotlin loop into a new `ByteArray(w*h*3)`. `withFrameMatte()` repeats the same pattern for every frame at lines 90-94 (desktop copy: `DeskBackgroundRemoval.kt:74` and `88`). At 720p that is 720 JNI calls plus a 2.7 MB allocation per frame.

**Fix:** Read the whole bitmap once with `getPixels(fullIntArray, ...)` or `copyPixelsToBuffer`, then convert in a tight loop; better, add a native entry that takes the `IntArray`/`Bitmap` directly and writes RGB into a reusable direct buffer so no large Kotlin `ByteArray` is created per frame.

**Impact:** Removes hundreds of JNI transitions and one multi-megabyte allocation per video frame; preprocessing stops dominating background removal.

**Effort:** M

---

## 16. Remove the `nativeMatte` input copy and per-frame output allocation

**File:** `shared/cpp/absent_bg_jni.cpp:42`

**Problem:** `nativeMatte()` calls `GetByteArrayElements(rgb)` which may copy the whole `w*h*3` RGB array into native memory, then creates a new `jbyteArray` via `NewByteArray` + `SetByteArrayRegion` (lines 57-58) every frame. Kotlin has already allocated `rgb`, so each frame pays an extra full-input copy plus a fresh alpha array.

**Fix:** Use `GetPrimitiveArrayCritical` for the read-only input and let Kotlin pass a preallocated output `ByteArray` filled with `SetByteArrayRegion`, or expose a direct `ByteBuffer` API and return an integer status instead of an array.

**Impact:** Eliminates one input copy and one output allocation per frame; at 360p–720p that is roughly 1–3 MB of copies per frame.

**Effort:** M

---

## 17. Bulk-write the Y plane in `MatteEncoder`

**File:** `shared/kotlin/app/absentmotion/ai/VideoBackground.kt:258`

**Problem:** `MatteEncoder.write()` writes the Y plane with `y.put(base + col * pixelStride, ...)` per pixel (518 k indexed puts at 720p) and rewrites both U/V planes with 128 for every pixel every frame (another 259 k puts). Indexed `ByteBuffer.put` includes bounds checks and cannot be vectorized.

**Fix:** Build one row in a reusable `ByteArray` of `matteLuma` values, then `y.position(base)` and `y.put(row, 0, width)` when `pixelStride == 1` (fallback otherwise). Write U/V with bulk `put` over contiguous ranges, or configure `COLOR_FormatYUV420Planar` and fill whole planes with `Arrays.fill`.

**Impact:** Removes tens of millions of per-pixel buffer calls for a multi-minute 720p matte; the encoder feed stops being a bottleneck.

**Effort:** M

---

## 18. Avoid the two full bitmap rotations in `BestCutout`

**File:** `shared/kotlin/app/absentmotion/ai/BestCutout.kt:98`

**Problem:** `stored.turned(turn)` materializes a rotated full-size Bitmap (getPixels + new `IntArray` + createBitmap + setPixels) before inference, and line 105 materializes another rotated bitmap back. For a 12 MP image this adds two ~48 MB `IntArray`s and two extra bitmaps on top of the decode.

**Fix:** Keep the decoded bitmap in stored orientation and pass `turn` into the native cutout so `netInput()` samples rotated coordinates; rotate only the low-resolution alpha with the existing `Cutout.turned()` and write the result with the original orientation metadata. If materialization is unavoidable, reuse one source/target bitmap pair.

**Impact:** Removes two full-image rotations and ~100 MB of transient memory for large cutouts; faster and much less OOM-prone.

**Effort:** M

---

## 19. Hoist the result plane pointers in `nativeUpscale`

**File:** `shared/cpp/ai_jni.cpp:387`

**Problem:** `const ncnn::Mat plane = result.channel(c)` is executed inside the per-pixel `for (c)` loop. Each evaluation constructs a `Mat` (refcount atomics) and reloads the channel pointer. For a 256×256 tile at 4× output that is 3 × 256 × 256 `Mat` constructions per tile.

**Fix:** Hoist `const float* p0 = result.channel(0); p1 = result.channel(1); p2 = result.channel(2);` before the `y/x` loops, and average all three channels in one pass over the same `dy/dx` window. Mirror in `pc/native/ai_desktop.cpp:442`.

**Impact:** Removes millions of refcount operations and redundant pointer loads per tile; the output conversion becomes cache-friendlier.

**Effort:** S

---

## 20. Fast-path the interior of `fillRgb`

**File:** `shared/cpp/ai_jni.cpp:166`

**Problem:** `fillRgb()` computes `std::clamp(x0 + x, 0, width - 1)` and `std::clamp(y0 + y, 0, height - 1)` for every pixel of every channel. Interior tiles, which are the vast majority, never need clamping but still pay two branches and a clamp per sample.

**Fix:** Split each row into left-border, interior, and right-border spans; direct-index the interior (`row + x0 + x`) and fill out-of-image rows by edge replication once. Apply the same change in `pc/native/ai_desktop.cpp:202`.

**Impact:** Removes two clamp/branch evaluations per sample in the hottest tile-conversion loop; measurable for 4× upscales with many tiles.

**Effort:** S

---

## 21. Copy each interpolation input once

**File:** `shared/cpp/ai_jni.cpp:438`

**Problem:** `nativeInterpolate()` reads both input arrays through `Pixels`/`GetPrimitiveArrayCritical` in `boxDown()` (lines 422-426), then reads both fully again with `GetIntArrayRegion` at lines 438-439 to build the `a`/`b` vectors used by `warpPixel()`. That is two extra full-frame copies per interpolated frame.

**Fix:** Copy each input once into `std::vector<uint32_t>` (or pin once) before `boxDown()`, use that vector for both downscaling and warping, and delete the later `GetIntArrayRegion`. Change `boxDown()` to accept `const uint32_t*`. Mirror in `pc/native/ai_desktop.cpp:495-497`.

**Impact:** Removes 2 × w·h × 4 bytes of copying per interpolated frame; at 1080p roughly 16 MB of avoidable memory traffic per frame.

**Effort:** S

---

## 22. Thread the desktop warp loop in `nativeInterpolate`

**File:** `pc/native/ai_desktop.cpp:526`

**Problem:** The warp/alpha loop has a threaded band implementation for Android (`pthread_create`, lines 528-541), but desktop compiles `#ifdef AM_DESKTOP rows(0, height);`, so the per-pixel bilinear warp runs on one thread even on many-core desktops.

**Fix:** Replace the desktop branch with `std::thread` or `std::async` bands using the same `rows(from, to)` lambda, sized to hardware concurrency; `ncnn::ParallelFor` or OpenMP is already linked on desktop and can be used instead.

**Impact:** Near-linear speedup of the post-network warp, which often dominates RIFE cost at high resolution on desktop.

**Effort:** S

---

## 23. Keep Vulkan blob/staging allocations across frames

**File:** `shared/cpp/ai_jni.cpp:515`

**Problem:** After every `nativeCutout` call, `m->blobVk->clear()` and `m->stagingVk->clear()` free all Vulkan blob and staging allocations. Video matte calls `nativeCutout` once per frame, so the next frame reallocates the same buffers. The same pattern appears in `nativeInpaint` (lines 338-341) and `nativeInterpolate` (lines 432-435).

**Fix:** Keep allocator contents for the model lifetime and reuse them when input dimensions match; clear only on close, on a `-3` GPU failure, or when the frame size changes. Add an explicit trim hook for memory pressure.

**Impact:** Removes per-frame Vulkan allocation churn; large win for 30 fps video matte/inpaint on mobile GPUs.

**Effort:** M

---

## 24. Batch the denoise JNI calls

**File:** `shared/cpp/denoise_jni.cpp:66`

**Problem:** `nativeModelProcess()` allocates a new `jfloatArray(480)` per 10 ms hop and copies 480 floats in and out. A 5-minute 48 kHz clip is 30,000 calls: 30,000 JNI array allocations and about 28.8 M floats copied in each direction.

**Fix:** Add a direct-buffer API (`nativeModelProcessBuffer(handle, FloatBuffer in, FloatBuffer out, int frames)`) or accept a reusable Kotlin `FloatArray` and fill it in place. Process several hops per JNI call (e.g. 4096 samples) inside native.

**Impact:** Removes most JNI transitions and allocations; noise reduction becomes compute-bound instead of call-bound.

**Effort:** M

---

## 25. Marshal desktop cutout pixels once, in place

**File:** `pc/native/ai_desktop.cpp:604`

**Problem:** `nativeCutoutPixels()` converts `IntArray` → `std::vector<jint> argb` → `std::vector<uint8_t> rgba`, runs the model, then converts `rgba` back to `argb` and calls `SetIntArrayRegion`. That is three full-image copies plus two channel-shuffle passes per cutout, while the Android path works directly on locked bitmap pixels.

**Fix:** Pin the `jintArray` with `GetPrimitiveArrayCritical` and treat it as RGBA/BGRA in place (as `nativeCutout` does on Android), or do one `GetIntArrayRegion` into an RGBA buffer and one `SetIntArrayRegion` back. Drop the intermediate `jint` vector.

**Impact:** Cuts desktop cutout preprocessing memory traffic by roughly 3× (about 48 MB for a 4 MP image) and removes two full-frame loops.

**Effort:** M

---

## 26. Open the Whisper model once for all caption windows

**File:** `shared/kotlin/app/absentmotion/ai/Captions.kt:516`

**Problem:** `Whisper.transcribe()` calls `nativeOpen(model.path, heads)` and `nativeClose()` for every invocation. `recogniseCaptions()` invokes it once per 10-minute window (lines 238-245), so a 1-hour video loads and initializes the Whisper model six times. The precision model is 874 MB, making each load a major I/O and memory operation.

**Fix:** Open one Whisper handle per `recogniseCaptions()` call and pass it to every window; clear/reset decoder state between windows if required. Alternatively keep a per-model context in a small pool keyed by model path and heads.

**Impact:** Removes N−1 full model loads; for long or precision caption jobs this is the largest latency win in the caption path.

**Effort:** M

---

## 27. Stream speech PCM instead of allocating the whole window

**File:** `shared/kotlin/app/absentmotion/ai/Captions.kt:275`

**Problem:** `speechPcm()` allocates a `FloatArray` for the whole window: 10 minutes at 16 kHz is 9.6 M floats (38 MB). `Whisper.nativeRun()` then copies it again into `std::vector<float>` (`whisper_jni.cpp:97`), peaking around 77 MB before the model is counted.

**Fix:** Transcribe in 30–60 second chunks with overlap and stitch the words, or pass a direct `FloatBuffer` to native and avoid the copy. `speechChunks()` already streams; `recogniseCaptions()` only needs to feed Whisper incrementally.

**Impact:** Cuts peak caption memory by about 2× and decouples window size from available heap; also gives finer progress updates.

**Effort:** M

---

## 28. Use big-core count for Whisper threads

**File:** `shared/cpp/whisper_jni.cpp:72`

**Problem:** `p.n_threads = std::clamp(std::thread::hardware_concurrency(), 1, 8)` counts little cores on big.LITTLE Android, so ggml can schedule work on slow cores. The AI nets already use `ncnn::get_big_cpu_count()` (`ai_jni.cpp:258`), but Whisper does not.

**Fix:** Use the big-core count (via `ncnn::get_big_cpu_count()`, or by reading `cpuinfo_max_freq` clusters) capped by `hardware_concurrency()`, and expose an override. On desktop use performance cores.

**Impact:** Faster Whisper encode/decode on asymmetric CPUs without raising the power budget; likely double-digit percent on mid-range phones.

**Effort:** S

---

## 29. Index 4-grams in `dropRepeats`

**File:** `shared/kotlin/app/absentmotion/ai/Captions.kt:428`

**Problem:** For each squeezed run, `dropRepeats()` scans the entire transcript for matching 4-grams: `(0..keys.size - 4).any { ... keys.subList(m, m + 4) == gram }`. With 10 k words and many runs this is O(n²), and it allocates a subList per comparison; long videos spend seconds here after transcription.

**Fix:** Build a `HashMap<QuadKey, IntArray/LongArray>` of 4-gram positions once using a rolling hash of the four `wordKey` strings. For each run, look up only positions within `REPEAT_WINDOW_MS` and compare strings only on hash hits.

**Impact:** Turns caption post-processing from quadratic to near-linear; removes a hidden CPU spike on long clips.

**Effort:** M

---

## 30. Reuse face-detection bitmaps and skip redundant detection

**File:** `shared/kotlin/app/absentmotion/ai/AiEnhance.kt:201`

**Problem:** `FaceWork.detect()` runs for every frame and each time creates a full ARGB `Bitmap` from the frame, a scaled bitmap, a rotated bitmap, and an RGB_565 copy (lines 201-205), then constructs a new `FaceDetector`. At video rates this is four large allocations per frame plus a full-image color conversion.

**Fix:** Keep reusable `Bitmap`/`IntArray`/`FaceDetector` instances in `FaceWork`; run detection every N frames (e.g. 3–5) when tracks are stable, and only on the downscaled image. Use a matrix only when `turn != 0`, and reuse the RGB_565 buffer.

**Impact:** Removes the dominant cost in Faces mode; skipping two-thirds of detections and eliminating allocations can substantially cut processing time.

**Effort:** M

---

## 31. Avoid ARGB↔RGB conversion passes in desktop rewrite

**File:** `pc/src/standins/kotlin/app/absentmotion/ai/DeskAiVideo.kt:51`

**Problem:** Desktop rewrite converts each frame RGB bytes → ARGB `IntArray` (line 65), passes it to `work.frame`, then converts ARGB back to RGB bytes (lines 51-55) before writing. That is three full-image conversions per frame plus the `encoded` buffer.

**Fix:** Extend `FrameSinkSpec`/`MediaEngine` to accept `rgba` or raw ARGB int frames end-to-end, or move the RGB↔ARGB conversion into the native frame sink. Keep one `IntArray` and write its bytes directly if the sink accepts `rgb32`.

**Impact:** Removes two full-frame passes per frame on desktop enhance/remove; large for 4K frames (~25 MB each).

**Effort:** M

---

## 32. Pool the per-frame arrays in `ObjectRemoval.frames`

**File:** `shared/kotlin/app/absentmotion/ai/ObjectRemoval.kt:425`

**Problem:** Each frame allocates `painted.copyOf()` (line 405), `resample` output, `growAndFeather` `ByteArray` + `ShortArray` (lines 103/112), `CleanPlate.background`'s `BooleanArray`/`ByteArray`/`IntArray` (lines 339-347), `argb.copyOf()` (line 425), and another `blendFill` window. At video rates this is tens of MB/s of garbage.

**Fix:** Hoist a `FrameScratch` in the `FrameWork` closure holding `painted`, `raw`, `alpha`, `out`, `unseen`, `hole`, and `fill` sized once; add in-place `growAndFeatherInto`/`backgroundInto` variants. Track painted-stroke and hole bounds while painting to avoid full `holeBounds` scans.

**Impact:** Removes most per-frame allocations and full-image scans in video object removal; lower GC pauses and OOM risk on long clips.

**Effort:** M

---

## 33. Do not hold a batch of ARGB frames in `rewriteVideo`

**File:** `shared/kotlin/app/absentmotion/ai/AiVideo.kt:257`

**Problem:** `rewriteVideo()` reads a whole batch of stamps into `ArrayList<Pair<Long, IntArray>>`, calling `yuv.argb(...)` for every frame before processing any of them. `enhanceBatch` allows up to 8 frames; at 1080p that is ~66 MB of live ARGB arrays plus decoder buffers, and the first inference waits for the whole batch.

**Fix:** Process each frame immediately after it is decoded, keeping `reader.read()`'s batch only as an internal decode window. Or cap the batch by bytes (e.g. 1/16 of heap) and release each `IntArray` right after `work.frame()`.

**Impact:** Cuts peak memory by up to 8× and starts inference earlier; less GC pressure and fewer OOM kills on 4K.

**Effort:** S

---

## 34. Bulk-write PCM samples in noise reduction

**File:** `shared/kotlin/app/absentmotion/ai/NoiseReduction.kt:76`

**Problem:** The decode loop calls `pcm.writeFloat(...)` once per sample (also for gap silence at line 71 and cleaned output at line 98). For 5 minutes of 48 kHz stereo that is 28.8 M `writeFloat` calls, each doing a 4-byte big-endian conversion and buffer checks. This can cost more than RNNoise itself.

**Fix:** Fill a reusable `FloatArray`/`ByteArray` block (e.g. 4096 samples), convert once with `ByteBuffer.asFloatBuffer().put()`, and write the block. Do the same for the mixed output using a `ShortArray`/`ByteBuffer`.

**Impact:** Removes tens of millions of per-sample calls; decode/encode phases stop dominating short clips.

**Effort:** S

---

## 35. Collapse the noise-reduction temp-file pipeline

**File:** `shared/kotlin/app/absentmotion/ai/NoiseReduction.kt:47`

**Problem:** `run()` always decodes the entire source to `ai-input-*.pcm`, resamples to 48 kHz and writes `ai-clean-*.pcm`, then resamples back and re-reads the original PCM for the wet mix. For a 5-minute 48 kHz stereo clip that is about 115 MB of temp files, three full disk passes, and two resampler runs even when `rate == 48000` (where no resampling is needed).

**Fix:** When `chunk.rate == 48000`, feed `PcmDecoder` chunks directly to the denoiser and write the WAV in one pass, using a ring buffer for the engine delay. Use the temp-file path only for non-48 kHz sources, and mix dry/wet from a small ring buffer instead of re-reading the decoded file.

**Impact:** Roughly halves disk I/O and removes both resampling passes for the common 48 kHz case; large for long recordings and low-end storage.

**Effort:** L
