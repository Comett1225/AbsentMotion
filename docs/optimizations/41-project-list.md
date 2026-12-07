# Project list, templates and recent projects — performance audit

Read-only inspection of the home/project-list UI (`shared/kotlin/app/absentmotion/ui/home`), the project/template/preset stores, and the recent-project pickers. No source was modified. Thirty-five concrete findings follow, grouped by area.

## Project list storage and reload

### 1. Every project list call walks every project's media directory
**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:90`

**Problem:** `info()` returns `sizeBytes = size + mediaDir(id).walkTopDown().filter { it.isFile }.sumOf { it.length() }` for every project, including entries that hit `listed` and need no XML parse. `list()` is called on every home refresh, resume, duplicate, delete, share-sheet open and device-send open, so the entire media tree is stat'ed repeatedly just to render the size fact.

**Fix:** Store the media byte total and a cheap media-directory stamp (directory mtime plus file count, or the largest child mtime) in `projects.index`; only re-walk when that stamp changes. If exact size is not visible in the card, compute it lazily when the fact row is expanded.

**Impact:** Removes O(total media files) filesystem calls from home load. Libraries containing hours of video stop paying a full media-tree walk before the first project card appears.

**Effort:** M

### 2. List metadata requires a full scene parse
**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:82`

**Problem:** When a project's mtime or size differs from the index, `info()` calls `file.projectScene()`, which parses the complete scene XML into `XmlNode`/`Scene` (all layers, keyframes, effects and media declarations) merely to read `title`, `width`, `height`, `fps`, `totalTime` and `type`. These are all attributes of the root `<scene>` element.

**Fix:** Read only the root element with a pull parser or a bounded prefix scan (`<scene ...>` through the closing `>`), extract the six attributes and stop. Keep the full parse for actually opening the project.

**Impact:** List refresh CPU and allocation drop by one to two orders of magnitude for multi-megabyte projects; cold home load with many large projects becomes proportional to directory size rather than XML size.

**Effort:** M

### 3. Damaged projects are never persisted in the index
**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:61`

**Problem:** `writeIndex()` writes only healthy entries (`if (!info.damaged)`), but both `HomeScreen` and `DeskHome` always call `list(includeDamaged = true)`. After a process restart, every damaged project is re-read (up to a 64 KB prefix plus regex) on every list call, and because `parsed` becomes true the index is rewritten each time.

**Fix:** Persist damaged entries with a `damaged` flag and the recovered title, using empty values for scene fields; or keep a separate small damaged index. Only rewrite the index when its content actually changed.

**Impact:** A corrupt project no longer adds repeated 64 KB reads and index rewrites to every home refresh.

**Effort:** S

### 4. `linkedBy` rebuilds the whole library to answer one lookup
**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:147`

**Problem:** `linkedBy(id)` first calls `list()` — full scene parsing and media-tree walks for every project — then opens every project XML as text and substring-searches for `link="…"` (and `linkOf()` itself is recomputed per project id). This runs from the asset delete dialog and from multi-delete.

**Fix:** Maintain a persisted reverse-link index (link UUID → project ids) updated on save/delete, or scan only the `<link>` attributes while parsing each project once and cache the result by project mtime. Reuse the `projects` list already held by the home screen instead of calling `list()`.

**Impact:** Asset deletion and "used by" warnings stop doing O(library size) XML reads and media stats before showing the dialog.

**Effort:** M

### 5. Deleting one project re-reads and re-parses the library several times
**File:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:252`

**Problem:** `delete()` reads and parses the deleted project's XML plus every version at lines 241–242, builds `others` by parsing every project and template scene at 252–253, scans project and template files again at 276, and then reads every version and recovery file at 278–283. A delete of a project that contains media therefore touches the entire library multiple times.

**Fix:** Make one pass over project/template/version files, accumulating used URIs while reading. Skip the global sweep entirely when the deleted project has no media references and its media folder is empty. Reuse the URI sets between the `others` and `projectFiles` phases instead of parsing the same text twice.

**Impact:** Deleting a single video project no longer reads hundreds of megabytes of unrelated XML; delete latency and I/O contention during home refresh both fall sharply.

**Effort:** L

### 6. Every version bump reloads the entire project list
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:240`

**Problem:** `LaunchedEffect(version, changes)` calls `store.list(includeDamaged = true)` for any version change. Delete already removes the item locally at 255–256 and then increments `version`, forcing a full rescan; duplicate, import, opening a project and settings restore do the same.

**Fix:** Expose a `Flow<List<ProjectInfo>>` (or an observable summary cache) from `ProjectStore`. Apply incremental updates from operation results (`duplicate()` already returns the new id; delete knows the removed ids) and reconcile external directory changes on a debounce.

**Impact:** No full parse plus media walk after every duplicate/delete/open; the list state stays stable and only the affected card changes.

**Effort:** M

### 7. `ON_RESUME` forces a full refresh even when nothing changed
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:238`

**Problem:** After the first resume, every `ON_RESUME` increments `version`. Returning from a permission dialog, document picker, share intent, screen lock or any transient activity triggers `store.list()` plus a `produceState` restart for every visible thumbnail.

**Fix:** On resume, compare the projects directory mtime (and optionally the media root mtime) with the value recorded at the last load; skip the reload when unchanged. Reload explicitly only after editor close, import, or a file-system event.

**Impact:** Removes a startup-sized I/O burst from ordinary app switching and prevents needless thumbnail churn.

**Effort:** S

### 8. Desktop home repeats the same full reload
**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:169`

**Problem:** `DeskHome` has the same `LaunchedEffect(version, changes)` pattern. Returning from the editor, creating a project, importing, duplicating or deleting all reparse every project and re-walk every media directory, even on a library that did not change externally.

**Fix:** Use the same summary Flow/incremental cache as the mobile home. Keep the desktop `projects` state and patch only added, removed or modified entries.

**Impact:** Desktop project grids stay responsive on large libraries and during routine mutations.

**Effort:** M

## Project list UI and thumbnails

### 9. Mobile thumbnail cache is bounded by count, not bytes
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:506`

**Problem:** The `LinkedHashMap` LRU retains 64 `Thumb` entries, each a decoded `ImageBitmap` whose source was decoded with the 512 px default. At 512×512×4 bytes this can retain roughly 64 MB of bitmaps on a phone, independent of the actual 80 dp slot size.

**Fix:** Replace the count cap with a byte-budgeted `LruCache` (or reuse the existing media thumbnail cache pattern) and decode at the tile's display size. Trim on `onTrimMemory`.

**Impact:** Lower heap pressure and GC pauses during scrolling, especially on low-RAM devices and after opening the app from the background.

**Effort:** S

### 10. The project list has no content types and animates every row
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:565`

**Problem:** `itemsIndexed(rows, key = …)` has no `contentType`, so date headers and cards share a slot type and LazyColumn cannot reuse compositions between them. Every row also receives `Modifier.animateItem(...)` at 567–568, so a search or sort that rebuilds `rows` animates the full visible list.

**Fix:** Give date and card rows distinct `contentType` values, and suppress `animateItem` while `query` is non-blank or during the initial load. Keep item animations for genuine insert/remove operations only.

**Impact:** Fewer compositions, layout passes and animation frames when filtering or changing sort order.

**Effort:** S

### 11. Thumbnail loading restarts on every list version change
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:898`

**Problem:** `produceState` is keyed by `version` in addition to `info.id`, `info.modified` and `info.thumbnail`. Every resume/delete/duplicate bumps `version`, restarting a coroutine for every visible card just to re-stat the PNG and usually return the already cached bitmap.

**Fix:** Remove `version` from the key. Carry the thumbnail's `lastModified` value in `ProjectInfo` from the store and invalidate only when that stamp changes.

**Impact:** A list refresh no longer spawns dozens of per-card IO coroutines or triggers redundant recompositions.

**Effort:** S

### 12. Project thumbnails are decoded four times larger than the slot
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:906`

**Problem:** `decodeThumbnail(file)` uses the default 512 px long-side limit. The thumbnail is drawn in an 80 dp box (about 240 px at 3× density), so the decoder allocates roughly four times the needed pixels per card and retains them in the cache.

**Fix:** Pass a target limit derived from the tile size (for example `160.dp`–`240.dp` at current density), or use `ImageDecoder.setTargetSize`. Share the same sampled decoder with template and send rows.

**Impact:** Shorter decode time and lower bitmap memory per visible card, which directly reduces first-scroll and fast-scroll jank.

**Effort:** S

### 13. Desktop thumbnails are decoded at full stored resolution
**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:461`

**Problem:** `rememberProjectThumb` calls `BitmapFactory.decodeFile(file.path)` with no `inSampleSize`/target size, while the card's image area is only a few hundred dp. Every project card decoded on desktop allocates the PNG's full resolution.

**Fix:** Use the sampled `decodeThumbnail(file, limit)` helper already used by the mobile list, with a limit based on the desktop tile size.

**Impact:** Large reductions in bitmap memory and decode time when scrolling the desktop grid or resizing the window.

**Effort:** S

### 14. Desktop thumbnail LRU retains 96 full-resolution bitmaps
**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:336`

**Problem:** The desktop cache is count-bounded at 96 entries, but each entry is a full-resolution decoded bitmap (see point 13). A 96-entry cache can pin well over 100 MB for a library of large preview PNGs.

**Fix:** Use a byte-sized cache (for example 48–64 MB), sampled bitmaps, and explicit eviction on window hide/trim. The same cache can serve the Projects and Assets sections.

**Impact:** Stable desktop heap while scrolling large libraries; fewer long GC pauses.

**Effort:** S

### 15. Desktop thumbnail coroutines restart with the global version
**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:456`

**Problem:** `rememberProjectThumb` keys `produceState` by `version`, so every refresh restarts the effect for every visible card. The cached bitmap is usually returned, but the coroutine dispatch, file stat and state write still occur for each card.

**Fix:** Key by project id plus thumbnail path/mtime only, as in point 11, and reuse the store-provided stamp.

**Impact:** Fewer dispatches and recompositions per desktop refresh; scrolling is unaffected by unrelated list mutations.

**Effort:** S

### 16. Desktop row building runs on the UI thread
**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:334`

**Problem:** `rows = remember(shown, byName, locale) { listRows(shown, byName, dateHeader(locale)) }` performs the sort, `Collator` comparison, `Instant`/`ZoneId` conversion and localized date formatting inside composition. With a large library this blocks the first frame and every sort/search update.

**Fix:** Build rows off the composition (store/ViewModel on `Dispatchers.Default`), or at minimum precompute sort keys and day groups in a `produceState`/`derivedStateOf` that does not run formatter work on the main thread.

**Impact:** Faster first render and no dropped frames while typing a search or changing sort.

**Effort:** M

### 17. Mobile row building also runs on the UI thread and pokes scroll state
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:525`

**Problem:** The `remember(shown, byName, locale)` block calls `listRows(...)` in composition. Inside it, lines 526–527 read `listState`/`gridState` visibility and call `requestScrollToItem(0)` from a remembered calculation, coupling row construction to scroll state and issuing a scroll command during composition.

**Fix:** Move `listRows` to a background/derived computation and delete the scroll reads and `requestScrollToItem` calls from this block. If a scroll reset is intended, do it in a `LaunchedEffect` keyed by the sort mode.

**Impact:** Removes sort/date-format work from the frame that handles search/sort and avoids scroll-position churn during recomposition.

**Effort:** M

### 18. Name sorting creates a new `Collator` for every sort
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:692`

**Problem:** `compareBy(java.text.Collator.getInstance(dates.locale)) { it.title }` creates a `Collator` each time the list is rebuilt and performs collation during every comparison. Collation is significantly more expensive than natural string comparison, especially for non-ASCII titles.

**Fix:** Remember the `Collator` per locale, precompute a `CollationKey` (or folded sort key) for each project once, and sort by that key. Keep the collator for display-name ordering only.

**Impact:** Lower sort latency and fewer allocations when switching between date and name sort on large, localized libraries.

**Effort:** S

### 19. Date grouping creates localized date objects per project
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:695`

**Problem:** Each project is converted with `Instant.ofEpochMilli(...).atZone(...).format(dates)` during grouping, then the formatted string is also used as the group key. This allocates a `ZonedDateTime` and runs a localized formatter for every project on every list rebuild.

**Fix:** Group by `LocalDate`/epoch-day first (or by a day bucket computed from the epoch millis), then format the header once per group. Cache the `DateTimeFormatter` alongside the locale.

**Impact:** Fewer formatter invocations and allocations; date-sorted lists with hundreds of projects rebuild faster.

**Effort:** S

### 20. Card facts are rebuilt on every recomposition
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:778`

**Problem:** `facts(info)` builds two nested lists, runs `aspectName`, `formatBytes`, string interpolation and FPS formatting for each card each time the card recomposes — including selection changes, menu opens and version bumps.

**Fix:** Precompute the fact rows when `rows` is built, or wrap the call in `remember(info) { facts(info) }` and pass the result into `ProjectCard`.

**Impact:** Less allocation and text-layout work while selecting, opening menus, or refreshing the list.

**Effort:** S

### 21. Multi-delete calls `linkedBy` once per selected asset
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:320`

**Problem:** `targets.filter { it.isElement }.flatMap { store.linkedBy(it.id) }` invokes the expensive `linkedBy` (full `list()` plus a text read of every project) for each selected asset, so deleting k assets costs k full library scans in one dialog.

**Fix:** Add a batched `linkedBy(ids: Collection<String>)` that scans each project once and collects all matching link UUIDs. Better, serve it from the reverse-link index proposed in point 4.

**Impact:** Multi-select deletion of assets becomes one scan instead of k scans, avoiding a multiplicative I/O cost.

**Effort:** S

## Templates and presets

### 22. Preset list sorting calls `savedTime()` through the comparator
**File:** `shared/kotlin/app/absentmotion/library/PresetStore.kt:123`

**Problem:** `sortedByDescending { it.savedTime() }` uses a selector inside a comparator, so `savedTime()` runs O(n log n) times. Each call performs `lastModified()` and can even call `setLastModified()` to repair timestamps, turning list sorting into repeated filesystem syscalls.

**Fix:** Materialize `file to file.savedTime()` once per file, sort that list by the cached timestamp, then load only the ordered ids.

**Impact:** Preset/template tab opening avoids hundreds of unnecessary file-stat and timestamp-repair calls.

**Effort:** S

### 23. `TemplateStore.list()` parses every template scene in full
**File:** `shared/kotlin/app/absentmotion/library/TemplateStore.kt:28`

**Problem:** Every call lists template directories, reads each `scene.xml` as a string and parses the complete scene tree to obtain title, dimensions, FPS and duration. There is no metadata index or mtime cache, so every Templates-tab visit re-parses all template content.

**Fix:** Add a `templates.index` (or per-template `meta.json`) storing title/width/height/fps/totalTime/modified/thumb mtime, updated on save/rename/delete. Parse `scene.xml` only when a template is opened.

**Impact:** Templates tab opens in directory-listing time instead of XML-parsing time, which matters most when templates contain many layers or embedded media.

**Effort:** M

### 24. Saved templates retain their full parsed scenes in list state
**File:** `shared/kotlin/app/absentmotion/library/TemplateStore.kt:31`

**Problem:** `SavedTemplate` contains a `Scene` (and therefore the complete `XmlNode` tree) for every template. `TemplatesTab`/`DeskTemplates` hold the whole list in `produceState`, keeping all template object graphs alive while only a title, duration, dimensions and thumbnail are displayed.

**Fix:** Introduce a lightweight `TemplateSummary` for list rendering (id, title, width, height, fps, totalTime, thumb, modified) and load the full `Scene` on demand for "open as project" or the template editor.

**Impact:** Heap use scales with template metadata instead of total template XML size; less GC pressure when the tab is open or retained during navigation.

**Effort:** M

### 25. Templates reload on any project change and on every remount
**File:** `shared/kotlin/app/absentmotion/ui/home/TemplatesTab.kt:95`

**Problem:** `savedTemplates` is keyed by `version` and `rev`. `HomeScreen` passes `version + changes` (line 295) for project edits, deletes and resumes, so editing or deleting a project re-parses every template. `TemplatesTab` is also removed from composition whenever `page != 1`, so returning to it recreates the state and repeats the load.

**Fix:** Keep template summaries in a shared repository keyed by the templates directory mtime and a template-only revision. Hoist the state above the page switch (or cache it in the store) so it survives leaving the tab.

**Impact:** Templates no longer reload after unrelated project work; tab switching becomes instant after the first load.

**Effort:** M

### 26. Presets are parsed even when the Templates sub-tab is selected
**File:** `shared/kotlin/app/absentmotion/ui/home/TemplatesTab.kt:96`

**Problem:** `savedPresets` is created and loaded unconditionally at the top of `TemplatesTab`, before `sub` is checked. Showing "My templates" still pays the full `PresetStore.list()` cost (directory listing, `savedTime` per file, full XML parse per preset).

**Fix:** Load presets only when `sub == 1`, or lazily on first switch to the Presets sub-tab and keep the result cached.

**Impact:** Halves the I/O and XML parsing on the templates tab when the user has many presets.

**Effort:** S

### 27. Desktop templates repeat both reload problems
**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:585`

**Problem:** `DeskTemplates` keys `savedTemplates` by `version` and `rev`, and the composable is only present while `section == DeskSection.Templates`. Every switch away and back destroys the state and re-parses all templates; any project change also forces the same reload. Line 586 loads presets eagerly in the same way.

**Fix:** Hoist a cached template/preset repository above `DeskHome`'s section switch, keyed by directory mtime and template/preset revisions, and load presets only for the Presets sub-tab.

**Impact:** Desktop section switching stops re-reading all template XML and all preset XML on each visit.

**Effort:** M

### 28. `PresetStore.list()` reads and parses every preset XML
**File:** `shared/kotlin/app/absentmotion/library/PresetStore.kt:124`

**Problem:** After sorting files, `mapNotNull { load(it.nameWithoutExtension) }` reads and parses each preset's full `scene.xml`. `SavedPreset` needs the scene only for previews/insertion, but every list call pays the parse cost for all presets.

**Fix:** Cache preset metadata by file mtime/size (id, title, layer type, placeholder, picture key) and parse the scene only when the preset is selected for preview/insertion. Invalidate the metadata entry on save/rename/delete.

**Impact:** Preset list load becomes metadata-only; large preset libraries no longer block the Templates tab.

**Effort:** M

### 29. Preset picture state is keyed by the whole scene object
**File:** `shared/kotlin/app/absentmotion/ui/home/TemplatesTab.kt:286`

**Problem:** `produceState(..., preset, engine != null)` uses `SavedPreset` as a key. `SavedPreset` is a data class holding `Scene`, whose `XmlNode.equals()` recursively compares names, attributes, children and text. Every recomposition of every preset card can therefore deep-compare the entire preset scene just to decide whether to restart the effect.

**Fix:** Key by stable cheap values: `preset.id`, the preset file's mtime, and the placeholder choice/revision. Avoid using the scene object itself as a Compose key.

**Impact:** Removes recursive scene equality checks from preset card recomposition and scrolling.

**Effort:** S

### 30. Preset thumbnail cache keys hash the entire serialized scene
**File:** `shared/kotlin/app/absentmotion/library/PresetStore.kt:91`

**Problem:** `sha256String(preset.scene.node.toXml() + choice)` serializes the complete preset scene to XML and hashes it for every card that requests a picture. This is CPU- and allocation-heavy for layer-rich presets and produces a new cache key when unrelated scene bytes change.

**Fix:** Key the cache by preset id plus the preset file's mtime/size (and the placeholder choice), which is already sufficient to invalidate on edits. Keep the hash only for content-addressed sharing if needed elsewhere.

**Impact:** Faster preset thumbnail loading and far less transient string/XML garbage during tab scroll.

**Effort:** S

### 31. Template/send thumbnails have no in-memory cache
**File:** `shared/kotlin/app/absentmotion/ui/home/TemplatesTab.kt:298`

**Problem:** `rememberFileBitmap` decodes the PNG inside `produceState` and keeps the result only for the lifetime of the composed item. Lazy list/grid items are disposed when scrolled offscreen, so scrolling back re-decodes the same 512 px PNG from disk and allocates a new bitmap. This helper is also used by send/share rows.

**Fix:** Use a shared, byte-bounded thumbnail cache keyed by `file to lastModified`, like the project list cache, and decode at the display size. Cancel or deduplicate concurrent decodes of the same file.

**Impact:** Revisiting template, preset and send rows becomes cache-hit fast; less disk I/O and GC during scrolling.

**Effort:** S

### 32. Preset cards render thumbnails through the engine one by one
**File:** `shared/kotlin/app/absentmotion/ui/home/TemplatesTab.kt:289`

**Problem:** On a cache miss, `presetCardPicture` builds a placeholder scene and calls the engine (`renderPresetPicture`) for each visible preset card. Opening the Presets sub-tab or scrolling quickly queues multiple still renders on the single engine thread, delaying each card's image and competing with preview/export work.

**Fix:** Render preset thumbnails when the preset is saved/imported (or in an idle background queue), store the PNG beside the preset, and let the list show a cheap placeholder until the cache exists. Cap concurrent renders to one.

**Impact:** Preset tab opens without engine stalls; scrolling does not queue renders per card.

**Effort:** M

## Recent projects, version history and pickers

### 33. Version history renders a still for every version missing a thumbnail
**File:** `shared/kotlin/app/absentmotion/ui/home/ProjectSafetyUi.kt:327`

**Problem:** Each `VersionRow` calls `versionThumbnail`; when the PNG is missing it reads the full version XML, parses the scene, and calls `engine.stillPng` at 160 px before the row can show an image. Opening a project with 20 versions and no thumbnails triggers one parse/render per visible row and can queue engine work behind the dialog.

**Fix:** Generate version thumbnails when the snapshot is created (or in one background pass per project after the dialog lists the versions), show a placeholder immediately, and render only the selected/last row on demand.

**Impact:** Version history opens instantly and does not compete with editor preview or export for the engine.

**Effort:** M

### 34. The recent-project share chooser uses the full project-list path
**File:** `android/src/main/kotlin/app/absentmotion/SharedMedia.kt:104`

**Problem:** `SharedMediaDialog` loads `store.list()` and sorts it just to show recent project titles and 36 dp thumbnails. That means full scene parsing and media-directory walks for every project, plus `rememberFileBitmap` decoding 512 px images for tiny rows (line 124) with no cache.

**Fix:** Use a `listSummaries(limit = 20)` query that returns only id/title/thumbnail/modified without media walks, and decode row thumbnails at ~72–96 px through the shared thumbnail cache.

**Impact:** Sharing media to a recent project stops blocking on the whole library and uses far less memory for the row images.

**Effort:** M

### 35. The send-to-device project picker repeats the same heavy load
**File:** `shared/kotlin/app/absentmotion/ui/home/DeviceSend.kt:793`

**Problem:** `SendScreen` reloads `store.list()` whenever `DeviceSend.view` changes, then `SendRow` decodes each 44 dp thumbnail from a 512 px source with no cache (line 835). Opening or toggling the send view reparses every project and re-decodes visible thumbnails.

**Fix:** Reuse the lightweight summary flow from point 34, keep the loaded list across view toggles, and serve 44 dp rows from the shared thumbnail cache at their display size.

**Impact:** Send screen opens faster and avoids repeated full-library parsing and bitmap allocation when the user switches between code and project views.

**Effort:** M
