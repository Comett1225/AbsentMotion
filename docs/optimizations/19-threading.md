# Threading, coroutines, locks and native queues — optimization audit

Read-only audit of engine, export, audio and preview threading in `shared/kotlin`, `shared/cpp`, `pc` and `android`. No source was changed and no builds or tests were run.

1. **Bound the engine detach wait instead of blocking the caller indefinitely**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:423-440`
    - **Problem:** `detach()` posts the surface release to the `am-engine` handler and then calls `done.await()` with no timeout. When the handler is busy with a long `renderScene`, export draw, or a queued GPU recovery, the caller (surface destruction, often the UI thread) blocks until the handler drains.
    - **Fix:** Use `done.await(250, TimeUnit.MILLISECONDS)` and fall back to an asynchronous detach when it expires; perform the release on a dedicated serial engine queue and never wait on the main thread.
    - **Impact:** high · **Effort:** S

2. **Make `EngineThread.close()` await native teardown before returning**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:939-961`
    - **Problem:** `close()` sets `closed`, launches `videos.close()` on `mediaScope`, posts the engine teardown to the handler, then cancels `mediaScope` and returns immediately. A caller can destroy or reuse the surface and start a new engine while the old GPU context, video decoders, and native engine are still alive; the teardown coroutine has no join point.
    - **Fix:** Make `close()` suspend (or return a `Job`/`CompletableFuture`) and join the posted cleanup; cancel `mediaScope` only after the handler completion latch fires, and make the method idempotent.
    - **Impact:** medium · **Effort:** S

3. **Stop dropping preview captures when an export session owns `captureLock`**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:702-723` and `:871-913`
    - **Problem:** `capturePreviewFrame()` returns `null` immediately when `captureLock.tryLock()` fails. `exportSession()` holds that same mutex for the whole export, so `PreviewCache.prepare()` treats every frame as refused, increments its index, and leaves permanent holes in the preview cache instead of retrying the same frame later.
    - **Fix:** Queue capture requests through a priority channel, let preview capture a cheap still under a separate read lane, or retry the same frame with backoff when `tryLock` fails and record a contention reason instead of skipping it.
    - **Impact:** medium · **Effort:** M

4. **Move the audio-scene rebuild off the caller of `EngineThread.setScene()`**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:442-475` and `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:82-90`
    - **Problem:** `setScene()` calls `audio.setScene(next)` synchronously; that runs `AudioClip.of(scene, wait = false)` over every layer track and calls native text-blip timing on the caller. Every edit or keyframe update therefore does scene-wide audio parsing on the UI thread before the engine render is even posted.
    - **Fix:** Publish the new scene to a conflated channel consumed by `mediaScope` (or a dedicated audio-control dispatcher), keep the latest scene in an atomic reference, and rebuild clips there; cancel the previous rebuild by generation.
    - **Impact:** medium · **Effort:** S

5. **Open proxy decoders outside `proxyLock` in `DeskEngineThread`**
    - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:360-379`
    - **Problem:** `loadProxies()` holds `proxyLock` while computing `wanted`, probing `VideoProxies.ready`, and opening a `NativeVideoSource` for every changed proxy. A slow ffmpeg open or a large proxy file serializes all other proxy and scene operations, and the lock is held across `withContext(dispatcher)` hops.
    - **Fix:** Snapshot `current` and `wanted` under the lock, open the new sources outside it, then re-acquire only to swap/close the map entries; keep per-URI open failures instead of holding the lock through the attempt.
    - **Impact:** medium · **Effort:** M

6. **Do not close a Skia target that may still be the displayed frame**
    - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:582-594`
    - **Problem:** When the three-slot target ring needs a new bitmap, the old `targets[nextTarget]` is closed from a `SwingUtilities.invokeLater` callback. `shownTarget` and the `frame` Compose state can still reference that bitmap if the ring wraps before the EDT paints, so the render thread can free pixels that the UI is reading.
    - **Fix:** Never close a target until the EDT has swapped `frame` away from it; use a ref-counted or four-slot handoff where the producer only closes a slot after an explicit consumer release callback.
    - **Impact:** high · **Effort:** M

7. **Separate the frame-store map lock from disk I/O**
    - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:122-138` and `:173-180`
    - **Problem:** `put()` and `get()` are both `@Synchronized`; `get()` seeks and reads the backing `RandomAccessFile` while holding the same monitor that the render coroutine needs for `put()`. A slow disk read stalls cache writes and vice versa, producing preview jank under I/O pressure.
    - **Fix:** Guard only `records` with a short map lock, use `FileChannel.read(buffer, offset)` for immutable frame records under a separate I/O lock, and append with a single writer; do not share the `RandomAccessFile` file pointer across readers.
    - **Impact:** high · **Effort:** M

8. **Make preview-cache decoding preemptible on seek**
    - **Evidence:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:210-251` and `:298-301`
    - **Problem:** `FramePlayer` uses one `am-cache-decode` `HandlerThread`. `want()` posts `work` and `removeCallbacks` cannot stop an in-flight `store[frame]` read plus `BitmapFactory` decode; a seek during playback waits for the target decode and two `AHEAD` decodes before the new frame appears.
    - **Fix:** Check `wanted`/`epoch` before and after the store read and again before `asImageBitmap`, abandon stale work immediately, and decode on a dedicated single-thread dispatcher with explicit cancellation instead of a `HandlerThread`.
    - **Impact:** medium · **Effort:** S

9. **Avoid one `async(Dispatchers.IO)` per video layer per export frame**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/media/VideoLibrary.kt:120-137` (especially `:129-131`)
    - **Problem:** `withExact()` runs `wanted.map { async(Dispatchers.IO) { sessions...exact(...) } }.awaitAll()`. Export calls `withExact` once per frame, so an N-layer scene creates N coroutines per frame on the shared 64-thread IO pool while each `exact()` blocks in MediaCodec/SurfaceTexture work, competing with proxies, saves, and file IO.
    - **Fix:** Give each session a persistent worker/actor and await pre-created jobs, or use a dedicated decoder dispatcher such as `Dispatchers.IO.limitedParallelism(min(4, cores))`; keep frame-to-frame ordering per session without allocating a coroutine per layer per frame.
    - **Impact:** high · **Effort:** M

10. **Close evicted video sessions outside the global `VideoLibrary` mutex**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/media/VideoLibrary.kt:109-118`, `:149-155` and `:168-179`
    - **Problem:** `reconcile()`, `trim()`, and `settle()` call `session.close()` while holding the single `lock`. Closing stops and releases `MediaCodec`, the image reader, and the extractor, which can block for milliseconds; meanwhile preview requests, `withExact`, and `retry()` wait on the same mutex.
    - **Fix:** Collect sessions to close while holding the lock, remove them from the map, then close them after `withLock` (or hand them to a cleanup coroutine); keep map mutation and close ordering explicit.
    - **Impact:** medium · **Effort:** S

11. **Replace the `Thread.sleep(50)` proxy pause with a resumable job state**
    - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:269-275` and `:349`
    - **Problem:** `waitWhilePlaying()` runs on the single `am-proxy` dispatcher and sleeps 50 ms in a loop while playback is active. Every proxy job occupies the only worker thread, so no other proxy can progress, and resuming after playback has up to a 50 ms start delay per job.
    - **Fix:** Park the proxy worker on a `Mutex` or `Channel` signalled by `playing = false`, or cancel/resume jobs by state; do not sleep on the dispatcher and do not hold a queue slot while paused.
    - **Impact:** medium · **Effort:** S

12. **Guard `VideoProxies` state transitions with one lock, not five synchronized sets**
    - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:190-216`, `:252-256` and `:278-294`
    - **Problem:** `forced`, `interrupted`, `removing`, `settled`, and `evicted` are individually synchronized, but transitions are compound. `remove()` subtracts from `interrupted` and adds to `removing` while `resume()` snapshots and clears `interrupted`; a URI can be re-enqueued after removal, and `clear()` can race with a job that is finishing and re-adding a proxy file.
    - **Fix:** Use one state map keyed by URI with atomic `compute` transitions (`Queued`, `Forced`, `Removing`, `Settled`), check `Removing`/generation in both `request()` and `enqueue()`, and cancel-and-await the old generation before deleting files.
    - **Impact:** low · **Effort:** S

13. **Bound VideoExport worker joins and unblock codecs on cancellation**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:221-238` and `:322-338`
    - **Problem:** `worker()` creates raw video/audio drain threads, and the `finally` block runs `workers.forEach { it.join() }` inside `NonCancellable` with no timeout. If `dequeueOutputBuffer`, `Mux.write`, or a native codec call wedges, cancellation never completes and the export service/persistent notification cannot end.
    - **Fix:** Keep `Thread`/`Future` handles, join with a bounded timeout, call `codec.stop()` and close the mux sink to unblock the workers, and surface `ExportStalled` instead of waiting indefinitely.
    - **Impact:** high · **Effort:** M

14. **Run the blocking export pipeline on an IO/export dispatcher, not `Dispatchers.Default`**
    - **Evidence:** `shared/kotlin/app/absentmotion/export/Exporter.kt:68-145` (outer `withContext(Dispatchers.Default)` at `:72`) and `:147-167`
    - **Problem:** The whole export, including codec configuration, blocking drain loops, muxer writes, and file IO, runs on the CPU `Dispatchers.Default` pool. Nested GIF frame coders also use `Dispatchers.Default`, so blocking waits reduce the parallelism available for pure pixel work and delay unrelated coroutines.
    - **Fix:** Use `Dispatchers.IO` or a dedicated single-thread export dispatcher for the outer pipeline, and reserve `Dispatchers.Default` for CPU-bound encode work with an explicit `limitedParallelism` budget.
    - **Impact:** medium · **Effort:** S

15. **Tie the export watchdog to structured concurrency and an explicit completion signal**
    - **Evidence:** `shared/kotlin/app/absentmotion/export/Exporter.kt:397-420`
    - **Problem:** `watched()` creates a detached `CoroutineScope(Dispatchers.Default).async`, polls `work.join()` in 1-second `withTimeoutOrNull` slices, and only `cancel()`s in `finally` without joining. The watchdog outlives its caller, detects stalls at 1-second granularity, and a cancelled work can keep running while a new export starts.
    - **Fix:** Use `coroutineScope { val work = async { ... }; withTimeoutOrNull(stallMs) { work.await() } }` with a heartbeat `AtomicLong` updated by the work itself, then `cancelAndJoin()` in `finally`; avoid a detached scope.
    - **Impact:** medium · **Effort:** M

16. **Stop orphaning threads from `finishedWithin` on timeout**
    - **Evidence:** `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:346-358`
    - **Problem:** `finishedWithin()` starts a new daemon thread for every call, and on timeout it returns without cancelling the `CompletableFuture`/interrupting the worker. A wedged `MediaCodecList` or `exactSizes` call leaves a thread blocked forever; repeated `confirmSize()` checks accumulate them.
    - **Fix:** Use one bounded executor owned by `DeviceCapabilities`, retain the `Future`, call `cancel(true)` and record the timeout, and reuse the running future for duplicate size checks instead of spawning a thread per attempt.
    - **Impact:** medium · **Effort:** S

17. **Do not cancel a running probe export without waiting for its engine session**
    - **Evidence:** `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:390-399`
    - **Problem:** `probeWithin()` launches `exportVideo()` in a detached `CoroutineScope(Dispatchers.Default)` and cancels on timeout. `exportVideo` may be blocked in MediaCodec/native code, and its `finally` joins workers and releases the export session; `cancel()` returns before that. A subsequent probe or user export can start while the old session still holds `captureLock` and the encoder.
    - **Fix:** Pass an abort token into `exportVideo`, close the codec/stop the session on timeout, and await a completion `CompletableDeferred` before allowing another probe or export; serialize probes through the export service.
    - **Impact:** high · **Effort:** M

18. **Bound audio-export worker joins**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/export/AudioExport.kt:213-260` (join at `:252-259`)
    - **Problem:** The `finally` block sets `stop`, then joins the `am-audio-out` and `am-audio-in` threads inside `NonCancellable` with no timeout. If `dequeueInputBuffer`, `dequeueOutputBuffer`, or `Mux.write` hangs, cancellation and the export service hang with it.
    - **Fix:** Join each worker with a short timeout, call `codec.stop()`/close the sink to unblock the blocking call, then abandon the worker and report `ExportStalled`; keep the stop flag atomic so a late worker exits.
    - **Impact:** high · **Effort:** S

19. **Terminate the desktop export writer thread when the encoder stalls**
    - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/export/DeskVideoExport.kt:254-274` and `:314-316`
    - **Problem:** The raw `am-export-write` thread blocks in `stdin.write`. On a stall, `failure` is set, but the thread remains alive; `finally` only calls `writer.join(WriterGraceMs)` and continues. The non-daemon thread keeps the encoder stdin and frame buffers alive, and each failed encoder attempt can leak another writer.
    - **Fix:** Close/destroy the encoder process stdin to unblock the write, mark the writer daemon for safety, join with a hard bound, and refuse to start a new attempt while the old writer is alive.
    - **Impact:** high · **Effort:** M

20. **Publish a stream snapshot to the Android audio mixer instead of locking its map**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:268-280` and `:139-141`
    - **Problem:** `mixBlock()` calls `mixStreams(..., ::stream)`; `stream(clip)` takes `synchronized(streams)` for every clip in every block, and `keepStreams()` locks the same monitor once per block. `closeStreams()` runs from `release()` on the main thread and closes every stream while holding it. The `THREAD_PRIORITY_URGENT_AUDIO` mixer can block behind UI/close work and underrun.
    - **Fix:** Let the audio thread own a volatile immutable snapshot of the stream list; rebuild the snapshot on a control coroutine (or at block boundaries) and close replaced streams off the audio thread. The mixer should perform no synchronized map lookup.
    - **Impact:** high · **Effort:** M

21. **Reuse an audio session thread instead of creating one per `play()`**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:93-104`, `:144` and `:163-166`
    - **Problem:** Every `play()` halts the previous session and starts a new `Thread("am-audio-mixer")`; the new thread also joins the previous one. Rapid play/seek creates and destroys threads and `AudioTrack` instances, and a stuck previous session delays the replacement.
    - **Fix:** Keep one long-lived mixer thread with start/stop/seek commands and a session generation, reuse the `AudioTrack`, and join the previous session only during teardown.
    - **Impact:** medium · **Effort:** S

22. **Move preroll waiting off the audio mixer thread**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:241-256`
    - **Problem:** `preroll()` loops with `Thread.sleep(5)` for up to 1.5 seconds on the urgent audio thread, repeatedly calling `keepStreams()` (locking the stream map) and `stream()` per clip. Playback start is delayed, and the thread cannot promptly observe `halt()`.
    - **Fix:** Prepare streams on the proxy/decoder side and signal a `CompletableDeferred` or condition when the first blocks are ready; on the mixer thread wait only with a cancellation-aware deadline and start the track immediately after the signal.
    - **Impact:** medium · **Effort:** M

23. **Parallelize or bound sound-track probing**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/audio/AudioEngine.kt:87-89` and `:285`; `shared/kotlin/app/absentmotion/audio/OfflineMix.kt:131-146`
    - **Problem:** `probe` is a single-thread executor. `OfflineMix.hasSoundTrack()` opens a `MediaExtractor` and can fall back to ffamp, so one slow or missing URI blocks every other clip's probe; until it finishes, `sounds` remains optimistically true and decoders may start for silent media.
    - **Fix:** Use a bounded 2–3 thread pool with per-URI in-flight deduplication and a timeout; on timeout mark the track unknown and let the decoder fail fast instead of stalling the queue.
    - **Impact:** medium · **Effort:** S

24. **Stop polling a 10 ms condition in idle audio streams**
    - **Evidence:** `shared/kotlin/app/absentmotion/audio/LayerStream.kt:64`, `:75-85` and `:197`
    - **Problem:** Each clip owns an `am-audio-stream` thread. When the ring is full, blank, or at EOF, the thread calls `changed.await(10, TimeUnit.MILLISECONDS)` and loops, producing up to 100 wakeups per second per stream even when no work can be done; 20 clips produce roughly 2,000 wakeups per second.
    - **Fix:** Wait without a timeout while there is no room and signal from `mix()`, `request()`, and `close()`; at EOF wait for a seek generation instead of polling; keep a long idle timeout only for retry/backoff cases.
    - **Impact:** medium · **Effort:** M

25. **Copy decoded audio into the ring without holding the mixer lock**
    - **Evidence:** `shared/kotlin/app/absentmotion/audio/LayerStream.kt:178-200` and `:260-274`
    - **Problem:** `write()` holds the `ReentrantLock` while copying a full chunk into the ring and calling `signalAll`; `mix()` on the audio thread waits on the same lock and then `copyWindow()` also runs under it. A decoder can hold the lock across a 1,024-frame copy, delaying the mixer enough to cause dropouts.
    - **Fix:** Use a single-producer/single-consumer ring with atomic read/write indices and acquire/release ordering, or copy into a staging buffer outside the lock and swap the committed range under a very short critical section.
    - **Impact:** high · **Effort:** M

26. **Close `LayerStream` with an interrupt/join, not just a flag**
    - **Evidence:** `shared/kotlin/app/absentmotion/audio/LayerStream.kt:295-298` and `:66-112`
    - **Problem:** `close()` sets `closed` and signals but does not interrupt or join the decoder thread. If the thread is blocked in `open()` or `decoder.next()`, it observes the flag only after that call returns; `keepFor()` can create a replacement stream while the old decoder/thread is still alive, multiplying threads and file handles on seeks and retries.
    - **Fix:** Retain the thread and decoder, interrupt the thread and close the `PcmSource` from `close()`, join with a bounded timeout, and make the run loop check `closed` before and after every blocking call.
    - **Impact:** medium · **Effort:** M

27. **Do not serialize text-blip synthesis under one global lock on the export path**
    - **Evidence:** `shared/kotlin/app/absentmotion/audio/TextBlips.kt:67-90` and `:85-93`
    - **Problem:** `build()` holds the global `lock` while synthesizing the whole WAV and writing it to disk. With `wait = true` (the `OfflineMix`/`AudioClip.of` export path), `clip()` calls it synchronously, so every text layer builds serially and export startup blocks; with `wait = false` the first playback misses blips until the worker drains.
    - **Fix:** Use a per-file in-flight `Future`/`Mutex`, synthesize to a temp file outside the global lock, and have export await all pending files once. Notify listeners once per drained batch, not per layer.
    - **Impact:** medium · **Effort:** M

28. **Quiesce the NDK image callback before freeing `Frames`**
    - **Evidence:** `shared/cpp/ndk_images.cpp:21-31` and `:78-91`
    - **Problem:** `Arrived()` locks `Frames`, drains images, and unlocks; `close()` sets `closed`, detaches the listener, deletes queued images, then deletes the reader and `Frames` without waiting for an in-flight callback. A callback already past the lock can touch freed memory or push an image into a deleted deque (use-after-free).
    - **Fix:** Allocate `Frames` with a reference count shared by the callback context, close under the lock, and wait for an `activeCallbacks == 0` condition (or an explicit quiescence barrier) before `AImageReader_delete` and `delete frames`.
    - **Impact:** high · **Effort:** M

29. **Synchronize the async readback callback with the caller**
    - **Evidence:** `shared/cpp/engine.cpp:1650-1681`
    - **Problem:** `Read::done` and `Read::ok` are plain `bool`s written by the Graphite readback callback and read on the caller thread after `submit(SyncToCpu::kYes)`/`checkAsyncWorkCompletion`; there is no atomic or acquire/release edge. The callback also writes into `rgba` while the caller clears `read->rgba`, so the code has a C++ data race and can observe partially copied pixels.
    - **Fix:** Make `done`/`ok` `std::atomic<bool>` with release/acquire, and wait on a `std::promise`/future or condition variable for the callback before reading `rgba`; clear the pointer only after the wait completes.
    - **Impact:** high · **Effort:** S

30. **Take the text-face cache lock only on a miss and stop copying axis vectors**
    - **Evidence:** `shared/cpp/text.cpp:126-150`
    - **Problem:** `find()` locks a process-global mutex and copies `Cached` (including the full variation-axis vector) for every `TextFace()` call; `keep()` locks again. Preview, export, and hit-test engine instances serialize on this mutex during text layout, and each cache hit performs heap allocation for the copied axes.
    - **Fix:** Store `std::shared_ptr<const Cached>` in a read-mostly map, look up without copying (atomic snapshot or `shared_mutex` read lock), and return only the `sk_sp`/axes reference. Build misses outside the lock and insert with `try_emplace`.
    - **Impact:** medium · **Effort:** M

31. **Replace `PaletteFor`'s global mutex and vector key with a read-mostly cache**
    - **Evidence:** `shared/cpp/effects.cpp:970-980`, `:1301-1316` and `:1623`
    - **Problem:** Every palette effect draw constructs a `std::vector<uint32_t>`, takes a process-global mutex, and searches `std::map<std::vector<uint32_t>, ...>`. `palette()` is called per effect per frame at `:1623`, and a cache miss runs `MakePalette()` while still holding the lock.
    - **Fix:** Hash the colors into a fixed key, cache `shared_ptr<const Palette>` in a copy-on-write or sharded map, return hits under a read lock, and build misses outside the lock; reuse the color vector across calls.
    - **Impact:** medium · **Effort:** S

32. **Publish the oriented-effect set copy-on-write instead of locking every frame**
    - **Evidence:** `shared/cpp/styles.cpp:2324-2341`
    - **Problem:** `FaceForward()` takes `gOrientedLock` and scans every seen layer's effects on every frame and hit test; `NoteOrientedEffect()` writes only when effects load. The global mutex is therefore on the render hot path and serializes preview/export/hit-test threads for a set that almost never changes.
    - **Fix:** Keep an immutable `std::shared_ptr<const std::set<std::string>>` that `NoteOrientedEffect()` replaces under a short write lock; `FaceForward()` atomically loads the pointer and returns immediately when it is empty, with no mutex.
    - **Impact:** medium · **Effort:** S

33. **Do not hold `fHeldLock` while snapshotting the GPU surface**
    - **Evidence:** `shared/cpp/effects.cpp:1386-1408`
    - **Problem:** `held()` takes `fHeldLock`, then calls `device->snapSpecial(*taken, true)` (a GPU readback/copy) inside the critical section. Another draw or `forgetHeld()` on the same runtime blocks for the entire snapshot, and the lock is held across a potentially expensive allocation.
    - **Fix:** Compute and validate the cache key under the lock, release it, perform the snapshot outside, then re-lock only to publish or discard the result; or keep per-layer cache entries with their own synchronization.
    - **Impact:** high · **Effort:** M

34. **Reuse a worker pool for the AI interpolation row bands**
    - **Evidence:** `shared/cpp/ai_jni.cpp:462-481`
    - **Problem:** Every `nativeInterpolate` call creates up to eight `pthread_t` workers, runs the row bands, and joins them. AI smoothing/export calls this once per output frame, so a long export performs thousands of thread create/join cycles and competes with the render and encode threads for CPU.
    - **Fix:** Use a persistent worker pool (or `ncnn::ParallelFor`/OpenMP) sized to big cores, reuse the band descriptors and worker state, and split rows only above a minimum work threshold.
    - **Impact:** high · **Effort:** M

35. **Cap decoder lanes globally instead of eight per video**
    - **Evidence:** `pc/native/video_ffamp.cpp:44-51`, `:121-137` and `:272-325`
    - **Problem:** `kLanes` is eight per `Video` object, and `route()` opens a new `Lane` (a `std::thread` plus a full ffmpeg decoder) whenever the current lanes are busy, up to that cap. A scene with several video layers can create tens of decoder threads and contexts, oversubscribing CPU and memory and competing with the export encoder.
    - **Fix:** Enforce one process-wide lane budget (for example 4–6) shared by all `Video` instances, evict the least-recently-used lanes across videos, and refuse to open a new lane when the global budget is exhausted instead of only checking the per-video count.
    - **Impact:** high · **Effort:** M
