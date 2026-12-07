1. **Replace per-export `encoderWorks` probes with a trial encode or cached capability**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:133`, `pc/src/standins/kotlin/app/absentmotion/media/FfampEngine.kt:471-472`, `third_party/FFamp/src/encoders.cpp:72-89`  
   **Problem:** `DeskEncoders.works` calls the JNI `encoderWorks`, which opens the candidate encoder, allocates a full-size I420 black frame, encodes two frames, finishes, and drains packets. `exportVideo` runs this sequentially for each candidate at line 229 before starting the real export, so a 4K export pays an extra encoder initialization and ~12 MB allocation per candidate, often seconds on hardware encoders.  
   **Fix:** Skip the pre-probe and start the real export with the first candidate; catch open/encode failure and fall through to the next encoder. If preflight is required, probe a tiny 64x64/128x128 frame, cache the result per adapter/driver version, and reuse `DeviceReport` instead of re-probing every export.  
   **Impact:** high · **Effort:** M

2. **Rank encoders by measured throughput instead of a hard-coded vendor order**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:113-119`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:229`, `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:110-111`  
   **Problem:** The candidate list is ordered by string (`videotoolbox`, `nvenc`, `qsv`, `amf`, `mf`), and the first one that passes `encoderWorks` wins. On hybrid systems this can pick a slower adapter, an adapter that requires cross-GPU copies, or a hardware encoder with worse throughput than the software encoder at the selected resolution. `DeviceReport`/probe/history data is not consulted.  
   **Fix:** Build the order from measured `ProbeResult`, `ExportTimes` history, and the actual adapter used by the renderer; prefer the same-GPU encoder, then other hardware, then software. Persist the measured encoder identity and fall back to the current list only when no measurement exists.  
   **Impact:** medium · **Effort:** M

3. **Do not cache negative `works` results forever**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:131-135`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:217`  
   **Problem:** `working` is a `ConcurrentHashMap<String, Boolean>` populated with `getOrPut`; a false result caused by a transient GPU-busy/driver-reset state excludes that encoder for the rest of the session. `getOrPut` is also non-atomic, so concurrent size sampling and a real export can launch duplicate probes.  
   **Fix:** Cache only successful probes in a concurrent set. Store failures with a timestamp and failure count (for example retry after 60 seconds or two attempts), keyed by name plus size/fps. Use `computeIfAbsent` when caching successes to make the update atomic.  
   **Impact:** medium · **Effort:** S

4. **Pass the requested audio bitrate when seeding the encoder report**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:121-125`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:151`, `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:145-150`  
   **Problem:** `seedReport` calls `audio(codec)` with the default `kbps = 0`; `aac_mf` is filtered by `kbps in 1..192`, so the seeded `DeviceReport` can contain no AAC encoder on Windows even though `aac_mf` is available and usable below 192 kbps. `DeviceReport.check` then reports AAC audio as unsupported, which forces a fallback or blocks export.  
   **Fix:** Enumerate audio encoders at each supported bitrate (at least 128 and 192 kbps) when seeding, merging duplicate names; or make `audio()` list capabilities independently of bitrate and apply the `aac_mf` bitrate limit only when selecting the encoder.  
   **Impact:** high · **Effort:** S

5. **Expire runtime encoder blacklist entries**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:93-98`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:217`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:325-338`  
   **Problem:** `EncoderTrouble.bad` is a session-wide set. A stall at 4K can blacklist a hardware encoder for all later exports, including smaller sizes where it works, and no timestamp or size context is recorded. Subsequent exports silently use software and become much slower.  
   **Fix:** Key entries by encoder plus width/height/fps (or adapter) and add a TTL/backoff, or clear the entry after a successful export or device reset. Only blacklist after repeated failures at the same settings.  
   **Impact:** medium · **Effort:** S

6. **Keep rendered PCM and progress across encoder retries**  
   **Evidence:** `shared/kotlin/app/absentmotion/export/Exporter.kt:373-389`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:226`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:280`  
   **Problem:** `retryingEncoder` calls `attempt()` again from scratch. Inside the attempt, `exportVideo` calls `writePcm` for the whole timeline again, and its `while (true)` restarts the frame loop after a muxer/encoder failure. A codec failure therefore discards all rendered video and re-synthesizes all audio.  
   **Fix:** Generate PCM once in `Exporter.export` outside the retry lambda and pass the file into `exportVideo`; reuse it across attempts. For encoder fallback, keep the successfully encoded position if the container supports continuation, or at minimum avoid re-probing and re-rendering audio.  
   **Impact:** medium · **Effort:** M

7. **Avoid one full-frame copy per frame in `exportFrame`**  
   **Evidence:** `pc/native/media_ffamp.cpp:483-489`  
   **Problem:** Every frame executes `x.pixels.resize(frameBytes)` and `GetByteArrayRegion` to copy the Java heap frame into a native vector; `encodeBGRA` then converts it again. At 4K this is a 33 MB copy per frame before any encoding work.  
   **Fix:** Pass a direct `ByteBuffer` and use `GetDirectBufferAddress`, or pin the Java array only around the BGRA-to-I420 conversion and release it before calling the encoder. Reuse a native scratch buffer and avoid `resize` when the size is unchanged.  
   **Impact:** high · **Effort:** M

8. **Replace scalar BGRA-to-I420 conversion with a SIMD path**  
   **Evidence:** `third_party/FFamp/src/desktop/video_encode.cpp:75-79`  
   **Problem:** `encodeBGRA` calls `bgraToI420` for every frame, converting each pixel scalar with alpha handling, and resizes the planar buffer on each call. At 4K60 this is hundreds of millions of pixel conversions per second on the CPU before the encoder sees a frame.  
   **Fix:** Use libyuv (`ARGBToI420`/`ABGRToI420`) or FFmpeg swscale with SIMD, or render I420 directly from the engine/Skia. Reuse the planar buffer across frames and skip conversion when the source is already I420.  
   **Impact:** high · **Effort:** L

9. **Use a reusable adaptive frame-buffer pool**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:63-66`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:279`  
   **Problem:** `frameBufferCount` caps at 4 buffers and 192 MiB, and every export attempt allocates 2-4 fresh `ByteArray(width * height * 4)` objects (132 MB at 4K). Java zeroes each new array, the buffers are discarded on retry, and the fixed count ignores encoder latency and available heap.  
   **Fix:** Allocate a per-export or process-wide pool once and reuse it across retries. Choose depth from measured encode latency and `Runtime.maxMemory()` minus render buffers; prefer `allocateDirect` buffers to avoid zeroing and reduce GC pressure.  
   **Impact:** medium · **Effort:** M

10. **Replace 50 ms queue polling with blocking take/put**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:281-282`  
   **Problem:** Every frame handoff does `runInterruptible(Dispatchers.IO)` and a `poll(50 ms)`/`offer(50 ms)` loop. This adds two dispatcher hops per frame and, under backpressure, a 50 ms check cycle; cancellation and stall detection also wait for the poll timeout.  
   **Fix:** Use `queue.take()`/`queue.put()` directly inside `runInterruptible`; they are interruptible and wake immediately when a buffer is freed. Keep the queues on a dedicated blocking dispatcher/thread and check failure/stall only after an interrupt or timeout.  
   **Impact:** medium · **Effort:** S

11. **Lower export threads, not the whole process**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:81-88`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:254-256`, `pc/native/priority.cpp:14-29`  
   **Problem:** On Windows `exportPriority(true)` changes the process priority class to `BELOW_NORMAL`, which also lowers UI/compositor threads. The writer thread is then lowered separately. This makes export slower without giving the UI a relative advantage, and `lowered` creates and joins a fresh thread for every encoder attempt just to open the encoder.  
   **Fix:** Keep the process at normal priority. Apply `SetThreadPriority(THREAD_PRIORITY_BELOW_NORMAL)` only to the draw/encode workers, and open the encoder on the existing writer thread instead of creating `am-export-open`.  
   **Impact:** medium · **Effort:** S

12. **Throttle progress updates from every frame**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:300`, `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:621`  
   **Problem:** `progress(...)` is invoked for every encoded frame; the lambda writes `phase.progress` and `ExportRun.progress` Compose state and feeds `ExportClock.add`. That causes state bookkeeping and possible recomposition at up to 60 Hz for the entire export.  
   **Fix:** Emit only when the percentage changes by at least 0.1% or at a 5-10 Hz cadence, tracking the last emission time; always emit at start and completion. Let the UI animate between updates.  
   **Impact:** medium · **Effort:** S

13. **Stop calling StatFs every 30 frames**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:301`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:219`, `shared/kotlin/app/absentmotion/export/ExportTarget.kt:99-107`  
   **Problem:** `tempExportSpace(result).requireStorage()` builds a new `ExportSpace`, walks parent directories, and calls `StatFs` every 30 frames; `checkStorage()` at the start performs another check. On slow or network volumes this syscall can block the draw loop.  
   **Fix:** Track bytes written in an atomic counter and check free space only every ~5 seconds or 256 MB, reusing the initial `ExportSpace`. Use the known free bytes minus bytes written instead of re-walking parents.  
   **Impact:** medium · **Effort:** S

14. **Select the encoder before rendering the full PCM track**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:226`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:190-208`  
   **Problem:** `writePcm` synthesizes and writes the entire audio timeline before `names.firstOrNull` probes or opens any encoder. For a 10-minute 48 kHz stereo mix this delays the first frame, writes about 115 MB, and is repeated on retry, even when encoder selection will fail immediately.  
   **Fix:** Select/probe the encoder first, then generate PCM lazily or stream it to the native encoder through a pipe/reader in parallel with video. If a temp PCM file is required, generate it once outside the retry loop and reuse it.  
   **Impact:** high · **Effort:** M

15. **Move native audio feeding off the video-frame path**  
   **Evidence:** `pc/native/media_ffamp.cpp:170-201`  
   **Problem:** `Export::frame` calls `feed` for every video frame; `feed` performs small `fread` calls, converts samples, and runs AAC/Opus encoding synchronously on the same thread that just encoded video, before `drain`. Audio and video encoding are therefore serialized.  
   **Fix:** Feed audio from a dedicated thread into a bounded packet queue, or pre-encode the audio track in parallel before/while video starts. Read in 0.5-1 second chunks and let the writer interleave audio and video packets.  
   **Impact:** medium · **Effort:** M

16. **Move encoded packets into the writer instead of copying them**  
   **Evidence:** `pc/native/media_ffamp.cpp:159-167`, `third_party/FFamp/src/mp4_write.cpp:883-892`, `third_party/FFamp/src/mkv_write.cpp:332-341`  
   **Problem:** Every `writer->write` allocates a new vector and copies the packet (`packet.data.assign`) before queueing it. Keyframes can be megabytes; `Export::drain` already owns the packet and discards it immediately after the call, so the copy is avoidable.  
   **Fix:** Add a `Writer::write(track, std::vector<uint8_t>&& data, ...)` overload (or a move-aware `Queued` path) and move `packet.data`. For encoder buffers that cannot be moved, use a ref-counted buffer pool instead of copying.  
   **Impact:** medium · **Effort:** M

17. **Write muxed samples on a separate writer thread with a large stdio buffer**  
   **Evidence:** `third_party/FFamp/src/writers.h:35-57`, `third_party/FFamp/src/mp4_write.cpp:785`, `pc/native/media_ffamp.cpp:159-167`  
   **Problem:** `Interleaver::push` calls `emit`, whose sink runs `Mp4Writer::put`/`MkvWriter` and `fwrite` synchronously on the encoder thread. `fwrite` is called per packet with the default stdio buffer, so keyframes flush frequently and the encoder stalls on disk I/O.  
   **Fix:** Put the interleaver sink behind a bounded writer thread/queue, batch samples into a 1-4 MB buffer, and call `setvbuf(data, nullptr, _IOFBF, 4 << 20)` when opening the temp file. Apply backpressure when the queue is full.  
   **Impact:** high · **Effort:** M

18. **Write Skia `Data` directly instead of copying `.bytes`**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/platform/DesktopPlatform.kt:218-231`  
   **Problem:** `image.encodeToData(...)?.use { it.bytes }` materializes a second full encoded image byte array, then `out.write(data)` copies it into the stream. For 4K PNG/JPEG sequence frames this doubles peak memory and adds a full copy per frame.  
   **Fix:** Stream the Skia `Data` directly with `Data.writeTo(out)` (or an equivalent API) instead of `it.bytes`; keep one reusable output buffer for sequence exports and avoid re-encoding through `ByteArray` when writing to a file descriptor.  
   **Impact:** medium · **Effort:** S

19. **Encode into a `.part` file on the destination volume**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:218`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:355`, `pc/src/standins/kotlin/app/absentmotion/export/DeskExportStore.kt:164-173`, `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:159-176`  
   **Problem:** `result` is always created in the cache. `adoptExport` only renames when the cache and destination are on the same `FileStore`; otherwise `copyInto` reads and rewrites the entire file and calls `force(false)`. With cache on C: and Movies on D:, every export does 2x I/O plus a full fsync.  
   **Fix:** Ask the target store for an `OpenExport`/file descriptor in the destination directory before encoding (the `MediaStoreExport.open` path already creates a `.part` there) and encode directly into it. Keep the copy path only for stores that cannot expose a descriptor, and avoid forcing the whole file before publish.  
   **Impact:** high · **Effort:** M

20. **Compute look-check data from the already drawn frame**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:290-299`  
   **Problem:** At frames 0 and half, the code calls `still(..., LookSide, LookSide)` again, which re-runs `syncVideo`/`applyFonts` and seeks renderers or video decoders, even though the full-resolution `pixels` for that frame was just produced. This adds two extra scene renders/seeks per export.  
   **Fix:** Downsample the existing `pixels` with a box filter to 32x32 and call `rgbaLook` on that; or make `frameInto` optionally emit a small look buffer during the normal render. Remove the second `still` call.  
   **Impact:** medium · **Effort:** S

21. **Cache the Windows known-folder lookup**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskExportStore.kt:52-56`, `pc/src/standins/kotlin/app/absentmotion/export/DeskExportStore.kt:87-92`, `shared/kotlin/app/absentmotion/export/Exporter.kt:296`  
   **Problem:** `preferred(root)` calls `DesktopNative.exportFolder` (`SHGetKnownFolderPath`) on every `open`, `save`, `storage`, and `location`. A sequence export calls `open` once per frame, producing tens of thousands of shell/COM lookups.  
   **Fix:** Cache `preferred(root)` in a `ConcurrentHashMap<String, File>` and invalidate it when the export-folder preference changes or the cached path disappears. Use the cached value in `base`, `dir`, `storage`, and `location`.  
   **Impact:** medium · **Effort:** S

22. **Stop creating a temp file and rewriting the pending journal per sequence frame**  
   **Evidence:** `shared/kotlin/app/absentmotion/export/Exporter.kt:293-302`, `pc/src/standins/kotlin/app/absentmotion/export/DeskExportStore.kt:92-121`, `pc/src/standins/kotlin/app/absentmotion/export/DeskExportStore.kt:35-44`  
   **Problem:** Each sequence frame goes through `store.save` -> `open` (createTempFile, RandomAccessFile, append journal) -> `publish` (freeFile, move, read and rewrite the whole journal). A 30 fps 10-minute sequence (18,000 files) performs 18,000 temp files, renames, and O(n²) journal rewrites.  
   **Fix:** Add a bulk sequence API that creates the destination folder once, writes frames directly to their final names (or one part file per frame moved at the end only if required), and journals the folder once. Batch pending updates or use an append-only log with periodic compaction.  
   **Impact:** high · **Effort:** M

23. **Check storage once per sequence, not in every `open`**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskExportStore.kt:102-104`, `pc/src/standins/kotlin/app/absentmotion/export/DeskExportStore.kt:69-74`, `shared/kotlin/app/absentmotion/export/Exporter.kt:296`  
   **Problem:** `MediaStoreExport.open` calls `space(dir).requireStorage()` for every file; `space` -> `exportSpaceAt` creates a new `StatFs` and walks parents. An 18,000-frame sequence performs 18,000 storage checks while creating files and encoding.  
   **Fix:** Check free space once when the sequence folder is created and then every N files or seconds using a cached `ExportSpace` and a byte counter. Add an optional `checkStorage` flag to `open` for bulk writers.  
   **Impact:** high · **Effort:** S

24. **Verify asynchronously and reuse muxer metadata**  
   **Evidence:** `shared/kotlin/app/absentmotion/export/Exporter.kt:220-223`, `pc/src/standins/kotlin/app/absentmotion/export/DeskExportVerify.kt:116-141`  
   **Problem:** `verified()` synchronously probes the file, scans the last two seconds of packets and frames, and decodes first/middle looks before returning the export result. On large files this adds an open/seek/decode pass on the completion path after encoding.  
   **Fix:** Publish the file first and run verification in a background coroutine. Reuse duration/track metadata already known by the muxer, skip the packet scan when the container duration is within tolerance, and cache verification by output URI.  
   **Impact:** medium · **Effort:** M

25. **Open one decoder for both look samples**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskExportVerify.kt:72-76`, `pc/src/standins/kotlin/app/absentmotion/media/FfampEngine.kt:405`, `pc/src/standins/kotlin/app/absentmotion/media/FfampEngine.kt:296-307`  
   **Problem:** `decodedLooks` calls `MediaEngine.current.still` twice. Each call constructs a new `Stills`, opens a `FrameReader`/decoder, probes the file, seeks, and closes it. Two full opens are paid for a 32x32 comparison.  
   **Fix:** Add a `Stills`/`Frames` session API and call `at()` twice on one instance, or expose a multi-time still that decodes both samples before closing. Reuse the same reader for first and middle checks.  
   **Impact:** medium · **Effort:** S

26. **Avoid reading whole images/GIFs into memory for verification**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskExportVerify.kt:163-167`  
   **Problem:** `uri.toFile()?.readBytes()` loads the entire export into a `ByteArray` before Skia decodes it. Large GIFs or frame exports can be hundreds of megabytes, causing allocation and GC spikes and delaying verification.  
   **Fix:** Use `Data.makeFromFileName`/memory-mapped file or a streaming codec source. For GIF, parse only the header/frame table (or use `Codec.framesInfo` from a mapped file) and read pixel data lazily.  
   **Impact:** medium · **Effort:** S

27. **Reuse GIF frame output buffers instead of `ByteArrayOutputStream.toByteArray`**  
   **Evidence:** `shared/kotlin/app/absentmotion/export/Exporter.kt:258-262`, `shared/kotlin/app/absentmotion/export/GifWriter.kt:42`  
   **Problem:** Every GIF frame allocates a new `ByteArrayOutputStream(width * height / 2 + 1024)` and then `toByteArray()` copies the compressed frame. `async(Dispatchers.Default)` also competes with rendering, and `writer.write` runs on the draw coroutine.  
   **Fix:** Give each lane/coder a reusable output buffer and an `encodeInto` method; write compressed frames to the output on a single ordered IO writer thread (or bounded queue), reusing buffers and avoiding the copy.  
   **Impact:** high · **Effort:** M

28. **Special-case opaque pixels in `ImageEncode.flatten`**  
   **Evidence:** `shared/kotlin/app/absentmotion/export/ImageEncode.kt:10-22`  
   **Problem:** `flatten` evaluates `(v * a + bg * (255 - a) + 127) / 255` and a branch for every channel of every pixel, even when alpha is 255 (the common case after rendering). At 720p that is about 2.8 million channel expressions per GIF frame, plus an extra full pass.  
   **Fix:** Fast-path `a == 255` to `into[i + c] = rgba[i + c]` and `a == 0` to the background; for the general case use a 256x256 premultiplied lookup table or fixed-point `(v * a * 257 + ...) ushr 16`. Combine flattening with the palette pass where possible.  
   **Impact:** medium · **Effort:** S

29. **Reuse GIF palette and LZW tables across frames**  
   **Evidence:** `shared/kotlin/app/absentmotion/export/GifWriter.kt:44-58`, `shared/kotlin/app/absentmotion/export/GifWriter.kt:103-129`, `shared/kotlin/app/absentmotion/export/GifWriter.kt:142-145`  
   **Problem:** Each frame clears 32,768 counts plus 3x32,768 sums, runs median-cut to build a 256-color palette, fills `keyToIndex`, and allocates/fills two 16,384-entry LZW hash arrays. The palette is recomputed even when consecutive frames are nearly identical.  
   **Fix:** Build one global palette for the GIF (or recompute every 15-30 frames or on scene cut), clear only touched bins, and reuse `keyToIndex`, LZW arrays, and box buffers across frames. Reset the LZW hash with a generation stamp instead of `fill(-1)`.  
   **Impact:** high · **Effort:** M

30. **Run GIF encoding on a dedicated low-priority pool with bounded lanes**  
   **Evidence:** `shared/kotlin/app/absentmotion/export/Exporter.kt:247`, `shared/kotlin/app/absentmotion/export/Exporter.kt:258`, `shared/kotlin/app/absentmotion/export/Exporter.kt:262`, `shared/kotlin/app/absentmotion/export/Exporter.kt:370-371`  
   **Problem:** `lanes` can be `cores - 1` up to 8, and each lane encodes on `Dispatchers.Default` while the renderer also uses `Default`; `writer.write` performs disk I/O on the draw coroutine. On an 8-core machine GIF export can starve frame drawing, and the lane memory estimate (`width * height * 6`) omits per-coder palette/indices/hash state.  
   **Fix:** Use a dedicated fixed pool of 2-4 GIF encoder threads at below-normal priority, give each a preallocated buffer, and hand completed frames to a single IO writer thread. Cap lanes by both memory and thermal state.  
   **Impact:** medium · **Effort:** S

31. **Cache/debounce video size sampling instead of re-encoding on every settings change**  
   **Evidence:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:394-401`, `shared/kotlin/app/absentmotion/export/SizeEstimate.kt:56-70`  
   **Problem:** Every change to `videoSettings` (or `hasAudio`/report/drawMs) starts `measureVideoBytes`, which runs a partial `exportVideo` with 240+ sample frames, writes a temp file, then parses it with `MediaExtractor`. Dragging a quality or resolution slider can repeatedly encode seconds of video.  
   **Fix:** Cache the sample by a hash of scene XML plus settings and audio flag, invalidating on scene edit. Reuse the last real export's packet stats when available; sample only the first GOP plus one later GOP and only after the user pauses on the setting.  
   **Impact:** high · **Effort:** M

32. **Aggregate packet bytes in one pass in `videoBytesFrom`**  
   **Evidence:** `shared/kotlin/app/absentmotion/export/SizeEstimate.kt:35-50`  
   **Problem:** The function stores every packet as a boxed `Pair<Long, Long>` in an `ArrayList`, then filters and sums; it also allocates a 16 MB `ByteBuffer` when `KEY_MAX_INPUT_SIZE` is absent and creates a fresh `MediaExtractor` per call. Long videos pay avoidable allocation and a second traversal.  
   **Fix:** Track the first PTS and accumulate sizes in the same `while` loop, dropping the list. Use `extractor.sampleSize` directly, reuse the extractor and buffer, and stop once the requested `fromUs` range has been passed.  
   **Impact:** low · **Effort:** S

33. **Throttle storage checks and reuse buffers in `exportAudio`**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskAudioExport.kt:35-46`  
   **Problem:** Every 0.5-second chunk calls `tempExportSpace(result).requireStorage()` (new `StatFs` plus parent walk), `mix(...).copyOf(wanted)` duplicates the mix array, and `ByteBuffer.allocate(...).array()` copies again. Long audio-only exports perform thousands of syscalls and allocations.  
   **Fix:** Check storage every ~5 seconds or 64 MB using `result.length()`, reuse a `ShortArray`/`ByteArray` sized to the chunk, and write directly from the mix array (or a `ShortBuffer` view) without `copyOf`/`array()`. Keep the float path only for Wav24.  
   **Impact:** medium · **Effort:** S

34. **Write mono PCM for mono exports**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:199-203`, `pc/native/media_ffamp.cpp:181-186`  
   **Problem:** `writePcm` always writes two-channel 16-bit samples (`wanted = frames * 2`, four bytes per frame) even when `s.audio.channels == 1`. The native `feed` then averages left and right for every frame, so the temp file is twice as large and the read/downmix work is wasted.  
   **Fix:** Pass `s.audio.channels` into `writePcm`, write one short per frame for mono, and update the native `soundFrames = fileBytes / (2 * channels)` plus the `feed` reader to honor the actual channel count. Alternatively pre-downmix in Kotlin.  
   **Impact:** low · **Effort:** S

35. **Reuse buffers for exact video frames instead of allocating per timestamp**  
   **Evidence:** `pc/src/standins/kotlin/app/absentmotion/media/FfampEngine.kt:384-388`  
   **Problem:** `frameExact` allocates a new `ByteArray(frames.bytes)` for each uncached timestamp and keeps up to six full frames in an LRU. For 4K VFR, AI-smoothed, or motion-blur exports this is about 33 MB per entry and heavy GC/bandwidth; `frames.read` copies into the fresh array as well.  
   **Fix:** Keep a small ring of reusable frame buffers and read into a free slot; return a `VideoFrame` that borrows the slot and copy only when the caller must outlive the next read. Cache decoded indices/metadata instead of full pixel arrays where possible.  
   **Impact:** medium · **Effort:** M
