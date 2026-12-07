# Storage, SAF/Document Access, Temp Files and Caches

Read-only audit of the file-storage paths in AbsentMotion. Findings are based on source inspection only; no builds or tests were run. Effort key: **S** = up to one day, **M** = one to three days.

---

### 1. Library refresh re-walks every project's media directory

**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:90`

**Problem:** `info()` always computes `sizeBytes` with `mediaDir(id).walkTopDown().filter { it.isFile }.sumOf { it.length() }`, even when the cached `ProjectInfo` matched by mtime/size. `list()` calls `info()` for every project on every refresh (`HomeScreen.kt:240`, the share dialog, and `DeskHome`).

**Fix:** Persist the per-project media byte total in `projects.index` and update it incrementally when `MediaKeeper` adds or removes files; return the cached value on the fast path, or compute it once in the background and keep it in `listed`.

**Impact:** Library refresh drops from O(total media files) `stat` calls to O(project count). A library with 100 projects and thousands of clips currently stalls on cold list/scroll.

**Effort:** M

---

### 2. Deleting projects scans and parses the whole library three times

**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:241-283`

**Problem:** `delete()` reads and parses every version of every deleted project (241-242), then reads and parses every other project and template scene (252-254), then reads every version and recovery file again (278-283) to build the `used` URI set.

**Fix:** Build one owned/used URI set in a single pass over project, template, version, and recovery files; reuse it for both deletion and `dropProxies`. Persist a kept-URI summary per file so unchanged files are not re-parsed.

**Impact:** Deleting one project can read and parse tens or hundreds of MB of XML before returning; deletion latency scales with total library size, not with the deleted project.

**Effort:** M

---

### 3. `mentions()` reads every scene file for one substring check

**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:300-301`

**Problem:** The method enumerates all project XML files plus all template `scene.xml` files and calls `readText().contains(part)` on each. It is used by `LinkedMediaTrees.unlinkFor()` (`LinkedMediaTrees.kt:202`) when a SAF folder is unlinked.

**Fix:** Maintain a small persistent index of external tree/document URIs referenced by each project, updated on save/import; or scan incrementally by mtime and use a streaming search so each file is read once.

**Impact:** Unlinking one folder reads the entire library. On 200 media-heavy projects this blocks the background thread for seconds and competes with the editor's disk queue.

**Effort:** M

---

### 4. `linkedBy()` lists all projects and reads every one after a full library list

**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:145-147`

**Problem:** `linkedBy()` calls `list()` — which itself triggers finding 1's media walk — and then calls `text(id)` for every project to search for a single `link="…"` string.

**Fix:** Resolve candidates from the id/UUID mapping (`linkOf`) first, and read only those files; ideally keep a persisted link→project index built during save.

**Impact:** Opening the "used by" / delete dialog for an element performs two full library I/O passes before showing anything.

**Effort:** S

---

### 5. Duplicating a project copies every media byte

**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:190-196`

**Problem:** `duplicate()` calls `from.copyRecursively(mediaDir(copy))` (195). Imported media files are immutable after `MediaKeeper` publishes them, so the copy duplicates data that could be shared.

**Fix:** For regular files on the same filesystem, create hard links (`java.nio.file.Files.createLink`) or reflinks; fall back to `copyRecursively` on failure. Copy the scene XML, thumbnail, and sidecars normally.

**Impact:** Duplicating a 2 GB project currently writes 2 GB and takes seconds; link/reflink duplication is near-instant and saves device storage.

**Effort:** M

---

### 6. Every autosave fsyncs the project file

**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:373-380` (called from `:151`)

**Problem:** `save(id, scene)` calls `writeAtomically` with the default `sync = true`, so `out.fd.sync()` runs for every debounced 400 ms autosave. `ProjectVersions.snapshotFile` also uses the syncing path (`ProjectVersions.kt:40`).

**Fix:** Use `sync = false` for routine autosaves and drafts; fsync on explicit save, editor exit, or when the last durable save is older than a few seconds. Keep `sync = true` for version snapshots only if their durability is required.

**Impact:** Each commit pays a 5–50 ms fsync plus write amplification on flash storage, adding latency to the single `am-disk` thread and to `flush()` on exit.

**Effort:** S

---

### 7. Version snapshot lists the version directory twice and probes names

**File:** `shared/kotlin/app/absentmotion/library/ProjectVersions.kt:44-53,64-67`

**Problem:** `snapshot()` calls `list(id)` (44), probes `File(dir(id), "$name.xml").exists()` in a loop (49), writes, then `prune(id)` calls `list(id)` again (65).

**Fix:** Keep the newest timestamp and a next-name counter per project in memory; allocate monotonically; pass the already-listed versions to `prune`. Invalidate the cache when the directory is modified externally.

**Impact:** Two directory listings plus N existence checks per snapshot. With 20 versions per project this is repeated metadata I/O on every snapshot (up to every two minutes per active project).

**Effort:** S

---

### 8. Scene digest scans XML byte-by-byte

**File:** `shared/kotlin/app/absentmotion/library/ProjectVersions.kt:107-127`

**Problem:** `File.sceneDigest()` reads with `source.read()` one byte at a time and runs a manual state machine to strip the `modifiedTime` attribute. It is used by `sameSceneFiles()` for recovery checks and file-based version snapshots.

**Fix:** Read 64 KiB chunks, search for the ` modifiedTime="` token with a token-length overlap, hash whole chunks, and only special-case the chunk containing the attribute. Alternatively store a digest sidecar when the scene is written.

**Impact:** A 20 MB project costs roughly 20 million virtual calls and per-byte branches; snapshot comparison becomes CPU-bound rather than I/O-bound.

**Effort:** M

---

### 9. Single-file import opens the SAF document twice

**File:** `shared/kotlin/app/absentmotion/library/Importer.kt:118-126`

**Problem:** `import()` opens `stream()` to read the first 4 KiB for type detection (118), then opens it again to read the full XML (126). Each `open()` re-resolves the document through the provider.

**Fix:** Use one `BufferedInputStream`/`PushbackInputStream`: read the head, unread it if needed, and continue with the same stream for `readText()`.

**Impact:** Halves provider round-trips and re-reads for every project XML imported from SAF, which matters for cloud-backed document providers.

**Effort:** S

---

### 10. Package import inflates the ZIP three times

**File:** `shared/kotlin/app/absentmotion/library/Importer.kt:155-183,235-240`

**Problem:** `fromPackage()` calls `eachEntry` once for manifest discovery (155), once for scene discovery (183), and once for media/font copying (235). Each call constructs a new `ZipInputStream(open().buffered())` (`:446`), reopening the SAF document and re-inflating every entry.

**Fix:** Use a single pass that stages metadata and copies media as entries are encountered; at minimum, keep the document open and limit the second pass to media entries only. Cache the manifest and scene texts in memory between passes.

**Impact:** 3× decompression and 3× SAF reads for every bundle, preset, or project ZIP. A 200 MB package moves about 600 MB through the provider and inflater.

**Effort:** M

---

### 11. Font import linearly reads every installed font

**File:** `shared/kotlin/app/absentmotion/library/Importer.kt:409`

**Problem:** `installFont()` lists the import directory and, for every file with a matching size, calls `it.readBytes().contentEquals(checked)`. Comparing a new font therefore reads all previously imported fonts of similar size.

**Fix:** Maintain a size→SHA-256 index of imported fonts, built once and updated on add/delete; compare hashes. At minimum, compare filename and size before reading bytes.

**Impact:** Importing one font can read hundreds of MB from a large font library, and the same scan runs for every font in a package.

**Effort:** S

---

### 12. `MediaKeeper.keep()` deduplicates by full content compare twice

**File:** `shared/kotlin/app/absentmotion/library/MediaKeeper.kt:32-36,61-66`

**Problem:** It first scans `scene.media` for a same-size/name entry and calls `same()` (32-33), then `earlierCopy()` lists the project directory and calls `same()` again for candidates (36, 61-66). `same()` opens two streams and compares the files byte-for-byte.

**Fix:** Build a per-project media index keyed by size + filename, with a stored SHA-256 (or a quick 64 KiB prefix hash) calculated once at import; reuse it for both checks and only copy when no hash matches.

**Impact:** Importing a 500 MB clip performs multiple full reads before the actual copy, and the cost grows with the number of same-size candidates.

**Effort:** M

---

### 13. `MediaKeeper.collect()` is O(N²) in directory listings

**File:** `shared/kotlin/app/absentmotion/library/MediaKeeper.kt:94-97` (with `:36,64`)

**Problem:** For each URI in the scene, `keep()` calls `earlierCopy()`, which calls `dir.listFiles()` over a directory that grows after each copy. Adding the Nth file scans all N−1 previously added files.

**Fix:** Build the name/size index once before the loop, update it when a file is published, and pass it into `keep()` so no repeated `listFiles()` occurs.

**Impact:** Adding 100 media files scans 1+2+…+100 directory entries and stats them repeatedly; import time grows quadratically with clip count.

**Effort:** M

---

### 14. Relinking probes every media URI multiple times

**File:** `shared/kotlin/app/absentmotion/library/MediaRelink.kt:37-42` (with `:14,25,41`)

**Problem:** `relink()` iterates all media; `opens()` opens an `AssetFileDescriptor` per URI (14), `find()` runs a MediaStore query per missing URI (25), and `exifTag()` opens another stream per image (41). The importer then checks existence again (`Importer.kt:339`).

**Fix:** Reuse the declaration's size/type, batch one MediaStore query for all missing names, open each descriptor once, and return a cache of resolved URIs from `relink()` to the importer instead of re-probing.

**Impact:** A project with 100 media performs 200–400 binder operations and potentially 100 MediaStore queries before import completes.

**Effort:** M

---

### 15. Image declaration opens the document twice and queries separately

**File:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:316-329`

**Problem:** `imageDeclaration()` opens an input stream for bounds (318), queries `DISPLAY_NAME`/`SIZE` (322), then opens another stream for EXIF (325), plus `getType()` when MIME is absent. The bounds and EXIF reads could share one descriptor.

**Fix:** Open one `ParcelFileDescriptor` and decode bounds plus EXIF from it; combine display name, size, and MIME into one cursor; cache the resulting declaration by URI + mtime.

**Impact:** 2–4 provider calls per picked image; picking 50 photos makes 100+ binder round-trips before any import starts.

**Effort:** S

---

### 16. Video declaration opens the video up to four times

**File:** `shared/kotlin/app/absentmotion/media/VideoMetadata.kt:18-41`

**Problem:** `videoDeclaration()` opens a demuxer (19), queries display name/size (25), opens a `MediaMetadataRetriever` (28), and when FPS is missing opens `VideoSources.timestamps` (36), which scans every sample; it may also call `getType()` (38).

**Fix:** Read rotation and duration from the demuxer format where available, use one retriever, and leave FPS unknown until the timeline actually needs it; reuse the demuxer for timestamp indexing.

**Impact:** Importing a long video can scan the full sample table and perform several SAF opens just to fill the media declaration.

**Effort:** M

---

### 17. `MediaAccess.allows()` canonicalizes paths on every call

**File:** `shared/kotlin/app/absentmotion/library/MediaAccess.kt:51-67`

**Problem:** `inMediaFolder()` canonicalizes `filesDir` and the URI path on each call (51-62), and `own.any { inside() }` canonicalizes each root again. `Exporter` calls `allows()` repeatedly per media (`Exporter.kt:465,471,474,498,515`).

**Fix:** Canonicalize `filesDir` and own roots once in the constructor as `Path` values; for `file:` URIs use `Path.normalize()`/`absolutePath` without `canonicalFile` when possible; memoize decisions per URI for the duration of an export.

**Impact:** Each media item in a package export costs several filesystem canonicalizations and string allocations; 200 media means thousands of path operations before copying begins.

**Effort:** S

---

### 18. Package export serializes the project XML twice

**File:** `shared/kotlin/app/absentmotion/export/Exporter.kt:488-493`

**Problem:** `writeProjectPackage()` first counts bytes by serializing the whole scene into `XmlByteCount` (`:488`), then serializes it again into the zip (`:493`). The `unchanged && original != null` shortcut only applies when no media URI was remapped.

**Fix:** Serialize once to a `ByteArray` (or temp file when above a threshold), use its size for the limit check, and write those bytes to the zip. If the XML is too large to buffer, count while writing and validate before finalizing.

**Impact:** Doubles XML serialization CPU and peak memory for every export with remapped media; large projects pay the full serialization cost twice.

**Effort:** S

---

### 19. Backup walks the entire tree twice

**File:** `shared/kotlin/app/absentmotion/ui/home/BackupUi.kt:202-206` (also `:116-122`, `:237-240`)

**Problem:** `backUp()`/`uploadWebDav()` compute `needed` with `Backup.files(...).sumOf { length() }`, then `Backup.write()` calls `files()` again (`Backup.kt:48-49`) to enumerate the same files.

**Fix:** Build the file list once, sum its sizes, and pass it into `writeFiles`; reuse the same list for the progress total.

**Impact:** Every backup doubles directory traversal and stat calls. On 10k media files this adds a noticeable delay before the first byte is written.

**Effort:** S

---

### 20. Backup pre-reads small files and re-reads large files for CRC

**File:** `shared/kotlin/app/absentmotion/library/Backup.kt:59-64,355-366`

**Problem:** `writeFiles()` loads every non-XML file ≤4 MiB into memory (`readBytes()`, 62), then `storedEntry()` scans it to compute CRC/size (355-366). Files >4 MiB are read from disk once for CRC and again when the zip body is written.

**Fix:** Use deflated entries for files that do not need stored alignment; for stored entries, either write through a temporary file and compute CRC there, or stream through a CRC-updating wrapper with a data descriptor. Avoid the 4 MiB `readBytes()` allocation.

**Impact:** 2× disk reads for every large media file in a backup and up to 4 MiB of temporary allocation per small file, increasing GC pressure and backup time.

**Effort:** S

---

### 21. Daily storage sweep parses every XML file

**File:** `shared/kotlin/app/absentmotion/library/StorageSweep.kt:38-51`

**Problem:** `sweepStorage()` reads and parses every project, version, recovery file, template scene, and preset to learn which URIs are referenced (44-45), then scans candidates (52-55).

**Fix:** Persist the used-URI set or a per-file mtime→URIs map and re-parse only files whose mtime changed; update the index on save/delete. The sweep can then work from the index plus a directory listing.

**Impact:** The daily background job does O(total project text) reads and parses; a large library can keep storage busy for seconds and delay startup cleanup.

**Effort:** M

---

### 22. Stale-temp sweep walks the media tree on every launch

**File:** `shared/kotlin/app/absentmotion/library/Recovery.kt:87-91` (called from `MainActivity.kt:271`)

**Problem:** `sweepStaleTemps()` walks `media`, `templates`, `projects`, `recovery`, `presets`, and `fonts/imported` up to depth 4 on every app start. Unlike `sweepStorageDaily`, it has no timestamp gate.

**Fix:** Gate it with a daily stamp (for example a separate `noBackupFilesDir/storage-temp-sweep` file), or restrict the walk to temporary-file directories and skip the media tree unless a `.part`/`.tmp` was seen in the directory listing.

**Impact:** Every cold start stats the entire media library, competing with project loading and thumbnail decoding for disk bandwidth.

**Effort:** S

---

### 23. Temp files outside the allowlist are never reclaimed

**File:** `shared/kotlin/app/absentmotion/library/Recovery.kt:63-75,88-93` (with `engine/SceneFile.kt:39`)

**Problem:** `appTemp()` recognizes only known media extensions plus `keep-`/`copy-`/`restore-` prefixes; the cache sweep deletes only `ai-*` and `probe-*` (93). Files such as `scene-*.xml` (`SceneFile.kt:39`), `screenshot-*.png`, `size-sample-*`, `export*.mp4/.wav`, and `reverse-*.yuv/.pcm` survive process and device crashes indefinitely.

**Fix:** Put all transient files in a common `cache/tmp/` directory or prefix them consistently, and sweep that directory by age at startup. Add the missing prefixes to the allowlist as a stopgap.

**Impact:** Failed exports and AI jobs can leave hundreds of MB in the cache until Android clears it; the sweep reports success while these files remain.

**Effort:** S

---

### 24. Export start opens every media twice for availability and versioning

**File:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:630-644`

**Problem:** The export flow first opens an `AssetFileDescriptor` for every media URI to detect missing files (630-631), then computes `mediaVersions` with `fileVersion()` (FD open) for every URI (643), then builds the staged key by serializing the scene (644 → `StagedExport.kt:22-29`).

**Fix:** Use one pass recording availability and version per URI, feed both checks from that map, and compute the staged hash from the scene revision plus cached media versions instead of re-serializing.

**Impact:** 2N binder calls before a single frame is exported; 100 media means 200 descriptor opens, which is visible on SAF-backed projects.

**Effort:** M

---

### 25. `VideoProxies.has()` opens a file descriptor per URI

**File:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:154-181` (with `MediaLibrary.kt:218-222`)

**Problem:** `has()` calls `mediaVersion()` (176-177), which on Android calls `fileVersion()` → `ContentResolver.openFileDescriptor()`. `among()` and `trim()`'s `kept()` do the same for every URI (154-157, 181).

**Fix:** Cache `uri → version` in memory for the editor session, invalidate on the media revision, and pass the version already computed by `VideoSources.timestamps()`/thumbnail code instead of opening the document again.

**Impact:** Timeline proxy badges and proxy trimming perform N binder/FD operations; for 50 clips this is 50+ open/close cycles per refresh.

**Effort:** S

---

### 26. Proxy trim lists the cache twice, sorts it, and deletes active parts

**File:** `shared/kotlin/app/absentmotion/media/VideoProxies.kt:385-401` (called at `:342,376`)

**Problem:** `trim()` deletes every `.part` file (387), then lists and sorts all `.mp4` files (388), and `kept()` re-opens media versions (389). It runs on every `prepare()` and after every completed proxy. `.part` deletion can hit a part created by a concurrent `limitChanged()`/`clear()` job.

**Fix:** Track total bytes and proxy keys incrementally; enumerate the directory once; never delete `.part` files owned by jobs in `queued`; require an explicit stale age (for example 24 h) before removing orphan parts.

**Impact:** Proxy creation spends time re-listing hundreds of cache entries per run and may discard an in-progress transcode, forcing a retry and a second full encode.

**Effort:** S

---

### 27. Disk preview store only appends; evicted/overwritten frames stay on disk

**File:** `shared/kotlin/app/absentmotion/editor/PreviewCache.kt:124-137,182-190`

**Problem:** `FrameStore.put()` writes at `end` and increments it (126-132); `removeWhere()` and `evictFarther()` remove records but never reclaim bytes. Re-rendering or evicting frames grows the backing file beyond `budget` until `close()` deletes it.

**Fix:** Reclaim free slots (free list) or compact when garbage exceeds 25%; optionally preallocate fixed-size slots per frame and truncate the file on close before deleting.

**Impact:** Long editing sessions can write many GB into `preview-cache-*.bin` even though the budget is much smaller, filling the cache and triggering OS cleanup or export failures.

**Effort:** M

---

### 28. Waveform cache validation opens a descriptor and prunes on every write

**File:** `shared/kotlin/app/absentmotion/audio/Waveform.kt:57-83`

**Problem:** `load()` computes `version` with `fileVersion()` (59) even on a cache hit; after writing it calls `pruneCache()` (74), which lists the directory and sorts all files (79-82). The filename uses `uri.hashCode()` + length, so collisions cause extra decode work.

**Fix:** Store the URI/version/mtime in the cache header and validate with a stat; prune once per day or when the directory exceeds a size threshold; use a longer hash of the full URI.

**Impact:** Every audio clip load performs a SAF FD open; every cache write does an O(N log N) sort of the waveform directory; collisions reduce hit rate and force re-decoding.

**Effort:** S

---

### 29. Community download/thumbnail caches are unbounded

**File:** `shared/kotlin/app/absentmotion/library/Community.kt:435-507,581-592`

**Problem:** `fetchPicture()`, `presetPicture()`, and `renderedEffectPictures()` write into `cache/community/thumbs`, and `download()` writes into `cache/community/files`/`release-files` with no size budget or eviction. `keepCached()` can leave a `.part` file behind on failure.

**Fix:** Add an LRU size cap (reuse the proxy trim pattern), delete files no longer referenced by the index, and clean orphan `.part` files at startup.

**Impact:** Installing and previewing community content grows the cache indefinitely; low-storage devices lose cache to the OS or run out of space for exports.

**Effort:** M

---

### 30. Cached community packages are fully re-hashed on every open

**File:** `shared/kotlin/app/absentmotion/library/Community.kt:509-515`

**Problem:** When the target file exists, `fetch()` returns it only after `sha256Of(target) == item.sha256` (511), hashing the entire package on every preview/import. Verification after download is necessary; verification on every reuse is not.

**Fix:** After the first successful verification, write a sidecar (`target.verified` with size + mtime + hash) and trust it while size and mtime match; re-verify only on mismatch.

**Impact:** Opening a 20 MB bundle repeatedly hashes 20 MB per open; large effects and presets pay seconds of CPU/IO each time.

**Effort:** S

---

### 31. SAF tree listing re-walks every folder on every media query

**File:** `android/src/main/kotlin/app/absentmotion/platform/LinkedMediaTrees.kt:208-258`

**Problem:** `listVisual()` and `listSounds()` run `LinkedTreeStore.walk` — a BFS over up to 4000 files and depth 4 — issuing a `ContentResolver.query` per directory (`:216,243,309-335`). `MediaLibrary.deviceMedia()` calls `linkedMedia` on every list (`MediaLibrary.kt:255`). No scan result is cached.

**Fix:** Cache scanned entries per tree URI with a revision/TTL, refresh incrementally through a `ContentObserver` or explicit user refresh, and reuse the same cached scan for visual and sound tabs.

**Impact:** Opening the media picker on a linked cloud/SAF folder performs dozens to hundreds of provider queries every time, even when nothing changed.

**Effort:** M

---

### 32. SAF item durations open a retriever per file on first listing

**File:** `android/src/main/kotlin/app/absentmotion/platform/LinkedMediaTrees.kt:354-409`

**Problem:** `videoDuration()`/`audioMeta()` call `MediaMetadataRetriever.setDataSource` for each video/audio file (364-390), and `saveMeta()` rewrites the whole metadata file (354-361). A first listing of 500 videos opens 500 retrievers before showing the grid.

**Fix:** Load duration lazily for visible items, batch-prefetch in the background, and persist metadata incrementally (append-only or per-entry files) instead of rewriting the whole map.

**Impact:** First open of a linked folder blocks on hundreds of codec/metadata opens; later lists still pay a full metadata-file rewrite.

**Effort:** M

---

### 33. Templates and presets re-parse every scene on each list

**File:** `shared/kotlin/app/absentmotion/library/TemplateStore.kt:28-32` and `shared/kotlin/app/absentmotion/library/PresetStore.kt:123-126`

**Problem:** `TemplateStore.list()` reads and `Scene.parse`s every `scene.xml`; `PresetStore.list()` loads and parses every preset. `TemplatesTab.kt:95-96` calls both on every `version`/`rev` change.

**Fix:** Store id/title/type/mtime in a small index (similar to `projects.index`) and refresh only changed files; use `savedTime` without a full parse for sorting.

**Impact:** Opening the Templates/Presets tab parses every saved item; 100 templates of 100 KB each means about 10 MB of XML parsing per tab switch.

**Effort:** M

---

### 34. HTTP cache writes and invalidation are non-atomic and never pruned

**File:** `shared/kotlin/app/absentmotion/ui/home/HttpCache.kt:12-26`

**Problem:** `HttpCache` writes `body` directly and `etag` separately (25); on a 304 it reads `body` without confirming that the body/etag pair is complete (18). `cache/http/*.body` and `.etag` files are never evicted.

**Fix:** Write body and etag to temp files and rename them as a pair (or store one metadata file plus body), validate body length/etag before use, and prune old entries by size/age.

**Impact:** A crash between writes leaves a stale or truncated body that is served on 304 or forces repeated downloads; the cache grows with every unique URL.

**Effort:** S

---

### 35. MediaStore library enumerates every image/video on each query

**File:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:240-262`

**Problem:** `deviceMedia()` runs two unpaged MediaStore queries and appends every row (247-252), then `refreshThumbnailVersions()` builds a map of all URIs and sorts the full list (259-261). It is called whenever the media tab refreshes.

**Fix:** Page the cursor (LIMIT/OFFSET or `ContentResolver` paging), load thumbnails only for visible rows, and cache the media index keyed by a MediaStore generation/`date_modified` marker.

**Impact:** On a 20k-photo device each media-tab open allocates 20k `DeviceMedia` objects and reads every row before the first thumbnail appears.

**Effort:** M
