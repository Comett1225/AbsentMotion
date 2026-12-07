# Export dialog, capability probing, and estimates — optimization audit

Read-only inspection of the export screen, settings persistence, device capability report, and size/time estimators. No source or build changes were made.

1. **Key GIF sampling to the idle state instead of the entire `Phase` object**
   - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:373`
   - Problem: `gifSample` uses `phase` as a `produceState` key. Every phase transition (`Idle` → `Running` → `Done` → `Idle`) resets the sample to `null` and, on the return to idle, repeats the 300 ms delay plus `measureGif`. The GIF settings and scene have not changed.
   - Fix: Keep the sample in a retained state keyed only by `kind`, `scene`, and `gifSettings`; trigger a measurement from a separate `LaunchedEffect` when the screen is idle and the key changed. Do not clear the current sample for phase transitions.
   - Impact: Medium — an extra five-frame render/encode and a “Calculating” flash after every GIF export or cancel.
   - Effort: S

2. **Give GIF estimates a formula fallback when sampling fails**
   - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:461`
   - Problem: The GIF branch sets `rawEstimate` only from `gifSample?.bytes ?: -1L`. If `measureGif` throws, `gifFailed` is set, `calculating` is forced false at lines 503–508, the estimate stays negative forever, and `InfoBlock` shows “Unknown” at line 1022 even though `estimateBytes(ExportKind.Gif, …)` exists at `ExportOptions.kt:264`.
   - Fix: When `gifFailed` is true, set `rawEstimate` from `estimateBytes(ExportKind.Gif, scene, current, false)` and continue applying the GIF size-ratio history. Keep the “calculating” label only while the sample is actually in flight.
   - Impact: High — no size estimate and no byte-based storage preflight for GIF on devices where sampling fails.
   - Effort: S

3. **Stop encoding the whole short video just to estimate its size**
   - Evidence: `shared/kotlin/app/absentmotion/export/SizeEstimate.kt:60`
   - Problem: `videoSizeSample` returns `null` when the project is shorter than the warm-up plus sample windows (roughly 8–13 s at 30 fps). `measureVideoBytes` then calls `exportVideo` with `sample == null` and returns `file.length()`, writing the complete export to a cache file. This runs after every video setting change (ExportScreen.kt:401).
   - Fix: Always use a bounded prefix sample (for example 2–4 s or the first two GOPs) and extrapolate with container and audio overhead. Return `null` only when the clip is shorter than one fragment where extrapolation is impossible.
   - Impact: High — seconds of duplicate encoding and large cache writes for typical short projects, especially at 1080p/4K.
   - Effort: M

4. **Cap the draw-time sample resolution before allocating a HardwareBuffer**
   - Evidence: `shared/kotlin/app/absentmotion/export/GifEstimate.kt:59`
   - Problem: `measureVideoDraw` allocates an export-sized RGBA `HardwareBuffer` (about 33 MB for 4K) plus engine buffers to time six frames, with no memory check. A 4K project on a low-memory device can fail this measurement or evict the preview resources.
   - Fix: Sample at a capped edge (for example 960–1280 px), scale the result by target-pixel ratio, and reject the allocation via `stillFits`/available-memory checks. Reuse a preview buffer when one is already allocated.
   - Impact: Medium — failed estimates, OOM/black previews, and slower sampling after every short-side, fps, or smoothing change.
   - Effort: M

5. **Reduce the six-second audio encode used for every estimate**
   - Evidence: `shared/kotlin/app/absentmotion/export/SizeEstimate.kt:116`
   - Problem: For lossy audio, `measureAudioBytes` encodes six 1-second windows plus a separate 20 ms header (`AudioSampleWindows = 6`, `AudioWholeSeconds = 12` at lines 78–79). The export dialog runs this from `measuredBytes` after a 300 ms debounce, so changing bitrate, codec, sample rate, or channels several times repeatedly encodes multi-second audio.
   - Fix: Use one or two 1-second windows and a constant per-format header estimate; cache encoded windows when only the bitrate label changes; fall back to the formula for formats whose payload is predictable.
   - Impact: Medium — repeated CPU work, heat, and input lag when adjusting audio-only or video audio settings.
   - Effort: M

6. **Do not allow export while the size sample is still pending**
   - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:503`
   - Problem: `calculating` only changes the label. `ExportBar`/`DeskButton` use `phase == Phase.Idle` and `blocked == null` (lines 789 and 1810), so Export can be pressed while `rawEstimate` is `-1`. `start()` then passes `estimateAtStart = null` into `blockedBySpace` at line 676, which only enforces `MinFreeBytes` and no longer checks the estimated output size.
   - Fix: Derive the button’s `enabled` from `!calculating`, or immediately use the formula estimate for the storage check while the sampled estimate is pending. Show “Calculating size…” rather than an enabled Export button.
   - Impact: Medium — avoidable mid-export storage failures and partial writes when free space is just above the 32 MB floor.
   - Effort: S

7. **Reuse the idle GIF sample when the export starts**
   - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:706`
   - Problem: `start()` calls `measureGif(engine, exported, s)` again even when `gifSample` was just produced for the same scene and settings. The duplicate render/flatten/encode happens before the real export inside the job, so the user waits with an idle-looking dialog.
   - Fix: Reuse the retained GIF sample when its key matches; only measure again if the sample is missing or stale. Move any required fresh measurement into the `Running` phase and feed its progress into the clock.
   - Impact: Medium — every GIF export pays an extra sampling pass of roughly the first frames, delaying the actual export and doubling initial engine work.
   - Effort: S

8. **Compute `hasAudio` only for kinds that need it**
   - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:366`
   - Problem: `hasAudio` always runs `AudioClip.of(scene)` (on the composition thread) and `OfflineMix.audible` (opening each audio clip with `MediaExtractor` at `OfflineMix.kt:129`) regardless of the selected kind. Opening the dialog on Frame, FrameAs, Sequence, GIF, or XML still probes every audio source.
   - Fix: Gate the probe by `kind` (Video, Audio, Package) and cache the result per scene for the screen lifetime; compute it lazily on first access instead of eagerly for all kinds.
   - Impact: Medium — unnecessary media-container IO and dialog-open latency on projects with many audio clips.
   - Effort: S

9. **Move bundle community/effect size calculation off the composition thread**
   - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1962`
   - Problem: `remember(scene, includeAddedEffects) { scene.communityBytes(...) + AddedEffectStore.bundleBytes(scene) }` runs on the main thread while composing `CommunityFields`. `communityBytes` walks the scene and media/font sizes; `bundleBytes` reads each used effect file (`AddedEffects.kt:276`).
   - Fix: Use `produceState`/`LaunchedEffect` with `Dispatchers.IO`, show a small “Calculating…” value, and invalidate when `includeAddedEffects` changes. Cache the result for the scene revision.
   - Impact: Medium — visible jank when opening the bundle page or toggling added effects on large projects.
   - Effort: S

10. **Share one sample set between sequence timing and size**
    - Evidence: `shared/kotlin/app/absentmotion/export/GifEstimate.kt:86`
    - Problem: `measureSequence` draws six frames via `drawSamples` for timing and then draws/encodes five more frames via `sizeSamples`; the sets overlap at the start and end. Every run re-renders full-resolution frames and re-encodes them.
    - Fix: Pick one stratified sample list and measure both duration and bytes from those frames, or cache the rendered pixels/encoded bytes between the timing and size passes. Reduce the count when the frames are expensive.
    - Impact: Medium — slow Sequence estimates and engine contention whenever image format, quality, fps, or resolution changes.
    - Effort: M

11. **Include smoothing and AI work in the sample wall-clock budget**
    - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1602`
    - Problem: `tooSlowToSample` budgets only `drawMs * sampledFrames` against 15 s, but Flow/Blend/AI interpolation and motion blur add work after the sampled source frames; AI model time is separately added to time estimates elsewhere. The size sample can therefore run far longer than 15 s.
    - Fix: Apply the interpolation/blur multiplier and a bounded AI estimate to the budget, or enforce a hard wall-clock timeout inside `measureVideoBytes` and abort with a formula fallback.
    - Impact: Medium — the dialog can spend much longer than the intended 15 s measuring, looks frozen, and ties up the engine.
    - Effort: S

12. **Memoize the choice lists that call `DeviceReport.check`**
    - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1207`
    - Problem: `resolutionChoices`, `containerChoices`, `codecChoices`, `audioCodecChoices`, and `audioFormatChoices` are called directly in composition. `containerChoices` alone evaluates every container × video codec × audio codec (up to 32 `check` calls) at `ExportChoices.kt:56`; each recomposition rebuilds these lists and repeats the checks.
    - Fix: Wrap each list in `remember` keyed by the relevant settings, `report`, and `hasAudio`, or compute a single `Choices` snapshot when the report or current settings change. Use stable keys rather than reconstructing lists inside `Segments`.
    - Impact: High — main-thread work and allocation on every recomposition, including slider animation, thermal updates, and estimate arrivals.
    - Effort: M

13. **Collect only the thermal level, not the whole ThermalState**
    - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:479`
    - Problem: `heat by thermal.state.collectAsState()` observes a data class containing `batteryCelsius` and `headroom`, which change on the two-second poll at `ThermalMonitor.kt:77`. Even when `level` stays `Normal`, the state value differs and the entire ExportScreen recomposes.
    - Fix: Collect `thermal.state.map { it.level }.distinctUntilChanged()` or use `derivedStateOf { state.level }`; only invalidate the heat text when the level changes.
    - Impact: Medium — periodic full-dialog recomposition while idle and exporting, including the expensive choice lists above.
    - Effort: S

14. **Cache export-history records instead of parsing JSON on each estimate**
    - Evidence: `shared/kotlin/app/absentmotion/export/ExportTime.kt:222`
    - Problem: `history()` reads `export_history` and parses up to 40 records every call. `ExportTimes.estimateMs` calls it at line 246, and `ExportScreen.ratioKey` calls `learns` (line 481), which calls it again, so one time estimate can parse the same history twice on the main thread.
    - Fix: Keep a memory-cached `List<ExportRecord>` invalidated by `record`, load it once per `ExportTimes` instance, and pass it into `estimateExportMs`/`historyExportMs` instead of re-reading prefs.
    - Impact: Medium — main-thread JSON parsing and allocation on every settings change or size-sample arrival; contributes to dialog jank.
    - Effort: S

15. **Cache size-ratio history instead of reading prefs during composition**
    - Evidence: `shared/kotlin/app/absentmotion/export/ExportTime.kt:87`
    - Problem: `ExportSizes.ratio(key)` reads `export_sizes` and parses a JSON array every time. It is called from the `estimate` and `timeMs` remembered expressions in `ExportScreen.kt:470` and `509`, so each new estimate or time value performs disk-backed parsing on the composition thread.
    - Fix: Load ratios once into a small in-memory map (or a `StateFlow`), invalidate on `record`, and expose the computed ratio as state rather than calling the prefs parser from composition.
    - Impact: Medium — jank when measurements complete and repeated allocations while changing settings.
    - Effort: S

16. **Remove `estimate` from the time-model key**
    - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:491`
    - Problem: `modelMs` includes `estimate` in its `remember` keys, but only the Package branch uses the size estimate (`estimate / 100_000` at line 498). Every change in sampled size or ratio recomputes time models for Video/GIF/Sequence, re-reading history and doing needless work.
    - Fix: Keep a separate package-time value keyed by size, and key the video/GIF/sequence time model only by its actual inputs (`current`, `report`, `heat.level`, `drawMs`, `gifSample`, `sequenceMs`, `aiMs`).
    - Impact: Low — extra main-thread estimate work and possible time-label flicker whenever the size sample updates.
    - Effort: S

17. **Derive the scroll-fade boolean outside composition**
    - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1047`
    - Problem: `scroll.canScrollForward` is read directly in composition for both `animateFloatAsState` and the icon description. `ScrollState` changes during a scroll, so the container recomposes on every drag delta even though only a fade alpha and description need updating.
    - Fix: Use `remember { derivedStateOf { scroll.canScrollForward } }` or `snapshotFlow` to drive the animation, and move the icon description read into a `graphicsLayer`/draw lambda where appropriate.
    - Impact: Low — extra recompositions while scrolling long option pages and at the scroll boundary.
    - Effort: S

18. **Read the single-video source bitrate off the main thread**
    - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1216`
    - Problem: The `source` `produceState` calls `readPicked` and `sourceVideoBitrate` directly; both may open the content resolver and parse the media container. The body runs on the composition dispatcher (main), and the result is not cached at screen level, so reopening the Video page repeats the work.
    - Fix: Wrap the lookup in `withContext(Dispatchers.IO)`, cache it by URI/version in a screen-level `remember`, and cancel obsolete requests through the `produceState` key.
    - Impact: Medium — visible freeze when opening Video settings for a large or remote video.
    - Effort: S

19. **Stop using a deep structural `Scene` as a `produceState` key**
    - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:385`
    - Problem: Many `produceState`/`remember` calls use `scene` as a key (`gifSample`, `drawMs`, `videoBytes`, `sequenceSample`, `measuredBytes`, and `aiMs`). `Scene` is a value class over `XmlNode`, whose `equals` at `shared/kotlin/app/absentmotion/model/XmlNode.kt:45` recursively compares every attribute, child, and text. Each recomposition therefore walks the whole scene once per keyed effect.
    - Fix: Key scene-dependent effects on a stable revision/identity token (an editor scene generation, or an identity wrapper around the root node) instead of the structural `Scene` value. Cache the scene key once per scene edit.
    - Impact: High for large scenes — O(scene size) main-thread comparisons on every recomposition, multiplied by the thermal poll and slider animation.
    - Effort: M

20. **Validate audio in `alternative()` suggestions**
    - Evidence: `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:134`
    - Problem: `alternative(s, width, height)` is used for all unsupported paths but checks only `formatProblem(..., false, sdk)` at line 218 and encoder size support. It never checks `takes(audio)` or the audio encoder, so a suggested codec/resolution can still be unsupported for the user's audio and “Use suggested” leads to another failure.
    - Fix: Pass `hasAudio` into `alternative`, validate the audio codec/encoder and bitrate for the candidate, and return a suggestion that either preserves working audio or explains that audio must change.
    - Impact: Medium — misleading suggestion button and repeated failure dialogs for devices missing a specific audio encoder.
    - Effort: M

21. **Treat an exact reported size point as authoritative**
    - Evidence: `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:68`
    - Problem: `fitsSize` requires both `inRange` (`width % widthAlign == 0`, etc.) and a covering `SizePoint`. An encoder can report 1920×1080 in `sizes` while `inRange` rejects it because its height alignment is 16 (1080 % 16 != 0). `unconfirmed` at line 123 also requires `inRange`, so `confirmSize` never fixes it; the resolution is treated as unsupported and `savable` can reset it.
    - Fix: If an exact or covering `SizePoint` was reported, treat it as supported without re-applying the range alignment. Alternatively align requested dimensions to the encoder alignment before `inRange`; do not require both checks when the point is known good.
    - Impact: High — false “cannot encode” warnings and silent setting resets for common 1080p output on encoders with 16/32-pixel alignment.
    - Effort: S

22. **Keep an encoder when one frame-rate query fails**
    - Evidence: `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:413`
    - Problem: `encoderCaps` maps every ProbeSize through `getSupportedFrameRatesFor` inside one `runCatching` in `analyseEncoders` (`:408`). One vendor exception for one size discards the entire mime/encoder entry, so `check` reports “no encoder” even though most sizes worked.
    - Fix: Wrap each `isSizeSupported`/`getSupportedFrameRatesFor` call individually, default a failed rate to 0 (or skip only that point), and keep the encoder with its successful size points. Log the failing size for diagnostics.
    - Impact: High — false missing-encoder/unsupported states and disabled export options on affected devices.
    - Effort: S

23. **Persist exact-size probe results**
    - Evidence: `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:288`
    - Problem: `confirmSize` updates `state.value` with `withSizes(found)` at line 292 but never calls `store(...)`; `store` is only used by `load` and `runCheckNow`. The expensive MediaCodecList/getCapabilities result is lost on process death, and the first dialog after every launch repeats the probe.
    - Fix: Persist the augmented report after a successful confirmation (debounced), or cache confirmed `SizePoint`s in prefs keyed by encoder/mime/resolution and merge them in `load`.
    - Impact: Medium — repeated multi-second codec probing and first-export latency after every launch.
    - Effort: S

24. **Mark a size confirmed only after the probe succeeds**
    - Evidence: `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:289`
    - Problem: `confirmed.add(...)` runs before `finishedWithin`. If the probe times out or throws, the key remains in the in-memory set and `confirmSize` never retries that encoder/size for the rest of the process.
    - Fix: Keep a separate in-flight set for deduplication, add to `confirmed` only after a non-null successful result, and allow a bounded retry after timeout or failure.
    - Impact: Medium — a transient codec-service timeout permanently disables exact-size refinement for that resolution until the app restarts.
    - Effort: S

25. **Cancel timed-out capability threads**
    - Evidence: `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:346`
    - Problem: `finishedWithin` starts a daemon thread and returns `null` on timeout without interrupting it. `exactSizes` can keep running MediaCodecList and `getCapabilitiesForType` after the dialog has moved on; changing resolution starts more such threads (called from `ExportScreen.kt:453`).
    - Fix: Move this work onto a cancellable coroutine/executor with interruption or a cancellation flag checked between encoders, and cap concurrent probes. At minimum, deduplicate by encoder/resolution and stop scheduling while one is in flight.
    - Impact: Medium — background CPU/codec contention and possible ANR-like stalls on vendor codecs.
    - Effort: M

26. **Do not report “Supported” before the encoder report exists**
    - Evidence: `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:295`
    - Problem: When `state.value` is null (load pending or failed), `check` falls back to `formatProblem` only and returns `Support.Supported`. `ExportScreen` then enables codec/resolution options and `hasEncoder` returns true at line 472, so the missing encoder is only discovered when export starts.
    - Fix: Introduce an explicit checking/unknown support state and keep export options disabled or annotated until the report is loaded. Provide a retry action if the report cannot load.
    - Impact: High — false-enabled options and avoidable failed first exports after launch or after a capability load failure.
    - Effort: S

27. **Replace the eager 56-size capability scan**
    - Evidence: `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:402`
    - Problem: `analyseEncoders` probes a fixed matrix of roughly 56 sizes per video encoder with `isSizeSupported` and `getSupportedFrameRatesFor`, on one daemon thread. `load` waits under a mutex up to 5 s (`ListLimitMs`); devices with many encoders perform a burst of vendor JNI calls and may time out.
    - Fix: Store ranges/alignment and compute coverage on demand for the requested aspect and resolution, or lazily probe only the currently selected size. Precompute off the dialog path and cache incrementally.
    - Impact: Medium — first export-dialog open can spend seconds listing encoders; timeouts leave the dialog in formula-only mode.
    - Effort: M

28. **Probe the selected codec, not just H.264/1080p**
    - Evidence: `shared/kotlin/app/absentmotion/export/DeviceCapabilities.kt:309`
    - Problem: `probe()` always exports the fixed 1080p H.264 `ProbeScene` with `ExportSettings(1080, 30)`. `estimateExportMs` at `ExportTime.kt:41` then scales it by a static `codecCost` (HEVC 1.3×, AV1 2.5×), which cannot represent hardware versus software per codec. A device with slow H.264 software and fast HEVC hardware gets the opposite of the true ranking.
    - Fix: Probe with the selected codec/resolution when the user starts an export (or keep one probe per codec), and use the generic probe only as a fallback. Store the probe key with the codec so estimates can select it.
    - Impact: High — multi-minute time-estimate errors for HEVC/AV1/VP9; users may cancel or pick worse settings.
    - Effort: M

29. **Bound and move `betterChoice` candidate scanning off the main thread**
    - Evidence: `shared/kotlin/app/absentmotion/export/ExportChoices.kt:115`
    - Problem: `betterChoice` enumerates all resolutions below the current one × all codecs and calls `check` on each until it finds `Supported`; `DeviceReport.alternative` performs a similar scan. On a device where nothing is supported this is up to about 72 checks, run from composition via `ExportScreen.kt:484`.
    - Fix: Shortlist candidates from the report (codec hardware flags and range membership), cap the scan, memoize by `(settings, report)`, and run it in a `produceState`/background effect when the warning is first needed.
    - Impact: Medium — extra main-thread work and possible ANR on unsupported/low-end configurations; delays the warning card.
    - Effort: M

30. **Do not use AI/Flow records for an Off-interpolation estimate**
    - Evidence: `shared/kotlin/app/absentmotion/export/ExportTime.kt:52`
    - Problem: For an Off target, the pool fallback chain is: exact Off records, then `{ it.interpolation == interpolation }` (again Off), then `{ interpolation == FrameInterpolation.Off }`, which accepts every usable record regardless of its interpolation. If only AI/Flow records exist, an Off export is estimated from those slower runs.
    - Fix: For an Off target, do not fall back to records whose interpolation is not Off; use the probe or draw-time measurement instead. If interpolation cost factors are modeled, apply them explicitly.
    - Impact: Medium — large overestimates after a user tries AI/Flow smoothing and then switches it off.
    - Effort: S

31. **Include image quality in sequence estimates and their history key**
    - Evidence: `shared/kotlin/app/absentmotion/export/ExportOptions.kt:265`
    - Problem: The Sequence formula uses only `s.image.bytesPerPixel`; `ExportSizes.key` at `ExportTime.kt:106` is `sequence.$how.${s.image.name}`. Changing JPEG/WebP quality never changes the formula estimate and reuses a ratio learned at a different quality, so the displayed size is flat across quality settings.
    - Fix: Add `imageQuality` to the history key and apply a quality factor for lossy image formats; keep the measured sequence path authoritative when available.
    - Impact: Medium — misleading sequence size and storage preflight; polluted correction history.
    - Effort: S

32. **Model image quality and background for still-frame fallback estimates**
    - Evidence: `shared/kotlin/app/absentmotion/export/ExportOptions.kt:268`
    - Problem: The FrameAs/Frame fallback estimate is `scene.width * scene.height * image.bytesPerPixel`, ignoring `imageQuality`, alpha flattening, and background. `ExportSizes.key` returns `null` for Frame/FrameAs (`ExportTime.kt:108`), so there is no learned correction either. This formula is used only when the exact frame measurement fails, but then it is the only estimate available.
    - Fix: Include quality/background/alpha in the formula and key, or make the exact frame path the sole estimate and surface a clear “cannot estimate” state instead of a misleading number.
    - Impact: Low–Medium — poor fallback estimates on low-memory devices where full-resolution frame measurement fails.
    - Effort: S

33. **Replace the Audio and Package time heuristics with measured rates**
    - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:498`
    - Problem: Package time is `estimate / 100_000` (a size-derived millisecond guess) and Audio time is `scene.totalTime / 20` (lossless) or `/ 14`, ignoring codec, sample rate, channels, track count, and disk speed. A 10-minute MP3 and a 10-minute FLAC report nearly the same time; a 2 GB package reports about 20 s regardless of media-copy speed.
    - Fix: Record audio encoding throughput per format and package write throughput, include them in `ExportTimes`/`ExportSizes`, or show “depends on disk” rather than a fabricated duration.
    - Impact: Medium — wrong time expectations and a poorly planned `ExportClock` ETA for audio/package exports.
    - Effort: M

34. **Surface capability-load failure and allow a retry**
    - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:449`
    - Problem: The initial `caps.load()` catches every exception, logs it, and leaves `report == null`; `reportTried` is set before the retry in `start()` (`:558`) and is never cleared after a second failure. The dialog stays on the permissive `formatProblem` fallback with no visible error and no manual “check again”.
    - Fix: Keep a capability-load state (`loading`/`ready`/`failed`), clear `reportTried` only after success, and expose a retry action in the warning area. Do not silently treat a failed load as supported.
    - Impact: Medium — users see enabled export options that fail at start, with no way to recover except closing and reopening the dialog.
    - Effort: S

35. **Do not confirm video sizes while a non-video kind is selected**
    - Evidence: `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:453`
    - Problem: `LaunchedEffect(report != null, videoSize) { … caps.confirmSize(...) }` runs regardless of `kind`. Opening the Audio, GIF, Frame, or Package page still triggers MediaCodec size probing for the remembered video resolution, including the timeout-prone `exactSizes` path.
    - Fix: Gate the effect on `kind == ExportKind.Video` (or the video settings page being visible), and defer confirmation until the Video page is actually opened.
    - Impact: Low–Medium — unnecessary codec-service work and dialog latency when exporting formats that do not use video settings.
    - Effort: S
