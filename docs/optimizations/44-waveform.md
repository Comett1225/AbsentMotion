# Waveform extraction, caching and drawing — 35 optimization points

Scope: waveform extraction and peak storage (`shared/kotlin/app/absentmotion/audio/Waveform.kt`, `PcmDecoder.kt`), the FFamp/desktop native audio read paths, waveform caching, and waveform drawing in the timeline and sound library. Read-only audit; no source was changed.

1. **Add a mipmapped peak pyramid instead of rescanning 10 ms bins per column** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:14-20`
   - **Problem:** `AudioPeaks.peak()` linearly scans every byte in `data[a..b]` for each requested range. A 1-hour clip contains 360,000 bins; when zoomed out, one 2 dp waveform column can cover thousands of bins, and the scan repeats for every column, every audio row, every timeline frame.
   - **Fix:** Store aligned max levels alongside level 0 (10 ms, 20 ms, 40 ms, 80 ms, ...). Query the range using the largest level whose blocks fit, plus at most two edge scans; build levels lazily when the cache is loaded. The draw loop can then request one peak per column in O(1) or O(log n).
   - **Impact:** high · **Effort:** M

2. **Decode only the range needed for first paint and persist partial peaks** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:57-85`
   - **Problem:** `load()` calls `decode()` which constructs `PcmDecoder` and reads the complete track before `AudioPeaks` is published. A 2-hour podcast therefore blocks the only waveform worker for the whole file, and the user sees no waveform until decoding finishes.
   - **Fix:** Decode the first few minutes (viewport plus a margin) for the initial cache entry, record the covered time range, publish it, and continue in the background or on idle. Persist the partial range so a later launch can render immediately and fill the rest only when scrolled.
   - **Impact:** high · **Effort:** L

3. **Stop the outer extraction loop when MAX_BINS is reached** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:90-102`
   - **Problem:** At line 96, `break` exits only the inner `for (i in 0 until chunk.frames)` loop. The outer `while (true)` keeps calling `decoder.next()` and scanning every remaining chunk of a track longer than the 24-hour `MAX_BINS` limit, even though every subsequent bin is discarded.
   - **Fix:** Set a `done` flag before the inner `break` and test it in the outer loop, or use a labeled break. Close the decoder immediately when the bin limit is reached.
   - **Impact:** medium · **Effort:** S

4. **Clamp the initial bin allocation and avoid the final full-array copy** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:88,103`
   - **Problem:** The initial `ByteArray` is sized directly from `decoder.durationUs` with no `MAX_BINS` clamp; a malformed or huge duration can allocate far beyond the intended cap (or overflow the `toInt()`). At the end, `bytes.copyOf(maxBin + 1)` duplicates the entire multi-megabyte array while the original is still live.
   - **Fix:** Clamp the initial size to `MAX_BINS`, allocate exactly `min(expectedBins, MAX_BINS)`, and trim only when the saving is meaningful. For a known-length, in-range track, pre-size to the exact bin count so the final copy is unnecessary.
   - **Impact:** medium · **Effort:** S

5. **Add a peak-only sink to Android PcmDecoder instead of materialising stereo shorts** — `android/src/main/kotlin/app/absentmotion/audio/PcmDecoder.kt:149-188`
   - **Problem:** `fill()` always writes a stereo `ShortArray`, duplicates mono into two channels, and downmixes 5.1+ with per-sample float multiplies and clamps. Waveform extraction immediately reduces those samples to one maximum per 10 ms bin, so all of that expansion, downmix and short conversion is wasted.
   - **Fix:** Introduce an optional `PcmSink`/consumer abstraction (or a peak-only mode) so the peak path scans decoder output directly and accumulates `max(abs(sample))` per bin. Only the playback/export path should build the interleaved stereo shorts.
   - **Impact:** medium · **Effort:** M

6. **Compute peaks while FFamp samples are still floats** — `android/src/main/kotlin/app/absentmotion/ffamp/Ffamp.kt:430-455`
   - **Problem:** `FfampPcm.next()` converts every float sample to a clamped `Short` in `chunk.pcm`, after which `peaksOf()` reads those shorts and divides by 128. Two hours at 48 kHz is 345.6 million frames and roughly 691 million float→short conversions just to derive a byte-per-bin waveform.
   - **Fix:** Add a peak-oriented path that reads the native float buffer and folds max abs per bin without allocating `ShortArray` or converting to fixed point. The existing short conversion remains only for playback/export callers.
   - **Impact:** high · **Effort:** M

7. **Reuse the JNI float buffer instead of allocating a vector for every audioRead** — `shared/cpp/ffamp_jni.cpp:239-244`
   - **Problem:** Every `audioRead()` invocation constructs `std::vector<float> pcm(frames * channels)`, decodes into it, copies it into the Java array with `SetFloatArrayRegion`, then destroys the vector. The waveform path calls this once per 4096 frames, about 84,000 times for a 2-hour/48 kHz track, creating allocator traffic and a copy per chunk.
   - **Fix:** Keep a reusable scratch vector in the native `Audio` handle, sized to the maximum requested frame count, or expose a direct `ByteBuffer`/critical-array path. Reject requests larger than the scratch capacity rather than reallocating per call.
   - **Impact:** medium · **Effort:** S

8. **Add a native whole-track peak extraction API** — `shared/cpp/ffamp_jni.cpp:239-245`, `third_party/FFamp/src/audio_decode.cpp:464-487`
   - **Problem:** There is no native peak operation. The JVM pulls every PCM frame through JNI, converts channels, and scans it in Kotlin. For waveform generation the useful output is a few hundred kilobytes of bin maxima, but the current path transfers and processes hundreds of megabytes of PCM.
   - **Fix:** Implement `AudioDecoder::peaks(binFrames, ByteArray/out)` that reads blocks sequentially, folds max abs per channel into bins, and stops at the requested duration/limit. Expose one `audioPeaks(handle, binFrames, maxBins)` JNI entry that returns the packed byte array. This removes per-chunk JNI calls, temporary arrays and Kotlin sample loops.
   - **Impact:** high · **Effort:** L

9. **Remove the unconditional zero-fill and repeated binary searches in AudioDecoder::read** — `third_party/FFamp/src/audio_decode.cpp:467,473-485`
   - **Problem:** `std::fill(out, out + frames * channels, 0.0f)` zeroes the whole destination even when the loop below copies over almost all of it. Inside the loop, every iteration performs `upper_bound` on `starts` and again on `blockFirst`; a sequential waveform scan repeats these O(log n) searches for every block instead of advancing a cursor.
   - **Fix:** Zero only the uncovered head/tail, and keep the current packet/block index in the decoder state when `start` follows the previous read. Fall back to binary search only after a seek or non-monotonic request.
   - **Impact:** medium · **Effort:** M

10. **Raise the desktop PCM read chunk from 1024 frames** — `pc/src/standins/kotlin/app/absentmotion/audio/DeskPcmDecoder.kt:62-64`, `pc/src/standins/kotlin/app/absentmotion/media/FfampEngine.kt:251-255`
   - **Problem:** `CHUNK_FRAMES = 1024` makes a 3-minute/48 kHz track issue about 8,400 `readNBytes`/`MediaStream.read` calls, even though the native `PcmInput` buffer is 4096 frames. Every call crosses the Java stream wrapper and copies a small slice.
   - **Fix:** Set `CHUNK_FRAMES` to 4096 or 16384, size the underlying `PcmInput` chunk to match, and read directly into the reusable byte buffer. This reduces call overhead and gives the native reader a larger sequential window.
   - **Impact:** medium · **Effort:** S

11. **Track raw integer maxima and normalize once per bin** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:98-99`
   - **Problem:** The hot loop computes `maxOf(abs(pcm[2*i]), abs(pcm[2*i+1])) / 128`, then reads and writes the byte bin for every sample. The only value needed is the maximum raw magnitude per bin; dividing, clamping and updating a byte array on every sample adds dependent work to the inner loop.
   - **Fix:** Keep an `IntArray`/`ShortArray` of raw maxima per bin, update it with `maxOf(abs(l), abs(r))`, and convert each bin to a byte once after the chunk (or at the end). This removes the byte load/store and normalization from the per-sample path.
   - **Impact:** medium · **Effort:** S

12. **Run waveform extraction on a small pool, not one worker** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:31,44-49`
   - **Problem:** `Executors.newSingleThreadExecutor` serializes every URI. A long file occupies the worker for minutes, so a short sound added afterward cannot get a waveform until the long decode finishes; `Thread.MIN_PRIORITY` changes scheduling priority, not queue order.
   - **Fix:** Use a fixed pool of 2-4 workers (or `Dispatchers.IO.limitedParallelism(2..4)`) with a priority queue that serves visible/selected/short tracks first. Keep per-source decoder instances independent to avoid native reentrancy issues.
   - **Impact:** high · **Effort:** M

13. **Cancel or deprioritize extraction when clips leave the scene** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:35-50`
   - **Problem:** `request()` enqueues a full decode and never checks whether the URI still belongs to the scene. Removing a clip, switching projects or closing the editor leaves stale jobs in the executor; with many scene edits the queue can contain obsolete multi-minute decodes.
   - **Fix:** Track jobs by URI plus a scene/revision token, cancel or skip jobs whose token is stale, bound the pending queue, and check the token inside `peaksOf()` so a long decode can stop early. Drop results for URIs no longer referenced.
   - **Impact:** high · **Effort:** M

14. **Stop clearing the entire asked map at 1024 entries** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:37-41`
   - **Problem:** `asked.clear()` discards the in-flight sentinel for every URI. If a URI still queued is requested again right after the clear, a second full decode is enqueued for the same file, duplicating work and memory.
   - **Fix:** Store a per-URI request state (queued/running/loaded/failed) in a `ConcurrentHashMap` and remove entries only when their job completes or fails. Bound the queue separately instead of clearing deduplication state wholesale.
   - **Impact:** medium · **Effort:** S

15. **Do not use `asked[uri] == 0` as a permanent success sentinel** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:40,48`
   - **Problem:** After a successful load, line 48 writes `0L`; line 40 then returns early for every future request. If the source file is replaced, the ready entry was evicted, or the cache was deleted, the waveform can never be refreshed in this process.
   - **Fix:** Replace the sentinel with an explicit state that records the loaded version and peaks. Re-request when the current `fileVersion`/cache version differs, when the ready entry is missing, or when a source-change event invalidates that URI.
   - **Impact:** high · **Effort:** M

16. **Replace `ready.clear()` at 512 entries with per-entry LRU eviction** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:46`
   - **Problem:** When the map exceeds 512 entries, all waveforms are cleared. Every visible audio clip loses its peaks at once, the timeline briefly renders without waveform data, and each still-visible URI must be re-read (and possibly re-decoded) to recover.
   - **Fix:** Evict one least-recently-used entry at a time, pin URIs referenced by visible layers or the current scene, and never evict an entry that is currently being drawn. A byte-aware LRU can combine this with point 18.
   - **Impact:** high · **Effort:** M

17. **Key the memory cache by URI plus file version** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:29,47`
   - **Problem:** `ready` is a `Map<String, AudioPeaks>` keyed only by URI. If the file behind a URI changes, the old `AudioPeaks` object is still served; there is no version check on lookup, so even a later successful extraction for the same URI would be indistinguishable.
   - **Fix:** Store the source version (and cache-format version) with each `AudioPeaks`, key or validate on `(uri, version)`, and treat a mismatch as a miss. Invalidate the old entry when replacing it.
   - **Impact:** medium · **Effort:** M

18. **Cap total bytes, not just entry count, in the memory cache** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:29,46,103`
   - **Problem:** The map allows 512 entries, and a 24-hour entry is 8.64 MB; the theoretical worst case is about 4.4 GB. Even 512 two-hour entries are roughly 350 MB of strongly held `ByteArray`s on a phone. The count cap does not reflect the actual cost of an entry.
   - **Fix:** Enforce a total byte budget (for example 16-32 MB) and a per-entry limit, evict by LRU/refcount, and store a downsampled or mipmapped representation for very long files. Do not keep full-resolution bins for URI entries that are not visible.
   - **Impact:** high · **Effort:** M

19. **Publish decoded peaks before writing the disk cache** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:57-76`
   - **Problem:** `load()` writes the cache file (possibly 8 MB) before returning, and `request()` only sets `ready[uri]` after that write completes. The first waveform is therefore delayed by disk I/O, and the single worker cannot start the next file until the write finishes.
   - **Fix:** Publish the decoded peaks to the memory cache immediately, then hand the cache write to a separate IO executor or a fire-and-forget write. The next extraction can proceed while the previous cache file is persisted.
   - **Impact:** medium · **Effort:** S

20. **Make waveform cache writes atomic** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:66-75`
   - **Problem:** The code writes directly to the final cache path. A process kill, disk-full condition or crash in the middle of a multi-megabyte write leaves a truncated file; the next load reads the header and fails, forcing another full decode, possibly repeatedly if the write keeps failing.
   - **Fix:** Write to a sibling `.tmp` file, flush/sync the stream, then atomically rename over the final path. Delete the temp file on failure and validate the header/size before use.
   - **Impact:** medium · **Effort:** S

21. **Validate the cached bin count before allocating** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:61-62`
   - **Problem:** `ByteArray(input.readInt())` trusts a value read from disk. A corrupt or truncated cache with a huge positive length can attempt a multi-gigabyte allocation (OOM), while a negative length throws. Both happen on the waveform worker while opening a project.
   - **Fix:** Require the length to be within `0..MAX_BINS`, ensure the remaining file length can supply that many bytes, and reject/delete the cache file otherwise. Keep the existing `runCatching`, but avoid starting the allocation on invalid metadata.
   - **Impact:** medium · **Effort:** S

22. **Version the cache format, not just the source file** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:59`
   - **Problem:** The cache version is only `"pts|" + fileVersion(source)`. If `BIN_MS`, the peak calculation, the channel mix or the cache header changes, existing `.bin` files still match the source version and are accepted with stale semantics.
   - **Fix:** Include a `CACHE_VERSION` constant, `BIN_MS`, and a peak-algorithm id in the version string (and ideally in the filename). Bump it whenever extraction semantics change so old files miss and are replaced.
   - **Impact:** low · **Effort:** S

23. **Step bin boundaries instead of converting a double per sample** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:92-95`
   - **Problem:** For every frame the loop evaluates `bin = ((first + i) / perBin).toInt()`: a double add, double division and double→int conversion. `perBin` is constant for the chunk, so a 2-hour/48 kHz track performs this calculation 345 million times just to identify 720,000 bins.
   - **Fix:** Compute the frame boundary for each bin once per chunk and iterate bins over contiguous frame ranges, or maintain a `nextBinFrame` and increment an integer bin when `i` crosses it. For the common integer rates (441 or 480 samples per 10 ms), use integer arithmetic.
   - **Impact:** high · **Effort:** S

24. **Bound the disk cache by bytes and pin active URIs** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:79-83`
   - **Problem:** `pruneCache` keeps 128 files regardless of size. At the 24-hour maximum, 128 entries can occupy about 1.1 GB; conversely, 128 small entries may be too few for a large library, and files referenced by an open project can be evicted and re-extracted on the next launch.
   - **Fix:** Maintain a metadata index with size and last-use time, enforce a total byte budget (for example 32-64 MB), and pin URIs referenced by recent/open projects. Run pruning during idle housekeeping rather than immediately after every write.
   - **Impact:** high · **Effort:** M

25. **Avoid `fileVersion` open/stat on every cache hit** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:59`
   - **Problem:** Every `load()` builds the version by calling `fileVersion`, which opens a file descriptor and calls `fstat` before the cache file is even read. Opening a project with 50 audio clips performs 50 descriptor opens/stats even when all caches are valid; remote/content providers can make each one expensive.
   - **Fix:** Cache the URI→version result for the session, or store the version in the cache filename and validate it lazily. When a cheap `MediaStore` modified/size value exists, use that instead of opening the descriptor on the hot path.
   - **Impact:** medium · **Effort:** S

26. **Use one backend probe per extraction instead of FFamp open plus system demuxer** — `android/src/main/kotlin/app/absentmotion/audio/PcmDecoder.kt:36,54`, `android/src/main/kotlin/app/absentmotion/ffamp/Ffamp.kt:471-476`
   - **Problem:** On a cache miss, `MediaBackend.ffamp()` performs its own version/probe work, `FfampPcm.openIfNeeded()` opens and probes an `FfampSource`, and if the system decoder is selected, `openDemuxer()`/`MediaExtractor`/`MediaCodec` opens the source again. `systemDecodes()` also constructs a `MediaFormat` (including CSD buffers) and a new `MediaCodecList` for each check.
   - **Fix:** Select one backend per URI/version and pass the opened source into the decoder; reuse an `FfampSource` when it was already probed; cache decoder capability by MIME/version and use a process-wide `MediaCodecList` instead of constructing it in `systemDecodes`.
   - **Impact:** medium · **Effort:** M

27. **Replace linear `indexOfFirst` in VideoTiming with binary search and hoist the mapping** — `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:66-72`, `shared/kotlin/app/absentmotion/model/VideoTiming.kt:69-89`
   - **Problem:** `drawAudioBar` calls `timing.mediaMs()` twice per 2 dp column. Each call first recomputes `itemAt(origin)`, then reaches `itemAt`/`mediaAt`, all of which linearly scan the `points` list with `indexOfFirst`. For a speed-mapped audio clip with many points, each column repeats several O(points) scans, per row, per frame.
   - **Fix:** Hoist `itemAt(origin)` once per draw, binary-search the sorted `points` by item/media, and compute the per-column media delta incrementally (or evaluate `mediaMs` once per column and add the local step). Keep a per-draw cursor for monotonic x values.
   - **Impact:** high · **Effort:** S

28. **Batch waveform columns into one draw call** — `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:67-75`
   - **Problem:** The loop issues one `drawLine` per 2 dp column. A full-width clip at high density produces hundreds of draw calls per audio row per frame; Compose/Skia command recording and rasterization overhead can dominate the actual peak lookup.
   - **Fix:** Accumulate the vertical segments into a single `Path` and draw it once, or use `drawPoints(PointMode.Lines)`/`drawVertices` with a precomputed point array. Quantize x to integer pixels so adjacent columns can share geometry.
   - **Impact:** high · **Effort:** S

29. **Cache the rendered waveform strip as a bitmap or Picture** — `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:46-77`
   - **Problem:** The waveform geometry and peak lookups are rebuilt on every draw, including playhead movement, hovering, scrolling and unrelated state changes. The only reusable input is the layer/source/zoom/trim combination, but nothing is retained between frames.
   - **Fix:** Render the visible waveform strip into an `ImageBitmap` or `Picture` keyed by `(src, pxPerMs, height, in/out, width bucket)`. Blit/translate it during playback and pan; rebuild only on zoom, trim, height, theme or source-version changes. A tiled cache can also handle horizontal pan without rebuilding.
   - **Impact:** high · **Effort:** M

30. **Use the existing Layer.videoTiming cache instead of a second timing map** — `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:37-44`, `shared/kotlin/app/absentmotion/model/VideoTiming.kt:116-121`
   - **Problem:** `timingOf()` builds and caches its own `VideoTiming` per layer id in a 512-entry `HashMap`, while `Layer.videoTiming` already caches `VideoTiming` by node in a 64-entry LRU. The same layer can therefore get two `VideoTiming` instances, repeating constructor work such as parsing the speed map and evaluating easing.
   - **Fix:** Delete `timingOf()` and use `layer.videoTiming` in `drawAudioBar`, or move both callers onto one shared cache with a single eviction policy. This also removes the weak-reference bookkeeping.
   - **Impact:** medium · **Effort:** S

31. **Stop publishing waveforms through snapshot state from the decode worker** — `shared/kotlin/app/absentmotion/audio/Waveform.kt:29,47`, `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:58`
   - **Problem:** `ready` is a `mutableStateMapOf`, and the worker assigns `ready[uri] = peaks` directly from a background thread. Every individual put invalidates all timeline draws that read the map; loading ten waveforms causes ten full timeline redraws. Concurrent snapshot writes also add snapshot bookkeeping on a worker that should only decode.
   - **Fix:** Keep peak data in a plain `ConcurrentHashMap` and publish a single revision counter/state on the main thread after a batch (or per completed job). The draw code can read the revision without subscribing to every map mutation; batch visible URIs into one update.
   - **Impact:** medium · **Effort:** M

32. **Request waveforms only for visible or relevant audio layers** — `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:31-34`
   - **Problem:** `LoadWaveforms` filters every audio layer in the scene and requests every `src`, including hidden rows and clips far outside the viewport. Opening a large project therefore decodes every track at once, saturating the single worker and filling the memory cache with waveforms the user may never see.
   - **Fix:** Derive the URI set from `view.visibleRows()` plus the selected/playing clip and a prefetch margin; request the rest on scroll, selection or idle. Keep already-loaded visible entries pinned, but do not eagerly decode the whole project.
   - **Impact:** medium · **Effort:** S

33. **Adapt the waveform column width to the 10 ms bin resolution** — `shared/kotlin/app/absentmotion/ui/editor/AudioTimeline.kt:64-75`
   - **Problem:** The loop always advances by `2.dp.toPx()`. At high zoom several columns fall inside one 10 ms bin and draw identical lines; at low zoom one column spans many bins and the same `peak()` call scans all of them. The column step is unrelated to the data resolution.
   - **Fix:** Use `step = max(2.dp.toPx(), AudioPeaks.BIN_MS * pxPerMs)` and iterate bins rather than arbitrary columns; aggregate whole bins per step and quantize x to integer pixels. This also makes the mip level selection from point 1 straightforward.
   - **Impact:** medium · **Effort:** S

34. **Pre-render decorative WaveformArt/WaveRow instead of recomputing sin loops** — `shared/kotlin/app/absentmotion/ui/editor/AudioTab.kt:369-381`, `shared/kotlin/app/absentmotion/ui/editor/SoundShelfGrid.kt:89`, `shared/kotlin/app/absentmotion/ui/editor/effects/AudioBrowser.kt:88-106`
   - **Problem:** Every `WaveformArt` draw computes two `sin` calls per column, and `WaveRow` redraws its full repeated bar pattern (nine bars per step across the tile width) for every folder tile. These are static decorations, but they are re-evaluated on recomposition and during lazy-grid scrolling, adding CPU and overdraw to library browsing.
   - **Fix:** Render each seed/size combination once into an `ImageBitmap` or `Picture` (or precompute a `Path` in `remember(seed, size)`), then draw the bitmap. Share the cache between `AudioTab`, `SoundShelfGrid` and `AudioBrowser`.
   - **Impact:** low · **Effort:** S

35. **Make the MediaCodec extraction loop cancellable** — `android/src/main/kotlin/app/absentmotion/audio/PcmDecoder.kt:102-138`
   - **Problem:** `decoded()` loops until end-of-stream with only a 10-second stall guard. There is no stop flag or coroutine check, so removing a long clip, switching projects or clearing the scene cannot abort the in-progress full-file decode; the waveform worker remains occupied until EOF.
   - **Fix:** Add a volatile cancellation token (or check `coroutineContext.isActive`) on each output-buffer iteration, release the codec/extractor promptly on cancel, and have `Waveforms` cancel the job when its URI leaves the scene. The same token can terminate `peaksOf()` early.
   - **Impact:** medium · **Effort:** S
