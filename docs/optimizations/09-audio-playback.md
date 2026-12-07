# Audio Playback, Mixing and Buffering — 35 Optimizations

1. **Replace the per-clip decoder thread with a bounded decode pool**
   - Evidence: `shared/kotlin/app/absentmotion/audio/LayerStream.kt:64` (`Thread({ run() }, "am-audio-stream").apply { isDaemon = true; start() }`), `LayerStream.kt:26` (constructed inside `keepFor`)
   - Problem: Every stream in the ±1.5 s window owns an OS thread with its own stack, a `MediaCodec`, and a 3 s ring. Twenty concurrent clips means twenty threads created/started from the playback path, all scheduled against the `URGENT_AUDIO` mixer thread.
   - Fix: Move fills onto a fixed pool of 2–4 decode workers (or one scheduler that round-robins streams), enqueueing a fill task only when `room() >= 2048`, and park idle streams on a condition instead of dedicating a thread. Keep the pool below `THREAD_PRIORITY_URGENT_AUDIO`.
   - Impact: high · Effort: M

2. **Copy the mix window outside the producer lock**
   - Evidence: `shared/kotlin/app/absentmotion/audio/LayerStream.kt:260-274` (`lock.withLock { … copyWindow(voice.base, voice.size, voice.win) … }`), `LayerStream.kt:280-293`, `LayerStream.kt:168-175`
   - Problem: `mix` performs the whole 2×(1024+128)-sample conversion inside the same `ReentrantLock` the decoder needs for `append` and `room`, so the producer stalls behind the mixer's copy while the ring is being drained; the lock is also held across `changed.awaitNanos`.
   - Fix: Under the lock, read `startAbs/endAbs/headStart/headEnd/eof` and publish `keepFrom` (which `room()` already honors), then release the lock and run `copyWindow` from the snapshot; re-check that `startAbs` did not move past `base` and retry once if it did.
   - Impact: high · Effort: M

3. **Remove the per-sample modulo and redundant branches in `copyWindow`**
   - Evidence: `shared/kotlin/app/absentmotion/audio/LayerStream.kt:281-292` (`val at = (abs % cap).toInt() * 2`), `LayerStream.kt:283-291`
   - Problem: Each output frame runs an integer modulo (~20–40 cycles), two range tests against `startAbs/endAbs`, two more against `head`, plus two multiplies. That is 1024 modulos per clip per block, ~48 k/s per clip, before any resampling.
   - Fix: Compute the covered range once (`lo = max(base, startAbs)`, `hi = min(base+frames, endAbs)`), derive `at = lo % cap` once, then walk at most two contiguous runs with plain indexes; do the same for the head segment and zero-fill the uncovered prefix/suffix once.
   - Impact: high · Effort: S

4. **Replace 10 ms timed awaits with condition signalling**
   - Evidence: `shared/kotlin/app/absentmotion/audio/LayerStream.kt:82-84` (`changed.await(10, TimeUnit.MILLISECONDS)`), `LayerStream.kt:197`
   - Problem: Every open stream wakes 100 times per second when the ring is full or empty and re-acquires the lock to re-evaluate `room()`. Thirty open clips produce ~3 000 pointless wakeups/s on battery-powered devices.
   - Fix: Use untimed `changed.await()` and signal from the consumer after `copyWindow` advances `keepFrom` (`mix` already signals at line 262), plus signal from `close()`. Keep a timeout only for the initial open, and split "room available" and "data available" into separate conditions.
   - Impact: medium · Effort: S

5. **Stop rebuilding `keepFor` state on every audio block**
   - Evidence: `shared/kotlin/app/absentmotion/audio/LayerStream.kt:17` (`val wanted = HashSet<Long>()`), `LayerStream.kt:21` (`clip.cue(t0)`), `LayerStream.kt:29` (`keys.filter { … }`), calls at `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:203,278-280`
   - Problem: `keepStreams` runs under the `streams` monitor every 21–46 ms, allocates a `HashSet` and a filtered key list, and evaluates `clip.cue(t0)` (nested `timeAt` plus `VideoTiming.mediaMs`) for every clip, although almost all blocks cross no clip boundary.
   - Fix: Keep a reusable set and removal list in the engine, precompute the next clip boundary and run `keepFor` only when `t0` crosses it (or every 250 ms), and cache each clip's cue between calls.
   - Impact: medium · Effort: S

6. **Never seek from the mixer thread; seek only in `prepare`**
   - Evidence: `shared/kotlin/app/absentmotion/audio/LayerStream.kt:227` (`request(next * 1000.0 / r, false)`), `LayerStream.kt:231` (`request((from - 256) * 1000.0 / r)`), `LayerStream.kt:263-267` (wait loop), `LayerStream.kt:320` (single 4 ms `waitUntil` shared by all clips)
   - Problem: A read-window miss detected in `mix` calls `request`, bumps `seekGen`, and requires a codec `flush()` plus `MediaExtractor.seekTo`, which takes tens of milliseconds; `mix` only waits 4 ms for all clips, so it gives up, restarts the voice, and outputs a gap. The float equality on `seekMs` re-issues requests on rounding differences.
   - Fix: Restrict seeking to `prepare()` driven by `keepFor`, which runs ahead of playback; on an unexpected miss, emit silence for that span without touching `seekGen` more than once; compare seek targets with an epsilon (`abs(seekMs - target) > 0.5`).
   - Impact: high · Effort: M

7. **Make `LayerStream.close()` cancel the decode thread and its codec**
   - Evidence: `shared/kotlin/app/absentmotion/audio/LayerStream.kt:295-298` (`closed = true; lock.withLock { changed.signalAll() }`), `LayerStream.kt:86` (`decoder.next()`), `LayerStream.kt:109-111` (decoder closed only in `finally`)
   - Problem: `close()` cannot interrupt a blocking `next()`; the thread and its `MediaCodec` live until the call returns (up to the 10 s stall timeout in `PcmDecoder`). Rapid scene edits accumulate live codecs and threads, and codec exhaustion then shows up as clips that silently fail to play.
   - Fix: Store the thread, `interrupt()` and `join(200 ms)` from a background thread in `close()`, and add a volatile `closed` flag to `PcmDecoder.decoded()` so a cancel does not wait for the stall timeout.
   - Impact: high · Effort: M

8. **Resolve each clip's stream once per block**
   - Evidence: `shared/kotlin/app/absentmotion/audio/LayerStream.kt:322,329,331` (`stream(clip)`), `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:276` (`synchronized(streams) { … }`), `pc/src/standins/kotlin/app/absentmotion/audio/DeskAudioEngine.kt:204`
   - Problem: `mixStreams` calls `stream(clip)` up to three times per clip (once per span iteration at line 329), and each call takes the `streams` monitor, so a 30-clip scene performs up to 90 contended lock acquisitions per block.
   - Fix: Fetch `val source = stream(clip)` once before the span loop, pass it to `resolveDuration`, `restart`, and `mix`; better, have `keepFor` return the resolved stream list so the mixer never touches the map.
   - Impact: medium · Effort: S

9. **Shrink the open-ahead window and the initial ring prefill**
   - Evidence: `shared/kotlin/app/absentmotion/audio/LayerStream.kt:19` (`t0 + AHEAD_MS < clip.startMs`), `LayerStream.kt:302` (`AHEAD_MS = 1500.0`), `LayerStream.kt:81-85` (fills until `room() < 2048`), `LayerStream.kt:137` (`cap = 3 * sourceRate`)
   - Problem: `keepFor` opens a decoder for every clip starting within 1.5 s, and each new stream immediately decodes a full 3 s into its ring. On Android each open clip consumes a `MediaCodec`; busy timelines hit the codec limit and burn CPU/IO decoding audio the user may scrub past.
   - Fix: Open at ~300–500 ms lookahead, prefill ~0.5–1 s (grow only while the clip is actually playing), and cap concurrently open decoders with an LRU/priority queue keyed by time-to-play.
   - Impact: high · Effort: M

10. **Cut the `AudioTrack` buffer to a low-latency size**
    - Evidence: `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:170-176` (`bufferFrames = max(bytes / 8, BLOCK * 6)`, `setBufferSizeInBytes(bufferFrames * 8)`), `AudioEngine.kt:283` (`BLOCK = 1024`)
    - Problem: At 48 kHz the buffer is at least 6×1024 = 6144 frames = 128 ms, and the mixer blocks once it is full, so preview audio trails the video by ~130 ms and every mix change becomes audible only after that delay.
    - Fix: Use `BLOCK = 256` (5.3 ms) with `bufferFrames = max(minFrames, 3 * BLOCK)`, set `setPerformanceMode(PERFORMANCE_MODE_LOW_LATENCY)`, and shrink `setBufferSizeInFrames` after `play()` when the device reports a larger minimum.
    - Impact: high · Effort: S

11. **Stop hiding scheduling overruns behind `WRITE_BLOCKING`**
    - Evidence: `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:258-266` (`track.write(…, AudioTrack.WRITE_BLOCKING)`), `AudioEngine.kt:202-223` (mix/write loop with no underrun check)
    - Problem: A mix overrun silently blocks the next `write`, so glitches are never attributed to a late block, and `getUnderrunCount()` is never read; buffer and quality tuning therefore has no feedback signal.
    - Fix: Keep one block of slack, use `WRITE_NON_BLOCKING` with `getTimestamp`/`getPlaybackHeadPosition` pacing (or check `getUnderrunCount()` every 16 blocks), and log the per-block mix duration so regressions are visible.
    - Impact: medium · Effort: M

12. **Reuse one `AudioTrack` across sessions**
    - Evidence: `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:172-177` (track built in `Session.run`), `AudioEngine.kt:231-234` (released in `finally`), `AudioEngine.kt:159-160` (pause/flush on halt)
    - Problem: Every `play()` performs `getNativeOutputSampleRate`, `getMinBufferSize`, builder configuration and allocation, and every stop releases the track, so rapid preview starts pay 10–40 ms of setup and can drop the first block.
    - Fix: Create one track per output rate in `AudioEngine`, reuse it across sessions with `pause()`/`flush()`/`play()`, and rebuild only when the routed device or sample rate changes.
    - Impact: medium · Effort: M

13. **Replace the preroll polling loop with readiness signalling**
    - Evidence: `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:241-256` (`Thread.sleep(5)` inside a 1.5 s deadline), `AudioEngine.kt:245-251` (`clips.all { … prepare(pos) }`)
    - Problem: `preroll` polls every 5 ms (up to 300 iterations), re-evaluating `mediaAt`/`wrap` for every clip and re-taking the streams lock; time-to-first-audio is still bounded by the slowest `MediaCodec` open.
    - Fix: Have `LayerStream.prepare` expose a per-`seekGen` latch/future completed when the first post-seek chunk is placed, and await all of them with one deadline; compute each clip's target position once before the loop.
    - Impact: medium · Effort: M

14. **Use the native limiter for the live master chain**
    - Evidence: `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:150` (`private val limiter = SafeLimiter(rate)`), `shared/kotlin/app/absentmotion/audio/FxRack.kt:61-83` (Kotlin per-sample limiter), `shared/kotlin/app/absentmotion/audio/OfflineMix.kt:20` (export already uses `NativeFx.limiter`)
    - Problem: Live playback runs a per-sample Kotlin limiter (branch, `abs`, division, two `coerceIn`) with no lookahead, while the C++ limiter with lookahead is already loaded and used for export.
    - Fix: `val limiter = NativeFx.limiter(rate) ?: SafeLimiter(rate)` in `Session`, keeping the Kotlin path only as the fallback when `amengine` fails to load.
    - Impact: medium · Effort: S

15. **Gate the true-peak meter on level and rate**
    - Evidence: `shared/kotlin/app/absentmotion/audio/LiveMix.kt:51-68` (3 sub-phases × 12 taps × 2 channels per sample), `LiveMix.kt:27-30` (separate abs-max pass), `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:271` (`mix.measure(out, BLOCK)` per block)
    - Problem: The meter performs 72 multiply-adds per sample (~3.5 M/s at 48 kHz) on the mixer thread plus a second full scan, even when the program is far below the ceiling and the UI only needs ~20 Hz updates.
    - Fix: Run the cheap abs-max first and invoke `TruePeak` only when it exceeds ~0.7 of the ceiling; reuse the FIR pass maximum as the peak value; publish the UI level at most every 50 ms.
    - Impact: high · Effort: M

16. **Share decoders between clips that reference the same media**
    - Evidence: `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:279` (`PcmDecoder(context, it.uri)`), `shared/kotlin/app/absentmotion/audio/LayerStream.kt:26,69` (one stream per clip id), `shared/kotlin/app/absentmotion/audio/AudioClip.kt:136-138` (ids derive from the track instance, not the URI)
    - Problem: Two layers using the same file get distinct clip ids and therefore separate `LayerStream`s, `PcmDecoder`s, `MediaCodec`s, 3 s rings and threads; a project reusing one 5 s sound ten times decodes it ten times concurrently.
    - Fix: Introduce a ref-counted `MediaSource` per `(uri, sampleRate)` that owns the demuxer/codec and hands out per-stream cursors; for short files (≤10 s) cache decoded PCM once and let streams read from the shared buffer, closing the source when the last stream releases it.
    - Impact: high · Effort: L

17. **Diff clips on scene updates instead of rebuilding every `AudioClip` and `VideoTiming`**
    - Evidence: `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:463` (`audio?.setScene(next)` on every prepared scene), `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:85` (`AudioClip.of(scene, wait = false)`), `shared/kotlin/app/absentmotion/audio/AudioClip.kt:51` (`private val timing = VideoTiming(layer)`), `shared/kotlin/app/absentmotion/model/VideoTiming.kt:43-66` (expands each non-linear segment into up to 250 samples and calls `NativeEngine.ease`), `VideoTiming.kt:116-121` (existing `videoTiming` LRU that `AudioClip` bypasses)
    - Problem: Every scene update walks all layer tracks and rebuilds every clip (including video layers, which also produce `AudioClip`s); each clip constructs a fresh `VideoTiming`, so thousands of speed points and native easing calls are recomputed on the engine thread while a keyframe is being dragged.
    - Fix: Diff by layer id + node identity and reuse unchanged `AudioClip`/`LayerStream` objects; use the cached `layer.videoTiming` inside `AudioClip` instead of `VideoTiming(layer)`; skip the whole rebuild when `scene.node === last.node`.
    - Impact: high · Effort: M

18. **Bulk-convert PCM in `PcmDecoder.fill`**
    - Evidence: `android/src/main/kotlin/app/absentmotion/audio/PcmDecoder.kt:181-186` (`src.get(f * channels)` per frame), `PcmDecoder.kt:172-178` (float path: multiply, clamp, `toInt` per sample), `PcmDecoder.kt:157-171` (multichannel path)
    - Problem: Absolute `ShortBuffer.get(index)` per sample per channel adds a bounds check and index arithmetic per sample, and the float path adds a multiply and two clamps; at 48 kHz stereo this is ~96 k conversions/s per decoded file inside the producer thread.
    - Fix: For 16-bit stereo (the common case) use `buffer.asShortBuffer().get(out, 0, frames * 2)` — the interleaved layout already matches — bulk-copy mono into a scratch and duplicate, and use `FloatBuffer.get(scratch, 0, n)` followed by one tight conversion loop for float PCM.
    - Impact: high · Effort: S

19. **Batch decoder output instead of one buffer per `next()`**
    - Evidence: `android/src/main/kotlin/app/absentmotion/audio/PcmDecoder.kt:102-139` (`decoded()` returns after a single output buffer), `PcmDecoder.kt:120` (`dequeueOutputBuffer(info, 5_000)`), `PcmDecoder.kt:105` (`System.nanoTime()` per iteration)
    - Problem: Each refill performs an input-queue/output-dequeue JNI round-trip and can wait 5 ms for one 1024-frame buffer, so the producer adds latency exactly when the ring is empty; a 21 ms chunk requires several of these trips.
    - Fix: After queueing input, loop `dequeueOutputBuffer(info, 0)` and append frames until a target (e.g. 4096 frames) or EOS, then return; keep the timed wait only until the first buffer of a batch arrives and grow `chunk.pcm` once to the target size.
    - Impact: medium · Effort: M

20. **Only clear the FX scratch when the clip actually contributes samples**
    - Evidence: `shared/kotlin/app/absentmotion/audio/FxRack.kt:100-105` (`if (clip.fx == null) return out; … Arrays.fill(scratch, 0, 2 * frames, 0f)`), `shared/kotlin/app/absentmotion/audio/LayerStream.kt:323` (`val dst = rack.target(clip, out, frames)` before any `span` check)
    - Problem: `mixStreams` requests the FX buffer for every clip with effects before knowing whether the clip has samples in this block; a silent or not-yet-started clip still zeroes 2×1024 floats (8 KB) per block — ~4 MB/s of dead writes for ten effect clips, plus cache pollution.
    - Fix: Compute the spans first and call `rack.target` only when a span exists (or pass `span.from/span.to` and clear only that range); keep the `slot?.tail > 0` path so tails still render.
    - Impact: medium · Effort: S

21. **Evaluate animated FX values into a slot buffer and upload only on change**
    - Evidence: `shared/kotlin/app/absentmotion/audio/FxRack.kt:130` (`if (slot.values !== spec.values) { fx.set(spec.values); slot.values = spec.values }`), `FxRack.kt:108` (`clip.fxAt(t0)`), `shared/kotlin/app/absentmotion/audio/AudioFx.kt:231-233` (`frozenAt`/`specAt`), `AudioFx.kt:239-250` (new `IntArray` + `FloatArray` per spec), `shared/kotlin/app/absentmotion/audio/AudioClip.kt:58-59`
    - Problem: For a clip with animated FX parameters, `fxAt` builds a new `FxSpec` every block by copying `XmlNode` attributes per animated parameter and allocating two arrays; `slot.values` can therefore never match by identity, so `nativeSet` runs through `GetPrimitiveArrayCritical` 46 times/s per clip even when consecutive blocks have identical values.
    - Fix: Resolve each parameter's keyframes when the `AudioClip` is built, evaluate into a slot-owned `FloatArray`, and call `nativeSet` only when a value changed beyond an epsilon (or when a transport-time bucket changes).
    - Impact: high · Effort: M

22. **Derive effect tails from the chain and fade them per block**
    - Evidence: `shared/kotlin/app/absentmotion/audio/FxRack.kt:96-98` (`tailFrames = rate * TAIL_S`), `FxRack.kt:133-147` (per-sample fade branch and peak scan over the whole block), `FxRack.kt:174-179` (`TAIL_S = 10`)
    - Problem: Any clip with any effect keeps its native chain processing for 10 s after its last sample (480 blocks of full-chain work, reverb/echo included), even for memoryless chains where the output is silence; the fade loop also branches and computes `abs` per sample.
    - Fix: Compute the tail from the unit kinds (0 for EQ/filters/compressor/gate/pan/ring-mod, 2–4 s or `time × feedback` for echo, 2–3 s for reverb), close the slot after one quiet block, and apply the fade as a start/end gain ramp per block rather than a per-sample comparison.
    - Impact: medium · Effort: S

23. **Cache the gain envelope instead of rebuilding it twice per span**
    - Evidence: `shared/kotlin/app/absentmotion/audio/AudioClip.kt:55-56` (`gainLayer.copy(t = …).gain.coerceIn(0f, MAX_GAIN)`), `AudioClip.kt:94` (`gainAt(a), gainAt(b)`), `shared/kotlin/app/absentmotion/audio/AudioClip.kt:23` (`element(GainRef)?.valueAt(t)`), `shared/kotlin/app/absentmotion/model/Scene.kt:376` (`node.path(ref.name)`)
    - Problem: Every span allocates two `Layer` copies, splits and walks the `"gain"` path twice, scans the keyframe list twice and blends twice; a non-cubic easing segment also crosses into `NativeEngine.ease` for each endpoint, all on the mixer thread.
    - Fix: Resolve the gain element and its keyframe array once in the `AudioClip` constructor, evaluate both endpoints in one numeric pass using `Easing.at` (Kotlin cubic), and read `g0/g1` from that; return constants without evaluation when the envelope is not keyframed.
    - Impact: medium · Effort: S

24. **Reduce the cost of the pitch-shift correlation search**
    - Evidence: `shared/kotlin/app/absentmotion/audio/Voice.kt:136-160` (`matched`: 768-sample template, ~385 coarse scores at stride 2, five fine scores), `Voice.kt:109-123` (`stretched` calls it every `HOP = 1024` samples), `Voice.kt:131-134` (`mono()` clamps and converts per read)
    - Problem: Pitch-preserving playback performs ~150 k score iterations (each with clamp + two array reads + 2 multiply-adds) per 1024 samples per voice — roughly 7 M iterations/s per pitch-shifted clip — which is several times the cost of the actual resampling.
    - Fix: Cut `MATCH` to 256–384, use stride 4 for the coarse pass and a ±8 fine search, skip the search when grain energy is below a gate, and cache the mono template; use an FFT cross-correlation if quality must be kept. Reserve the current search for export.
    - Impact: high · Effort: L

25. **Hoist the per-sample clip-edge ramp out of the inner loop**
    - Evidence: `shared/kotlin/app/absentmotion/audio/Voice.kt:86-88` (`val t = clipMs0 + k * dtMs; gain = (g0 + (g1-g0) * k * inv) * (minOf(t, clipLenMs - t) / RAMP_MS).coerceIn(0.0, 1.0)`)
    - Problem: For every sample of every voice the code computes a time, a `minOf`, a divide and two clamps for a 2 ms clip-edge ramp, even though the envelope is only non-constant for ~96 frames at each end and the interior recomputes the same 1.0.
    - Fix: Precompute `rampFrames = ceil(RAMP_MS / dtMs)` and split the loop into head/interior/tail; the interior applies only `g0 + dg * k` (or a single gain when `g0 == g1`), and the edges index a precomputed ramp LUT.
    - Impact: medium · Effort: M

26. **Keep multiple sinc tables instead of flushing on every step change**
    - Evidence: `shared/kotlin/app/absentmotion/audio/Resampler.kt:69-78` (`if (k != key) { key = k; cutoff = …; phases.fill(null) }`), `Resampler.kt:16-29` (`kernel` computes `sin`/`cos` per tap), `Resampler.kt:46` (`step > 1.0001` selects the dynamic kernel)
    - Problem: With a keyframed speed ramp (or preview speed changes) the playback step changes across spans, so `k = round(step * 256)` flips periodically and every flip discards all 257 cached phases; the next 257 samples rebuild 16-tap kernels with ~48 transcendentals each on the audio thread.
    - Fix: Keep an LRU of kernel tables keyed by `k` (4–8 entries) rather than one, build at most one phase per sample, and bucket the cutoff so a 1-unit `k` change reuses the previous table.
    - Impact: medium · Effort: M

27. **Use `HIGH` resampling for live playback**
    - Evidence: `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:32` (`@Volatile var quality = Resampler.ULTRA`), `shared/kotlin/app/absentmotion/audio/Resampler.kt:45-56` (16-tap windowed sinc per sample, dynamic kernel above 1.0001), `Resampler.kt:38-44` (4-point cubic `HIGH`)
    - Problem: Live preview defaults to ULTRA — 32 multiply-adds plus a table lookup per sample per voice, versus roughly 8 operations for HIGH — for an inaudible difference at 1× speed on phone speakers; this is the largest per-sample cost in live mixing after pitch shifting.
    - Fix: Default live playback to `Resampler.HIGH` and keep `Resampler.ULTRA` for `OfflineMix`/export (it is already passed explicitly there at `AudioEngine.kt:79`); force HIGH whenever `abs(step - 1) < 0.001`.
    - Impact: high · Effort: S

28. **Render 16-bit export directly instead of float-then-short**
    - Evidence: `shared/kotlin/app/absentmotion/audio/OfflineMix.kt:30-31` (`floats(startUs, endUs).let { mixed -> ShortArray(mixed.size) { (mixed[it] * 32767f).roundToInt().coerceIn(-32768, 32767).toShort() } }`), `android/src/main/kotlin/app/absentmotion/export/AudioExport.kt:176-178` (16-bit WAV path calls `mix(...)`)
    - Problem: The dominant export formats (16-bit WAV, MP3, AAC) allocate a `FloatArray` for the whole request, then a `ShortArray` of the same size, and run `roundToInt` plus a clamp per sample; the float buffer is pure overhead.
    - Fix: Add `pcm16(startUs, endUs, out: ShortArray)` to `OfflineMix` that converts each 1024-frame `blockAt` result straight into shorts, and route `AudioExport`/`VideoExport` 16-bit paths through it.
    - Impact: medium · Effort: S

29. **Reuse an output buffer in `OfflineMix.floats`**
    - Evidence: `shared/kotlin/app/absentmotion/audio/OfflineMix.kt:36` (`val out = FloatArray(frames * 2)`), `OfflineMix.kt:38-45` (per-block `min` + `arraycopy`), `android/src/main/kotlin/app/absentmotion/export/AudioExport.kt:162` (`BlockFrames = 22050`), `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:470-474` (requests up to `rate/2` frames)
    - Problem: Every request allocates `frames × 2` floats — 176 KB for the 22 050-frame WAV block — and copies from the internal block in a loop; a five-minute export allocates and discards ~100 MB, adding GC pauses to the render pipeline.
    - Fix: Accept a caller-owned buffer (`floats(startUs, endUs, out)`) or expose a sequential `renderNext(out)` cursor, and reuse one scratch array in `writeWav`/`feedAudio`.
    - Impact: medium · Effort: M

30. **Replace the per-call buffer compaction in `OfflineSource`**
    - Evidence: `shared/kotlin/app/absentmotion/audio/OfflineMix.kt:204-209` (`val drop = minOf(from - 32768 - start, end - start); System.arraycopy(buf, 2 * drop, buf, 0, …)`)
    - Problem: `window()` shifts the retained tail on every call; during sequential export that memmoves roughly the 32 k-frame history plus read-ahead (~128 KB) every 1024 frames, costing more than the mixing and evicting L2.
    - Fix: Use a ring buffer with head/tail indexes (as `LayerStream` does) or an offset into a growable buffer, discarding the prefix only when the offset exceeds e.g. 64 k frames with a single copy.
    - Impact: medium · Effort: M

31. **Coarse-scan the span end for nested-scene clips**
    - Evidence: `shared/kotlin/app/absentmotion/audio/AudioClip.kt:110-117` (`while (to < n) { val next = source.timeAt(t0 + to * dt, true, false) …; timing.mediaMs(next.ms - gainLayer.startTime) … }`), `shared/kotlin/app/absentmotion/model/NestedScenes.kt:112-122` (`timeAt` allocates a `SceneTime` per parent), `shared/kotlin/app/absentmotion/model/VideoTiming.kt:92`
    - Problem: For a clip inside a nested scene, `nestedSpan` walks every sample of the block (up to 1024), allocating a `SceneTime` chain and evaluating `mediaMs` (wrap + remap + two linear point scans) per sample; this runs per nested clip per block and dwarfs the resampling.
    - Fix: Scan at a 32–64 frame stride while rate and `mediaMs` stay linear, refine only near a detected break (rate change or in/out crossing), and add an allocation-free `timeAt(rootMs, out: SceneTime)` overload.
    - Impact: high · Effort: M

32. **Binary-search the speed map instead of scanning it**
    - Evidence: `shared/kotlin/app/absentmotion/model/VideoTiming.kt:73` (`points.indexOfFirst { it.media > media }`), `VideoTiming.kt:86` (`indexOfFirst { it.item > item }`), `VideoTiming.kt:105` (`indexOfFirst` in `speed`), `VideoTiming.kt:51-59` (up to 250 samples added per non-linear key pair)
    - Problem: Every `mediaMs`/`speed` call linearly scans `points` from index 0; `mediaMs` performs `itemAt(origin)` plus `mediaAt`, i.e. two scans, and audio calls these repeatedly per block. A speed map with ten eased segments can exceed 2 000 points, so one block can spend hundreds of thousands of comparisons here.
    - Fix: Build parallel `DoubleArray`s of `item` and `media` and use `java.util.Arrays.binarySearch`; for the audio path, remember the last index and advance it monotonically because times increase.
    - Impact: high · Effort: S

33. **Bulk-convert to 16-bit in `DeskOutput.write`**
    - Evidence: `pc/src/standins/kotlin/app/absentmotion/audio/DeskOutput.kt:35-39` (`for (i in 0 until 2 * frames) { val v = (block[i] * 32767f).toInt().coerceIn(…); bytes[2*i] = v.toByte(); bytes[2*i+1] = (v shr 8).toByte() }`)
    - Problem: Every sample is clamped and split into two bounds-checked byte stores (96 k iterations/s at 48 kHz), which is more work than the mixer's output stage and adds to the audio-thread budget.
    - Fix: Keep a `ShortArray`/little-endian `ByteBuffer` pair, convert with one loop into the `ShortBuffer`, and write the backing bytes in one `line.write` call; reuse both buffers across blocks.
    - Impact: medium · Effort: S

34. **Remove the extra block from the desktop playhead latency**
    - Evidence: `pc/src/standins/kotlin/app/absentmotion/audio/DeskOutput.kt:116-119` (`delayNs = chunk + if (latencyNs >= 0) latencyNs else chunk`), `macos/native/audio_mac.cpp:15-17` (`kAudioDevicePropertyLatency + kAudioDevicePropertySafetyOffset + kAudioDevicePropertyBufferFrameSize`)
    - Problem: `latencyNs` already sums device latency, safety offset, the hardware buffer and stream latency, and `chunk` (one written block, `step × 1e9 / rate`) is added on top; `positionMs` therefore subtracts roughly one extra block (~10.7 ms at 512 frames/48 kHz), which shows up as playhead drift on macOS.
    - Fix: Use `delayNs = latencyNs` (or subtract `bufferFrames × 1e9 / rate` from the CoreAudio sum) and validate against a loopback measurement; re-read the latency when the default output device changes.
    - Impact: medium · Effort: S

35. **Memoize text-blip layout and stop touching WAV mtimes on every edit**
    - Evidence: `shared/kotlin/app/absentmotion/audio/TextBlips.kt:56-58` (`NativeEngine.blipTimes(layer.content, …)`), `TextBlips.kt:65-68` (key string, `File`, `setLastModified`), `TextBlips.kt:85-93` (queue/build/`AudioClip` construction), called at `AudioClip.kt:142` for every text layer
    - Problem: Every scene update re-runs the native text layout for every text layer, joins all blip times into a cache key, then `build()` writes the cached WAV's modification time — a disk metadata write — and rebuilds an `XmlNode`/`Layer`/`AudioClip`, even when the text is unchanged.
    - Fix: Memoize `blipTimes` and the resulting `AudioClip` by `(layer.id, layer.node identity)`; track last use in memory and touch the file only when it is older than half the sweep grace period, on the blips worker instead of the engine thread.
    - Impact: medium · Effort: S
