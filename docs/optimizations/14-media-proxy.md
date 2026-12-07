# Media import, proxies, thumbnails and file access — optimization audit

1. **Cache GL attribute and uniform locations instead of looking them up per proxy frame**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:803-814` — `ProxyGl.paint` calls `glGetAttribLocation("corner")` and three `glGetUniformLocation` calls on every draw; `transcode` (`VideoProxies.kt:590`) and `transcodeJoined` (`VideoProxies.kt:701`) call it once per encoded frame.
   - **Problem:** Four driver-side name lookups are performed for every frame of every proxy, although the program and names never change after `link()`. On Android GLES these lookups are comparatively expensive and serialize on the GL thread, slowing proxy creation.
   - **Fix:** Resolve `corner`, `transform`, `across` and `down` once after `link()` and store the four locations as fields; use them directly in `paint`.
   - **Impact:** high · **Effort:** S

2. **Stop re-hashing every open media URI on each proxy trim**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:154-157` (`kept()` stats every URI in `open` and computes three SHA-256 keys per URI) and `VideoProxies.kt:385-401`, called from `prepare()` before and after each transcode (`VideoProxies.kt:342,376`).
   - **Problem:** `trim()` runs on the single proxy worker every time a proxy is created, and each run re-reads `mediaVersion` plus three `ProxyRules.key` digests for every URI currently open in the editor. With 20 videos open this is ~120 SHA-256 computations and ~60 file stats per completed proxy, and it grows with project size.
   - **Fix:** Record the key→uri mapping already produced during creation (`owners` at `VideoProxies.kt:403`) and build the kept set from those keys, or cache the kept set and invalidate it only from `inUse()`/`settingChanged()`/`clear()`.
   - **Impact:** high · **Effort:** M

3. **Stop rewriting the proxy file mtime on every lookup**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:168-173` — `ready()` calls `file.setLastModified(System.currentTimeMillis())` whenever a proxy exists.
   - **Problem:** Every scene media load (`pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:361`) and every thumbnail strip (`shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:115`) issues a synchronous metadata write per video. It also defeats the LRU used by `trim()`, which sorts by `lastModified` (`VideoProxies.kt:388`), because touched proxies all appear equally recent.
   - **Fix:** Keep last-touch times in an in-memory map and use them for trim ordering; only call `setLastModified` in a throttled flush (for example once per 10 minutes) or when a proxy is actually used for playback, not for presence checks.
   - **Impact:** medium · **Effort:** S

4. **Read proxy settings once per operation instead of per URI**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:140-148` and `VideoProxies.kt:169-177` — `ready()` calls `used()` and `shortSide()`, `has()` calls `shortSide()`, and `among()` (`VideoProxies.kt:181`) calls `has()` for every video; each goes back to `getSharedPreferences`.
   - **Problem:** Timeline and menu recompositions query `has`/`among` for all videos, causing two preference lookups per URI; on the desktop stand-in each lookup takes a synchronized `Properties` read, on Android each crosses the prefs cache.
   - **Fix:** Keep `@Volatile` cached copies of `enabled`, `used`, `shortSide` and `limitGb`, primed in `settingChanged()`/`limitChanged()` and on process start.
   - **Impact:** low · **Effort:** S

5. **Run proxy transcodes on a small worker pool instead of one MIN_PRIORITY thread**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:112` — the `scope` is a single-thread `newSingleThreadExecutor` at `Thread.MIN_PRIORITY`; every `prepare` job is dispatched to it (`VideoProxies.kt:225`).
   - **Problem:** One long 4K proxy blocks every other queued proxy, and on multi-core desktops the encoder/GL work uses one core while five others idle. The thread priority already keeps it out of the UI's way.
   - **Fix:** Use a bounded pool (for example `min(2, cores-1)` workers) plus a `Semaphore`/ordered deque, keeping the low priority; keep one worker on low-core mobile devices.
   - **Impact:** medium · **Effort:** M

6. **Replace the `yield()` spin that waits for forced proxies with a real queue**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:225-230` — a lazy job loops on `while (uri !in forced && synchronized(queued) { queued.keys.any { it != uri && it in forced } }) yield()`.
   - **Problem:** Each waiting job busy-spins on the single proxy thread, taking the `queued` lock and scanning all queued keys on every turn until the forced URI runs. This burns CPU and adds contention while a user-requested proxy waits behind automatic work.
   - **Fix:** Model the wait as a suspendable signal (a `Channel<Unit>` or a `Mutex` + `Condition`) notified when `forced` changes or a forced job completes; keep the `forced` set as the priority marker.
   - **Impact:** medium · **Effort:** M

7. **Build proxy key hex with a lookup table instead of `String.format`**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:97-99` — `digest()` does `sha256(...).joinToString("") { b -> "%02x".format(b) }.take(32)`.
   - **Problem:** Every key costs 32 `java.util.Formatter` invocations plus a 64-character string and a `take(32)` copy. Keys are computed by `ready`, `has`, `remove`, `drop`, `trim` and `prepare`, so this runs constantly during proxy maintenance.
   - **Fix:** Format the first 16 digest bytes with a static `char[16]` hex table into a `CharArray`, or `take(16).toHexString()` with a custom extension; drop the post-format truncation.
   - **Impact:** medium · **Effort:** S

8. **Cache `sourceInfo` results per URI and version**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:449-459` — `sourceInfo` opens a `MediaExtractor` and reads the video track each call; callers include `makeable()` (`VideoProxies.kt:179`), `prepare` (`VideoProxies.kt:328`) and `reuseEarlier` (`VideoProxies.kt:418`).
   - **Problem:** `makeable` runs from a Compose `produceState` when the proxy menu opens (`shared/kotlin/app/absentmotion/ui/editor/EditorMenus.kt:418`), and `prepare` runs again right after; each call re-parses the container header. Width, height, HDR, fps and duration are immutable for a given `mediaVersion`.
   - **Fix:** Keep a small LRU keyed by `uri + mediaVersion` holding `SourceInfo`; reuse it in `makeable`, `prepare` and `reuseEarlier`.
   - **Impact:** medium · **Effort:** S

9. **Verify proxies by frame count and endpoints instead of re-demuxing both files**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:362` — after transcoding, `ProxyRules.sameFrames(VideoSources.timestamps(context, uri), VideoSources.timestamps(context, Uri.fromFile(part)...))` compares every timestamp; `sameFrames` is at `VideoProxies.kt:101-102`.
   - **Problem:** The source index is usually cached, but the freshly written `.part` gets a brand-new index key, so the whole proxy is demuxed again just to compare frame times. For a long clip this doubles the read work after an already expensive transcode.
   - **Fix:** Compare `size`, first and last timestamps (and optionally a few sampled indices) with the same ±1 ms tolerance; or take the duration/frame count from the `MediaMuxer`/encoder output format.
   - **Impact:** medium · **Effort:** M

10. **Stop re-stating the file on every `VideoSources.timestamps` lookup**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoSources.kt:25-27` — `index()` computes `mediaVersion(context, uri)` inside the per-URI lock before the LRU lookup.
   - **Problem:** On Android `mediaVersion` calls `openFileDescriptor` + `Os.fstat`; on desktop it constructs a `URI` and `File` and asks length/lastModified. This is paid on every call even for a cached index, from `VideoThumbnails.kt:114`, `DeskFrameReader.kt:19` and `VideoDecoder.kt:119`.
   - **Fix:** Keep the index keyed by URI only and revalidate the version on file-change notifications, on a coarse TTL, or when callers already hold a version; expose `timestamps(context, uri, version)` for hot paths.
   - **Impact:** high · **Effort:** S

11. **Avoid enumerating every packet to build the frame index**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoSources.kt:28-45` — the first access loops `while (extractor.hasSample) { sampleTime; sampleFlags; advance() }` collecting every timestamp and sync point.
   - **Problem:** A 2-hour 60 fps clip performs roughly 432,000 extractor round-trips under the per-URI monitor on an IO thread before the first frame can be shown or thumbnailed. On desktop the same data is first materialized by `MediaEngine.packets` (`pc/src/standins/kotlin/android/media/MediaExtractor.kt:68-80`), so the cost is paid again in Kotlin.
   - **Fix:** Derive frame count/fps from the container (`KEY_DURATION`, `KEY_FRAME_RATE`) and enumerate only sync samples for `syncGapUs`; fill the full timestamp array lazily for the ranges that proxies, export or the decoder actually request.
   - **Impact:** high · **Effort:** L

12. **Deduplicate already-ordered timestamps without sorting**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoSources.kt:43` and `VideoSources.kt:64-69` — `Stamps.sortedDistinct()` sorts the entire sample array and allocates a copy, and the sync array is sorted again.
   - **Problem:** `MediaExtractor` emits samples in non-decreasing time order, so the `O(n log n)` sort (and its full copy) is redundant work on top of the one-time index build.
   - **Fix:** Deduplicate in a single forward pass into the existing array and return it when no duplicates were found; add a debug assertion that input times are monotonic.
   - **Impact:** low · **Effort:** S

13. **Cache the codec list and per-MIME capabilities instead of rebuilding them per decoder**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:32-45` — `decoderNames` constructs `MediaCodecList(REGULAR_CODECS)`, calls `getCapabilitiesForType` for every matching codec, and calls `findDecoderForFormat` (another full scan) on each invocation.
   - **Problem:** Opening any video decoder — layer playback, `FrameReader` for export, `transcode` for proxies — re-enumerates all platform codecs and queries their capabilities. Codec enumeration is one of the slower media framework calls.
   - **Fix:** Cache the `MediaCodecList`, its `codecInfos`, and a `mime → List<MediaCodecInfo>` map (plus the `isSizeSupported` result per size) in a companion object for the process lifetime.
   - **Impact:** high · **Effort:** S

14. **Shorten the decoder open retry loop**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/VideoDecoder.kt:47-77` and constants at `VideoDecoder.kt:79-81` — up to 11 attempts with `Thread.sleep(300)` between them, retrying every candidate codec each round.
   - **Problem:** A genuinely unavailable or rejected format can block the calling coroutine for 3.3 s, and the inner loop re-`configure`s names that already failed with a non-transient error; `codecBusy` (`VideoDecoder.kt:83-84`) is the only reason a retry can help.
   - **Fix:** Try each name once; only retry the names that failed with transient/insufficient-resource errors, with a short bounded backoff (for example 3 × 50 ms), and cache permanently failed names per MIME.
   - **Impact:** medium · **Effort:** S

15. **Open each picture once for bounds, pixels and EXIF**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:115-131` — `decodePicture` opens a stream for bounds (`117`), opens it again for the decode (`125`), and `mirroredByExif` → `exifTag` opens a third stream (`131`, `228-230`).
   - **Problem:** Every decoded picture and every picture thumbnail costs three ContentProvider opens/file descriptors, each a Binder round-trip on Android. A multi-select import or a scene with many images multiplies this.
   - **Fix:** Open one `ParcelFileDescriptor`, decode bounds and pixels with `BitmapFactory.decodeFileDescriptor` (seek back to 0 between passes), read orientation with `ExifInterface(fd)`, then close once.
   - **Impact:** high · **Effort:** M

16. **Avoid a second full-size bitmap when downscaling pictures**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:119-130` — `inSampleSize` is a power of two, then `Bitmap.createScaledBitmap` allocates another bitmap and redraws the sample.
   - **Problem:** A 6000 px photo with a 4096 limit decodes at full size (or 3000 px) and then allocates and draws a second multi-megabyte bitmap. This doubles peak memory and adds a full-image copy on the import/decode path.
   - **Fix:** Use `inDensity`/`inTargetDensity` or `ImageDecoder.setTargetSize` (API 28+) to decode directly at the requested size; fall back to the current two-step path only when exact scaling is unavailable.
   - **Impact:** medium · **Effort:** S

17. **Decode a scene's pictures in parallel instead of one at a time**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:87-99` — `loadPictures` loops URIs sequentially, awaiting `decode(uri)` before starting the next; the caller is `prepareLocked` (`MediaLibrary.kt:64-71`).
   - **Problem:** Ten high-resolution images are decoded serially even though each decode already hops to `Dispatchers.IO`; wall-clock load time grows linearly and the engine receives pictures late. `Dispatchers.IO` has spare parallelism.
   - **Fix:** Decode with `async` under a `Semaphore(2..3)` inside `coroutineScope`, then install results (and update `loaded`) in URI order on the calling context.
   - **Impact:** medium · **Effort:** M

18. **Stop fstat-ing every image on every scene update**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:64-68` — the `key` lambda passed to `loadPictures` calls `withContext(Dispatchers.IO) { fileVersion(resolver, Uri.parse(uri)) }` for each image; `MediaLibrary.update` is called on every scene change (`android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:471`).
   - **Problem:** Each edit re-opens and fstats every picture in the scene, sequentially, just to discover that nothing changed. `fileVersion` is `openFileDescriptor` + `Os.fstat` (`MediaLibrary.kt:218-222`).
   - **Fix:** Cache the version together with the decoded picture and revalidate only on `MediaLibrarySource.revision` changes, app resume, or an explicit refresh; or use the MediaStore `date_modified` value already available in `DeviceMedia`.
   - **Impact:** medium · **Effort:** M

19. **Walk the scene XML once per media update**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:39-41` (`imageUris`), `49` (`modelUris` twice via `kept.flatMapTo`), `64` and `72` (again in `prepareLocked`), and `74` — each call recursively walks all nodes (`shared/kotlin/app/absentmotion/model/Media.kt:66-82`).
   - **Problem:** A single `update()` recomputes the image and model URI sets three to five times, allocating `buildSet`/`HashSet` temporaries and visiting every layer each time. This runs on every edit, so large scenes pay it continuously.
   - **Fix:** Compute `images`, `models` and the scene's kept set once at the start of `update`, then pass them into `prepareLocked`; use the same sets for removals and publishing.
   - **Impact:** medium · **Effort:** S

20. **List a model folder once, not once per texture**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:143-153` — for `file:` models, the companion opener at `149-152` calls `folder.list()` and `canonicalFile` for every texture name requested by `parseModel`.
   - **Problem:** A model with ten companion textures performs ten full directory listings plus ten symlink-resolving `canonicalFile` calls on the IO thread, although the folder contents cannot change during the parse.
   - **Fix:** List the folder once, build a lowercase name→`File` map, canonicalize the folder once, and answer all companion lookups from that map.
   - **Impact:** medium · **Effort:** S

21. **Query the device library once and keep it sorted in SQL**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:240-262` — separate Images and Videos queries, both fully materialized, then filtered, version-mapped and re-sorted in Kotlin; the comparator parses `lastPathSegment` as a number on every comparison (`261`).
   - **Problem:** Two full cursor walks and two sorts over every media row, plus a string-to-long parse inside `O(n log n)` comparisons. On a phone with tens of thousands of photos this is noticeable every time the import sheet refreshes.
   - **Fix:** Query `MediaStore.Files` once with `media_type IN (image, video)` and `ORDER BY date_added DESC, _id DESC`, or merge the two already sorted cursors; store a numeric id in `DeviceMedia` instead of parsing the URI in the comparator.
   - **Impact:** medium · **Effort:** M

22. **Size the thumbnail cache and requests for the grid, not for a fixed 272 px**
   - **Evidence:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:264-266` (12 MB phone / 96 MB desktop LRU) and `MediaLibrary.kt:293-300` (`resolver.loadThumbnail(uri, Size(272, 272))`).
   - **Problem:** A 272² ARGB thumbnail is ~296 KB, so the phone cache holds only ~40 images while the import grid can show hundreds; scrolling evicts and re-decodes through `loadThumbnail`/`fallbackThumbnail`. Every grid cell pays for preview-sized pixels.
   - **Fix:** Request a size derived from the cell (for example 128 px for the grid, 272 px for a detail preview) with the size in the cache key, or add a small disk cache keyed by URI+version.
   - **Impact:** medium · **Effort:** M

23. **Replace the single global thumbnail mutex with per-source locking**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:39-41` (`retrieving = Mutex()`) used at `VideoThumbnails.kt:82` and `VideoThumbnails.kt:108,112`.
   - **Problem:** One strip request holds the global mutex while opening a grabber and decoding every tile, so every other strip on screen and every `videoFrameSample` (used by the media looks panel) waits behind it. A slow remote or 4K clip stalls all timeline thumbnails.
   - **Fix:** Use a mutex per URI (or a striped array keyed by URI hash) and cap concurrent decode work with a semaphore, so independent layers progress in parallel.
   - **Impact:** medium · **Effort:** S

24. **Reuse frame grabbers across strip requests**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:111-129` — `thumbnailsAt` calls `openGrabber` per invocation and releases it in `finally` (`129`); on desktop `tileAt` builds a new `Stills` (native `Frames` open + index) for each grabber (`pc/src/standins/kotlin/android/media/MediaMetadataRetriever.kt:39-43`).
   - **Problem:** Zooming or scrolling changes `tiles`, reruns the `produceState` (`VideoThumbnails.kt:75-83`) and reopens the decoder for the same video. Each reopen re-probes and re-indexes the file, dominating thumbnail latency.
   - **Fix:** Keep an LRU of open `FrameGrabber`s keyed by source+size with a short idle timeout, closing them on eviction/project close; clear it in `dropVideoThumbnails`.
   - **Impact:** high · **Effort:** M

25. **Stop fstat-ing every video for thumbnail cache validation**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:47-53` (`recheckVideoThumbnails` fstats every known URI) and `VideoThumbnails.kt:78,107` (`thumbnailVersion` → `mediaVersion` inside each `produceState`).
   - **Problem:** Every visible strip, plus every resume, re-reads file versions through `openFileDescriptor`/`File` metadata. The version is only needed to detect external edits and is already computed by `VideoProxies.ready()` for the same URI.
   - **Fix:** Keep a `uri → version` map updated from project/media revisions (and a slow TTL for external changes), and pass the already-known version into `ready()`/`thumbnailsAt` instead of re-stating.
   - **Impact:** medium · **Effort:** S

26. **Key thumbnail cache entries by resolved frame time**
   - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/VideoThumbnails.kt:124-126` — `val time = pts.ptsAt(timeUs)` selects the frame but `val key = FrameKey(uri, version, timeUs)` stores it under the requested time.
   - **Problem:** Adjacent tile requests that snap to the same frame (common at high zoom-out and for VFR sources) produce different keys, so the same decoded bitmap is produced and retained multiple times while the 256-entry cache fills with duplicates.
   - **Fix:** Build `FrameKey` from `time` (the resolved PTS) plus URI/version, and use the same key for lookup and store.
   - **Impact:** medium · **Effort:** S

27. **Stop rescanning and probing the whole desk library for every MediaStore query**
   - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskGallery.kt:19` (`scan` → `DeskLibrary.files`), `DeskGallery.kt:48-52` (full scan/sort and `files.parallelStream().forEach { duration(it) }` → ffprobe every video), and `DeskGallery.kt:33-40` (rewrites `device-media.json`).
   - **Problem:** `deviceMedia` issues separate image and video queries, so each refresh walks every linked folder twice and probes every video in parallel before returning a cursor. With thousands of files the import sheet waits on ffprobe processes and a full preferences write; the probe also runs on the common ForkJoinPool.
   - **Fix:** Cache the directory scan, probe durations lazily (visible page only, with a small worker pool), persist them incrementally keyed by path+size+mtime, and let the cursor return before durations are filled.
   - **Impact:** high · **Effort:** M

28. **Cache the linked-folder file index**
   - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskLibrary.kt:102-115` — `files()` re-reads recent/hidden/folders, then `walkTopDown().maxDepth(8)` with `isFile`, `extension.lowercase()`, `it !in hidden` and `length() > 0` per entry.
   - **Problem:** Every library refresh performs a fresh recursive walk and per-entry metadata calls, and `DeskGallery.query` calls it for each media type. Large photo/video folders become a repeated disk-scan cost each time the import sheet opens.
   - **Fix:** Maintain a cached index per root (files by extension) invalidated by a `WatchService` or the existing library revision, and update it incrementally instead of walking on every query.
   - **Impact:** high · **Effort:** M

29. **Keep one frame-decoder session per `DeskFrameReader`**
   - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/media/DeskFrameReader.kt:63-85` — the fallback path opens `MediaEngine.current.yuv(file, seconds, 1, false)` per requested PTS and allocates a new I420 buffer (`69`); the batched path requires a monotone run of ≤96 indices (`35`).
   - **Problem:** Sparse or out-of-order requests (export ranges, edited in-points, reverse) create a new native decoder session, seek and full-frame allocation for every frame, which is dramatically slower than sequential decode.
   - **Fix:** Hold one persistent `Frames` session in the reader, map PTS values to frame indices via `timestamps`, and read them in sorted order with seeks only when the jump exceeds a threshold; reuse the I420 buffer.
   - **Impact:** high · **Effort:** M

30. **Deduplicate imports with a fingerprint instead of full byte comparisons**
   - **Evidence:** `shared/kotlin/app/absentmotion/library/MediaKeeper.kt:30-37` and `61-66` — `keep()` checks `scene.media` with `same()` and `earlierCopy()` calls `same()` for every same-size file; `same`/`equal` (`MediaKeeper.kt:110-123`) open both streams and compare every byte.
   - **Problem:** Importing several large clips can read gigabytes multiple times just to discover they are different, while the user waits; the scan is also done before free-space checks.
   - **Fix:** Compute a cheap fingerprint once during the copy (size + first/last 64 KB hash, or a full SHA-256 streamed while copying) and compare that; store it in a sidecar or the media declaration for future imports.
   - **Impact:** high · **Effort:** M

31. **Reuse frame buffers in `FfampVideoSource.frameExact`**
   - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/media/FfampEngine.kt:356-358` (LRU of six `VideoFrame`s) and `FfampEngine.kt:384-388` (`val data = ByteArray(frames.bytes)` on every cache miss).
   - **Problem:** Exact-time access allocates a full RGBA frame per distinct timestamp (8 MB at 1080p), and the six-entry cache misses constantly during sequential playback/export, causing GC pressure and copy bandwidth.
   - **Fix:** Cache decoded frames by frame index in a small ring/pool of reusable byte arrays, and return a view over the pooled buffer only for the duration of the call.
   - **Impact:** medium · **Effort:** M

32. **Return the cached desk frame instead of copying it on every hit**
   - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskMedia.kt:49-61` — cache hits return `copy(it)` (`52`), misses return `copy(made)` (`60`); `copy()` allocates a new `BufferedImage` and copies the raster (`DeskMedia.kt:70`).
   - **Problem:** Every thumbnail cell and every preview frame duplicates the entire image (up to 4 MB at 1024²) although callers only draw it. At grid-scroll rates this is pure allocation and GC work.
   - **Fix:** Return the cached image directly (it is never mutated by callers) or cache separate immutable thumbnails per requested size; copy only in the rare caller that needs to mutate.
   - **Impact:** medium · **Effort:** S

33. **Bulk-copy decoded pixels in `Stills.at` instead of `setRGB` per pixel**
   - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/media/FfampEngine.kt:310-318` — `BufferedImage(... TYPE_INT_RGB).apply { setRGB(0, 0, width, height, pixels, 0, width) }`.
   - **Problem:** `setRGB` converts every pixel through the `ColorModel`; a 288² still does ~83k conversions per frame, and thumbnails request many stills.
   - **Fix:** Build the `BufferedImage` around a `DataBufferInt` backed by the decoded ints (mask/normalize alpha) or use `setDataElements`, avoiding per-pixel color conversion.
   - **Impact:** medium · **Effort:** S

34. **Cache `Stills` decoders per file and size**
   - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/media/FfampEngine.kt:405` — `still()` does `Stills(file, maxSide).use { it.at(timeMs) }`, and `Stills` opens a native `Frames` session plus buffers in its initializer (`FfampEngine.kt:289-308`).
   - **Problem:** Every still re-probes the file, opens the native decoder, indexes it and allocates full-frame buffers. High-resolution callers bypass `DeskMedia.frame`'s cache because `maxSide > 1024` (`DeskMedia.kt:50`), so each requested still pays decoder startup again.
   - **Fix:** Keep an LRU of `Stills` keyed by file+size (closing on eviction), or route high-resolution stills through a bounded still cache; reuse the decoder for successive times.
   - **Impact:** medium · **Effort:** M

35. **Return the decoded image from the desktop `loadThumbnail` without repacking it**
   - **Evidence:** `pc/src/standins/kotlin/android/content/Context.kt:122-130` — the image path does `decodeThumb` (already returns a scaled `BufferedImage`), then `createScaledBitmap`, then wraps the result in a new `TYPE_INT_ARGB` `BufferedImage` and draws it (`129`) before constructing `Bitmap`.
   - **Problem:** Each image thumbnail allocates and redraws two extra full-size images; the video path additionally pays the `DeskMedia.frame` copy. This is pure copy/GC work on the import grid's critical path.
   - **Fix:** Return `android.graphics.Bitmap(img)` directly (the stand-in `Bitmap` is a `BufferedImage` wrapper) and let `decodeThumb`/`createScaledBitmap` produce the final size; remove the ARGB repack.
   - **Impact:** medium · **Effort:** S
