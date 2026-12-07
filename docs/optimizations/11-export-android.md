# Android Export Pipeline and MediaCodec Optimizations

Scope: `android/src/main/kotlin/app/absentmotion/export/*.kt` (VideoExport, AudioExport, ExportVerify, ExportStore, ExportService, AvcExportCrop). Read-only audit; no source changes.

1. **Cache the `MediaCodecList` and codec capability scans**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:120`, `:185-190`, `:495`
   - **Problem:** `openVideoEncoder` builds a fresh `MediaCodecList(REGULAR_CODECS)`; `turnsForEncoder` calls `hardwareEncodes` twice, each building another list and calling `encodeSize`/`getCapabilitiesForType` for every encoder; `startEncoder` builds one more for audio. Every export and every encoder retry repeats this media-service/native enumeration before the first frame.
   - **Fix:** Hoist `private val codecInfos by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }` and a `ConcurrentHashMap<String, MediaCodecInfo.CodecCapabilities>` keyed by `"$name|$mime"`. Make `hardwareEncodes` reuse that cache, and evaluate portrait/landscape fit from the same filtered list instead of scanning twice.
   - **Impact:** medium · **Effort:** S

2. **Reuse the `CodecCapabilities` object obtained during size checking**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:105-110`, `:129`, `:139-140`
   - **Problem:** `encodeSize` calls `getCapabilitiesForType(mime)`, then `openVideoEncoder` calls it again at `:129` and repeatedly dereferences `caps.videoCapabilities!!` at `:139-140`. Each candidate pays a redundant capability lookup and null check, and the code cannot share parsed `profileLevels`/size data with the attempt loop.
   - **Fix:** Change `encodeSize` to return a `Candidate(info, caps, codedWidth, codedHeight)` and use `candidate.caps.videoCapabilities` for the bitrate range, frame-rate query, bitrate-mode check, and profile selection. Store the candidate list instead of rebuilding `info to size` pairs.
   - **Impact:** low · **Effort:** S

3. **Replace 10 ms output polling in `drain` with an async codec callback**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:397`, `:441`
   - **Problem:** The dedicated video drain thread calls `codec.dequeueOutputBuffer(info, 10_000)` in a loop. When the encoder has no output ready it wakes roughly 100 times per second for the whole export, competing with the render thread and adding up to 10 ms latency per output buffer; cancellation relies on the `stop` flag because the wait cannot be interrupted.
   - **Fix:** Put the codec in async mode with `codec.setCallback` on a `HandlerThread` and write samples from `onOutputBufferAvailable`, using a bounded queue if `mux.write` can block. Alternatively keep a blocking `dequeueOutputBuffer(info, -1)` on the drain thread and unblock it from the cancel path with `codec.stop()`; keep the existing `stop` checks between buffers.
   - **Impact:** medium · **Effort:** M

4. **Stop polling for audio input buffers every 10 ms**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:455-458`
   - **Problem:** `queue()` loops on `dequeueInputBuffer(10_000)` while the codec input queue is full. With a slow AAC/Opus encoder this becomes a 100 Hz spin per audio feeder; `feedAll` repeatedly enters `queue`, so the thread wakes constantly and the encoder gets no benefit from the polling.
   - **Fix:** Use `dequeueInputBuffer(100_000)` (or an async input callback) and break on `stop`; keep the 10 ms cadence only for tests. A 100 ms timeout still yields responsive cancellation and removes 90% of the wakeups.
   - **Impact:** low · **Effort:** S

5. **Rewrite the AVC SPS only when a keyframe actually contains one**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:176`, `:429-438`
   - **Problem:** With `KEY_I_FRAME_INTERVAL = 1`, the crop/pad path copies every keyframe into `ByteArray(info.size)`, scans all NAL units, and calls `cropAvcParameterSets` (which rebuilds every NAL) even though most codecs emit SPS/PPS in `csd-0` and not in each IDR. A 10-minute export can copy and parse hundreds of full keyframes unnecessarily.
   - **Fix:** Rewrite `csd-0` once at `INFO_OUTPUT_FORMAT_CHANGED` (already done at `:401-408`). In `drain`, walk the start codes and NAL headers of a keyframe (without copying payload) to see whether an SPS/PPS is present; if absent, pass `output` directly to `mux.write`. Cache the rewritten parameter-set bytes and reuse them when an encoder repeats SPS in-band.
   - **Impact:** medium · **Effort:** S

6. **Throttle per-frame progress callbacks**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:258` (caller: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:621`)
   - **Problem:** `progress((i + 1f) / count * drawnShare)` runs once per rendered frame. The caller updates Compose state (`phase.progress`, `clock.add(done)`) and the volatile `ExportRun.progress` on every call, so a 60 fps export can trigger 60 recompositions and 60 clock calculations per second, stealing main-thread time from encoding.
   - **Fix:** Track `lastReported` and emit only when the fraction advances by at least 0.005 (or every 10 frames), always emitting `1f` at completion. Update the export clock at the same throttled cadence; the foreground notification already quantizes to 1%.
   - **Impact:** medium · **Effort:** S

7. **Cache the free-space probe instead of constructing `StatFs` on every check**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:259`, `android/src/main/kotlin/app/absentmotion/export/ExportStore.kt:224-228`, `android/src/main/kotlin/app/absentmotion/export/AudioExport.kt:182`, `:200`
   - **Problem:** `ensureStorage()` calls `freeSpace()`, which allocates a new `StatFs(Environment.getExternalStorageDirectory().path)` and performs a `statfs` syscall every time. Video checks every 30 frames (2×/s at 60 fps), audio writers check every 22050-frame block, and long exports perform thousands of probes; each probe also creates garbage.
   - **Fix:** Replace the global helper with an export-scoped `StorageProbe` that holds one `StatFs`, caches `availableBytes` for 1–2 s (or until 64 MB have been written), and calls `restat()`. Use a conservative reserve so a cached value cannot miss ENOSPC before the next refresh; pass the probe through `checkStorage`.
   - **Impact:** medium · **Effort:** S

8. **Eliminate the temp MP4 + WAV + MOV merge and final copy chain**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:206`, `:325`, `:343-344`, `:354-383`
   - **Problem:** For PCM audio (any container) or MOV with ffamp, `ffampWritesMov` forces a temp MP4 for video, `writeMov` writes a full temp WAV for PCM, ffamp merges to a second temp MOV, then `picture.setLength(0)` and a byte-for-byte copy to the destination fd. The video payload is written three times (temp MP4, merged MOV, final fd) and read twice, with two full-size temp files; on slow storage this can dominate export time.
   - **Fix:** Add fd/path output to `FfampNative.merge`/`rewrap` so ffamp writes directly to the destination `out` (staging only when the provider is non-seekable). For PCM-in-MOV, mux PCM and video in one pass (write the WAV samples through the MOV writer) instead of the ffamp merge; keep the temp path only as a fallback for providers that cannot seek.
   - **Impact:** high · **Effort:** L

9. **Serialize muxing on one thread instead of two encoder drains contending on `Mux`**
   - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:218`, `:229`, `:236`, `:438`
   - **Problem:** The video and audio drain threads both call `mux.write(track, ...)`. `Mux` serializes every write, including the underlying `MediaMuxer.writeSampleData`/Matroska write, so on a slow destination the two encoder drains block each other; a slow audio write can stall video output-buffer release and vice versa.
   - **Fix:** Introduce a single mux thread with a bounded queue of `(track, ByteBuffer, BufferInfo)` (capacity in bytes, e.g. 1 s of encoded data); drains enqueue and return, the mux thread writes, and a poison pill plus condition variables handle stop. This removes lock contention, makes backpressure explicit, and eliminates the separate early-buffer path for muxer start.
   - **Impact:** medium · **Effort:** M

10. **Capture look frames from the rendered frame instead of re-rendering stills**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:241-246`, `:257`
    - **Problem:** `look(0)` runs immediately after frame 0 is drawn and `look(frames / 2)` runs at the middle; both call `engine.still(..., 32, 32)`, which performs `atFrame`/`withExact` and a native still render. With video layers this can seek the decoder to the sample time and then force the next `draw` to seek back, adding two extra decoder repositions and two full renders per export for a 32×32 sample.
    - **Fix:** Capture the 32×32 look from the frame already being drawn: on the ImageWriter/EncoderFeed paths, blit/downscale the `HardwareBuffer` before queueing; on the direct surface path, add an engine entry that renders a 32×32 readback in the same frame pass. Avoid calling the independent `still` API from inside the frame loop.
    - **Impact:** medium · **Effort:** M

11. **Replace the 8-way configure trial with capability-filtered attempts**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:141-155`
    - **Problem:** Nested loops try up to 8 combinations (`bestEffort` × High/Baseline × bitrate mode), calling `codec.reset()` after each failed `configure`. Failed configures can be expensive in codec firmware, and on hot or under-rated devices the first attempt is best-effort even when the codec advertised support for the exact settings.
    - **Fix:** Build a short ordered list of valid combinations from `caps.profileLevels`, `encoderCapabilities.isBitrateModeSupported`, and `getSupportedFrameRatesFor`; skip unsupported profile/level/mode pairs. Try the preferred-quality valid combination first, then at most one fallback (best-effort or Baseline), instead of exhaustively enumerating all 8.
    - **Impact:** medium · **Effort:** M

12. **Set `KEY_LEVEL` together with the High profile**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:132`, `:180`
    - **Problem:** `KEY_PROFILE` is set to `AVCProfileHigh` without `KEY_LEVEL`. Some encoders reject the format or choose a level too low for the resolution/frame rate, causing a failed `configure`, a fallback to Baseline, and lower quality at the same bitrate.
    - **Fix:** From `caps.profileLevels`, filter entries whose `profile` is `AVCProfileHigh`, choose the highest level whose macroblock rate covers `width × height × fps`, and set both `KEY_PROFILE` and `KEY_LEVEL`. If no compatible High level exists, do not request High profile.
    - **Impact:** low · **Effort:** S

13. **Scope and expire the encoder failure blacklist**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:91-98`, `:123`
    - **Problem:** `EncoderTrouble.bad` and `HighRefused` are process-lifetime sets. `bad` is keyed only by codec name, so one transient failure (e.g. the encoder was temporarily busy) permanently ranks that codec last for every later export, including smaller sizes where it works, pushing exports onto slower software encoders.
    - **Fix:** Key failures by `name|mime|codedSize|fps|profile`, track a failure count, and expire entries after a time window or a successful open. Clear the sets on process start. Keep a separate permanent set only for `ERROR_UNSUPPORTED`/permanent codec errors; do not demote a codec for a size it has not failed at.
    - **Impact:** medium · **Effort:** S

14. **Reuse audio block buffers and write directly into the codec input**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:470-476`, `:484-485`
    - **Problem:** Every ~0.5 s block allocates the mixer's `ShortArray`, then `toChannels` allocates another array for mono, then `.copyOf(want * channels)` always allocates again even when the size matches. At 44.1 kHz stereo this is about 88 KB per array and 176–220 KB of short-lived garbage per block (~350–440 KB/s), which can cause GC pauses that starve the audio feeder and add input latency.
    - **Fix:** Allocate one `ShortArray(rate / 2 * channels)` per `feedAudio` call and add a `mixInto(startUs, endUs, dest): Int` API to `AudioMix` (or copy from the existing mixer output into the reusable buffer). Downmix in place, pad only the final block, and copy directly into the MediaCodec input `ShortBuffer` in chunks.
    - **Impact:** medium · **Effort:** M

15. **Use `findEncoderForFormat` and prefilter audio encoder candidates**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:493-509`
    - **Problem:** `startEncoder` enumerates every encoder for the mime and calls `configure` + `start` in enumeration order until one succeeds. For AAC at a specific rate/channel count/bitrate, an incompatible codec fails only after create/configure/start; on devices with several AAC encoders this adds startup latency to every audio export and can pick a worse codec.
    - **Fix:** Call `MediaCodecList(REGULAR_CODECS).findEncoderForFormat(format)` first, then validate `audioCapabilities` (`supportedSampleRates`, `maxInputChannelCount`, `bitrateRange`) before `createByCodecName`. Sort remaining fallbacks hardware-first and configure only candidates that advertise the requested settings.
    - **Impact:** medium · **Effort:** S

16. **Batch per-frame engine dispatches during rendering**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:239`, `:247-262`, `:316` (also `:289`, `:307`)
    - **Problem:** Each frame calls `ExportSession.render` or `renderInto`, which performs `atFrame` → `withContext(dispatcher)` → `prepareTextTime` → native draw. A 10-minute 60 fps export performs 36,000 coroutine dispatches and 36,000 `prepareTextTime` calls; the render loop also suspends between frames, so the engine thread can go idle while the caller handles progress.
    - **Fix:** Add an `ExportSession.renderFrames(frames: IntArray, presentNs: LongArray, onFrame: (Int) -> Unit)` API that runs the loop inside one `withContext(dispatcher)`, calls `prepareTextTime` per frame, and sends throttled progress through a `Channel`. Keep the existing per-frame API for tests and one-off stills.
    - **Impact:** medium · **Effort:** M

17. **Add a stall timeout to ImageWriter and EncoderFeed waits**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:287`, `:305-306`
    - **Problem:** `writer.dequeueInputImage()` blocks indefinitely, and `feed.ready()` waits on a `Future.get()` with no timeout. If the encoder stalls (thermal shutdown, codec error, or a stuck native copy), the export thread blocks forever, the foreground service and partial wake lock persist, and cancellation cannot interrupt the native wait.
    - **Fix:** Add a watchdog around the frame loop: if no frame has completed for 10 s, set the failure, call `codec.stop()`, and surface `ExportStalled`. Use `Future.get(5, TimeUnit.SECONDS)` in `EncoderFeed.done`, and check `stop` between waits so the service can always end.
    - **Impact:** medium · **Effort:** M

18. **Use the ImageWriter path for crop-only (540p padding), not just no-crop**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:282-284`, `:302-303`
    - **Problem:** The zero-copy ImageWriter path is disabled whenever `crop != null`. Any 540p export that needs coded-size padding falls back to `EncoderFeed`, which allocates two full RGBA `HardwareBuffer`s and performs a native GPU copy per frame, adding a full-frame blit and roughly 2× buffer memory for a common resolution.
    - **Fix:** Build the ImageWriter at coded size and add a padded render entry (`renderBufferPadded(buffer, timeMs, padRight, padBottom)`) that sets the viewport/clears the pad; then allow `crop != null` on API 33. Keep `EncoderFeed` only for the rotation case, which needs a geometric transform.
    - **Impact:** medium · **Effort:** M

19. **Reuse block buffers in the WAV and MP3 writers**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/AudioExport.kt:176-179`, `:197-198`, `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:484-485`
    - **Problem:** `writeWav` allocates the mixer's `ShortArray`, then `toChannels` (another array for mono), then a PCM `ByteArray`; `writeMp3` allocates the mixer array, a `toChannels` copy for mono, and a JNI `ByteArray`. At 44.1 kHz/16-bit stereo a 0.5 s block is 88 KB, so audio-only exports generate hundreds of MB of short-lived arrays and repeated conversions.
    - **Fix:** Add a reusable block buffer and a `mixInto` variant; downmix into the same buffer and write PCM bytes into a reused `ByteArray`/`ByteBuffer`. Only allocate when the requested size changes, and pass the reusable buffer to the MP3 JNI encoder.
    - **Impact:** medium · **Effort:** M

20. **Avoid the per-block JNI `ByteArray` in the MP3 encoder**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/AudioExport.kt:30`, `:198`
    - **Problem:** `nativeEncode` returns a new `ByteArray` for every encoded block; JNI must allocate and copy the compressed frame into a Java array, then `BufferedOutputStream.write` copies it again into the 64 KB buffer. At 128 kbps this is modest (~16 KB/s), but the allocation and double copy occur for every block of every MP3 export.
    - **Fix:** Add `nativeEncode(handle, pcm, frames, directBuffer): Int` that writes into a reusable direct `ByteBuffer` and returns the byte count; write that buffer to `Channels.newChannel(out)` directly. Keep the array-returning method for tests and fallback.
    - **Impact:** low · **Effort:** M

21. **Write FLAC frames directly from the codec `ByteBuffer`**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/AudioExport.kt:114-120`
    - **Problem:** `FlacSink.write` allocates `ByteArray(info.size)`, copies the codec buffer into it, then `BufferedOutputStream.write` copies it again into the 64 KB buffer. FLAC frames arrive roughly every 4096 samples, so this is not huge, but both copies are pure overhead and the allocation churns.
    - **Fix:** If the codec buffer is array-backed, duplicate it, set position/limit to `info.offset`/`info.offset + info.size`, and write `dup.array()` at `dup.arrayOffset() + dup.position()`. Otherwise create `Channels.newChannel(out)` once and write the positioned duplicate. Remove the per-frame `ByteArray` allocation.
    - **Impact:** low · **Effort:** S

22. **Replace the 50 ms `encodeAudio` supervisor poll with worker completion signaling**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/AudioExport.kt:236-249`
    - **Problem:** The `while (workers.any { it.isAlive })` loop wakes every 50 ms for the entire audio export, reads the `fed` `AtomicLong`, calls `beat`, compares `System.nanoTime`, and calls `checkStorage`. A 2-hour M4A/Ogg/FLAC export causes 144,000 wakeups, keeping the foreground service CPU busy and adding scheduling jitter.
    - **Fix:** Have the workers complete a `Channel`/`CompletableFuture` when they finish, and await that with a timeout for stall detection; use `delay(250–500)` only as a fallback. Check storage only when `fed` advances by about 5 seconds of frames (`rate * 5`) rather than on every tick.
    - **Impact:** low · **Effort:** S

23. **Use one decode deadline for the whole export verification**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportVerify.kt:149`, `:163`, `:170`, `:181`
    - **Problem:** `decodeBudgetMs` gives each probe a fresh 0.8–5 s budget. A large file can spend the per-probe budget three times (about 2.5 s at 4K, 5 s at 8K), so verification can take 7.5–15 s or more after the file is already written, keeping the UI in the running phase.
    - **Fix:** Compute one `deadline = SystemClock.elapsedRealtime() + decodeBudgetMs(...)` in `decodeFrames` and pass it to all three probes; if the deadline passes, return null/unchecked instead of starting another probe. Budget the first/last frames first and treat the middle look as optional.
    - **Impact:** medium · **Effort:** S

24. **Stop decoding an animated GIF twice during verification**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportVerify.kt:333-339`, `:345-364`, `:268-319`
    - **Problem:** For an animated GIF, `verifyPicture` first calls `decodedSize` (ImageDecoder decodes a software bitmap at a sampled size) and then `gifFacts` streams the entire file to count frames and duration. Large GIFs are read twice and decoded at least once just to obtain dimensions that are available in the GIF header.
    - **Fix:** For `expect.animated`, call `gifFacts` first and use `gif.width`/`gif.height` when the header is valid; skip `decodedSize` for GIFs and fall back to ImageDecoder only for non-GIF or malformed files. This removes one full decode and one full file read.
    - **Impact:** medium · **Effort:** S

25. **Avoid scanning every sample to find the last sample time**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportVerify.kt:174-178`
    - **Problem:** After `seekTo(duration, SEEK_TO_PREVIOUS_SYNC)`, the code loops `extractor.sampleTime`/`advance()` to the end of the track to find `lastSample`. If the final GOP is long (5–10 s on some encoders), this walks hundreds of samples and reads their headers before seeking back and decoding the last frame.
    - **Fix:** Derive the expected final timestamp from the track duration and frame duration (`durationUs - 1_000_000L / fps`) and compare the decoded last PTS to it with a tolerance of about 1.5 frame durations. That avoids walking the final GOP to EOS; only fall back to the existing sample scan if the track duration is missing or zero.
    - **Impact:** low · **Effort:** S

26. **Increase the GIF parser buffer and skip block payloads without copying**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportVerify.kt:269`, `:278-286`
    - **Problem:** `gifFacts` uses `input.buffered()` (8 KB default) and calls `readFully(buffer, 0, size)` into a 768-byte scratch for every image-data sub-block. Animated GIF payloads are mostly sub-blocks of at most 255 bytes, so a large GIF causes tens of thousands of copies through the scratch and DataInputStream.
    - **Fix:** Wrap the stream in `BufferedInputStream(input, 1 shl 16)` and use `skipBytes(size)` for payload blocks, keeping the scratch only for the 3-byte delay field and headers. `skipBytes` still consumes the data but avoids the per-block copy and method overhead.
    - **Impact:** low · **Effort:** S

27. **Batch pending-export journal writes instead of O(n²) per-frame rewrites**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportStore.kt:130`, `:116-117`, `:32-41`
    - **Problem:** On the MediaStore path, every sequence frame calls `save` → `openScoped` → `pending.add` (append a line, open/close the file), then on publish `done` → `pending.remove`, which reads all lines, filters, writes a `.new` file, and renames. For N frames this is O(N²) line I/O and several file open/close/rename operations per frame; 1000 frames means roughly 1,000,000 line operations and 1000+ renames.
    - **Fix:** Keep pending entries in an in-memory `LinkedHashSet`, append to the file in batches (e.g. every 32 entries or once per second), and compact only when tombstones exceed 25%. Use an append-only journal with tombstones and compact at startup; skip pending tracking entirely for sequence frames that are published immediately.
    - **Impact:** high · **Effort:** M

28. **Stop creating and renaming a `.part` document for every sequence frame**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportStore.kt:270-296`, `:299-307`
    - **Problem:** `TreeExport.save` uses `open`, so each frame creates a `.part` document, queries `renames(made)`, opens an fd, writes, renames to the final name, and removes the pending entry. That is at least four to six ContentProvider binder calls per frame; a 300-frame sequence performs ~1,500 SAF operations, often tens of milliseconds each, so sequence export can spend minutes in SAF overhead.
    - **Fix:** For sequence exports, create the final document directly with `create(name, mime, dir)` (names are unique; delete on write failure) and skip `.part`/rename. Reserve the atomic `.part` path for single-file video/audio exports where crash recovery matters.
    - **Impact:** high · **Effort:** M

29. **Cache SAF capability probes per tree instead of per document**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportStore.kt:260-268`, `:273-284`
    - **Problem:** `renames()` queries `COLUMN_FLAGS` for every created `.part` document, and `open()` tries `"rw"`, then `"w"` plus an `lseek`, for every file that needs seek. Rename support and seekability are properties of the provider/tree, so repeated exports and sequences repeat the same binder probes hundreds of times.
    - **Fix:** Probe once per `TreeExport` instance (or per authority/tree URI) and cache `supportsRename`, `supportsRw`, and `seekable` booleans. Re-probe only on the first failure; use the cached values to choose the `.part` or direct-create path and the `"rw"`/`"w"` mode without trial opens.
    - **Impact:** medium · **Effort:** M

30. **Buffer the `save()` output streams**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportStore.kt:169`, `:215`, `:232-235`
    - **Problem:** `MediaStoreExport.save` writes through `fdStream`, a `FilterOutputStream(FileOutputStream(fd))` with no buffer, and `FolderExport.save` uses `file.outputStream()` (a bare `FileOutputStream`). Callers such as PNG/WebP encoders, the XML writer, staged file copies, and package zips often write small chunks, so every write becomes a syscall.
    - **Fix:** In `save`, wrap the sink in a `BufferedOutputStream(..., 1 shl 16)` whose `close` only flushes (or explicitly flush before `publish`). Keep `open` unbuffered because MediaMuxer/ffamp need direct seekable fd writes; apply the same wrapper in `FolderExport.save`.
    - **Impact:** medium · **Effort:** S

31. **Replace the linear name scan in `freeFile`**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportStore.kt:194-199`
    - **Problem:** `freeFile` starts at suffix 1 and calls `File.exists()` for each candidate until a free name is found. Exporting the same name N times costs 1+2+…+N stats; a folder with hundreds of duplicates makes each new export progressively slower and does O(n) syscalls.
    - **Fix:** List the directory once (`dir.list()`), build a set of existing names, and choose the first free suffix from the set (or parse the maximum existing suffix). If the base name does not exist, return immediately. Cache the last suffix per `(dir, base)` in the `ExportStore` instance.
    - **Impact:** low · **Effort:** S

32. **Cache notification formatters and `PendingIntent`s**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:194-211`
    - **Problem:** `progressNotification` rebuilds the notification up to twice per second. Each build creates a `NumberFormat` (locale data), calls `packageManager.getLaunchIntentForPackage`, and creates two `PendingIntent`s with `FLAG_UPDATE_CURRENT`; these are main-thread binder/locale operations while the export runs, causing jank and extra CPU.
    - **Fix:** Cache `NumberFormat.getPercentInstance()`, the launch `PendingIntent`, and the cancel `PendingIntent` as lazy fields. Build the notification from those cached objects and only update the content text/progress; alternatively use a precomputed `"$percent%"` string if localized percent formatting is not required.
    - **Impact:** medium · **Effort:** S

33. **Create the notification channel once**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:130-131`
    - **Problem:** `onStartCommand` calls `NotificationManagerCompat.createNotificationChannel` every time, including the cancel action and service restarts. Each call is a binder round trip and constructs a new channel object, although the channel is immutable after creation.
    - **Fix:** Create the channel in `onCreate` behind an `AtomicBoolean`/`by lazy`, or check `NotificationManagerCompat.getNotificationChannel(Channel) == null` before creating it. Keep `onStartCommand` focused on `startForeground` and progress setup.
    - **Impact:** low · **Effort:** S

34. **Drive progress from changes instead of a 500 ms Handler poll**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/ExportService.kt:145-161`, `:239`
    - **Problem:** The service posts `tick` every 500 ms for the whole export; `update()` wakes the main looper even when `percent()` and the title are unchanged, then reposts. A 2-hour export causes 14,400 main-thread wakeups, preventing idle and adding jank while the exporter is already updating `ExportRun.progress`.
    - **Fix:** Expose progress as a `MutableStateFlow<Float>` or a callback that posts a notification only when the percent/title changes (conflated), or have the exporter post a message when progress crosses a threshold. If polling is kept, use 1–2 s and `postAtTime` aligned to the next second; stop the tick immediately when `!running`.
    - **Impact:** low · **Effort:** S

35. **Replace the string-based SPS parser with a bit reader/writer**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/AvcExportCrop.kt:19-32`, `:92-101`
    - **Problem:** `cropAvcSps` converts the SPS to a `String` with eight characters per byte, calls `substring(at, at + size).toInt(2)` for every field, and builds the cropped SPS as another bit-string before re-encoding. Although an SPS is small, the crop path can invoke this for repeated parameter sets, and every invocation creates dozens of strings/substrings plus a bit-string copy of the SPS.
    - **Fix:** Implement a `BitReader` over the `ByteArray` (an `Int` bit buffer with `read(n)`/`skip(n)`) and a `BitWriter` that appends bits to a `ByteArrayOutputStream`. Parse the profile/chroma/frame-crop fields into locals and write the new crop offsets directly, eliminating all `String`/`substring` allocations.
    - **Impact:** medium · **Effort:** M
