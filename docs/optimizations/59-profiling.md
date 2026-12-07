# 59 — Profiling hooks, frame timing, crash notes and performance telemetry

Read-only audit of AbsentMotion's instrumentation paths: the crash-note sampler, ANR/breadcrumb writers, Vulkan/OpenGL present timing, preview render counters, export estimates, thermal polling, and the bench/debug harnesses. Effort: **S** = up to half a day, **M** = one to three days, **L** = more than three days.

## 1. Crash handler builds a full snapshot on the crashing thread

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:236-244`

**Problem:** The uncaught-exception handler calls `snapshot()` and `writeCrash()` synchronously before chaining to the previous handler. `snapshot()` performs `ActivityManager.getMemoryInfo`, `StatFs`, SharedPreferences reads, a project walk and crumb formatting; `writeCrash()` lists the crash directory twice and writes up to 64 KB. This runs on a thread that may already be out of memory or stuck in an ANR.

**Fix:** Use the already-maintained `last` snapshot plus only the new exception text for the synchronous path, and hand the full snapshot/project summary to the crash-note worker with a short bounded wait. Pass the trace directly to a pre-sized writer instead of rebuilding it with `stackTraceToString()`.

**Impact:** Crash reporting can stall or fail under the exact memory pressure it is meant to document, and incomplete notes result. **Effort:** M

## 2. Five-second sampler persists a full snapshot even when nothing changed

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:253,327-338`

**Problem:** `scheduleWithFixedDelay({ sample(); persist() }, 5, 5, SECONDS)` runs forever while the process is alive. Each `persist()` rebuilds the entire snapshot, encodes it to UTF-8 and rewrites the mapped 32 KB state file, even when the screen, project and crumbs are unchanged and the app is in the background.

**Fix:** Keep a dirty flag set by `note`/`onScreen`/project changes, persist immediately on lifecycle stop, and otherwise back off to 30–60 s when idle. Skip the write when the encoded payload is byte-identical to the previous one.

**Impact:** Removes a steady 5-second wakeup plus allocation/disk write from every editor session; improves battery and background behavior. **Effort:** S

## 3. Two separate `getMemoryInfo` calls per snapshot

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:295-296,315-316`

**Problem:** `snapshot()` creates one `ActivityManager.MemoryInfo`, reads it for the device line, then creates a second one and calls `activities?.getMemoryInfo(it)` again solely for `likelyCause()`. This doubles the binder traffic on every 5-second persist and on the crash path.

**Fix:** Reuse the first `info` object/values for `likelyCause()`; keep the object in a field and refresh it in place.

**Impact:** One less binder round-trip per sample and per crash note; measurable on low-end devices and during ANRs. **Effort:** S

## 4. `publish()` writes state on every note and screen transition

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:258-263,270-273,382-385`

**Problem:** `onScreen()` calls `note()` (which calls `save()`) and then `publish()` (which calls `save()` again). Every `during()` start/end also calls `publish()`. `publish()` additionally invokes `ActivityManager.setProcessStateSummary` on the caller's thread. Rapid open/import/export navigation queues redundant persists and IPC.

**Fix:** Separate "state changed" from "persist now"; coalesce with the existing `pending` flag, throttle `setProcessStateSummary` with a trailing 1 s update, and avoid the duplicate `save()` in `onScreen()`.

**Impact:** Fewer disk writes and binder calls while navigating; avoids main-thread jank when opening projects or starting exports. **Effort:** S

## 5. `writeCrash` repeatedly rescans the crash directory

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:181-188`

**Problem:** `writeCrash()` calls `crashEntries(folder)` once per name-collision attempt (`while (crashEntries(folder).any ...)`) and again to prune old files. Each call lists the directory, parses every filename, constructs `CrashEntry` objects and sorts the result.

**Fix:** List once, build a used-name set and a size-ordered list, choose the free name and prune in the same pass; write the new file last.

**Impact:** Removes one full directory scan/sort allocation from every crash and native-crash write. **Effort:** S

## 6. Startup exit scan reads every historical exit and builds tombstones

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:406-418,450-456`

**Problem:** `getHistoricalProcessExitReasons(packageName, 0, 0)` requests the full history. For each unshown exit, `details()` reads a trace of up to 256 KB and runs tombstone/readable-string parsing, and `infos.firstOrNull { ... }` is a linear lookup inside the exit loop. This runs on the disk dispatcher but still competes with the first project load and engine start.

**Fix:** Ask for a bounded number (e.g. 20), index `infos` by `(timestamp, reason)`, and defer trace parsing until the crash note is actually shown or shared.

**Impact:** Cuts cold-start I/O and CPU after a crash; reduces the chance that the crash dialog arrives after first frame. **Effort:** M

## 7. Protobuf tombstone parser copies every field

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:102-107,118-128`

**Problem:** Every length-delimited protobuf field is materialized with `b.copyOfRange(i, i + n)`. Tombstone threads are then re-parsed repeatedly (thread entry → thread → frames → each frame), producing thousands of temporary arrays for a 256 KB native crash trace.

**Fix:** Represent fields as `(start, length)` views over the original `ByteArray` and add an offset-aware `protoFields` that does not copy; parse each thread/frame list once and cache it.

**Impact:** Lower allocation and parsing time for native-crash notes, which matters on the low-RAM devices most likely to produce them. **Effort:** M

## 8. Crash-log redaction regexes run on UI open

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:389`, `shared/kotlin/app/absentmotion/library/CrashDetails.kt:128-131`

**Problem:** `text(entry)` reads the whole file and applies `redactPaths` (three global regexes) plus `redactHome` every time the details screen or report sheet opens. The same 64 KB file is re-redacted on each visit.

**Fix:** Redact once when the crash file is written (or cache the redacted text keyed by file timestamp) and keep the raw file internal.

**Impact:** Removes regex work and a second full-file copy from the crash-details UI; avoids jank on low-end phones. **Effort:** S

## 9. `readableStrings` keeps scanning after reaching `maxChars`

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:148-160`

**Problem:** The output is capped by `out.length < maxChars`, but the loop still walks every byte of the input and appends into an unbounded `run` buffer when a long printable blob appears. For a 256 KB trace this does work that can no longer contribute to the result.

**Fix:** Break out once `out.length >= maxChars` and cap `run` (e.g. `if (run.length < maxChars)`) so a single long string cannot grow without bound.

**Impact:** Reduces time and peak allocation when formatting native/ANR traces. **Effort:** S

## 10. `StallWatch` keeps only one overwritten stall and no performance context

**File:** `android/src/main/kotlin/app/absentmotion/library/StallWatch.kt:18-30`

**Problem:** After 2.5 s the watchdog writes the main-thread stack to one `stall.txt` and then sleeps until the main thread answers. Every later stall overwrites the same file, and the record has no stall duration, RSS, thermal level, last render time, or screen name.

**Fix:** Keep a ring of the last N stalls with start/end timestamps, duration, RSS, thermal state, last render p95 and current screen; write each entry atomically. Include the last few stalls in `CrashLogs.snapshot()`.

**Impact:** ANR reports get one stack with no context today; a ring makes recurring freezes distinguishable from one-off slow starts. **Effort:** M

## 11. Crash snapshot has no performance section

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:291-324`

**Problem:** The snapshot includes RAM, storage, screen, GPU, project summary and last actions, but nothing about frame time, last render/still cost, preview-cache state, thermal level, or playback statistics. Freezes and thermal throttling therefore produce notes that look identical to ordinary crashes.

**Fix:** Add a compact `Performance:` block sourced from a fixed-size ring: last/percentile render ms, last still ms, preview cache hit/miss, thermal level, and playback frame-lag counters.

**Impact:** Makes crash and ANR reports actionable for performance bugs without asking users to reproduce with a profiler. **Effort:** M

## 12. `hs_err` scan reads and splits up to 4 MB per file at startup

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:350-363`, `shared/kotlin/app/absentmotion/library/CrashDetails.kt:191-234`

**Problem:** `recordHsErr()` reads each candidate file up to 4 MB, decodes it to a String, then `parseHsErr()` calls `text.lines()` and performs multiple `indexOf`/regex passes over the whole document. This happens on the crash-note worker during startup.

**Fix:** Stream only the header, `Dynamic libraries:` table and frame sections; stop after those sections and cap at 256 KB. Skip files whose header lacks the JVM fatal-error marker before loading the rest.

**Impact:** Avoids a startup memory spike and CPU work on desktop when stale `hs_err` files are present. **Effort:** M

## 13. Memory history is only 60 seconds and has no peak

**File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:210`, `shared/kotlin/app/absentmotion/library/CrashDetails.kt:36-40`

**Problem:** `Ring<MemorySample>(12)` samples every 5 s, so the note shows only the last minute. If an OOM follows several minutes of growth, the ramp and peak are gone; `memoryLine()` reports raw samples but no max or trend.

**Fix:** Keep a coarse 10-minute ring (e.g. 60 samples at 10 s) alongside the detailed 1-minute ring, and include peak/min/free-lowest values in the summary.

**Impact:** OOM reports preserve the memory ramp instead of only the final minute, making the cause easier to confirm. **Effort:** S

## 14. Playback start calls `timing()` and discards the result

**File:** `shared/kotlin/app/absentmotion/ui/editor/EditorScreen.kt:324`

**Problem:** Before the first `withFrameNanos`, playback calls `state.engine.timing()`. That call collects present timings, sorts them, formats JSON and clears the vector, then the returned string is ignored. The first video frame and audio start wait for it.

**Fix:** Add a cheap `resetTiming()`/`markTimingStart()` API and call full `timing()` only when playback stops.

**Impact:** Removes a potential multi-millisecond start stall behind sorting up to 32k timestamps, with no loss of data. **Effort:** S

## 15. `timing()` sorts up to 32k present times on the render dispatcher

**File:** `shared/cpp/engine.cpp:1874-1901`

**Problem:** `timing()` runs `collectTimings`, `std::sort` over the whole vector, allocates a `gaps` vector, sorts that, and formats a JSON string. `EngineThread.timing()` dispatches this onto the same handler used for rendering, so it blocks the next preview frame.

**Fix:** Maintain a running ring/histogram of gaps as presents arrive; `timing()` should copy a small aggregate (counts, percentiles) rather than sort the raw history. Return a struct instead of a JSON string.

**Impact:** Eliminates a stop/start hitch on long Vulkan playback and reduces native allocation churn. **Effort:** M

## 16. Present-timing vector grows to 32k with an O(n) erase

**File:** `shared/cpp/engine.cpp:1863`

**Problem:** When `timings.size() > 32768`, the engine erases the first 16384 entries. That shifts the remaining half of the vector and keeps growing the allocation over a long session, even though the consumer only needs a recent window.

**Fix:** Use a fixed-capacity ring buffer (e.g. 4096 entries) with a head index, or a histogram that never stores per-present entries.

**Impact:** Removes periodic latency spikes and unbounded memory growth during long Vulkan playback. **Effort:** S

## 17. `collectTimings` runs every fourth presented frame with no active consumer

**File:** `shared/cpp/engine.cpp:1815,1858-1867`

**Problem:** Preview presents use `presentTimeNs <= 0`, so every fourth present calls `vkGetPastPresentationTiming` twice and appends to the vector. The data is only consumed when playback stops, and on OpenGL the function returns immediately. The driver is being polled for data nobody is reading yet.

**Fix:** Enable collection only while a timing recorder is active (playback started, or a perf sampling session), and batch one query per second instead of every fourth frame.

**Impact:** Removes avoidable driver calls and vector growth from Vulkan preview; reduces jank risk on drivers where presentation queries are expensive. **Effort:** M

## 18. OpenGL presents have no frame-time history

**File:** `shared/cpp/engine.cpp:1846,569-570,1870-1876`

**Problem:** The GL path sets `eglPresentationTimeANDROID` but never records actual present times. `timing()` requires `fDisplayTiming` (Vulkan `VK_GOOGLE_display_timing`), so GL returns `samples=0`; the Kotlin side filters that string out and logs nothing.

**Fix:** Record per-present timestamps on the GL path in a small ring, or derive frame intervals from `Choreographer`/`FrameMetrics` on the Kotlin side and feed the same aggregate structure.

**Impact:** OpenGL devices currently have zero playback/jank telemetry; this closes the parity gap for roughly half the backends. **Effort:** M

## 19. `timing()` undercounts skipped vsyncs and omits percentiles

**File:** `shared/cpp/engine.cpp:1882-1899`

**Problem:** Any gap greater than 1.5× the median increments `missed` by exactly one, regardless of how many refresh intervals were skipped. A 2-vsync gap and a 10-vsync gap both count once, and the output has only mean/min/max, no p95/p99.

**Fix:** Compute `skipped = Σ max(0, round(gap / refreshDuration) - 1)`, add p50/p95/p99 and a small histogram, and report the number of observed gaps.

**Impact:** Jank measurements currently look better than reality and cannot be compared across refresh rates; this makes them usable for regressions. **Effort:** S

## 20. `RenderStats` is bench-only and unbounded

**File:** `shared/kotlin/app/absentmotion/engine/RenderStats.kt:4-14`, `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:687`

**Problem:** `recording` defaults to false and is only enabled by the debug `runBench` harness. Production previews never record render time. While recording, `times` is an unbounded `ArrayList<Double>` and `take()` copies the whole list.

**Fix:** Make a fixed-size ring/histogram always-on at negligible cost, gate only the verbose logging, and expose p50/p95/max plus sample count to the crash notes and a debug overlay.

**Impact:** There is currently no field evidence of preview jank; this provides it without the bench harness. **Effort:** M

## 21. Android `EngineThread` has no `lastRenderMs`, unlike desktop

**File:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:679-688`

**Problem:** The Android engine times `previewStill` into `lastStillMs` but never stores the `renderScene` duration; the desktop engine has `lastRenderMs` (`DeskEngineThread.kt:590,777`). Tests and crash notes have to infer preview cost from the `renders` counter.

**Fix:** Add `@Volatile var lastRenderMs` plus a rolling p50/p95 in `renderNow()`, and include them in `CrashLogs.snapshot()` and the playback log.

**Impact:** Preview performance regressions become visible in user reports and desktop/Android parity checks. **Effort:** S

## 22. `requestRender` coalesces but is not vsync-paced

**File:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:600-606`

**Problem:** Producers post a plain Handler message; `renderNow()` can run several times between display frames (e.g. a media frame callback plus a scene change), doing redundant GPU work, or run immediately after a missed deadline. There is no notion of a frame deadline or a "skip this frame" decision.

**Fix:** Schedule via `Choreographer`/a frame-deadline callback on the engine thread, keep the dirty flag, and drop a request when a frame is already pending for the current vsync.

**Impact:** Less wasted GPU/battery and steadier preview pacing on low-end devices. **Effort:** M

## 23. Playback loop records no frame lateness or skips

**File:** `shared/kotlin/app/absentmotion/ui/editor/EditorScreen.kt:335-369`

**Problem:** Each `withFrameNanos` computes a frame from the audio clock or elapsed nanos and assigns it. Nothing counts duplicate frames, skipped scene frames, late `withFrameNanos` wakeups, or time spent waiting for recomposition; `previewFrameOffset()` only computes position.

**Fix:** Track `expectedFrame`, `shownFrame`, `skipped`, and `lateNs` in the loop, feed a small ring at stop, and include it in the `AMPlay`/crash performance section.

**Impact:** Playback smoothness can be quantified and regression-tested instead of judged by eye. **Effort:** S

## 24. Audio/video drift is never measured

**File:** `shared/kotlin/app/absentmotion/ui/editor/EditorScreen.kt:348-352`

**Problem:** When audio is audible, the video frame is derived from `audio.positionMs()`; `maxOf(frame, startFrame)` at line 366 hides backward jumps. There is no periodic comparison of the audio clock against wall time, so start latency and resampling drift are invisible.

**Fix:** Once per second, compare the frame implied by `audio.positionMs()` with the frame implied by `withFrameNanos` elapsed time; record mean/max absolute drift and include it in the playback timing log.

**Impact:** A/V sync issues currently surface only as "feels off"; drift data makes them diagnosable and testable. **Effort:** S

## 25. Export estimates reparse SharedPreferences JSON on the UI thread

**File:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:481,491-493,509`, `shared/kotlin/app/absentmotion/export/ExportTime.kt:222-228`

**Problem:** `ratioKey()` calls `times.learns()`, `modelMs` calls `times.estimateMs()`, and line 509 calls `ratioKey()` again; each path calls `history()`, which reads `export_history` and parses up to 40 `JSONObject` records. This happens during composition when export settings, probe or thermal level change.

**Fix:** Cache the parsed `List<ExportRecord>` inside `ExportTimes`, invalidate it in `record()`, or compute estimates in a `LaunchedEffect`/`produceState` off the main thread.

**Impact:** Removes main-thread parsing/jank when the user adjusts export options, especially on low-end devices. **Effort:** S

## 26. `ThermalMonitor` emits a new state whenever its raw floats change

**File:** `shared/kotlin/app/absentmotion/export/ThermalMonitor.kt:71-88`

**Problem:** `ThermalState` carries `headroom` and `batteryCelsius`, which fluctuate independently of `level`. `flow.value = it` therefore emits on many 2-second polls. `ExportScreen` collects the whole state (`heat`) and uses `heat.level` in `remember` keys, so the export screen recomposes and may re-run estimates even when the thermal level is unchanged.

**Fix:** Emit a distinct `level`/`status` flow only when either changes, and keep raw headroom/battery in a separate non-observed or conflated channel.

**Impact:** Removes periodic recomposition and export-history re-reads while the export sheet is open; saves wakeups/battery. **Effort:** S

## 27. Thermal status callback does binder/broadcast work on the main thread

**File:** `shared/kotlin/app/absentmotion/export/ThermalMonitor.kt:82-83`

**Problem:** The listener is registered with `app.mainExecutor`; its `refresh()` calls `getThermalHeadroom()` (binder) and `registerReceiver(null, ACTION_BATTERY_CHANGED)` (sticky broadcast lookup) on the main thread whenever thermal status changes.

**Fix:** Dispatch `refresh()` to `Dispatchers.Default` (or a dedicated single-thread executor) and cache the battery temperature; only publish the resulting level back on the main flow.

**Impact:** Avoids frame drops exactly when the device is hot and the UI most needs to stay responsive. **Effort:** S

## 28. Export frame timing logs only averages and mixes copy wait into draw

**File:** `android/src/main/kotlin/app/absentmotion/export/VideoExport.kt:247-266` (see also `:224,305-306`)

**Problem:** `spent[0]` accumulates the whole draw callback, which includes `feed.ready()`, while `spent[1]` is set to the cumulative `feed.waitedNs` and is updated again by the final `flush()` outside `spent[0]`. The log's derived "drawing" figure (`spent[0] - spent[1]`) can therefore be negative, and only averages are reported; there are no p50/p95, blocked-codec counts, or per-frame stalls.

**Fix:** Keep separate per-frame `drawNs` and `copyNs` accumulators, return feed wait from `ready()`, record a histogram, and count frames where `ready()`/`send()` blocked above a threshold.

**Impact:** Encoder stalls and slow frames are hidden today, which leads to wrong export-time tuning and misleading bug reports. **Effort:** M

## 29. Native video-frame import logs every frame

**File:** `shared/cpp/engine.cpp:1086-1094`

**Problem:** `setVideoFrame()` measures each copy with `steady_clock` and calls `__android_log_print` for every imported frame, per layer, at 30–60 fps during preview and export. Log formatting and logd IPC occur in the hottest path and remain in release builds.

**Fix:** Gate the per-frame log behind a debug/perf flag, or log only when the copy exceeds a threshold (e.g. > 8 ms) and rate-limit to once per second.

**Impact:** Removes continuous CPU/logcat churn from video playback and export; reduces jank on low-end devices. **Effort:** S

## 30. Flow logging recomputes `heldMegabytes()` over all cached frames

**File:** `shared/cpp/engine.cpp:1134-1163`

**Problem:** Every new optical-flow estimate logs a line and calls `heldMegabytes()`, which walks every `fVideoFrames` entry (frames and flows), every picture and every datamosh mark. During smoothing this becomes O(cached frames) work inside the per-frame estimation path.

**Fix:** Maintain running byte totals on insert/erase (or compute memory only when the log is actually enabled), and gate the log behind a debug flag.

**Impact:** Speeds up AI/flow smoothing exports as the frame cache grows and eliminates log spam that obscures real timing. **Effort:** M

## 31. Interpolation/datamosh log every synthesized frame or step

**File:** `shared/cpp/engine.cpp:1209-1210,1305-1307`

**Problem:** `interpolateVideo()` logs every mixed frame and `moshFrame()` logs every step, with the latter also calling `heldMegabytes()`. Long smoothing/datamosh jobs produce hundreds of log lines per second.

**Fix:** Log a sampled summary (e.g. every 30 frames or once per second), include only totals and percentiles, and suppress per-frame lines unless a slow-frame threshold is crossed.

**Impact:** Less log I/O and CPU during AI/flow export, and timing output that is readable enough to diagnose. **Effort:** S

## 32. Bench FrameMetrics listener appends unbounded per-frame samples under a lock

**File:** `android/src/debug/kotlin/app/absentmotion/Bench.kt:23-27`

**Problem:** The listener appends up to seven `Double` values per frame to `ArrayList`s while holding `synchronized(ui)`, for the full duration of each phase. There is no cap or aggregation, and percentile helpers sort the full lists later.

**Fix:** Update fixed-size histograms/reservoir on the metrics thread, take a lock-free snapshot at phase end, and cap retained samples.

**Impact:** The benchmark's own allocation/locking distorts the UI timings it is trying to measure, especially in long phases. **Effort:** S

## 33. Bench classifies jank against a hardcoded 60 Hz budget

**File:** `android/src/debug/kotlin/app/absentmotion/Bench.kt:41-43`

**Problem:** `frames.count { it > 1000.0 / 60 }` uses a 16.67 ms threshold regardless of display refresh. On 90/120 Hz devices normal frames are counted as slow; on a 30 Hz-capped display some real jank is missed. The refresh interval is not recorded.

**Fix:** Read the refresh rate from `Display`/`WindowMetrics`, compare against the actual frame interval, and report both the threshold and the observed interval.

**Impact:** Bench results become comparable across devices instead of systematically biased by screen refresh. **Effort:** S

## 34. MediaBench peak-memory thread samples `/proc` every 10 ms

**File:** `android/src/debug/kotlin/app/absentmotion/MediaBench.kt:28-44`

**Problem:** The daemon reads the entire `/proc/self/status` file and parses it with `readLines()` 100 times per second for the whole benchmark. That allocation and CPU work competes with the decoder being measured, and the 10 ms cadence still misses short peaks.

**Fix:** Sample every 50–100 ms, read only the `VmRSS` line with `RandomAccessFile` or use `Debug.MemoryInfo`, and subtract the sampler's own baseline in the report.

**Impact:** Media benchmark throughput and peak-memory numbers become more representative of real playback. **Effort:** S

## 35. AI speed benchmark uses one timed iteration and caches it forever

**File:** `shared/kotlin/app/absentmotion/ai/AiDevice.kt:261-276`

**Problem:** `benchmark()` runs one warmup plus one measured inference, then stores the result in `rates[model to gpu]` for the lifetime of the process. There is no median, variance or thermal context, so a single slow run permanently biases AI export estimates and tiering.

**Fix:** Run 3–5 iterations, discard the first, use the median and record the spread; invalidate `rates` when `ThermalLevel` changes or after a resume.

**Impact:** AI ETA and performance class estimates become stable and less sensitive to background load/thermal throttling. **Effort:** S
