1. **Share one decoder session per source URI instead of one per layer**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/media/VideoLibrary.kt:67`, `:117`, `:218`; `shared/cpp/engine.cpp:355`, `:362`
   - **Problem:** `sessions` is keyed by layer id, so two layers using the same clip each create their own `VideoDecoder` (MediaExtractor + MediaCodec + ImageReader), decode the same PTS independently, and import the same frame under different layer keys. Split-screen or repeated clips multiply codec instances, decode work and GPU memory.
   - **Fix:** Key sessions by resolved source (`uri`, file version, proxy/original choice), refcount the layers that use them, and fan one decoded frame out to every layer id. Keep `fPictures` per layer, but key the engine's imported-texture cache by hardware-buffer id so the second layer reuses the same SkImage.
   - **Impact:** high
   - **Effort:** L

2. **Decode preview frames directly into an engine-owned texture**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:121-125`; `android/src/main/kotlin/app/absentmotion/media/VideoLibrary.kt:393-395`
   - **Problem:** Every preview frame travels decoder → ImageReader → AHardwareBuffer → JNI → Skia import, including image acquisition, crop metadata and buffer lifetime bookkeeping. The decoded frame is already on the GPU, so the intermediate reader adds latency and memory pressure.
   - **Fix:** Configure MediaCodec with an engine-owned `SurfaceTexture`/`Surface` backed by an external OES or Vulkan texture and sample that texture directly when drawing the layer. Keep the ImageReader path only for export/AI consumers that need CPU pixels.
   - **Impact:** high
   - **Effort:** L

3. **Keep a warm sharp decoder instead of reopening one for every paused still**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/media/VideoLibrary.kt:214-215`, `:257-261`, `:358-361`, `:412`
   - **Problem:** With a proxy, a second full-resolution `VideoDecoder` is created after 200 ms of idle and then torn down 1.5 s after the full frame. Scrubbing with pauses longer than 1.5 s recreates a MediaCodec, an ImageReader and an extractor for every still, and each visible layer can hold its own full-res decoder.
   - **Fix:** Keep one sharp decoder per source in a small LRU (or for the session lifetime), and close it on source/scene change, `hold()`, or memory trim instead of on a 1.5 s timer.
   - **Impact:** medium
   - **Effort:** M

4. **Reuse the main decoder's frames for AI interpolation instead of decoding twice**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/media/VideoLibrary.kt:441-447`, `:518-529`
   - **Problem:** `mixed()` decodes `a`/`b`/`before`/`after` on the main decoder and imports them, then `aiFrame()` opens a separate `FrameReader` on the same file and decodes `a` and `b` again into YUV, converts them to `IntArray`, and copies each into a new Bitmap. The same source frames are decoded twice and copied three times.
   - **Fix:** Expose the YUV/ARGB of already-decoded frames from `VideoDecoder`/`FrameReader` (or a shared PTS cache) and pass the `IntArray` directly to `AiSmooth.between`; avoid the `Bitmap.createBitmap` copy on the AI path.
   - **Impact:** high
   - **Effort:** M

5. **Cache decoded PTS for backward seeks instead of re-decoding the GOP**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:150-152`, `:216-228`
   - **Problem:** Every backward request flushes the codec and seeks to the previous sync sample. A one-frame back-step on a 2 s-GOP proxy decodes up to 60 frames again, so arrow-key scrubbing is O(GOP) per step.
   - **Fix:** Keep a small ring of decoded frames (or one GOP of AVFrames/hardware buffers) in `VideoDecoder`/native and return a hit without touching MediaCodec; fall back to the flush+seek path only on a ring miss.
   - **Impact:** high
   - **Effort:** L

6. **Use MediaCodec.flush() in reposition instead of stop/configure/start**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:217-222`
   - **Problem:** `flushable` is only set after the first output buffer or format change, so a seek immediately after starting takes the `stop()` → `configure()` → `start()` path. That tears down codec state and costs tens of milliseconds even though `flush()` is valid in the Executing state.
   - **Fix:** Flush whenever `queued` is true, set `flushable` on a successful `start()`, and reserve stop/configure/start for surface or format changes.
   - **Impact:** medium
   - **Effort:** S

7. **Drain all free input buffers before waiting for output**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:157-172`
   - **Problem:** The loop queues at most one sample via `dequeueInputBuffer(0)` and then waits up to 5 ms in `dequeueOutputBuffer(5_000)`. A 60 fps 4K stream needs roughly one sample every 16 ms and decoders usually want several inputs queued, so the codec can starve while the loop sleeps on output.
   - **Fix:** Loop `dequeueInputBuffer(0)` until it returns `< 0`, queue every available sample, and only then call `dequeueOutputBuffer` with a larger timeout (or move to async mode).
   - **Impact:** medium
   - **Effort:** S

8. **Give the ImageReader enough buffers and stop treating one poll miss as a lost position**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:79`, `:121`, `:230-238`
   - **Problem:** `MAX_IMAGES = 3` is the minimum for a surface pipeline; when `current` plus queued images occupy all slots the decoder stalls. `show()` polls for up to 2 s and on failure sets `positioned = false`, forcing a full seek on the next request even when only one buffer arrived late.
   - **Fix:** Allocate 4–6 images, keep the last good frame and retry once with a short deadline before invalidating the position, and signal completion from the ImageReader listener instead of polling.
   - **Impact:** medium
   - **Effort:** M

9. **Make the soft-decode path suspend instead of runBlocking per frame**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:246-249`
   - **Problem:** Each software frame creates a `runBlocking` event loop and a new `StopReading` context, then drives `DesktopFrameInput.read` synchronously. That blocks the `VideoLibrary` worker and allocates coroutine machinery once per frame.
   - **Fix:** Make `VideoDecoder.frame` suspend (its callers already run in coroutines), call `source.read` directly, and hoist the `StopReading` context to the session.
   - **Impact:** medium
   - **Effort:** S

10. **Open the demuxer and track index once per media instead of three or four times**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:87-88`, `:119`, `:124`; `shared/kotlin/app/absentmotion/media/FrameReader.kt:54-58`; `shared/kotlin/app/absentmotion/media/MediaBackend.kt:50-56`, `:104-110`
   - **Problem:** Each `VideoDecoder` opens `openDemuxer`, may probe `MediaBackend.ffamp` (system extractor plus FFamp when the FFamp preference is off), opens `VideoSources.timestamps` (another FFamp source and full sample table), and calls `ffamp.softFrames` (another FFamp source plus `systemDecodes`); `FrameReader` repeats the pattern. A clip pays 3–4 file handles/tables and several codec-list scans before its first frame.
   - **Fix:** Build one `VideoSource` object (demuxer, track format, timestamps, sync list, soft-capability) and pass it into decoder/reader sessions; probe the soft decoder only after a system decoder failure or for known unsupported codecs.
   - **Impact:** high
   - **Effort:** M

11. **Cache MediaCodec decoder-name resolution**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:32-44`, `:51`
   - **Problem:** `decoderNames()` constructs `MediaCodecList(REGULAR_CODECS)`, filters every codec, and calls `getCapabilitiesForType()`/`isSizeSupported()` per codec on every decoder open; `MediaBackend.systemReads` also calls it. Codec capabilities are static for the process.
   - **Fix:** Memoize the name list and `findDecoderForFormat` result per (mime, width, height, secure/tunnel flags) in a process-wide map, and invalidate only on an explicit codec reset.
   - **Impact:** medium
   - **Effort:** S

12. **Use the sync index to decide forward seeks**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:152`, `:224`; `shared/kotlin/app/absentmotion/media/VideoSources.kt:21`, `:72-77`
   - **Problem:** Repositioning triggers on a fixed 1 s forward threshold and always uses `SEEK_TO_PREVIOUS_SYNC`. With a 10 s GOP, advancing 1.1 s from mid-GOP seeks back to the GOP start and re-decodes about 6 s instead of continuing; with dense keyframes the code under-seeks.
   - **Fix:** Expose keyframe positions from `VideoSources`, compare `wanted - currentPts` with the distance from the previous sync to `wanted`, and only seek when the keyframe jump is cheaper; otherwise continue decoding forward.
   - **Impact:** high
   - **Effort:** M

13. **Stop re-seeking on every backward tracking batch**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/MotionTrack.kt:140-157`, `:183-185`, `:331-332`; `shared/kotlin/app/absentmotion/media/FrameReader.kt:95-101`
   - **Problem:** `TrackRange.Backward`/`Whole` emits descending PTS; `trackFrames` chunks it into 24-frame batches, sorts each batch ascending, and calls `FrameReader.read`. Because the next batch starts below `lastPts`, `FrameReader` flushes and seeks to a previous keyframe for every batch, re-decoding the same GOP repeatedly.
   - **Fix:** Add a reverse-read mode that decodes one GOP forward into a ring and walks it backward, or keep a per-run decoder positioned at the GOP end and feed batches in decode order; do not feed a descending stream through the forward-only `FrameReader`.
   - **Impact:** high
   - **Effort:** M

14. **Cache FFamp track metadata and sample tables**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/ffamp/Ffamp.kt:69`, `:152-158`; `shared/cpp/ffamp_jni.cpp:105-106`, `:131-146`
   - **Problem:** Every `FfampSource.info()` calls `track()`, which scans all samples for the largest one and allocates a 21-element array; `format()` rebuilds a `MediaFormat` and copies CSD; `Table` allocates pts/sizes/syncs plus three temporary vectors each time a track is selected. `first()`, `format()` and `FfampRetriever.scaledFrame` call `info()` repeatedly.
   - **Fix:** Compute and cache `info`, `MediaFormat` and CSD per (source, track), precompute the largest sample during the table build, share one `Table` per selected track, and fill the Java arrays directly without temporary vectors.
   - **Impact:** medium
   - **Effort:** M

15. **Stop copying every soft-decoded frame through a Java direct buffer**
   - **Evidence:** `shared/cpp/ffamp_jni.cpp:196-211`; `android/src/main/kotlin/app/absentmotion/ffamp/Ffamp.kt:349-372`
   - **Problem:** Each frame is copied I420 from the native `ready` deque into a direct ByteBuffer, sliced into three planes, and then read again by `SoftFrame`/`picture()`. A 4K I420 frame is about 12 MB per copy per frame.
   - **Fix:** Expose a native picture handle/AHardwareBuffer from `videoTake`, or add a native `pictureFromVideo(video, wanted)` that converts directly from the native frame into the pooled output; remove the Java buffer round trip.
   - **Impact:** high
   - **Effort:** L

16. **Pool the AHardwareBuffers and vectorize YUV→RGBA in picture()**
   - **Evidence:** `shared/cpp/ffamp_jni.cpp:254-282`
   - **Problem:** Every call allocates and locks an RGBA AHardwareBuffer and converts with a scalar per-pixel loop that executes `std::clamp` three times per pixel. At 1080p that is about 2 million iterations plus an allocation per frame.
   - **Fix:** Keep a small buffer pool keyed by (width, height) and reuse it; convert rows with libyuv `I420ToABGR` (NEON) or a fixed-point integer kernel through the locked pointer; recycle the buffer in `SoftFrame.close`.
   - **Impact:** high
   - **Effort:** M

17. **Avoid the extra sample copy in FfampNative.read for non-4-byte NAL lengths**
   - **Evidence:** `shared/cpp/ffamp_jni.cpp:158-163`
   - **Problem:** When `nalLengthSize` is 1–3, the function allocates a `std::vector` copy of the whole sample and then converts length prefixes to start codes in the destination; every sample pays a heap allocation and an extra pass.
   - **Fix:** Convert in place from the end of the buffer (each 4-byte start code replaces a shorter length field safely backwards), or read directly into a scratch buffer with 3 bytes of headroom; keep the 4-byte fast path.
   - **Impact:** low
   - **Effort:** S

18. **Do not blit full-size imported frames to RGBA in Graphite**
   - **Evidence:** `shared/cpp/engine.cpp:909-1040`; `shared/cpp/engine.cpp:841-859`
   - **Problem:** `importFrame` already builds a Vulkan texture with YCbCr conversion info for BT.601/709/2020, but `copyFrame` returns the imported image early only when `converted` is true (the GL path). On Graphite every frame, even full-crop/no-scale, is drawn into a new RGBA render target before use.
   - **Fix:** When the crop covers the full image, `fit == 1` and the frame is not raw YUV, return the imported YCbCr image directly and let Skia's sampler convert; copy only for crop/scale or when conversion support is missing.
   - **Impact:** high
   - **Effort:** M

19. **Remove the per-frame CPU/GPU sync in copyFrame and releaseImported**
   - **Evidence:** `shared/cpp/engine.cpp:1041-1053`, `:901-903`
   - **Problem:** Every Graphite frame copy does `insertRecording` + `submit(SyncToCpu::kYes)`, and `releaseImported` then submits a barrier and calls `vkQueueWaitIdle`. That serializes CPU and GPU once per displayed video frame and blocks the render thread on the queue.
   - **Fix:** Submit asynchronously, attach a fence/finished-proc that returns the AHardwareBuffer to the producer when the GPU completes, and batch deferred releases at frame boundaries; never call `vkQueueWaitIdle` on the hot path.
   - **Impact:** high
   - **Effort:** L

20. **Reuse render targets instead of allocating one per video frame**
   - **Evidence:** `shared/cpp/engine.cpp:1013-1016`, `:1040`
   - **Problem:** `copyFrame` creates a new `SkSurface::RenderTarget` (and `makeImageSnapshot`) for each frame; the Ganesh path uses `Budgeted::kNo`, so every frame allocates an uncompressed texture that is discarded after import.
   - **Fix:** Keep a small pool of `SkSurface`s keyed by (width, height, alpha), reuse them across frames, and clear or fully cover before drawing; alternatively draw into a persistent layer texture.
   - **Impact:** medium
   - **Effort:** M

21. **Give decoder-side caches a real byte budget and trim them**
   - **Evidence:** `shared/cpp/engine.cpp:1134-1145`, `:1450-1455`, `:362-371`
   - **Problem:** `heldMegabytes()` only walks `fVideoFrames`, `fPictures` and `fMosh` to log; nothing enforces a cap, and `trim()` clears flows/uploads/imported but not interpolated source frames or per-layer pictures. Many smoothed layers can pin hundreds of MB through memory-pressure events.
   - **Fix:** Maintain running byte counters on insert/erase, set a budget from the GPU/process memory class, evict least-recently-used `fVideoFrames`/`fPictures`/trails when over budget, and drop interpolation frames first in `trim()`.
   - **Impact:** medium
   - **Effort:** M

22. **Reuse the GL YUV target texture and stop resetting the GL context per frame**
   - **Evidence:** `shared/cpp/gl_yuv.cpp:153-157`, `:208-211`, `:220-222`
   - **Problem:** Each converted frame allocates a new RGBA texture (`glGenTextures` + `glTexStorage2D`), attaches it to the FBO, wraps it in a new `SkImage`, and calls `context->resetContext()`, which discards Skia's cached GL state. At 60 fps this is constant texture allocation and state invalidation.
   - **Fix:** Keep a ring of RGBA textures/FBOs keyed by size and wrap them with `BorrowTextureFrom` plus a release proc, or render into a persistent surface and snapshot; restore the few changed GL states instead of calling `resetContext()`.
   - **Impact:** high
   - **Effort:** M

23. **Encode automatic preview frames as JPEG, not PNG**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:413`, `:526-531`
   - **Problem:** The automatic preview cache compresses every captured frame with `Bitmap.CompressFormat.PNG`, which is an order of magnitude slower than JPEG and produces much larger records, filling the byte budget sooner. These are disposable screen-sized previews, not deliverables.
   - **Fix:** Call `encode(pixels, cell)` (JPEG quality 85) for the automatic cache too, or use a fast lossless codec only for pixel-art/low-divisor modes; keep PNG for explicit exports.
   - **Impact:** high
   - **Effort:** S

24. **Skip the checkerboard flatten pass for opaque previews**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:89-107`, `:413`, `:527`
   - **Problem:** `flattenOnChecker` scans all `width * height` pixels and tests alpha even when the scene background is opaque or the source has no alpha; at 1080p that is 2 million alpha loads and branches per frame before encoding.
   - **Fix:** Have the engine report whether the captured frame can contain transparency (scene background alpha plus layer alphas) and bypass `flattenOnChecker` when opaque; otherwise scan only the rows covered by a precomputed alpha mask.
   - **Impact:** medium
   - **Effort:** S

25. **Evict frame-store records in bulk to the required byte target**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:415`, `:149-157`
   - **Problem:** `while (!built.put(frame, stored)) if (!built.evictFarther(at, frame)) ...` removes exactly one record per attempt, re-locking and re-scanning the `TreeMap` first/last keys for each eviction. When the budget is full, each new frame triggers a long remove/put cycle.
   - **Fix:** Compute the shortfall (`bytes + stored.size - budget`), remove farthest records in one locked pass until enough space is free, then insert once and update `bytes`/`count` once per batch.
   - **Impact:** medium
   - **Effort:** S

26. **Maintain cached run ranges incrementally instead of rescanning the TreeMap**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:159-169`, `:337-339`; `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2368`
   - **Problem:** `runs()` is called from the timeline on recomposition and iterates every cached frame key to rebuild `IntRange`s, allocating a new list each time. A 10k-frame cache costs 10k iterations and allocations per UI update.
   - **Fix:** Maintain a run list or coverage bitset incrementally in `put`/`removeWhere`/`evictFarther`, and return an immutable snapshot invalidated only when `count`/`bytes` change.
   - **Impact:** medium
   - **Effort:** S

27. **Do not hold the FrameStore monitor while reading a frame from disk**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:173-180`
   - **Problem:** `get(frame)` is `@Synchronized` and performs `RandomAccessFile.seek` + `readFully` while holding the store lock; `put`, `removeWhere` and `runs` block for the duration of a disk read, and a slow read stalls the renderer or UI.
   - **Fix:** Copy the offset/size under the lock, release it, then read through a `FileChannel`/`pread` (or a per-file reader lock); use a dedicated decoder reader so writes and reads can proceed concurrently.
   - **Impact:** medium
   - **Effort:** M

28. **Bound the FramePlayer bitmap pool and size prefetch from decode cost**
   - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:52-53`, `:242-252`, `:282-289`
   - **Problem:** `POOL = 5` and `victim()` returns null when every cached frame is recent or within `target..target+AHEAD`; `decode()` still inserts the new frame, so `decoded` can grow past the pool. Prefetch is a fixed two frames regardless of frame size, fps or decode time, so playback can outrun it and then stall.
   - **Fix:** Enforce a hard cap by evicting the farthest frame even if it is inside the protected window, and derive `AHEAD` from a running decode-time estimate (`fps * decodeMs`) capped by memory; optionally decode on two threads.
   - **Impact:** medium
   - **Effort:** M

29. **Keep keyframe positions from the single VideoSources index pass**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoSources.kt:25-46`; `shared/kotlin/app/absentmotion/tools/MediaTools.kt:166-187`
   - **Problem:** `VideoSources.index` already walks every sample and collects `syncs`, but stores only `longestSyncGap`; `keyframeTimes()` then opens another `MediaExtractor` and walks the entire track again for the same flags. Trimming, export and proxy decisions repeat this per request.
   - **Fix:** Store the sorted sync PTS array in `Index`, expose `VideoSources.keyframes(context, uri)`, and delete the second extractor walk; use the same data for proxy `needs()` and seek decisions.
   - **Impact:** medium
   - **Effort:** M

30. **Remove the global thumbnail decode mutex**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:41`, `:82`, `:108`, `:111-129`
   - **Problem:** One process-wide `retrieving` mutex serializes every timeline strip, picker still (`videoFrameSample`) and `thumbnailsAt` call, even for different URIs. Scrolling several video layers queues their thumbnail work behind one slow decoder.
   - **Fix:** Use a per-URI `Mutex` (or a `Semaphore(2)` concurrency limit), keep one decoder per active strip, and cancel a strip's job when it scrolls out of view.
   - **Impact:** medium
   - **Effort:** M

31. **Vectorize and hoist the Kotlin YUV→ARGB conversion**
   - **Evidence:** `shared/kotlin/app/absentmotion/ai/VideoBackground.kt:98-125`; `shared/kotlin/app/absentmotion/ai/AiVideo.kt:260`
   - **Problem:** `argbInto` performs three `ByteBuffer.get` calls, a float multiply/divide chain, `roundToInt` and a clamp inside `channel()` for every output pixel. That is millions of scalar operations per AI frame, and `argb()` also allocates a new `IntArray` per frame.
   - **Fix:** Precompute integer BT.601/709/2020 coefficients and 256-entry Y/U/V tables once, hoist the source row/column scaling out of the inner loop, write with integer shifts, and reuse an output `IntArray` per consumer.
   - **Impact:** high
   - **Effort:** M

32. **Cache GL attribute and uniform locations in ProxyGl**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:803-814`
   - **Problem:** `paint()` calls `glGetAttribLocation` and `glGetUniformLocation` four times per frame. These are driver queries that can round-trip and synchronize, and proxy transcoding calls `paint()` for every output frame.
   - **Fix:** Query `corner`, `transform`, `across` and `down` once after linking in the constructor and store them as fields; reuse the same locations for every draw.
   - **Impact:** medium
   - **Effort:** S

33. **Avoid scanning the whole range in shownFrom before transcoding**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:512`, `:729-733`
   - **Problem:** When transcoding a trimmed range, `shownFrom` advances the extractor through every sample up to `endUs` just to find the first visible PTS, then seeks back to `startUs`. For a long trimmed clip this walks thousands of samples before decoding a frame.
   - **Fix:** Use the sync/sample table (`Ffamp Table` or the new VideoSources index) to binary-search the first sample at or after `startUs`, decode from the previous sync, and derive the first shown PTS from the first decoded buffer; or skip the pre-scan when `startUs` equals a keyframe.
   - **Impact:** medium
   - **Effort:** M

34. **Stop opening a FrameGrabber just to read rotation and duration**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoMetadata.kt:28-34`; `android/src/main/kotlin/app/absentmotion/ffamp/Ffamp.kt:74-80`
   - **Problem:** `videoDeclaration` already has the selected `MediaFormat` (which carries `KEY_ROTATION` and `KEY_DURATION`), but opens `openGrabber` — a separate FfampSource or MediaMetadataRetriever — to extract the same rotation and duration. Importing a library of videos pays an extra native handle and metadata probe per file.
   - **Fix:** Read `KEY_ROTATION` and `KEY_DURATION` from the format first, and use the grabber only as a fallback when the container omits them or when real rotation metadata disagrees with the track matrix.
   - **Impact:** medium
   - **Effort:** S

35. **Replace Yuv.luma's per-byte ByteBuffer access with bulk row copies**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/Yuv.kt:21-44`
   - **Problem:** `luma()` calls `y.get(at)` once per source sample inside a factor² box filter. With `trackFactor` returning 1 for clips up to 960 px, this loops every pixel of every frame even though the common Y plane has `pixelStride == 1` and can be copied a row at a time.
   - **Fix:** When `yPixel == 1`, copy each needed source row into a reusable `ByteArray` with one bulk `get`, then run the box filter over the array; add a direct crop copy for `factor == 1` and keep integer accumulation. For other strides, de-interleave one row at a time.
   - **Impact:** high
   - **Effort:** M
