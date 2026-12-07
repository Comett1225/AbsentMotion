# Library, Community Packs, and Added Effects — Performance Audit

Read-only audit of the library layer, community pack flow, and added-effect/brush pack handling. Findings are concrete code-level optimizations; no source files were modified and no builds/tests were run.

Effort scale: **S** = under half a day, **M** = 1–2 days, **L** = 3+ days.

---

## 1. Parse community “added” dates once, not inside the sort comparator

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:670`

**Problem:** `communityMatches` uses `sortedByDescending { communityAdded(it.added) }`. The selector calls `Instant.parse` (then falls back to `LocalDate.parse`) on every comparison, so a 500-item list performs roughly 9,000 date parses per sort, each allocating parser state and exception objects for malformed fallbacks. This runs on every search query, sort change, and tag filter.

**Fix:** Add an `addedAtMs: Long?` field to `CommunityItem`, populate it once in `parseCommunityIndex`, and sort by that precomputed `Long?` (nulls last). Keep `communityAdded` only for one-off parsing.

**Impact:** High for large indexes; removes thousands of date parses and allocations per keystroke/filter, stabilizing frame time.

**Effort:** S

---

## 2. Debounce community search and memoize the filtered result

**File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:428`

**Problem:** `SearchField` (line 168) writes `state.query` on every character, and the pager page calls `communityMatches(itemsOf(category), browse.query, ...)` directly in composition. With `beyondViewportPageCount = 1`, multiple pages re-filter and re-sort the full item list per keystroke, even though the grid is already busy scrolling.

**Fix:** Pass `debounced(state.query, 150)` (the existing helper) into filtering while keeping the text field immediate, and wrap the result in `remember(items, debouncedQuery, sort, include, exclude)`. Hoist the result to the page level so header and grid share one computation.

**Impact:** Medium–high; eliminates full-list sorts on each key press and removes duplicate work across pager pages.

**Effort:** S

---

## 3. Compute community day groups once per item list

**File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:730`

**Problem:** The “New” page executes `communityDays(items, ZoneId.systemDefault())` inside the `LazyVerticalGrid` content lambda. It re-parses every `added` value, sorts all items, and regroups them on every recomposition (selection, count refresh, pager offset changes), even when the item list is unchanged.

**Fix:** Compute with `remember(items, zone) { communityDays(items, zone) }`, capture `ZoneId.systemDefault()` in a `remember`, and reuse the precomputed day index from point 1.

**Impact:** Medium; removes repeated O(n log n) grouping/parsing during unrelated UI state changes.

**Effort:** S

---

## 4. Replace quadratic pack matching with an inverted index

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:269`

**Problem:** `CommunityIndex.effectPacks` builds every candidate pack by scanning all missing uses, then on each `while` iteration recomputes `matches` for every remaining pack with `it in remaining` (a list scan). This is roughly O(packs × missing² × contents) and allocates a new map each round. Projects referencing many added effects pay this before every missing-effect prompt.

**Fix:** Build an `id → packs` inverted index once, count uncovered uses per pack, and repeatedly select the pack covering the most uncovered ids (priority queue or sorted multimap). Remove covered ids from the counts instead of rescanning every pack.

**Impact:** Medium–high for projects with many missing effects; faster prompt display and less allocation/GC.

**Effort:** M

---

## 5. Replace per-byte `String.format` hashing with a hex lookup table

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:654`

**Problem:** `sha256String` converts each digest byte with `String.format(Locale.ROOT, "%02x", it)`, producing one formatter call, one `String`, and a joined list per hash. It is called for every HTTP cache key (`HttpCache.kt:11`), every community thumbnail cache key, and every preset card cache key. The duplicate `hex` helper in `UpdateDownload.kt:134` has the same problem.

**Fix:** Convert into a reusable `CharArray(64)` using a static `HexDigits` table, then `String(chars)`. Share one implementation between `Community.kt` and `UpdateDownload.kt`.

**Impact:** Medium; removes thousands of formatter calls and temporary strings while loading a community grid or preset list.

**Effort:** S

---

## 6. Stop rehashing the whole cached pack on every add

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:510`

**Problem:** When a target file already exists, `fetch` verifies it by reading the entire file through `sha256Of(target)`. A 20 MB bundle or a 512 KB effect pack is fully re-read every time the Add button is pressed, even when the file was verified seconds earlier.

**Fix:** Write a sidecar (`<target>.sha256`) containing the verified hash and size after a successful download, and trust it when size and mtime match. Continue full verification after network downloads.

**Impact:** Medium; faster Add response and less flash I/O for repeated opens of the same item.

**Effort:** S

---

## 7. Coalesce concurrent picture fetches and use unique temp files

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:437`

**Problem:** `fetchPicture` checks the cache and then downloads without any in-flight lock. A grid card and the detail sheet can request the same thumbnail/hero simultaneously, causing duplicate HTTP requests. Both then call `keepCached`, which uses a fixed `<name>.part` path (line 583), so the two writers can clobber the same temp file and race on rename.

**Fix:** Keep a per-URL in-flight map/mutex (as `download()` already does for files) and have waiters reuse the first result. In `keepCached`, create a unique temp file (`File.createTempFile`) and atomically move it into place.

**Impact:** Medium–high when opening a sheet from the grid; removes duplicate transfers and prevents corrupt thumbnail cache entries.

**Effort:** S

---

## 8. Bound concurrent thumbnail work in the community grid

**File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:692`

**Problem:** Every visible card owns a `LaunchedEffect` that can download a thumbnail, render a preset, or trigger a full effect-pack download plus engine renders. With a large adaptive grid, that is an unbounded number of concurrent HTTP connections, decodes, and engine jobs; each failed request also retries three times with increasing delay.

**Fix:** Add a shared semaphore (3–4 permits) around thumbnail/download work, prioritize visible keys, and never start full pack rendering from a card. Queue renders separately and only for cards that remain visible.

**Impact:** High; smoother scrolling, lower connection/CPU contention, and fewer retry storms on weak networks.

**Effort:** M

---

## 9. Reuse a bounded executor instead of creating a thread pool per call

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:51`

**Problem:** `inParallel` creates a new fixed thread pool for every `effectPictures` call, submits all tasks at once, and calls `shutdownNow()` when finished. With `PICTURE_DOWNLOADS = 24`, each pack preview creates 24 threads and an unbounded task queue, then discards them.

**Fix:** Use a shared bounded dispatcher/pool (e.g., `Dispatchers.IO.limitedParallelism(4)` with `async`/`awaitAll`) or a single reusable executor with 4–6 workers.

**Impact:** Medium; avoids thread creation/stack churn and reduces GC pressure during pack previews.

**Effort:** S

---

## 10. Fetch only small thumbnails before showing a pack preview

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:421`

**Problem:** `effectPictures` downloads both `content.thumbnail` and `content.hero` for every effect in a pack. `AddedEffectDialogs.pickCommunity` (line 153) calls it before presenting the preview dialog. An official pack can contain up to 500 effects, so this can fetch hundreds of heroes (up to 150 KB each) that the compact preview rows never display.

**Fix:** In `pickCommunity`, fetch only thumbnails and cap the number of eager fetches. Fetch a hero lazily when the user opens that effect’s detail, keyed by `(item.sha256, effect.id)`.

**Impact:** High for official/large packs; much faster preview opening and lower peak network/memory use.

**Effort:** M

---

## 11. Cap decoded community thumbnails by bytes, not entry count

**File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:1171`

**Problem:** `ThumbKeeper` retains up to 60 decoded `ImageBitmap`s plus file paths, with no byte accounting. `decodeCommunityThumb` (line 1199) always samples to a 512 px edge, so each entry can be about 1 MiB in ARGB; the cache can exceed 60 MiB and ignores the much smaller on-screen card size.

**Fix:** Make it a byte-budgeted LRU (e.g., 12–16 MiB) keyed by `thumbKey`, evicting using `allocationByteCount`. Decode at the target cell size (160–220 dp equivalent) and re-decode at higher resolution only for the detail sheet.

**Impact:** Medium–high on low-RAM devices; reduces GC pauses and OOM risk while scrolling community.

**Effort:** M

---

## 12. Render only effects that lack thumbnails, and only visible ones

**File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:1105`

**Problem:** `CommunityEffectTiles` returns early only when *all* contents have thumbnails. If one is missing, it calls `renderedEffectPictures`, which downloads the pack and renders **every** effect, including those already covered by a thumbnail. The UI then prefers the thumbnail, so most of that work is discarded.

**Fix:** Pass only `item.contents.filter { it.thumbnail == null }` to the renderer, render lazily per visible tile, and reuse each cached key independently.

**Impact:** High for mixed packs; avoids potentially hundreds of unnecessary engine renders and image encodes.

**Effort:** M

---

## 13. Index effect definitions by id for installed checks

**File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:832`

**Problem:** The sheet computes `installed` from `item.installedIn(catalog)`, which loops all pack contents and calls `catalog.find` for each. `EffectCatalog.find` is a linear scan over all definitions. The sheet also collects the entire effects flow, so a recomposition over a 500-effect pack performs O(500 × definitions) scans on the main thread.

**Fix:** Give `EffectCatalog` an `id → EffectDefinition` map built once (see point 31), compute the installed set once with `remember(item.sha256, catalog)`, and reuse it for the button state.

**Impact:** Medium–high; removes main-thread scanning while the sheet is open and during catalog updates.

**Effort:** S

---

## 14. Avoid loading every cached effect image into memory per sheet

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:475`

**Problem:** If the cache directory exists, `renderedEffectPictures` reads every `.webp` into a `Map<String, ByteArray>` before returning. It also treats the directory as complete, so an interrupted render permanently leaves the remaining effects without previews.

**Fix:** Write a manifest of rendered keys atomically after rendering; return file paths (or a key→File map) and let `EffectPicture` decode lazily. Check the manifest against expected keys and render only missing entries.

**Impact:** Medium; lowers peak heap and fixes permanently incomplete effect-preview caches.

**Effort:** M

---

## 15. Cache the parsed community index and stop refetching it per pack tap

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:393`

**Problem:** Every `CommunityClient.index()` performs a conditional HTTP request and parses the index JSON (up to 4 MB). `EffectBrowser`’s `openPack` calls it for every official pack tap (`EffectBrowser.kt:598`), and `PackUpdates.check` calls it daily. Only `CommunityTab` keeps a session copy, so the same index is repeatedly parsed elsewhere.

**Fix:** Keep a process-wide `@Volatile` parsed `CommunityIndex` keyed by the cached body hash/ETag with a short TTL, share it with `EffectBrowser`, `PackUpdates`, and the brush browser, and expose an explicit refresh.

**Impact:** Medium–high; removes repeated multi-megabyte JSON parsing and network validation when opening pack details.

**Effort:** M

---

## 16. Cache preset metadata instead of reparsing every saved scene

**File:line:** `shared/kotlin/app/absentmotion/library/PresetStore.kt:123`

**Problem:** `list()` reads and parses every preset XML on each call, then retains the full `Scene` inside every `SavedPreset`. `TemplatesTab.kt:96`, `PresetScreen`, and `savePreset` call it repeatedly; a revision bump (rename/delete) reparses the whole library.

**Fix:** Persist a small preset index (`id`, `title`, mtime, size, `hasLayer`) like `ProjectStore` does. `list()` validates mtime/size and returns metadata; parse the scene only when the preset is opened, applied, or rendered.

**Impact:** High for large preset libraries; faster Templates/Preset screens and significantly lower heap usage.

**Effort:** M

---

## 17. Do not write and read back a preset just to construct `SavedPreset`

**File:line:** `shared/kotlin/app/absentmotion/editor/PresetActions.kt:51`

**Problem:** `savePreset` evaluates `store.list().map { it.title }` for name uniqueness, writes the preset, then calls `store.load` to parse the file it just wrote. That is a full library parse, a disk write, and a read/parse per save.

**Fix:** Resolve the title from the cached preset index (or a single lightweight title pass), write atomically, and return `SavedPreset(id, presetScene)` directly from the in-memory scene after the write succeeds.

**Impact:** Medium; faster preset creation and less disk/battery use.

**Effort:** S

---

## 18. Use file identity for preset card cache keys

**File:line:** `shared/kotlin/app/absentmotion/library/PresetStore.kt:91`

**Problem:** `presetCardPicture` builds its cache key from `preset.scene.node.toXml() + choice` and then SHA-256s that string. Every visible preset card serializes its entire scene tree to XML and runs the slow hex hash before it can even check the cache.

**Fix:** Key by preset id + scene file size/mtime + placeholder choice + renderer version (or a hash stored once at save time). Avoid XML serialization in the card path entirely.

**Impact:** Medium; removes full-scene serialization and hashing from initial Templates rendering.

**Effort:** S

---

## 19. Serialize preset preview renders and reduce probe frames

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:620`

**Problem:** `renderPresetPicture` renders five 64 px probe stills, then a 512 px still, all through the single engine. `rememberPresetPicture` starts this for every visible preset card at once, so opening Templates can enqueue six renders per card and delay the editor/export preview.

**Fix:** Add a low-priority single-flight render queue, reduce probe count (or use the placeholder frame at poster time), and render cards at 256 px. Reuse a stored preset thumbnail when one exists.

**Impact:** High on first open of Templates; much less engine contention and faster card population.

**Effort:** M

---

## 20. Index templates instead of parsing every scene on list

**File:line:** `shared/kotlin/app/absentmotion/library/TemplateStore.kt:28`

**Problem:** `list()` parses every template’s `scene.xml` and stores the full `Scene` in each `SavedTemplate`. `TemplatesTab`, `DeskLibrary`, and the Add popup call it on load and after revisions, so a library with many templates repeatedly pays XML parsing and high heap retention.

**Fix:** Persist a template metadata index (id, title, dimensions, fps, modified, thumbnail presence) keyed by mtime/size; load the scene on demand for opening/editing.

**Impact:** High with many templates; faster tab switches and lower memory.

**Effort:** M

---

## 21. Add missing media in one scene rebuild

**File:line:** `shared/kotlin/app/absentmotion/library/Importer.kt:340`

**Problem:** For every missing media URI, the importer does `scene = scene.withMedia(...)`, and each `withMedia` copies the scene node tree. It then rebuilds the children map again. A damaged project with hundreds of missing assets becomes O(N²) XML-tree copying.

**Fix:** Build all `MediaDeclaration` nodes in one list, append them once, and apply the “missing” attribute in a single `copy(children = ...)` pass.

**Impact:** Medium–high for incomplete imports; faster import and less GC churn.

**Effort:** S

---

## 22. Avoid one fsync per model texture during localization

**File:line:** `shared/kotlin/app/absentmotion/library/TemplateStore.kt:97`

**Problem:** `copyModel` calls `it.fd.sync()` for every file in a model folder. Models with many textures pay one synchronous disk flush per small file during template adoption/preset creation, which dominates the copy itself on slow storage.

**Fix:** Write all model files and rely on the final directory rename for atomicity; if durability is required, sync only the main model file or the final directory entry.

**Impact:** Medium; faster template/preset adoption from 3D model folders.

**Effort:** S

---

## 23. Stop walking every project’s media tree in `list()`

**File:line:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:90`

**Problem:** Each `ProjectInfo` built by `list()` calls `mediaDir(id).walkTopDown().filter { it.isFile }.sumOf { it.length() }`. Every home/project-list refresh stats the full media tree of every project, which is expensive for libraries with many media files and large proxy/model folders.

**Fix:** Store the media byte total in the project index and recompute it only when the media directory mtime changes, or compute it lazily in the background and show the cached value in the list.

**Impact:** High for large libraries; faster home/project list and substantially less flash I/O.

**Effort:** M

---

## 24. Build a used-media reference index for deletion

**File:line:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:240`

**Problem:** `delete` parses every project and template, every version snapshot, every recovery file, and then scans project/template files again, all to decide whether media is still referenced. Deleting one project can read the entire library several times.

**Fix:** Maintain a persisted URI→owner index updated on save/import/delete/version changes. Use a single indexed pass for normal deletion and fall back to the full scan only if the index is stale or unreadable.

**Impact:** High; deletion latency and battery use drop sharply for long-time users.

**Effort:** L

---

## 25. Read ZIP packages once with `ZipFile` instead of three sequential passes

**File:line:** `shared/kotlin/app/absentmotion/library/Importer.kt:443`

**Problem:** `fromPackage` calls `eachEntry` three times: once for the manifest, once for scene XML, and once for media/fonts. Each pass reopens the stream and decompresses every preceding entry again, and `drain()` consumes skipped data. FLA import likewise performs two passes. Large community bundles therefore pay roughly 2–3× decompression/IO.

**Fix:** Spool the incoming stream to a temp file once, open it with `java.util.zip.ZipFile` for random-access entries, enforce the same entry/size limits, and delete the temp file in `finally`.

**Impact:** High for large `.absproj`/community bundles; import time and CPU approach a single decompression pass.

**Effort:** M

---

## 26. Avoid rereading every installed font to deduplicate imports

**File:line:** `shared/kotlin/app/absentmotion/library/Importer.kt:409`

**Problem:** For each bundled font, `installFont` lists `fonts/imported`, filters by size, and then calls `readBytes().contentEquals(checked)` on each same-size file. Importing a pack with many fonts becomes O(fonts²) in full file reads.

**Fix:** Keep a persisted font hash index (name, size, SHA-256) in the font library. Compare size and hash metadata first; only read bytes when the index is missing an entry.

**Impact:** Medium for font-heavy projects/packs; faster import and less IO.

**Effort:** S

---

## 27. Stop parsing every version snapshot during the daily storage sweep

**File:line:** `shared/kotlin/app/absentmotion/library/StorageSweep.kt:38`

**Problem:** `sweepStorage` reads and parses every project XML, every version `.xml`/`.damaged`, every recovery file, every template, and every preset just to collect referenced media names. Long-time users can have hundreds of snapshots, so cleanup does a large amount of XML parsing on startup/day.

**Fix:** Persist referenced media names in the project index when saving/creating snapshots; let the sweep consume the index and parse only entries missing from it or marked dirty. Cap the number of snapshots parsed per run.

**Impact:** Medium–high for users with many versions; faster startup cleanup and less battery/IO.

**Effort:** L

---

## 28. Load palettes off the composition thread

**File:line:** `shared/kotlin/app/absentmotion/library/PaletteLibrary.kt:91`

**Problem:** The constructor reads and parses `palettes.json` synchronously in `init`, and `rememberPaletteLibrary` (`PaletteSheet.kt:83`) calls `PaletteLibrary.at(context.filesDir)` during composition. First opening the palette sheet or color picker performs disk I/O and JSON parsing on the UI thread.

**Fix:** Make the user-palette list load asynchronously (StateFlow/produceState), start from built-ins, then swap in parsed user palettes. Perform the unreadable-file rename on the IO dispatcher.

**Impact:** Medium; removes first-open palette jank on slow storage.

**Effort:** S

---

## 29. Cache the project link map per library revision

**File:line:** `shared/kotlin/app/absentmotion/library/ProjectStore.kt:119`

**Problem:** `withLinkedElements` builds `byLink` by listing every project file and UUID-hashing every id on each load that contains links. Nested linked elements also call `read` per element, and `idOfLink` rebuilds the same list.

**Fix:** Cache `link → id` in `ProjectStore`, invalidated on save/delete/new id, and reuse it for `idOfLink`, `linkedBy`, and linked-element resolution.

**Impact:** Medium for projects with linked assets; faster project open and fewer directory scans.

**Effort:** M

---

## 30. Give added-effect pictures stable paths

**File:line:** `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:78`

**Problem:** `withAdded` generates `UUID.randomUUID()` inside the synthetic path for every effect picture and hero on every catalog rebuild. After any add/remove/placement, all `addedPicture` paths change, invalidating `EffectPicture`’s `remember(path)` and its 8 MiB path-keyed LRU, so every visible added-effect thumbnail is reloaded and flashes.

**Fix:** Use stable paths such as `added/<key>/picture.webp` and `added/<key>/hero.webp`; include a content version only when the file changes, and key the image cache by those stable paths.

**Impact:** High in the effect browser after installs/removals; removes redundant disk reads, decoding, and visual flicker.

**Effort:** S

---

## 31. Index `EffectDefinition` lookup by id

**File:line:** `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:25`

**Problem:** `EffectCatalog.find` scans `definitions` linearly. It is called per effect tile, per preview action, per missing-use check, and per `installedIn` content check. Official packs with hundreds of added effects multiply these scans during browser composition and import dialogs.

**Fix:** Build an `id → EffectDefinition` map once when the catalog is constructed/parsed and use it for `find`, `action`, `isMissing`, and installed-state checks.

**Impact:** Medium–high; removes repeated O(n) scans from the effect browser and added-effect dialogs.

**Effort:** S

---

## 32. Precompute catalog tiles and category lists

**File:line:** `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:31`

**Problem:** `listed()` rebuilds `tiles` (`definitions + definitions.flatMap { it.shortcutTiles() }`) and filters it on every call. `EffectBrowser` calls `listed` multiple times per category tile and creator page, and `categories` allocates a list and scans for “new” on each access.

**Fix:** Cache `tiles`, `listedByCategory`, and `categories` in the catalog instance, recomputing only when `definitions`, `newest`, or placement sets change.

**Impact:** Medium; less allocation and CPU during effect-browser recomposition and scrolling.

**Effort:** S

---

## 33. Cache added-effect metadata by file stamp

**File:line:** `shared/kotlin/app/absentmotion/effects/AddedEffects.kt:264`

**Problem:** `AddedEffectStore.definitions()` lists `effects-added` and fully parses every JSON on every catalog refresh (`withAdded` runs after each add, remove, or placement). It also calls `Files.getLastModifiedTime` per file. With hundreds of effects this turns a one-effect change into a full reparse.

**Fix:** Keep an in-memory `key → (mtime, size, EffectDefinition)` cache, reparse only files whose stamp changed, and invalidate entries in `putAll`/`remove`.

**Impact:** High with large added-effect libraries; faster installs/removals and browser updates.

**Effort:** M

---

## 34. Update the added-effect catalog incrementally

**File:line:** `shared/kotlin/app/absentmotion/effects/AddedEffects.kt:380`

**Problem:** After saving effects, `changeAddedEffects` calls `withAdded(store)`, which rescans the whole directory and rebuilds every definition, then copies the catalog and status map for all effects. Every single add/remove pays the full catalog cost.

**Fix:** Have the store return only the added/changed/removed definitions, and produce the new catalog by replacing those ids in the existing definition list and status map. Keep the stable picture map and placement sets.

**Impact:** Medium–high; lower install/remove latency and less allocation after every effect operation.

**Effort:** M

---

## 35. Do not download full brush files to render grid previews

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/BrushBrowser.kt:191`

**Problem:** Each visible `BrushEntry.Shared` launches `client.download(shared.item).readBytes()` and `CustomBrush.decode` just to draw a preview. Community brush files can be up to 1 MB, so scrolling the community source downloads and decodes many megabytes before the user selects anything; picking the brush then downloads it again (cache hit, but still re-reads).

**Fix:** Use `CommunityItem.thumbnail` when the index provides one; otherwise fetch a small preview asset or defer the full download until tap. Run preview work behind a small shared semaphore and keep an LRU of decoded previews.

**Impact:** Medium–high; less network/IO and memory while browsing community brushes.

**Effort:** M
