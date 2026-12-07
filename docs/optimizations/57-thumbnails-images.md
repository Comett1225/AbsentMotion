# 57 — Thumbnails, image decode and image cache

Read-only performance audit of AbsentMotion. Scope: project/template/preset thumbnails, effect thumbnails, Community thumbnails, media-library and video-frame thumbnails, and the image caches around them. No source files were changed.

Effort: **S** = under half a day, **M** = one to three days, **L** = more than three days and/or cross-cutting.

## 1. Home project thumbnail cache is destroyed by every page switch

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:505-509` (cache); `HomeScreen.kt:293-313` (conditional page content)
- **Problem:** `thumbs` is a `remember` inside `ProjectsPane`. The composable is replaced entirely by `CommunityTab` or `TemplatesTab` when the user changes page, so the 64 decoded project thumbnails are discarded. Returning to Projects re-reads and re-decodes every visible PNG.
- **Fix:** Hoist the cache to `HomeScreen` (above the page branch) or a process-level `LruCache<String, Thumb>` keyed by project id and thumbnail stamp; seed each `produceState` from it and evict on memory trim.
- **Impact:** Page switching currently costs dozens of file reads, PNG decodes and blank tiles; a session-level cache makes return-to-Projects effectively instant.
- **Effort:** S

## 2. ProjectStore.list walks every project media folder on every refresh

- **File:line:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:90`
- **Problem:** Even when the parsed-metadata index hits, `info()` returns `info.copy(sizeBytes = size + mediaDir(id).walkTopDown().filter { it.isFile }.sumOf { it.length() })`. Every home list refresh therefore walks every media file of every project, although line 61 already stores a `sizeBytes` value in the index.
- **Fix:** Reuse the indexed size while the XML and media directory are unchanged, and update it incrementally on import/delete; otherwise compute media size lazily when the project is opened or selected.
- **Impact:** Home startup latency scales with total project media count before the first thumbnail is even decoded; large libraries can spend substantial time stat-ing media files on every refresh.
- **Effort:** M

## 3. Template and preset lists reparse every XML on every list refresh

- **File:line:** `shared/kotlin/app/absentmotion/library/TemplateStore.kt:28-32`; `shared/kotlin/app/absentmotion/library/PresetStore.kt:123-126`
- **Problem:** `TemplateStore.list()` calls `Scene.parse(file.readText())` for every template and `PresetStore.list()` parses every preset, only to show title and dimensions. `TemplatesTab` keys these loads on `version` (`TemplatesTab.kt:95-96`), which changes after every project save/import, so all XMLs are parsed again even if no template or preset changed.
- **Fix:** Maintain a small metadata index (id, title, width, height, duration, file stamp) keyed by XML mtime/size, and parse a full `Scene` only when opening or embedding the item.
- **Impact:** Opening Templates/Presets, and returning after any edit elsewhere, costs N full XML parses before the thumbnail grid can render.
- **Effort:** M

## 4. rememberFileBitmap is a decode with no cache and no in-flight deduplication

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/TemplatesTab.kt:296-302`
- **Problem:** The helper has no memory cache and starts at `null`, so every Lazy item entry reopens and decodes its file. It is used by template cards (`TemplatesTab.kt:226`), DeviceSend (`DeviceSend.kt:494,835`), SharedMedia (`SharedMedia.kt:124`), AddPopup (`AddPopup.kt:314`) and the desktop library (`DeskLibrary.kt:340`). Two compositions showing the same file also decode it twice concurrently.
- **Fix:** Add a module-level byte-bounded `LruCache` keyed by `(path, lastModified, limit)`; seed `produceState` from it and deduplicate in-flight decodes with a keyed `Deferred`.
- **Impact:** Scrolling any of those lists re-decodes PNGs, flashes blank thumbnails and duplicates work across screens.
- **Effort:** M

## 5. Project and template thumbnails are stored as quality-100 PNG

- **File:line:** `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:928-934`; call site `android/src/main/kotlin/app/absentmotion/MainActivity.kt:669-671`
- **Problem:** `stillPng` copies the rendered pixels into an ARGB bitmap and compresses with `Bitmap.CompressFormat.PNG` at quality 100. Project, template and version thumbnails are photo-like 256 px images, where PNG is commonly several times larger than WebP/JPEG.
- **Fix:** Add a `stillWebp`/`stillJpeg` variant (WebP quality ~80 for opaque images, PNG only for transparency) and use it for thumbnail files; keep PNG for full-quality screenshots. Support both extensions when reading.
- **Impact:** Smaller thumbnail files reduce close/import write time, home decode time, backup/export payloads and cache pressure.
- **Effort:** M

## 6. Editor close regenerates a thumbnail unconditionally

- **File:line:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:884-890`; desktop equivalent `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:322`
- **Problem:** Every close calls `saveThumbnail`. `EngineThread.stillPng` waits for media, fonts and effects, pins/prepares the scene, seeks videos for an exact frame, captures under `captureLock`, restores the scene and requests a re-render. A close with no visual change still pays the full capture cost.
- **Fix:** Store the scene revision/digest and time used for the existing thumbnail; skip regeneration when the closing scene and time match, or regenerate only when the file is missing/older than a throttle window.
- **Impact:** Faster editor close, less engine contention and no unnecessary capture-lock hold while navigating home.
- **Effort:** S

## 7. Import renders thumbnails serially for every imported project

- **File:line:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:648-653`
- **Problem:** After import, the code loops over every report, loads the scene and calls `saveThumbnail` one by one. Each call is a full engine capture under `captureLock`. A 20-project import therefore performs 20 serial captures before the import job is done.
- **Fix:** Reuse a thumbnail embedded in the imported bundle/template when present; otherwise enqueue bounded-parallel captures (2 workers) after the import result is shown, or generate the first thumbnail and lazily fill the rest on home entry.
- **Impact:** Batch import completion time drops substantially and the user can open the first project sooner.
- **Effort:** M

## 8. Version-history thumbnails are generated by a full engine render on first view

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/ProjectSafetyUi.kt:325-334`; `shared/kotlin/app/absentmotion/library/ProjectVersions.kt:14`
- **Problem:** Snapshots only write the XML; `Version.thumbnail` points to a PNG that is normally absent. `versionThumbnail` therefore parses the full XML and calls `engine.stillPng` at 160 px on first display, one version at a time under the engine capture lock. Scrolling History can trigger many renders.
- **Fix:** Write a small thumbnail when taking the snapshot (reuse the current project thumbnail), or batch-generate missing version thumbnails asynchronously when History opens; cache the resulting file and bitmap.
- **Impact:** History currently opens/scolls with engine renders and scene churn instead of cheap file decodes.
- **Effort:** M

## 9. Version rows have no in-memory thumbnail cache

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/ProjectSafetyUi.kt:303`
- **Problem:** `produceState` is keyed by `version.file` and has no shared bitmap cache. When a row leaves the Lazy viewport and comes back, the 160 px PNG is decoded again (and it may re-enter the missing-file render path).
- **Fix:** Use a bounded LRU keyed by version thumbnail path plus lastModified, seeded as the initial `produceState` value.
- **Impact:** Long version histories scroll without repeated disk reads and decodes.
- **Effort:** S

## 10. Preset cards render and decode 512 px images for 80 dp rows

- **File:line:** `shared/kotlin/app/absentmotion/library/PresetStore.kt:89-99`; `shared/kotlin/app/absentmotion/library/Community.kt:58-60`; consumer `shared/kotlin/app/absentmotion/ui/home/TemplatesTab.kt:284-293`
- **Problem:** `presetCardPicture` renders `PRESET_PICTURE_SIDE = 512` (after five probe renders), caches PNG bytes on disk, and `rememberPresetPicture` decodes them again at a 512 limit. The card is only 80 dp. The cache key is a SHA-256 of the full scene XML, recomputed per card appearance, and there is no in-memory bitmap cache.
- **Fix:** Render and cache a 192–256 px card image, reserve 512 for the detail view; hash once per preset revision; add an in-memory bitmap LRU keyed by preset id, digest and file stamp.
- **Impact:** Lower preset grid render/decode cost and memory, especially after edits invalidate many cache entries.
- **Effort:** S

## 11. Desktop home wallpaper is decoded at full resolution into a static cache

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:681-693`
- **Problem:** `rememberHomePicture` calls `BitmapFactory.decodeFile(file.path)` with no bounds/sampling and stores the resulting `ImageBitmap` in the process-global `homePictureCache`. A 4K wallpaper becomes a 30 MB+ bitmap that survives the whole session. The cache key is only the file path, so an in-place replacement at the same path remains stale.
- **Fix:** Decode with `inSampleSize`/`ImageDecoder.setTargetSize` based on window size, key the cache by path plus lastModified/size, and drop the bitmap on memory trim or wallpaper change.
- **Impact:** Large reduction in desktop home memory and first-paint allocation.
- **Effort:** S

## 12. Android animated effect thumbnails are never cached

- **File:line:** `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:485-496`
- **Problem:** `effectStills` is an `LruCache<String, BitmapDrawable>` with an 8 MB budget. On API 28+, most effect thumbnails decode to `AnimatedImageDrawable`, which is deliberately not stored, so every effect tile that re-enters composition reopens the asset and runs `ImageDecoder.decodeDrawable` again.
- **Fix:** Add a separate bounded cache for animated drawables (size them by estimated frame bytes or native allocation), stop them on eviction, or cache only the first frame as a `BitmapDrawable` for grid use and decode the animation for the detail view.
- **Impact:** Effect browser scrolling currently pays repeated asset reads and animated decodes; caching the drawable removes the dominant per-tile cost.
- **Effort:** M

## 13. Every Android animated effect tile hosts an AndroidView and runs an infinite animation

- **File:line:** `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:503-513`
- **Problem:** Animated effects are rendered with `AndroidView { ImageView(it) }`; every visible tile gets its own View, measure/layout pass and `AnimatedImageDrawable` running at its native frame rate. A grid with 20 animated tiles runs 20 independent animations and view instances.
- **Fix:** Use a static first frame for grid tiles and animate only the focused/detail tile; alternatively draw the `AnimatedImageDrawable` through a Compose canvas with a central animation clock and cap simultaneous animated tiles.
- **Impact:** Lower scroll frame time, CPU and battery in the effect browser, especially on low-end devices.
- **Effort:** M

## 14. Android effect animations keep running when the app is backgrounded

- **File:line:** `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:498-501`
- **Problem:** The `DisposableEffect` only stops the drawable when the composable is disposed. Backgrounding the app does not dispose the effect browser, so every animated tile continues ticking/invalidating while invisible.
- **Fix:** Observe the lifecycle (`LocalLifecycleOwner`) and stop drawables on `ON_STOP`, restart on `ON_START`; optionally pause when the window loses focus.
- **Impact:** Eliminates background CPU/battery drain from dozens of animated thumbnails.
- **Effort:** S

## 15. Effect choice option thumbnails are decoded eagerly when the panel opens

- **File:line:** `shared/kotlin/app/absentmotion/ui/editor/panels/EffectSettings.kt:475-477`; loader `EffectSettings.kt:517-519`
- **Problem:** `EffectChoice` starts a `produceState` as soon as the effect settings row composes. `choicePictures` decodes **all** option thumbnails (`count` WebP files) even when the user never opens the choice sheet. A layer with several choice parameters decodes dozens of images just to show the panel.
- **Fix:** Load on first `open == true` (or when the sheet is about to be shown), cache the decoded list per effect+param, and decode at the tile size actually used.
- **Impact:** Faster effect-panel open and lower transient memory on lower-end devices.
- **Effort:** S

## 16. Desktop effect animation cache decodes every frame at full asset size

- **File:line:** `pc/src/standins/kotlin/app/absentmotion/platform/DeskThumbnails.kt:34-59`; consumer `DeskThumbnails.kt:66-82`
- **Problem:** `decodeFrames` decodes the entire animated WebP at 192×192 (30 frames for preset animations, generated by `tools/effect_thumbs.py:30`) and the cache stores all frames. One animation is roughly 4.4 MB; the 48 MB cache holds only about ten. Every visible tile then runs its own `LaunchedEffect` delay loop.
- **Fix:** Decode only the first frame for grid tiles and decode the animation on hover/detail, or scale frames to the actual tile size and cap stored frames per animation. Use a shared frame clock instead of one loop per tile.
- **Impact:** Reduces animation-cache thrash, steady-state memory and CPU during effect browsing.
- **Effort:** M

## 17. Desktop effect animation cache is keyed only by path and recomputes its size linearly

- **File:line:** `pc/src/standins/kotlin/app/absentmotion/platform/DeskThumbnails.kt:25-32`
- **Problem:** The cache key is just the thumbnail path; there is no file mtime/size or catalog generation. If an added effect file is replaced at the same path, stale frames are served. `keep` also calls `animations.values.sumOf { it.bytes }` on every insertion, so each new tile walks the whole cache.
- **Fix:** Include a content stamp (lastModified + size or catalog revision) in the key, and maintain a running byte total while evicting the least-recently-used entry.
- **Impact:** Correct thumbnails after effect updates and less CPU on the first effect-grid scroll.
- **Effort:** S

## 18. Community grid thumbnail loading has no concurrency limit

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:692-719`
- **Problem:** Each card starts its own `LaunchedEffect` that performs HTTP download, file cache read and decode. Flinging past 100 cards can start dozens of simultaneous network requests and `ImageDecoder` jobs; `withRetries(3, 2000)` adds retry delays per item. Disposal cancels the visible coroutine but does not bound the work already launched.
- **Fix:** Route all card image loads through a shared worker queue or `Semaphore(4)` with priority for visible keys; cancel queued (not started) loads on dispose. Keep the retry policy but apply it inside the queue.
- **Impact:** Prevents network bursts, memory spikes and scroll stalls while browsing Community.
- **Effort:** M

## 19. Community thumbnail cache dies with the tab composable

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:305-307`
- **Problem:** `thumbs`, `files` and `ThumbKeeper` are `remember`ed inside `CommunityTab`. Leaving the Community page disposes them, so all decoded bitmaps are dropped even though the index and disk files survive. Returning to Community re-reads and re-decodes up to 60 thumbnails.
- **Fix:** Hoist the maps/keeper to a session-level object (similar to `sessionIndex`) or an app-level bitmap cache keyed by `thumbKey` plus `sha256`; keep the disk cache as the backing store.
- **Impact:** Tab switching avoids shimmer/re-decode work and reduces allocation churn.
- **Effort:** M

## 20. Community bitmap cache is count-bounded, not byte-bounded

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:1171-1186`; decode size `CommunityTab.kt:1199-1208`
- **Problem:** `ThumbKeeper` caps only 60 idle keys. With 512 px ARGB thumbnails (about 1 MB each) plus all currently live grid items, the retained set can be 60–100 MB and is not accounted for. Eviction neither uses actual bitmap bytes nor recycles anything.
- **Fix:** Use a byte-budget LRU (`sizeOf = allocationByteCount`) with live keys pinned; decode at the card’s display size instead of a fixed 512.
- **Impact:** Bounds Community memory on tablets/large grids and reduces OOM pressure when combined with the effect animation cache.
- **Effort:** S

## 21. Community disk cache accepts corrupt files forever

- **File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:435-449`
- **Problem:** `fetchPicture` accepts a cached file merely because its length is in `1..limit`. If a download was truncated or the file is corrupt, every later `thumbnail()` returns it; `decodeCommunityThumb` returns null and `CommunityTab` records `thumbs[key] = null`, leaving the card blank for the rest of the session. The bad file is never deleted.
- **Fix:** Validate the cached image header (or decode it once) before accepting it; on decode failure delete the cache file and retry once, then keep a short negative marker to avoid a request storm.
- **Impact:** Prevents permanent blank thumbnails and repeated failed decodes after a bad cache write.
- **Effort:** S

## 22. Community detail sheet re-reads the cached file and fully decodes the hero

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:986-994`; `shared/kotlin/app/absentmotion/library/Community.kt:432-433`
- **Problem:** The grid already has a decoded `thumb`, but opening the sheet calls `client.thumbnail(item)` again. `pictureBytes` reads the whole cached file into a new `ByteArray`, and `BitmapFactory.decodeByteArray` decodes it at full size with no bounds/sample pass. Every detail visit repeats file IO and allocation.
- **Fix:** Pass the grid bitmap or cached bytes into the sheet and use them as the seed; decode the hero sampled to sheet width, and only fetch when the cached image is missing.
- **Impact:** Faster detail-sheet open and a smaller memory spike (up to several MB for each hero).
- **Effort:** S

## 23. Community effect detail tiles decode every rendered picture at once

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:1104-1108`
- **Problem:** `renderedEffectPictures(...).mapValues { decodeCommunityThumb(bytes) }` decodes every effect picture for the pack up front, at 512 px, even for tiles outside the visible `FlowRow`. A pack with many effects allocates all of those bitmaps before the first tile is shown.
- **Fix:** Decode per tile in a `produceState`/`LazyRow` when it becomes visible, at the tile’s 76–96 dp size; keep the rendered bytes cached and decode on demand.
- **Impact:** Removes a large first-frame memory spike and shortens the detail sheet’s initial load for large packs.
- **Effort:** M

## 24. Android never sweeps Community/preset thumbnail caches

- **File:line:** `shared/kotlin/app/absentmotion/library/Recovery.kt:78-94`; cache writers `shared/kotlin/app/absentmotion/library/Community.kt:437` and `PresetStore.kt:92`
- **Problem:** Android’s `sweepStaleTemps` only removes stale `.tmp/.part` files and `ai-`/`probe-` files in the cache root. `cacheDir/community/thumbs` and `cacheDir/presets` are never trimmed. The desktop has `trimDeskCache` (`DeskApp.kt:213,771`), but Android has no equivalent, so browsed thumbnails and regenerated preset previews accumulate indefinitely.
- **Fix:** Add an Android cache sweep with an age and total-size budget for `community/thumbs`, `presets`, `http` and the downloader work dirs; run it during startup or `onTrimMemory` off the main thread.
- **Impact:** Prevents unbounded storage growth (each effect thumb is up to 150 KB and each preset preview is a PNG) and keeps cache directory enumeration cheap.
- **Effort:** S

## 25. MediaStore thumbnail cache is a fixed 12 MB on mobile

- **File:line:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:264-267`
- **Problem:** The cache is hard-coded to `12 * 1024 * 1024` on mobile. A 272×272 ARGB thumbnail costs about 296 KB, so the cache holds only ~40 entries. A 96 dp media grid (three or four columns) fills that within two or three rows; scrolling then evicts and reloads thumbnails through `loadThumbnail`.
- **Fix:** Size the cache from `ActivityManager.memoryClass` (for example one eighth of the heap, with a floor/ceiling), decode grid thumbnails at 192–224 px, and prefetch the next visible row. Keep the 96 MB desktop budget separate.
- **Impact:** Fewer ContentResolver/MediaStore round trips and fewer visible reloads while scrolling the media picker.
- **Effort:** S

## 26. mediaThumbnail enters Dispatchers.IO even when the cache already hits

- **File:line:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:282-290`; consumer `shared/kotlin/app/absentmotion/ui/editor/MediaTab.kt:350`
- **Problem:** `mediaThumbnail` always starts with `withContext(Dispatchers.IO)` before checking `cachedMediaThumbnail`. Every `produceState` revision (library change, resume, add/remove) dispatches an IO task for every visible item even though the vast majority are cache hits. The composition initial value already calls `cachedMediaThumbnail`, so the same cache is consulted twice.
- **Fix:** Return the cached `Bitmap` synchronously before entering `withContext`; in `produceState`, skip the coroutine when the initial cached value matches the current revision, and only dispatch on a miss.
- **Impact:** Avoids floods of IO dispatches and scroll jank during media-library revisions.
- **Effort:** S

## 27. Tool-sheet video thumbnails are downloaded again on every open

- **File:line:** `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:776`; loader `shared/kotlin/app/absentmotion/tools/VideoDownloader.kt:306-326`
- **Problem:** The thumbnail `produceState` has no cache. `thumbnail(urls)` tries up to four URLs with 10-second connect/read timeouts, reads up to 8 MB per candidate, and repeats when the user reopens the sheet or the info object changes.
- **Fix:** Cache thumbnails by URL/content hash in memory and on disk, stop after the first successful candidate, and store a short expiry/negative entry so failures do not retry immediately.
- **Impact:** Removes repeated network traffic and long blank-preview waits for the same video link.
- **Effort:** S

## 28. slotPicture decodes each image twice and leaves it oversized

- **File:line:** `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:140-151`
- **Problem:** The image path opens the URI once for `inJustDecodeBounds` and again for the real decode. `inSampleSize = Integer.highestOneBit(maxSide / 288)` can leave an image close to 575 px for a 288 px slot, and there is no exact resize or cache. Every slot appearance repeats both reads and the decode.
- **Fix:** Decode in one pass with `ImageDecoder` target size (or `decodePicture`), scale to the exact slot size, and add an LRU keyed by URI, lastModified and target size. Prefer video frame cache for the video branch.
- **Impact:** Lower template-editor/picker first-paint time and memory, and no repeated file reads when switching slots.
- **Effort:** M

## 29. firstFrame opens a fresh frame grabber for every request

- **File:line:** `shared/kotlin/app/absentmotion/media/MediaBackend.kt:118-120`; callers `AndroidPlatform.kt:143`, `MediaLibrary.kt:302-303`
- **Problem:** `firstFrame` constructs a new `FrameGrabber` (ffamp or `MediaMetadataRetriever`), sets the data source, seeks to the first sync frame, decodes and releases, every time. Video slot previews and media fallback thumbnails therefore pay `setDataSource` and retriever setup per call.
- **Fix:** Pool grabbers per URI/thread with idle eviction, or cache the first frame keyed by URI, media version and requested size. Reuse the same retriever for multiple frames of the same video.
- **Impact:** Faster video thumbnails and slot previews, less native retriever churn, less serialization behind the video lock.
- **Effort:** M

## 30. One global video-thumbnail mutex serializes unrelated strips

- **File:line:** `shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:41`; locks at `82` and `108`
- **Problem:** A single `retrieving = Mutex()` wraps every `thumbnailsAt` call and every `videoFrameSample`. One layer’s multi-tile strip blocks all other layer thumbnails, effect look samples and history previews, even when they use different source videos.
- **Fix:** Use a per-URI mutex (or a small semaphore of two to three) and a separate short-lived path for single-frame samples; keep one retriever per source rather than one global lock.
- **Impact:** Independent video thumbnails can load concurrently, removing head-of-line blocking in the editor.
- **Effort:** M

## 31. First video thumbnail scans every sample in the file

- **File:line:** `shared/kotlin/app/absentmotion/media/VideoSources.kt:25-46`
- **Problem:** `VideoSources.index` runs a full `MediaExtractor` pass over every sample (up to `MAX_SAMPLES = 1_000_000`) under a per-URI lock before `thumbnailsAt` can decode its first tile. The index is memory-only and is rebuilt after process death.
- **Fix:** Persist the index, or compute only sync-sample/PTS estimates needed for thumbnails and build the full index lazily in the background. Trigger indexing when media is added rather than when the first thumbnail is requested.
- **Impact:** Long/high-frame-rate videos can otherwise spend seconds before the first thumbnail appears.
- **Effort:** M

## 32. Desktop remote video thumbnails decode at full resolution

- **File:line:** `pc/src/standins/kotlin/app/absentmotion/tools/DeskVideoDownloader.kt:137-150`
- **Problem:** The desktop downloader reads up to 8 MB of encoded image and calls `Image.makeFromEncoded` without any downscale or cache. A remote thumbnail served at 1920 px is fully decoded just to fill a small tool-sheet tile; reopening the sheet fetches and decodes it again.
- **Fix:** Decode with a target size (Skia codec scaling or decode then resize) to the actual preview edge, and cache the resulting image by URL/content hash.
- **Impact:** Lower tool-sheet memory and CPU, and no repeated download/decode for the same link.
- **Effort:** S

## 33. Export preview writes a 900 px PNG then decodes it back

- **File:line:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1849-1860`
- **Problem:** `DeskStill` asks the engine for a 900 px PNG in `cacheDir`, then `BitmapFactory.decodeFile`s that PNG into an `ImageBitmap` and deletes it. The preview is never used as a file, so every scene/time change pays PNG encoding, disk write, disk read and decode.
- **Fix:** Use the engine’s raw RGBA still path (`still`/`previewStill` and `rawFrameImage`) sized to the preview, or keep a reusable file and decode it once. Do not round-trip through PNG for an on-screen preview.
- **Impact:** Faster export-sheet previews and less disk churn while scrubbing time.
- **Effort:** M

## 34. PresetStill re-renders a multi-probe preset preview on every composition

- **File:line:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:2243-2249`; renderer `shared/kotlin/app/absentmotion/library/Community.kt:616-630`
- **Problem:** `PresetStill` calls `renderPresetPicture` in a `produceState` keyed by `scene`. That function performs five probe stills plus a final export-session still and full decode, with no result cache. Any recomposition with a new `Scene` instance reruns the whole render.
- **Fix:** Reuse `PresetStore.presetCardPicture`’s disk cache or `remember` the result keyed by a scene digest; render once at the display size when the share sheet opens.
- **Impact:** Preset/bundle sharing opens faster and avoids repeated engine export sessions.
- **Effort:** M

## 35. Editor asset pickers decode project thumbnails without a cache

- **File:line:** `shared/kotlin/app/absentmotion/ui/editor/ElementUi.kt:124-126`; desktop counterpart `shared/kotlin/app/absentmotion/ui/editor/desk/DeskLibrary.kt:311-313`
- **Problem:** Both pickers call `BitmapFactory.decodeFile(info.thumbnail.path)` inside each Lazy item’s `produceState`, with no shared cache, no target size and no bounds pass. Scrolling the asset strip re-decodes every 256 px PNG as rows leave and re-enter composition.
- **Fix:** Route both through the cached `rememberFileBitmap` helper (or a shared byte-bounded cache) keyed by path and lastModified, decoding at the 75–96 dp tile size.
- **Impact:** Smoother asset browsing and fewer duplicate decodes when the same project appears in multiple pickers.
- **Effort:** S
