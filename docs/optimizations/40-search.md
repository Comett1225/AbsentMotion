# Search Performance Audit — Effects, Media, Fonts, Community

Read-only audit of the search pipeline: query normalization, candidate filtering, ranking, and result binding. No source files were modified and no builds or tests were run. Line numbers refer to the current tree at audit time.

Effort scale: **S** = under half a day, **M** = 1–2 days, **L** = 3+ days.

The effect corpus is the 242-entry `index.json` plus shortcut tiles; the bundled font catalog contains 248 variants and is searched alongside the full Google metadata list; media and community lists are unbounded.

---

## 1. Build the flat search corpus once per catalog

**File:line:** `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:29,65-69`

**Problem:** `tiles` is a computed getter that concatenates `definitions` and `flatMap { it.shortcutTiles() }`. `shortcutTiles()` copies every shortcut `EffectDefinition`, so every call allocates a new list plus one object per shortcut. `search()` calls `tiles` and then makes two full passes over it (`partition` and the later `rest.filter`). `listed()` also calls it, so opening a category repeatedly reallocates the same corpus. This is directly on the effect-search keystroke path.

**Fix:** make `tiles` a `by lazy` value computed once per immutable catalog instance, and add a parallel lazy `searchTiles` list containing the definition plus precomputed folded search keys. Run ranking and fallback matching in one pass over `searchTiles`.

**Impact:** Removes one full corpus rebuild, shortcut copies, and one redundant scan per search; reduces GC pressure on every query and category render.

**Effort:** S

---

## 2. Precompute one folded search haystack per pipeline item

**File:line:** `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:66-69`

**Problem:** For each tile, `search()` calls `matchesSearch` once for the name and once per alias. Tiles that miss the name pass call `matchesSearch` again with name, description, and a spread alias array. Each call maps and folds every field, and translated catalogs accumulate several aliases, so one broad query performs thousands of per-field folding lookups and list allocations.

**Fix:** When the catalog is parsed/translated, store a folded search string for each tile (`foldedName`, `foldedAliases`, `foldedDescription`) or a single delimiter-joined folded haystack. Add a `matchesSearchWords(foldedQuery, foldedFields)` entry point that avoids re-folding candidates.

**Impact:** High: turns a query into one normalized lookup per tile instead of one per name/alias/field; particularly visible in non-English catalogs with many aliases.

**Effort:** M

---

## 3. Normalize rank inputs once and remove per-alias splitting

**File:line:** `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:174-181`

**Problem:** `searchRank` trims and lowercases the query and candidate name on every invocation; it is invoked once per alias per effect through `minOf`. It also calls `n.split(' ', '-', '/', '(')` to find word boundaries, allocating a list for every candidate on every query. Unlike `matchesSearch`, it does not strip accents, so an exact match such as `Écho` can receive rank 3 and be sorted into the slow fallback bucket.

**Fix:** Pass an already-folded query into a rank function that accepts a pre-folded name/alias array. Replace `split` with an index scan that checks the start of the string and after each separator. Use the same accent-folding helper as `matchesSearch`.

**Impact:** Removes repeated query lowercasing and per-candidate list allocation, and keeps ranking consistent with the match predicate.

**Effort:** S

---

## 4. Stop allocating `(aliases + name)` for every candidate

**File:line:** `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:67`

**Problem:** The ranking map builds `(e.aliases + e.name).minOf { ... }` for every named effect. That allocates a combined list per effect per keystroke just to feed `minOf`. Since translation currently appends the canonical name to `aliases` as well (`EffectCatalog.kt:156`), the name is also ranked twice.

**Fix:** Iterate the existing alias list first and check the canonical name separately, skipping it when it is already present; or store a precomputed `rankNames: Array<String>` on the tile. Avoid concatenation entirely.

**Impact:** Eliminates one list allocation per matching effect and removes duplicate rank work; measurable on broad queries that match most of the catalog.

**Effort:** S

---

## 5. Debounce effect search and move catalog search off the input path

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:389-391,467-469`

**Problem:** The desktop `SearchField` and mobile `BasicTextField` write the raw query on every character. `browserBody` immediately recomposes and the `remember(catalog, query, ...)` block calls `catalog.search(query)` plus the preset scan synchronously on the main thread. Every keystroke therefore rebuilds/ranks the corpus and invalidates the grid.

**Fix:** Keep the raw text for the field, but feed `debounced(query, 150)` into the result computation (the helper already exists in `SearchField.kt`). Optionally compute the debounced result in a `produceState` on `Dispatchers.Default` and keep the previous list visible while the new one is being computed.

**Impact:** High: reduces catalog ranking from one run per character to one run per settled query and removes main-thread hitches during typing.

**Effort:** S

---

## 6. Use one `LazyGridState` for search instead of one per query string

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:483`

**Problem:** `grids.getOrPut(if (searching) "search:$query" ...)` creates and retains a new `LazyGridState` for every distinct query string. `back()` only removes keys after the user leaves search, and closing the browser disposes the whole map, so a long typing session accumulates states that are never reused.

**Fix:** Use a single `"search"` grid state, and when the debounced query changes call `scrollToItem(0)` on it. Alternatively evict the previous search state when the query changes.

**Impact:** Prevents unbounded state growth and repeated layout/scroll-state setup while preserving the intended reset-to-top behavior.

**Effort:** S

---

## 7. Make preset fallback reuse the name-result set and an id index

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:467-469`

**Problem:** After `catalog.search(query)`, the code scans every definition and every preset name with `matchesSearch`, then checks `d !in found` against a `List` for each definition. That is a second full catalog scan plus O(definitions × matches) list membership checks on every query, and preset names are folded again even when unchanged.

**Fix:** Have `EffectCatalog.search` return name matches and preset matches from one pass, or expose a precomputed preset-name index. Use a `HashSet<String>` of matched ids for deduplication, and pre-fold preset names when parsing.

**Impact:** Medium–high: removes a full definition/preset scan and the quadratic membership check from each keystroke.

**Effort:** S

---

## 8. Stop appending the canonical name to the alias list during translation

**File:line:** `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:156`

**Problem:** Translation sets `aliases = (translated aliases + existing aliases + name).filter { ... }.distinct()`. The canonical `name` is already checked separately by search and rank, so this duplicates it in every tile’s alias list. Alias lists grow with each translation and `distinct()` allocates on every catalog translation, while `search()` and `searchRank()` iterate the enlarged list for every query.

**Fix:** Keep only localized/legacy alternate names in `aliases`; match/rank the canonical name separately. If old names must remain searchable, store them once in a separate immutable list and pre-fold it.

**Impact:** Medium: fewer aliases to iterate and rank, less translation allocation, and no duplicate name checks per query.

**Effort:** S

---

## 9. Sort the description-match bucket with a precomputed key

**File:line:** `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:69`

**Problem:** `rest.filter { ... }.sortedBy { it.name.lowercase() }` evaluates the selector on every comparison, so a broad query that produces many description matches allocates a lowercase string O(k log k) times. The same pattern appears for category listings at `EffectBrowser.kt:477`.

**Fix:** Add an immutable `sortName = name.lowercase(Locale.ROOT)` to the definition/tile, or decorate once with `map { it to it.name.lowercase() }` and sort the pairs. Use the precomputed key in both search and category sorting.

**Impact:** Medium: removes thousands of temporary strings per large result set and makes sorting allocation-free.

**Effort:** S

---

## 10. Build media search fields when MediaStore is scanned

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/MediaTab.kt:299` (model at `shared/kotlin/app/absentmotion/media/MediaLibrary.kt:237-261`)

**Problem:** `matchesSearch(query, it.name, it.album)` normalizes every media name and album on the first query and relies on the global folded cache for later queries. A large library has thousands of entries, many sharing an album, so album strings are folded repeatedly and the 4096-entry global cache can evict names between searches.

**Fix:** Add folded `searchText` (or `foldedName` + `foldedAlbum`) to `DeviceMedia` while `deviceMedia()` runs on `Dispatchers.IO`; fold each album once while scanning. Add a `matchesFolded(queryWords, fields)` path that skips normalization.

**Impact:** High for the first search after launch/media refresh, medium thereafter; removes UI-thread normalization of the whole library.

**Effort:** M

---

## 11. Filter media off the composition thread

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/MediaTab.kt:299`

**Problem:** The `remember(media, album, query)` block runs during composition on the main thread. Debouncing limits how often it runs, but every settled query still scans and folds the entire media list on the frame that renders the search field, which can drop frames on libraries with thousands of items.

**Fix:** Move filtering into a `produceState`/`LaunchedEffect` keyed by `(media, album, debouncedQuery)` on `Dispatchers.Default`. Keep the previous result list until the new one is ready, and show the existing empty-state logic from the last completed query.

**Impact:** High for large libraries: removes the full-library scan from the main thread and prevents typing jank.

**Effort:** M

---

## 12. Remember the desk folder grouping

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskFolders.kt:76`

**Problem:** When a desk library is searching, `groupByFolder(items, query, roots, file, texts)` is called directly inside the `LazyGrid` content lambda. The grouping filters every item and groups by `File`, and the content lambda can be re-invoked on recomposition, scroll/measure updates, hover changes, and theme changes, repeating the same result for an unchanged query.

**Fix:** Compute the groups with `remember(items, query, roots) { groupByFolder(...) }` before `DeskGrid`, and pass the stable list into the grid. Keep `file`/`texts` functions stable or capture only stable values so the memo is not invalidated accidentally.

**Impact:** Medium–high: avoids repeated full-library grouping during unrelated UI updates.

**Effort:** S

---

## 13. Resolve each item's file once in folder grouping

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskFolders.kt:36-39`

**Problem:** `groupByFolder` calls `file(it)` once to build `parents` and again to build `groups`. For desk media the lambda is `File(platform.libraryFilePath(it.uri))`, so URI-to-path resolution runs twice per item per search. Folder names are also folded again by `matchesSearch` when checking `parents.keys` and are used in the final sort.

**Fix:** Build one `(item, file, parent, foldedTexts)` tuple list in a single pass, reuse the `File`/parent for both groupings, and precompute the folder sort key. Resolve `libraryFilePath` for each URI only once per library revision.

**Impact:** Medium: halves URI/path resolution and File allocation during media/audio search.

**Effort:** M

---

## 14. Precompute desk media/audio search fields instead of building arrays per item

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskMedia.kt:63,102`

**Problem:** The `texts` lambdas allocate `arrayOf(it.name, it.album)` for media and `arrayOf(it.title, it.name)` for audio for every item, on every `matchesSearch` call. Those arrays are then spread into the vararg parameter, adding another allocation layer to the hottest part of desk search.

**Fix:** Add a folded search string to `DeviceMedia`/`DeviceAudio` at load time and pass a function returning that precomputed string. Use a non-vararg `matchesSearch` overload for the indexed case.

**Impact:** Medium: removes two arrays and repeated field folding per item per query.

**Effort:** S

---

## 15. Remember the opened-folder prefix filter

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskFolders.kt:86`

**Problem:** When a folder is open (and the query is blank), `items(items.filter { file(it).startsWith(base) })` runs in the grid content on every recomposition. It resolves a `File` for every item and performs a path-prefix check, even though neither the folder nor the item list changed. Hover, context-menu, and selection updates can trigger it.

**Fix:** Wrap the filter in `remember(current, items)`, or maintain a `parent folder -> items` index when the library is loaded and look up the current folder directly.

**Impact:** Medium: avoids repeating path resolution for the whole library during ordinary folder browsing.

**Effort:** S

---

## 16. Build the album list and name map once per media revision

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/MediaTab.kt:311,317`

**Problem:** The album button calls `media.firstOrNull { it.albumId == album }` on every composition, scanning the full media list even when the album popup is closed. Opening the popup calls `media.distinctBy { it.albumId }` inside composition, rebuilding the album list on each recomposition while the popup is open.

**Fix:** `remember(media)` an `albumId -> album` map and a de-duplicated album list. Read the current name from the map and render the popup from the cached list.

**Impact:** Low–medium: removes a full-list scan from the media tile header and repeated album de-duplication.

**Effort:** S

---

## 17. Use background filtering for the inline AudioTab list

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/AudioTab.kt:111` (background variant at `AudioTab.kt:231-232`)

**Problem:** The inline sound list does `remember(sorted, query) { sorted.filter { matchesSearch(...) } }` on the main thread. The sound-browser dialog already filters the same `DeviceAudio` fields in a `produceState` on `Dispatchers.Default`, so the inline path is the inconsistent, jank-prone one on large audio libraries.

**Fix:** Move the inline list to the same `produceState`/`Dispatchers.Default` pattern keyed by `(sorted, query)`, or factor the background search into a shared helper used by both the inline tab and the dialog.

**Impact:** Medium: removes main-thread filtering of the audio library and makes both sound lists behave consistently.

**Effort:** S

---

## 18. Debounce the font query before `arrange`

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/FontBrowser.kt:118-127,146`

**Problem:** The font `BasicTextField` writes `search` on every character, and the `remember(... search ...)` block runs `GoogleFonts.arrange` synchronously during composition. `arrange` filters imported, app, and device entries, filters roughly two thousand Google families, computes labels, and may sort the result. A single keystroke therefore does the whole font search on the main thread.

**Fix:** Use `debounced(search.orEmpty(), 150)` for the `arrange` input while keeping the raw text in the field. Compute the arrangement in a `produceState` on `Dispatchers.Default` if it still shows up in traces.

**Impact:** High: reduces full font search from one run per character to one run per settled query.

**Effort:** S

---

## 19. Cache the localized `FontName.label`

**File:line:** `shared/kotlin/app/absentmotion/fonts/FontName.kt:9-10`

**Problem:** `label` is a getter that calls `AppText.get` with string formatting and a weight-resource lookup on every access. `GoogleFonts.arrange` accesses it for every font entry through `matchesSearch(query, it.name.label, ...)`; the font grid accesses it again per row; alphabetical sorting can access it per comparison. These are resource lookups and string allocations on the search hot path.

**Fix:** Store a precomputed display label (and a folded label) on `FontEntry` when the entry is constructed, or cache it in `FontName` keyed by the app language. Search should use the folded family/name, not the formatted weight label.

**Impact:** Medium–high: removes hundreds of resource lookups and formatted strings per query and per grid render.

**Effort:** S

---

## 20. Precompute normalized Google family keys

**File:line:** `shared/kotlin/app/absentmotion/fonts/GoogleFonts.kt:56,87-91`

**Problem:** `key(value) = value.lowercase().filter { it.isLetterOrDigit() }` allocates a new string for every app, device, and Google family during each `arrange` call. It is used to build `appKeys`, filter `deviceShown`, build `deviceKeys`, and filter every Google family. The same families are re-keyed on every font-search keystroke.

**Fix:** Add an immutable `searchKey` field to `GoogleFamily` at parse time and to `FontEntry` at construction. Use those fields for deduplication and comparison instead of calling `key()` inside the query path.

**Impact:** Medium: removes thousands of temporary strings per Google-font query and speeds up set construction.

**Effort:** S

---

## 21. Hoist dedupe and category filtering out of `arrange`

**File:line:** `shared/kotlin/app/absentmotion/fonts/GoogleFonts.kt:85-92` (category prefilter at `FontBrowser.kt:126`)

**Problem:** Every query rebuilds `appKeys`, `deviceShown`, `deviceKeys`, and a category-filtered Google list. Even when the source is `Imported` or `App` and remote results are not needed, the code still builds the app/device key sets. `FontBrowser` also creates `google.filter { category ... }` before `arrange`, so the Google list is scanned twice per query.

**Fix:** Cache the dedupe key sets and the category-filtered Google list keyed by `(app, device, google, categories)`. Pass those stable inputs into `arrange`, and skip set construction entirely for source filters that never show remote results.

**Impact:** Medium: removes three set builds and two Google scans per font-search keystroke.

**Effort:** M

---

## 22. Separate the base local catalog from query filtering

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/FontBrowser.kt:119-126`

**Problem:** `kept()` filters the full `FontCatalog.entries` by categories and language, optionally sorts it alphabetically, and wraps imported/device names in new `FontEntry` objects on every query. Categories, language, sorting, and the underlying lists do not change while the user types, but all of that work is redone for every character.

**Fix:** `remember(revision, categories, language, sorting)` the base filtered/sorted imported, app, and device lists and the `FontEntry` wrappers. Apply only the query match in the per-keystroke path, then concatenate the cached lists.

**Impact:** High: removes repeated category/language filtering, alphabetical sorting, and wrapper allocation from each font-search keystroke.

**Effort:** M

---

## 23. Replace per-result `localFile` probing with a cached availability map

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/FontBrowser.kt:161-162`

**Problem:** Each visible font result starts `produceState` and dispatches `library.localFile(entry.name.xml)` on `Dispatchers.IO` to decide whether to show the download icon. When the result list changes, those items leave and re-enter composition, so the same `localFile` probes (path/bundled/system checks) are dispatched again for the same fonts.

**Fix:** Build a `needsDownload`/availability map once per `FontLibrary` revision from the font index, and read it synchronously in the row. Only fall back to the IO probe for entries missing from the index.

**Impact:** Medium–high on desktop/wide grids: eliminates repeated IO jobs and file probes during query churn.

**Effort:** M

---

## 24. Cache `FontName.xml`

**File:line:** `shared/kotlin/app/absentmotion/fonts/FontName.kt:7-8`

**Problem:** `xml` is a computed getter that builds a new string and escapes the family each time it is read. It is used as the `LazyGrid` item key, the `produceState` key, the favourite membership key, the click target, and the preview input. Those reads happen repeatedly for every visible row, and `escape()` performs a per-character loop plus `%02X` formatting for special characters.

**Fix:** Make `xml` a cached/lazy value per `FontName`, or store the encoded name on `FontEntry` at construction. Prefer the `FontName` object itself as a grid key where the string form is not required.

**Impact:** Medium: removes repeated string building and escaping from font-grid composition and key comparisons.

**Effort:** S

---

## 25. Rank Google font matches instead of scanning and appending raw order

**File:line:** `shared/kotlin/app/absentmotion/fonts/GoogleFonts.kt:90-92`

**Problem:** The remote path filters every Google family with a substring match, then appends the survivors after all local results in metadata order. Broad queries materialize the whole matching set, and there is no exact/prefix relevance ordering even though the local catalog gets source and category ordering. Search quality and result-list size are both left to the raw metadata order.

**Fix:** Precompute a folded family name and prefix buckets in `GoogleFamily`, then score exact match, word-start match, and substring match in that order; cap the initial result set and keep the remainder behind a “more” section. Apply the existing category/dedupe filters before scoring.

**Impact:** Medium: better relevance and a smaller list to filter/compose for broad queries.

**Effort:** M

---

## 26. Debounce and memoize community filtering

**File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:428`

**Problem:** `communityMatches(itemsOf(category), browse.query, ...)` is called inline in composition for every pager page. `browse.query` changes on every character, and `beyondViewportPageCount = 1` means neighboring pages also run the full filter and sort. The result list is recreated even when only an unrelated parent state (selection, counts, pager scroll) changes.

**Fix:** Use a debounced query for filtering, hoist `remember(stableCategoryItems, debouncedQuery, sort, include, exclude)` to the page level, and pass the stable result into `CommunityItemsPage`. Keep the raw query for the text field.

**Impact:** High: avoids multiple full-index filters and sorts per keystroke and per unrelated recomposition.

**Effort:** S

---

## 27. Precompute a folded community haystack and stop `tags.toTypedArray()`

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:665-667`

**Problem:** For every item and every query, `matchesSearch` is called with the title, creator, and a freshly allocated `Array` from `item.tags`. `matchesSearch` then maps and folds each field. The same `tags` list is scanned again for `containsAll(include)` and `none { it in exclude }`.

**Fix:** At `parseCommunityIndex` time, store one folded `searchText` containing title, creator, and tags, or separate folded title/creator/tag strings. Match query words against that single haystack, and keep the raw tag list only for include/exclude set logic.

**Impact:** High: removes one array allocation, four-plus field mappings, and repeated tag folding per item per query.

**Effort:** M

---

## 28. Store `addedAtMs` during index parsing

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:670`

**Problem:** `sortedByDescending { communityAdded(it.added) }` calls `Instant.parse` (then `LocalDate.parse` and `atStartOfDay`) from the comparator. The selector is evaluated on every comparison, so a 500-item list performs roughly 9,000 date parses per sort; malformed values also allocate parser exceptions. This runs on every query, sort change, and tag filter.

**Fix:** Parse `added` once in `parseCommunityIndex` into `addedAtMs: Long?` (nulls last), and sort by that field. Keep the string only for display, and reuse the timestamp for day grouping.

**Impact:** High for large indexes: removes thousands of parser calls and exception allocations per keystroke.

**Effort:** S

---

## 29. Cache the title `Collator` and precompute title keys

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:672-673`

**Problem:** `Collator.getInstance(locale)` is constructed on every title-sorted call, which is expensive and locale-dependent. The comparator then evaluates `a.title.ifEmpty { a.name }` and `b.title.ifEmpty { b.name }` on every comparison, allocating/choosing a display title inside the sort.

**Fix:** Cache one `Collator` per locale in a process map (or remember it in the browse state) and precompute the comparison title once per item. Use `sortedWith(compareBy(collator) { it.sortTitle })` or decorate once before sorting.

**Impact:** Medium: removes repeated collator construction and per-comparison fallback work from A–Z sorting.

**Effort:** S

---

## 30. Pass stable per-category lists to the tag memo

**File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:411,165`

**Problem:** `itemsOf(category)` filters `current.items` into a new list on every composition of the header and every page. `CommunityBrowseControls` uses `remember(items) { items.flatMap { it.tags.distinct() }...toSortedMap(Collator) }`, so the new list identity invalidates the tag index every time and rebuilds all tag counts and the sorted map, even when the items did not change.

**Fix:** `remember(current.items)` a `byKind` map and stable `all`/per-category lists, then pass those references to the header and pages. Derive tag counts from the stable list or from a precomputed per-category tag index.

**Impact:** Medium–high: stops repeated tag-index construction and list allocation during pager scroll, selection, and count refresh.

**Effort:** S

---

## 31. Remember day grouping and parse each community date once

**File:line:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:730` (parsing at `Community.kt:683-684`)

**Problem:** `communityDays(items, ZoneId.systemDefault())` is called inside the `LazyGrid` content lambda. It parses `added` once with `Instant.parse` at line 683 and again through `communityAdded` at line 684, then sorts and groups the entire list on every recomposition. Selection, count refresh, pager offset, and theme changes all trigger it even when the search result is unchanged.

**Fix:** `remember(items, zone) { communityDays(items, zone) }`, use the precomputed `addedAtMs` from point 28 to avoid both parses, and group the already-sorted list instead of sorting it again.

**Impact:** Medium: removes O(n log n) parsing/sorting and a duplicate parse per item from unrelated recompositions.

**Effort:** S

---

## 32. Match and rank community results in one pass, with a fast path for unfiltered lists

**File:line:** `shared/kotlin/app/absentmotion/library/Community.kt:665-673`

**Problem:** The function always iterates every item, calls `matchesSearch` even when `query` is blank (where it can only return true), scans `tags` for include/exclude, and then sorts the entire filtered list by date or title. There is no relevance ranking, so an exact title match can be buried below a newer item that matched only a tag. For an unfiltered list, the filter pass and sort are pure overhead.

**Fix:** When query is blank and include/exclude are empty, return the pre-sorted index order directly. Otherwise fold matching and scoring into one pass (exact title, title prefix, word start, tag match) and sort by `(score, addedAtMs)` or `(score, titleKey)`; use a bounded top-N if the UI only needs the first screenful.

**Impact:** Medium: removes a redundant full scan for the common unfiltered case and improves relevance while keeping sorting cost bounded.

**Effort:** M

---

## 33. Segment or enlarge the global folded-text cache

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/SearchField.kt:50-58`

**Problem:** One access-ordered `LinkedHashMap` capped at 4096 entries serves effects, font labels, media names/albums, community titles/tags, and descriptions, and every lookup is wrapped in a global `synchronized` block. A large media or community library can evict effect and font entries between queries; filters running on `Dispatchers.Default` also serialize on this lock.

**Fix:** Give each dataset its own folded-text index sized to its content (or store folded fields on the item as in the media/community points above). Use a `ConcurrentHashMap` without an LRU for immutable dataset strings, and keep the synchronized LRU only for ad-hoc UI strings.

**Impact:** High for large libraries: prevents cache thrash and lock contention, keeping repeated searches allocation-light.

**Effort:** M

---

## 34. Remove the eager field list in `matchesSearch`

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/SearchField.kt:68-72`

**Problem:** `val fields = texts.map(::folded)` allocates a list and folds every supplied field before checking any word. If the first query word misses, all remaining fields were still folded; the vararg call also creates an array at every call site. This runs for every candidate in effect, media, font, and community search.

**Fix:** Iterate words and fields by index, folding a field lazily only when it is needed, and return false as soon as a word has no matching field. Add overloads for a single string, an array, or a `List` to avoid vararg arrays and the intermediate list.

**Impact:** Medium: removes one list and several fold calls per candidate, especially for multi-field fallback matches.

**Effort:** S

---

## 35. Use a script-aware folding fast path

**File:line:** `shared/kotlin/app/absentmotion/ui/editor/SearchField.kt:54-57`

**Problem:** Any string containing a non-ASCII character goes through `Normalizer.normalize(..., NFD)`, a regex mark strip, and `lowercase(Locale.ROOT)`. Most Cyrillic, Greek, CJK, Arabic, and Hebrew strings have no decomposable marks, so the normalization and regex work is wasted. Effect aliases and community metadata are localized into 24+ languages, so these strings are common even in English sessions.

**Fix:** Fast-path ASCII and Latin-1 strings, and only run NFD when the string contains characters in known decomposable ranges. Replace the regex with a single-pass mark check/strip, or pre-fold localized aliases and community fields at import time using the same helper.

**Impact:** Medium: reduces per-string normalization cost for non-English catalogs and community content.

**Effort:** S
