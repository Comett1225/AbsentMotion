# Asset loading, effect catalog and i18n performance audit

Read-only audit of `EffectCatalog`, effect-asset loading, thumbnail decoding and the language-pack/i18n path. Measured inputs: 242 effect JSON files (~0.94 MB excluding `foreign.json`), 325 WebP thumbnails of which 126 are animated, six bump-map PNGs totalling 2.24 MB (about 3.0 MB once base64-encoded), and a German language pack of 282 entries / 1.49 MB. No source code was changed.

1. **Cache the flattened tile list** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:29`
   - **Problem:** `tiles` is a computed getter, so every `listed()` and `search()` call allocates a new list containing all 242 definitions and clones every shortcut tile via `shortcutTiles()`. `EffectsCategoryTile` calls `listed()` twice per tile (`EffectBrowser.kt:708,725`), so the category home repeats this flattening dozens of times per recomposition.
   - **Fix:** Replace the getter with a lazily initialized `val tiles` (or compute it once in `parse`/`withAdded`) and treat the result as immutable. Keep shortcut clones in that cached list.
   - **Impact:** medium · **Effort:** S

2. **Index definitions by id for `find()`** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:25`
   - **Problem:** `find()` linearly scans up to 242 `EffectDefinition` objects. It is called in list-building loops such as favourites resolution (`EffectBrowser.kt:525,573,671`), `missingAddedEffectUses` (`AddedEffects.kt:451`) and effect-detail lookups.
   - **Fix:** Add a private `byId` map initialised lazily with `definitions.associateBy { it.id }`; make `find()` a map lookup. Rebuild it automatically when `copy(definitions = ...)` creates a new catalog.
   - **Impact:** medium · **Effort:** S

3. **Precompute category membership indexes** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:31-38`
   - **Problem:** `listed(category)` filters the entire tile list and re-evaluates `isAdded`, `isNew`, `alsoIn` and `isShownInCategory` on every call. The category home calls `listed(key)` twice for each category tile (`EffectBrowser.kt:708,725`), and each call also rebuilds `tiles`.
   - **Fix:** Build a `Map<String, List<EffectDefinition>>` lazily once per catalog: one bucket per primary category, plus buckets for `alsoIn`, `new`, and `added`. Return the bucket directly from `listed()`.
   - **Impact:** medium · **Effort:** M

4. **Cache the computed categories list** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:72-74`
   - **Problem:** `categories` rebuilds the base list, conditionally inserts `new`, drops/concatenates the AI entry, then maps every pair through `categoryNames` on every read. It is read from the browser heading, category tiles and folder sorting (`EffectBrowser.kt:293,496-497`), so it is recreated repeatedly during scrolling and recomposition.
   - **Fix:** Make `categories` a lazy `val` on the catalog instance; only recompute when `definitions` or `categoryNames` change (which already yields a new catalog instance).
   - **Impact:** low · **Effort:** S

5. **Remove per-query `Triple` and lowercase allocations in search** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:65-69`
   - **Problem:** For every query, each name match allocates a `Triple`, lowercases the name, and the non-matching remainder is sorted with `name.lowercase()` again. Typing in the search field re-runs this over the full catalog on each keystroke.
   - **Fix:** Precompute a lowercase sort key once when caching the tile list, sort `List<Pair<EffectDefinition, String>>` with `compareBy`, and avoid `Triple`. Use `Locale.ROOT` explicitly.
   - **Impact:** medium · **Effort:** M

6. **Search a pre-folded haystack instead of re-folding fields per candidate** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:66,69` and `shared/kotlin/app/absentmotion/ui/editor/SearchField.kt:68-72`
   - **Problem:** The first pass calls `matchesSearch` for the name and for each alias; the second pass calls it again with `name`, `description`, and a freshly allocated `it.aliases.toTypedArray()` for each non-matching effect. `matchesSearch` then maps every field through the global synchronized `folded()` cache. The catalog is scanned and folded twice per query.
   - **Fix:** At parse time, lazily build one folded search string per tile (`name + "\n" + description + "\n" + aliases`), then perform a single `words.all { haystack.contains(it) }` per effect. This also eliminates the vararg array allocation.
   - **Impact:** medium · **Effort:** M

7. **Hoist query normalisation out of `searchRank`** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:169-178`
   - **Problem:** `searchRank` trims and lowercases the query for every name/alias comparison, then splits each candidate name on four delimiters. With aliases and 242 effects this repeats the same query normalisation hundreds of times per keystroke.
   - **Fix:** Normalise the query once in `search()` and pass the folded value into `searchRank`; precompute each candidate's normalised name and split segments in the same lazy search-index used by point 6.
   - **Impact:** medium · **Effort:** S

8. **Replace `d !in found` with an id set in preset search** — `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:477-480`
   - **Problem:** `d !in found` invokes `List.contains`, which uses `EffectDefinition`'s generated data-class `equals`. For every definition whose preset name matches, it scans the whole result list with deep comparisons of params, presets, shaders and images; a broad query can therefore do O(n²) expensive comparisons on every search keystroke.
   - **Fix:** Build `val foundIds = found.mapTo(HashSet()) { it.id }` once and filter with `it.id !in foundIds`.
   - **Impact:** medium · **Effort:** S

9. **Parse effect JSONs concurrently** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:123-128`
   - **Problem:** `List(keys.length()) { ... }.mapNotNull` opens, reads and parses all 242 small JSON assets sequentially inside one dispatcher task. On cold start the per-asset open/read latency dominates, while the JSON parsing is independent.
   - **Fix:** Add a suspend `parseConcurrent` used by `EffectCatalog.read`: prefetch/parse chunks with `coroutineScope` and `async(Dispatchers.IO.limitedParallelism(4))`, preserving index order. Keep the existing synchronous `parse` for tests and non-suspend callers.
   - **Impact:** high · **Effort:** M

10. **Ship one packed catalog instead of 242 separate assets** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:124-128`
   - **Problem:** Every catalog load performs 242 separate `open("$key.json")` calls in addition to `index.json`, `releases.json` and the i18n file. AssetManager open/stat overhead per small file is a meaningful part of startup and repeats for every `EffectCatalog.read`.
   - **Fix:** Extend the build-time asset task to emit a single length-prefixed `catalog.bin` (or one concatenated JSON) containing the definitions; load it with one stream and parse entries by offset. Keep per-effect JSONs only if they are needed for incremental asset updates.
   - **Impact:** high · **Effort:** L

11. **Cache parsed i18n JSON per language** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:131`
   - **Problem:** Every non-English catalog parse reads and re-parses the entire 200–300 KB `effects/i18n/<tag>.json` into a `JSONObject`. That happens on relabel, import and any other `EffectCatalog.read`, even though the file only changes with an app/language update.
   - **Fix:** Keep a process-level `ConcurrentHashMap<String, JSONObject>` keyed by language tag and pack stamp/version, and reuse the parsed object. Alternatively cache the fully translated catalog keyed by `(tag, baseCatalogVersion)`.
   - **Impact:** medium · **Effort:** S

12. **Reuse the language-neutral base catalog on language switches** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:115-121` and `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:132-139`
   - **Problem:** Changing language calls `EffectCatalog.read(local)`, which re-opens and re-parses all 242 effect JSONs plus added effects. Only the i18n JSON differs; shader definitions, params and images are unchanged. The engine then re-merges statuses and replaces the newly parsed added effects with the previous ones in `withRuntimeStatusFrom`, so most of the added-effect work is discarded.
   - **Fix:** Cache one base catalog after the first parse (English definitions and open resolver), then on a language change only run `base.translated(parsedI18n)` and `withAdded`. Keep `withRuntimeStatusFrom` to carry statuses forward.
   - **Impact:** high · **Effort:** M

13. **Copy only translated fields in `EffectDefinition.translated`** — `shared/kotlin/app/absentmotion/effects/EffectDefinition.kt:145-166`
   - **Problem:** For every translated effect the function rebuilds the whole `params` list, every preset and every shortcut, even when the JSON only contains a name/description or only one parameter label. With 242 effects and about 2,277 parameters, that is thousands of `copy` allocations on every language load.
   - **Fix:** Check `params.length() > 0`, `presetNames.length() > 0` and `json.has("shortcuts")` before mapping those lists; return the original sub-list when no translation exists. Longer term, keep translations as an overlay (`name`, `labels`, `options`) instead of materialising copied definitions.
   - **Impact:** medium · **Effort:** M

14. **Avoid rebuilding the alias list when there are no localised aliases** — `shared/kotlin/app/absentmotion/effects/EffectDefinition.kt:151`
   - **Problem:** `(localisedAliases + aliases + name).filter { ... }.distinct()` allocates at least three lists and a hash set for every translated effect, even when the i18n JSON contains no alias array and the English name is already present in `aliases`.
   - **Fix:** Fast-path `if (localisedAliases.isEmpty() && name in aliases) aliases`; otherwise build one `LinkedHashSet` in order (localised aliases, existing aliases, name) and convert to a list once.
   - **Impact:** low · **Effort:** S

15. **Cache `EffectDefinition.runtimeXml()`** — `shared/kotlin/app/absentmotion/effects/EffectDefinition.kt:190-197`
   - **Problem:** Every call rebuilds the attribute list, all param nodes, all pass nodes and every embedded image, then serialises the whole tree with `toXml()`. It is called once per definition in the engine startup loop and again by `EffectCatalog.loadInto`, so each XML is built at least twice; for `bumpmap2` each build includes roughly 3 MB of base64 texture data.
   - **Fix:** Add a body-level `private val cachedRuntimeXml by lazy { ... }` and have `runtimeXml()` return it. A `copy()` produces a new instance and therefore a fresh cache, which is correct when status/params change.
   - **Impact:** high · **Effort:** S

16. **Encode embedded PNG textures lazily** — `shared/kotlin/app/absentmotion/effects/EffectDefinition.kt:247-254`
   - **Problem:** `bumpmap2` declares six PNG images (2.24 MB total). `stages()` reads and base64-encodes all six during every catalog parse, producing about 3 MB of strings that stay reachable through `EffectDefinition.images` for the lifetime of the catalog, even if the effect is never applied.
   - **Fix:** Store the image source path in the definition and base64-encode on first `runtimeXml()` (or first effect instantiation), caching the encoded string per catalog and image name. Alternatively pass the texture bytes to the native loader directly and avoid base64 entirely.
   - **Impact:** high · **Effort:** M

17. **Do not decode inline base64 images just to validate non-emptiness** — `shared/kotlin/app/absentmotion/effects/EffectDefinition.kt:253`
   - **Problem:** For inline images, `Base64.getDecoder().decode(it).isNotEmpty()` allocates the complete decoded byte array (up to the added-effect size limit) solely to check that the result is non-empty, then discards it.
   - **Fix:** Validate with a length/alphabet check, or decode only the first base64 quantum and check the remaining length. The full decode can be deferred to the native image-loading path.
   - **Impact:** low · **Effort:** S

18. **Hoist per-definition regex compilation** — `shared/kotlin/app/absentmotion/effects/EffectDefinition.kt:54,99,225,241-242` and `shared/kotlin/app/absentmotion/effects/AddedEffects.kt:73`
   - **Problem:** `Regex` objects are constructed inside frequently executed parse/format paths: colour formatting (`EffectDefinition.kt:54`), every default `EffectPreset` slug, every effect page slug and every effect's stage validation. `creatorSlug` also compiles its regex per call.
   - **Fix:** Move them to top-level `private val` constants (or use manual character checks for the slug/page regexes) so the pattern is compiled once per process.
   - **Impact:** low · **Effort:** S

19. **Use a seen-id set for the `after` validation** — `shared/kotlin/app/absentmotion/effects/EffectDefinition.kt:217`
   - **Problem:** `parsed.take(i).any { it.id == p.after }` allocates a prefix list and scans it for every parameter, making the validation O(n²) in list copies. It runs for all 2,277 parameters on every catalog parse.
   - **Fix:** Iterate once with a `HashSet<String>` of previously seen ids; check `p.after == null || p.after in seen`, then add `p.id`.
   - **Impact:** low · **Effort:** S

20. **Use stable paths for added-effect pictures** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:79-82`
   - **Problem:** `withAdded` assigns a fresh `UUID` to every picture and hero path on every catalog rebuild. Any cache keyed by path (the 8 MB `effectStills` LRU, Compose `remember(path)`, the desktop animation cache) misses after every add/remove/relabel, and the old entries remain until evicted. Unchanged images are re-read and re-decoded for no reason.
   - **Fix:** Derive the path from stable data, e.g. `added/${effect.key}/${file.length()}-${file.lastModified()}.webp`, and rebuild `addedPictures` only when the file stamp changes. Keep the UUID out of the cache key entirely.
   - **Impact:** high · **Effort:** S

21. **Cache installed added-effect definitions by file stamp** — `shared/kotlin/app/absentmotion/effects/AddedEffects.kt:264-274`
   - **Problem:** `AddedEffectStore.definitions()` lists the directory, filters and sorts it, opens every JSON, parses it, and performs an extra `Files.getLastModifiedTime` syscall per file. It is called from `EffectCatalog.withAdded` on every catalog read and after every add/remove, so a user with many installed effects pays the full re-parse each time.
   - **Fix:** Keep a process-level cache keyed by the added-effects directory, with a map of `file name -> (size, mtime, EffectDefinition)`. Invalidate a single entry when `putAll`/`remove` writes or deletes it. Avoid the second stat after parsing by using the stat already used for the cache key.
   - **Impact:** medium · **Effort:** M

22. **Decode choice-preview images only when the picker opens** — `shared/kotlin/app/absentmotion/ui/editor/panels/EffectSettings.kt:475-476,517-519`
   - **Problem:** Every `EffectChoice` composable starts a `produceState` on composition and decodes all of its option thumbnails (`param.options.size` WebP files) on `Dispatchers.IO`, even when the option sheet is never opened. Effects with several choice parameters start several independent decode batches when the settings panel opens.
   - **Fix:** Move the decode behind the first `open == true` (or load a single visible option), cache the `List<ImageBitmap>` in a map keyed by `effect + param.id`, and reuse it on subsequent opens. Do not gate `sheet` on the entire list being loaded.
   - **Impact:** medium · **Effort:** S

23. **Share the motion-sheet sample pictures** — `shared/kotlin/app/absentmotion/ui/editor/MotionSheets.kt:192,238,331-343`
   - **Problem:** `rememberMotionPictures()` has its own `produceState` per call site. Each motion sheet instance reopens `colorwheels.webp` and `huesaturation.webp`, decodes both 192×192 images, and creates a cropped `Bitmap` copy every time.
   - **Fix:** Put the decoded/cropped list in one process-level lazy cache (or a `remember` one level above both call sites) and reuse it across sheets. The source images are static, so no invalidation is needed.
   - **Impact:** low · **Effort:** S

24. **Key `EffectPicture` decoding by path, not by catalog identity** — `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:491-497`
   - **Problem:** `produceState<Drawable?>(null, catalog)` restarts the producer whenever the `EffectCatalog` instance changes. Status updates, placement saves, imports and relabels all create new catalog instances, so every visible thumbnail is decoded again even though the asset path and open resolver are unchanged.
   - **Fix:** Key the producer on `path` (and the stable added-picture path from point 20), not on the whole catalog. Keep the loader function in a `remember(path)` block or use `rememberUpdatedState` for the rare resolver change.
   - **Impact:** high · **Effort:** S

25. **Bound thumbnail decode concurrency** — `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:494`
   - **Problem:** Each `EffectPicture` launches `withContext(Dispatchers.IO) { catalog.drawable(path) }` independently. A fast scroll through a 3-column grid can start dozens of simultaneous WebP/animated-WebP decodes on the shared 64-thread IO pool, oversubscribing CPU and memory bandwidth.
   - **Fix:** Introduce a thumbnail dispatcher with `Dispatchers.IO.limitedParallelism(3)` (or a shared `Semaphore(3)`) and cancel stale producers when a tile leaves composition. Keep hero/detail decoding on a separate lane.
   - **Impact:** medium · **Effort:** S

26. **Decode a static first frame for grid thumbnails** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:90-95`, `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:504-511` and `pc/src/standins/kotlin/app/absentmotion/platform/DeskThumbnails.kt:37-54`
   - **Problem:** 126 of the 325 WebP thumbnails are animated. `EffectCatalog.drawable` returns `AnimatedImageDrawable` on Android, and every visible grid tile starts an infinite animation; the desktop loader eagerly decodes all frames of each animation. A scrolling grid runs many decoders/animators at once for images displayed at roughly 120 dp.
   - **Fix:** Add a `static: Boolean` (or `animated: Boolean`) parameter to `Thumbnail`/`EffectPicture`. For tiles, presets and category covers decode only the first frame (`ImageDecoder.decodeBitmap` / a cached static WebP); use the animated version only in the effect detail hero.
   - **Impact:** high · **Effort:** M

27. **Resize/reshape the still-image cache and cache animated fallbacks** — `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:485-495`
   - **Problem:** `effectStills` is an 8 MB LRU, and only `BitmapDrawable` instances are inserted. Animated drawables are explicitly not cached, so returning to a tile re-decodes the animated WebP. The 325 WebP thumbnails alone total 19.4 MB compressed, so the cache thrashes after a few screens of scrolling.
   - **Fix:** Raise the budget for static thumbnails (or size it from `ActivityManager.memoryClass`) and always cache a static frame for animated thumbnails. Optionally keep animated drawables in a separate, much smaller cache used only by the detail view.
   - **Impact:** medium · **Effort:** M

28. **Parse official pack metadata once, not per creator tile** — `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:199,507,722,790-800`
   - **Problem:** `packCovers()` is a composable with its own `remember(context)` that reads and parses `effect-packs.json` (127 KB) through `officialEffectPacks`. It is called inside each `AddedCreatorTile` item and each category tile, so a page with N creators performs N full JSON reads/parses on composition. `officialPacks` at line 199 performs another parse.
   - **Fix:** Compute `officialPacks` and the resulting `covers` set once in `BrowserBody` (or a process-level lazy keyed by context/build) and pass the set into `creatorPicture`/tile helpers. Remove the per-tile `packCovers()` calls.
   - **Impact:** medium · **Effort:** S

29. **Reuse the catalog and migration parser in `Importer.forApp`** — `shared/kotlin/app/absentmotion/library/Importer.kt:491-503`, `shared/kotlin/app/absentmotion/compat/EffectMigration.kt:409-410`
   - **Problem:** Constructing an importer always calls `EffectCatalog.read(context)` (242 JSON parses plus added effects and i18n) and `EffectMigration.read(context, catalog)` (reads and parses the 221 KB `foreign.json`). It is constructed for every import batch (`MainActivity.kt:617`) and twice in the preset paths (`PresetStore.kt:103,108`), even though the engine already holds a catalog.
   - **Fix:** Add optional `catalog`/`migration` parameters to `Importer.forApp`; call sites pass the engine's current catalog snapshot or an app-level cached base catalog. Make `EffectMigration` a lazy singleton keyed by the catalog version instead of rebuilding it per import.
   - **Impact:** medium · **Effort:** M

30. **Key effect-load status by id, not by the full XML string** — `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:227-243` and `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:97-100`
   - **Problem:** The startup job materialises `catalog.definitions.map { it.runtimeXml() }` and then stores results in a `HashMap<String, String>` keyed by those full XML strings. The keys include all embedded base64 images, so the entire XML set stays alive for the whole load. `catalog.loadInto` then calls `it.runtimeXml()` again, building every XML a second time.
   - **Fix:** Loop over definitions and call `loadEffect(def.runtimeXml())` once per definition, storing `status[def.id]`. Apply the statuses with a direct map/copy instead of `loadInto { status[it] ?: "" }`, so the XML strings can be released immediately.
   - **Impact:** high · **Effort:** S

31. **Do not reload every effect synchronously on engine restart** — `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:272`
   - **Problem:** Whenever a new native engine is created (including GPU-loss recovery), `engine()` calls `effects.value.loadInto(next::loadEffect)` before returning. That rebuilds all XML and loads/compiles 242 shaders synchronously, delaying the first frame and any recovery render.
   - **Fix:** Reuse the cached `runtimeXml()` strings from point 15 and load effects incrementally after the initial scene is presented, or initially load only the effects referenced by the current scene and queue the rest during idle. Keep status updates incremental.
   - **Impact:** medium · **Effort:** M

32. **Check the language stamp before opening the pack** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:17-24`
   - **Problem:** `prepare` opens `langpacks/<tag>.pack` and constructs a `GZIPInputStream` before checking `done.isDirectory` and the mark file at line 24. This runs on every `EffectCatalog.read` and every Help screen open, even when the pack was already extracted and unchanged.
   - **Fix:** Emit a tiny `langpacks/<tag>.stamp` asset at build time and compare it with the mark file before opening the pack. Only open/decompress the pack when the stamp differs or the extracted directory is missing.
   - **Impact:** medium · **Effort:** S

33. **Resolve the language root once and stop stat-ing every base asset** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:12-14` and `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:118`
   - **Problem:** `open()` calls `file()`, which constructs a `File` and calls `isFile()` for every requested path. The catalog requests 242 base effect JSONs that are never inside a language pack (only help pages and `effects/i18n/` are packed), so every parse performs 242 guaranteed-miss stats before falling back to `assets.open`. The same stat happens for every help subresource.
   - **Fix:** Check `File(root, tag).isDirectory` once per parse and build two resolvers: base effect JSONs always use `context.assets.open(path)`; only `help/` and `effects/i18n/` consult the extracted pack directory. For help requests, cache the prepared-root flag rather than calling `file()` per subresource.
   - **Impact:** high · **Effort:** S

34. **Reduce language-pack extraction syscalls** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:27-36`
   - **Problem:** Extraction calls `target.parentFile?.mkdirs()` and `target.writeBytes(bytes)` separately for each of the 282 entries in a German pack (1.49 MB), and uses the default small `GZIPInputStream` buffer. That is hundreds of directory stats and open/write/close cycles during the first switch to a language.
   - **Fix:** Pre-create the distinct parent directories once, read through a 64 KB buffered input, and write with a reused buffered output buffer per file. The pack format could also store directory entries so extraction can create them in one sweep.
   - **Impact:** low · **Effort:** S

35. **Do not hold a global monitor across pack extraction** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:16-43`
   - **Problem:** `@Synchronized prepare` holds the object monitor for the entire open/decompress/extract/rename sequence. A slow first-time extraction blocks every other caller, including the catalog read on the engine thread and the help screen's checks, and serialises unrelated language tags.
   - **Fix:** Use a per-tag state (`ConcurrentHashMap<String, CompletableDeferred<Boolean>>`) so only callers for the same tag wait; perform I/O outside the monitor and synchronise only the final directory swap/mark update.
   - **Impact:** medium · **Effort:** M
