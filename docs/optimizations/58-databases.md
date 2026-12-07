# 58 — Local databases, indexes, JSON stores and preference reads

Read-only performance audit of AbsentMotion persistence paths. All 35 findings below were verified in source; line numbers are from the current tree.

---

### 1. `apply()` is a synchronous full-file commit on the desktop backend

- **File:** `pc/src/standins/kotlin/android/content/Context.kt:181`
- **Problem:** `SharedPreferences.Editor.apply()` immediately calls `commit()`. Every preference changed from a composable or key handler rewrites the properties file on the caller thread, unlike Android's asynchronous `apply()`.
- **Fix:** Queue edits to a single-thread executor, coalesce multiple editors targeting the same file, and expose `apply()` as fire-and-forget while keeping `commit()` synchronous.
- **Impact:** Removes UI-thread disk I/O and file moves from every desktop settings toggle, panel resize and shortcut rebind.
- **Effort:** M

### 2. Every preference write rewrites the whole file and embeds a timestamp

- **File:** `pc/src/standins/kotlin/android/content/Context.kt:177`
- **Problem:** `Properties.store` writes all keys plus a generated date comment. A one-key change rewrites the entire preferences file, and the timestamp makes even identical values produce different bytes.
- **Fix:** Serialize only changed keys to a compact record/append log, or compare the new serialized content with the previous bytes and skip the write when unchanged.
- **Impact:** Cuts write amplification for files such as `desk_library` that hold hundreds of paths and are updated repeatedly.
- **Effort:** M

### 3. Typed preference getters and string sets re-parse storage on every read

- **File:** `pc/src/standins/kotlin/android/content/Context.kt:148-153`
- **Problem:** All values are stored as strings. `getInt`, `getLong`, `getFloat` and `getBoolean` call `getString` and parse each time, and `getStringSet` splits on `\u0001` and allocates a new set per read; callers such as `EffectBrowser` immediately call `.toSet()` again.
- **Fix:** Cache decoded typed values when a file is loaded and invalidate on commit, or store native typed entries in the backing file.
- **Impact:** Removes repeated parsing and set allocation in composables that read the same preference on each recomposition.
- **Effort:** S

### 4. Opening a preference file blocks the first caller while the whole file is loaded

- **File:** `pc/src/standins/kotlin/android/content/Context.kt:186`
- **Problem:** `named()` synchronizes a global map and constructs `SharedPreferences`, whose initializer reads and parses the entire properties file on the calling thread. First use from a composable or settings screen pays the full file read.
- **Fix:** Preload known preference files on a background thread at startup and make `named()` return a proxy that reads asynchronously; alternatively mmap/index the file instead of loading all properties eagerly.
- **Impact:** Avoids jank on first open of settings, media library, effects and language screens.
- **Effort:** M

### 5. `AppSettings` eagerly reads roughly thirty preferences during construction

- **File:** `shared/kotlin/app/absentmotion/library/AppSettings.kt:23-50`
- **Problem:** The constructor performs about thirty individual preference lookups and derives theme state before the first frame. On first access this also forces synchronous loading of the `settings` file.
- **Fix:** Load the settings snapshot on a background dispatcher, or group the values into one compact record and parse it once; make rarely used fields lazy.
- **Impact:** Reduces app/editor startup work and removes a long chain of preference reads from the main thread.
- **Effort:** M

### 6. Adding one effect performs two separate preference commits

- **File:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:245-268`
- **Problem:** `learn()` writes `habits` with one editor, then the caller writes `recent` with another editor. On the desktop backend each call rewrites the complete `effects` properties file.
- **Fix:** Accumulate `habits` and `recent` in one `SharedPreferences.Editor` and call `apply()` once per user action.
- **Impact:** Halves preference I/O on every effect insertion; `learn()` is also called on preview interactions.
- **Effort:** S

### 7. Editor panel geometry rewrites five keys after every drag settle

- **File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskWorkspace.kt:134-139`
- **Problem:** A keyed `LaunchedEffect` delays 300 ms and then writes `libraryWidth`, `inspectorWidth`, `timelineFraction`, `libraryOpen` and `inspectorOpen` in one editor. It also runs once on initial composition with unchanged values, and each run rewrites the whole `desk-workspace` file.
- **Fix:** Use `snapshotFlow` with `distinctUntilChanged`, write only the value that changed, and skip the initial emission.
- **Impact:** Removes redundant file rewrites after opening the editor and trims persistence work during divider drags.
- **Effort:** S

### 8. Help-window geometry is persisted on every move and resize event

- **File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskHelpWindow.kt:61-69`
- **Problem:** `componentMoved` and `componentResized` each call `prefs.putInt` four times through `java.util.prefs`, which can hit the Windows registry or a backing file repeatedly while the user drags or resizes the window.
- **Fix:** Debounce geometry writes and flush once on window close or after a short idle gap.
- **Impact:** Avoids a burst of synchronous preference writes during window interaction.
- **Effort:** S

### 9. The desktop media library rescans folder trees on every `files()` call

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskLibrary.kt:102-114`
- **Problem:** `files()` re-reads `hidden` and `recent`, then recursively walks every pinned/linked root to depth 8, stat-ing files and checking extension and size, up to 4000 entries. There is no persisted file index or watcher invalidation.
- **Fix:** Maintain a persistent file index per root (path, extension, size, mtime) and update it incrementally with a directory watcher; fall back to a full scan only when the watcher reports overflow.
- **Impact:** Media, sound and gallery tabs open without traversing large user folders each time.
- **Effort:** L

### 10. Opening a project writes the library preferences twice

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskLibrary.kt:34-44`
- **Problem:** `open()` writes an empty `recent:` entry, then immediately writes `recent:<id>`. Both calls use `commit()` and each rewrites the whole `desk_library` file.
- **Fix:** Build one editor that removes `recent:` and writes `recent:<id>` in a single commit, preferably through the asynchronous preference queue.
- **Impact:** Halves write and notification work on every project open.
- **Effort:** S

### 11. `forgetProjects()` copies every preference value to inspect keys

- **File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskLibrary.kt:52`
- **Problem:** `prefs.all.keys` materializes a new map containing all values, including 500-path project lists, only to test key prefixes.
- **Fix:** Add a key-only accessor to the preference backend and iterate that.
- **Impact:** Avoids a large transient allocation during startup cleanup on libraries with many recent-project keys.
- **Effort:** S

### 12. Project listing walks every project's media directory to compute size

- **File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:90`
- **Problem:** `info()` computes `sizeBytes` by recursively walking `media/<id>` and summing every file length on every `list()`. Home calls `list()` on each version/change signal.
- **Fix:** Persist media byte totals in the project index and update them incrementally on media add/delete/save, or cache per-directory totals keyed by mtime.
- **Impact:** Home load time no longer scales with the number of media files in all projects.
- **Effort:** M

### 13. The project index is fully re-serialized on any change

- **File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:58-62`
- **Problem:** `writeIndex()` constructs a new `JSONObject` containing every project entry, serializes it and rewrites `projects.index` whenever one project is parsed or one file disappears/appears.
- **Fix:** Use SQLite (one row per project) or per-project sidecars; at minimum update the index only when an entry actually changed and write incrementally.
- **Impact:** Reduces home-list latency and write volume on large libraries.
- **Effort:** M

### 14. Damaged projects are deliberately omitted from the index and re-parsed forever

- **File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:61`
- **Problem:** `writeIndex()` skips `info.damaged`, so a corrupt project has no cached metadata. Every `list()` parses its XML again to recover the title and mark it damaged.
- **Fix:** Store a damaged flag and recovered title in the index just like healthy entries, keyed by mtime and size.
- **Impact:** Prevents a single damaged project from adding a full XML parse to every home refresh.
- **Effort:** S

### 15. `linkedBy()` scans every project file once per linked element

- **File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:145-147`
- **Problem:** `linkedBy()` calls `list()` and then reads the full text of every project to test whether it contains the link. `HomeScreen` calls it for each element target, producing an O(elements × projects × file size) scan.
- **Fix:** Build a link-to-project index in one pass over project headers, or persist link usage in the project index when saving.
- **Impact:** The "used by" list on the home screen becomes linear instead of quadratic.
- **Effort:** M

### 16. Scene loading rebuilds the project-id and link maps every time

- **File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:119-122`
- **Problem:** `withLinkedElements()` calls `projectIds()` (a directory listing) and computes `linkOf(id)` for every project on each scene load, then reads each linked element's XML separately.
- **Fix:** Cache the id/link map in the store and invalidate it on create/delete/rename; resolve linked scenes from the same cached index.
- **Impact:** Opening projects that use linked elements avoids repeated directory listings and UUID derivation.
- **Effort:** M

### 17. Project deletion performs multiple full-library parse passes

- **File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:241-283`
- **Problem:** `delete()` first reads and parses the deleted project plus every version to collect owned URIs, then reads and parses every remaining project, template and version again to decide which media to keep. `others` also re-parses all projects a second time.
- **Fix:** Collect all referenced URIs in one streaming pass over project, template, version and recovery files, and reuse that set for proxy dropping and media deletion.
- **Impact:** Deleting large projects no longer blocks on repeated full-library scans.
- **Effort:** M

### 18. `mentions()` reads every project and template file per lookup

- **File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:300-301`
- **Problem:** The method concatenates every project and template `scene.xml`, reads each fully as text and searches for a substring. It is used at startup when deciding whether a linked media tree is still referenced.
- **Fix:** Maintain a persisted URI/reference index, or scan files as a stream and stop at the first match instead of allocating each full string.
- **Impact:** Startup media-permission cleanup avoids reading the entire project library.
- **Effort:** M

### 19. A process-wide lock plus default fsync serializes unrelated stores

- **File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:373-381`
- **Problem:** `writeFileAtomically` synchronizes on one global `atomicWrites` object for every target and defaults to `sync = true`. A slow project fsync blocks palette, preset, theme, template, recovery and tool-record writes; callers on the UI thread can stall behind disk work.
- **Fix:** Use per-target or per-directory locks, default `sync = false` for derived stores, and reserve fsync for project/version files that need crash durability.
- **Impact:** Removes cross-store head-of-line blocking and unnecessary fsyncs.
- **Effort:** M

### 20. Every autosave lists version directories, hashes the newest version and prunes twice

- **File:** `shared/kotlin/app/absentmotion/library/ProjectVersions.kt:44-67`
- **Problem:** `snapshot()` calls `list(id)` (directory listing, filename parsing and sort), compares the full newest version via SHA-256 when outside the 120 s gap, writes a new version, then `prune()` lists the directory and computes retention again. This runs after each debounced project save.
- **Fix:** Keep the newest version timestamp in memory, skip content hashing while inside the snapshot gap, and maintain a count/date index so prune does not re-list and re-sort.
- **Impact:** Cuts per-save CPU and directory I/O for the autosave hot path.
- **Effort:** M

### 21. All project savers share one disk thread

- **File:** `shared/kotlin/app/absentmotion/library/SaveQueue.kt:11-13`
- **Problem:** `DiskThread.executor` is a single-threaded scheduler and `ProjectSaver` defaults to it. A large XML write, recovery write or fsync for one project delays every other project's save, snapshot and draft persistence.
- **Fix:** Use one serialized queue per open project or a small bounded pool with per-project ordering; keep the single thread only for cross-store maintenance.
- **Impact:** Saves in multi-project or rapid-switch workflows no longer queue behind unrelated disk work.
- **Effort:** M

### 22. Daily storage sweep parses every project, version, template and preset

- **File:** `shared/kotlin/app/absentmotion/library/StorageSweep.kt:38-51`
- **Problem:** Once a day, `sweepStorage` reads every project XML, every version `.xml`/`.damaged`, every recovery file, template scene and preset, then parses each to extract kept URIs before checking candidates.
- **Fix:** Persist the URI reference set per scene when saving, or restrict parsing to files modified since the last sweep and maintain a global reference index.
- **Impact:** Reduces startup background I/O proportional to total library size.
- **Effort:** L

### 23. Template listing parses every `scene.xml` on every open

- **File:** `shared/kotlin/app/absentmotion/library/TemplateStore.kt:28-32`
- **Problem:** `list()` reads and parses each template's full scene XML, checks for `thumb.png` and computes `savedTime()` every time the templates tab is shown or its revision changes.
- **Fix:** Store template title, dimensions, thumbnail name and mtime in a small index or sidecar, and load the scene only when the template is used.
- **Impact:** Templates tab opens in time proportional to template count, not total XML size.
- **Effort:** M

### 24. Preset listing parses every preset scene to render cards

- **File:** `shared/kotlin/app/absentmotion/library/PresetStore.kt:123-126`
- **Problem:** `list()` parses every preset XML into a `Scene` to construct `SavedPreset`, and the home/preset screens call it whenever the preset revision changes.
- **Fix:** Persist preset metadata (title, placeholder, layer kind, thumbnail key, mtime) at save time and parse the scene lazily on selection.
- **Impact:** Preset grids avoid loading unrelated scene geometry and media declarations.
- **Effort:** M

### 25. Palette saves pretty-print and rewrite the whole JSON document per edit

- **File:** `shared/kotlin/app/absentmotion/library/PaletteLibrary.kt:138-143`
- **Problem:** `toJson()` uses `toString(1)` and `save()` rewrites the complete palette file on every color add/delete/sort/rename/choose. Larger user palettes magnify the write.
- **Fix:** Serialize compact JSON (`toString()`), debounce rapid color edits, and skip the write when the palette content is unchanged.
- **Impact:** Reduces I/O while dragging colors or sorting palettes.
- **Effort:** S

### 26. Export estimates re-parse JSON preference records on each read and write

- **File:** `shared/kotlin/app/absentmotion/export/ExportTime.kt:87-98`
- **Problem:** `ExportSizes.records()` builds a `JSONArray` from a preference string per call; `ExportTimes.history()` does the same for the full history. `record()` then reads, concatenates, serializes and writes the whole array. `estimateMs()` calls `history()` during export setup.
- **Fix:** Keep records in memory after first load, append and persist on a debounce, and cap/trim without re-parsing on every estimate.
- **Impact:** Export screen setup and repeated size estimates become allocation-free after warm-up.
- **Effort:** S

### 27. Tool listing reads and hashes every tool file on every call

- **File:** `shared/kotlin/app/absentmotion/tools/custom/ToolStore.kt:66-84`
- **Problem:** `list()` loads each tool folder, reads every file into a `ByteArray`, computes the package hash and verifies the signature. `find()` calls `list()`, so running or toggling one tool re-hashes all installed tools.
- **Fix:** Persist the package hash and signed result in `record.json` at install/update, load script and assets lazily, and make `find()` read only that tool's record.
- **Impact:** Tools tab and tool execution start in time proportional to tool count, not tool payload size.
- **Effort:** M

### 28. Added-effect definitions are re-read and re-parsed for every catalog build

- **File:** `shared/kotlin/app/absentmotion/effects/AddedEffects.kt:264-274`
- **Problem:** `definitions()` lists `effects-added`, opens each JSON, parses it into an effect definition and stats the file. `EffectCatalog.withAdded()` calls this whenever a catalog is read, including language changes and editor startup.
- **Fix:** Cache parsed definitions keyed by directory mtime or a manifest hash, and invalidate only when additive effect files change.
- **Impact:** Editor open and catalog refresh no longer scale with the number of installed effect JSON files.
- **Effort:** M

### 29. The community index is fetched over HTTP and fully parsed on every call

- **File:** `shared/kotlin/app/absentmotion/library/Community.kt:393-398`
- **Problem:** `CommunityClient.index()` calls `HttpCache.get` for `index.json` and runs `parseCommunityIndex` on the entire document each time. Separate tabs and `PackUpdates.check()` each create a client and repeat the work.
- **Fix:** Cache the parsed `CommunityIndex` in memory with a short TTL and single-flight the refresh; reuse the client instance.
- **Impact:** Community, effects, brushes and pack-update flows avoid repeated downloads and multi-megabyte JSON parsing.
- **Effort:** S

### 30. `HttpCache` always performs a network revalidation and writes entries non-atomically

- **File:** `shared/kotlin/app/absentmotion/ui/home/HttpCache.kt:14-26`
- **Problem:** Even when a cached body exists, `get()` always opens a connection and sends `If-None-Match`; there is no freshness lifetime or single-flight. On `200`, the body and ETag are written as two independent files, so a crash can leave a body without a tag or an orphaned tag.
- **Fix:** Persist a fetch timestamp and serve fresh entries without network I/O; write body and metadata to a temp directory and rename together; cap entries and evict oldest.
- **Impact:** Startup and tab switches avoid unnecessary network round-trips; cache remains valid after interruption.
- **Effort:** M

### 31. Every crash breadcrumb builds a full device and project snapshot

- **File:** `shared/kotlin/app/absentmotion/library/CrashLogs.kt:265-273`
- **Problem:** `note()` calls `save()`, which schedules `persist()`, and `persist()` calls `snapshot()`. That snapshot queries `StatFs`, `/proc/self/status`, memory info, preferences, media reader selection and project summary for each breadcrumb.
- **Fix:** Persist only the breadcrumb ring and current action on each note; build the full summary on the 5-second sampler and at crash time.
- **Impact:** Removes repeated device/project introspection from effect additions, screen transitions and other instrumented actions.
- **Effort:** S

### 32. Scene preparation `fstat`s every image before checking the cache

- **File:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:65`
- **Problem:** `loadPictures` invokes the key lambda first, and that lambda calls `fileVersion()` for each image, which opens a file descriptor and performs `Os.fstat`. This happens for every image on every `prepare()`/scene update before comparing with the cached entry.
- **Fix:** Cache the version with the loaded bitmap and refresh it only on an explicit media revision or when the URI changes; batch stat calls on a background thread.
- **Impact:** Edits and layer changes with many images avoid one open+fstat syscall per image per update.
- **Effort:** M

### 33. Device media enumeration loads and sorts the entire MediaStore result

- **File:** `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:240-262`
- **Problem:** `deviceMedia()` queries all image and video rows with no limit, materializes every row into `DeviceMedia`, merges linked media, refreshes the full thumbnail-version map and sorts the complete list on each media-tab load.
- **Fix:** Add `LIMIT/OFFSET` paging or a windowed query, sort in SQL (`date_added DESC, _id DESC`) and keep a small in-memory index instead of re-sorting everything.
- **Impact:** Media picker opens faster and uses less memory on devices with thousands of media items.
- **Effort:** M

### 34. Font usage and favourites JSON is parsed on every read; saving writes two keys

- **File:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:60-70`
- **Problem:** `recent` parses the `uses` object and `recent` array and sorts on every access; `favourites` parses an array every access. `remember()` parses both again and performs two separate preference writes (`recent` and `uses`).
- **Fix:** Cache the decoded lists and usage map in memory, update them in place, and write both keys through one editor.
- **Impact:** Font browser recomposition avoids repeated JSON parsing and halves preference writes per font use.
- **Effort:** S

### 35. Custom theme JSON is read and parsed on every palette lookup

- **File:** `shared/kotlin/app/absentmotion/ui/theme/Themes.kt:62`
- **Problem:** `Themes.custom()` calls `customFile(context).readText()` and `ThemeFile.parse` each time. `palette()` invokes it whenever the selected theme is `custom`, including `themeAccent`, `look()` and `restoreLook()` during recomposition.
- **Fix:** Cache the parsed custom theme keyed by file mtime or a revision counter updated on import.
- **Impact:** Custom-theme users avoid a file read and JSON parse on every theme-dependent composition.
- **Effort:** S
