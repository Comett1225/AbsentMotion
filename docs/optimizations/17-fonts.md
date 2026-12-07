# Font loading, shaping and font cache

1. **Share one `FontLibrary` per process instead of constructing it in composables**
   - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:42-46`; construction sites `shared/kotlin/app/absentmotion/ui/theme/UiFont.kt:58`, `shared/kotlin/app/absentmotion/ui/editor/TextEditor.kt:94`, `shared/kotlin/app/absentmotion/ui/editor/CaptionsSheet.kt:154`.
   - **Problem:** every instance creates three directories and runs `unicodeMapsOnce()` under the global `ImportLock` in its constructor. Composables create fresh instances, so the same disk scan and prefs reads run repeatedly and can block the main thread.
   - **Fix:** make the library an application-scoped singleton initialized on `Dispatchers.IO`; guard `unicodeMapsOnce` with a process-wide `AtomicBoolean` and move the marker check out of the constructor.
   - **Impact:** high. **Effort:** M.

2. **Cache the bundled asset index instead of re-listing assets per library**
   - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:47-51`.
   - **Problem:** `bundledNames` calls `AssetManager.list("fonts")` and then `list("fonts/$folder")` for every folder, once per `FontLibrary` instance. Each call is an AssetManager binder round trip and the result is identical for the app.
   - **Fix:** build a process-wide `Map<String, Set<String>>` once (or prefetch it in the singleton), and return the immutable set from `bundledNames`.
   - **Impact:** medium. **Effort:** S.

3. **Build the system font index once and stop duplicating enumeration**
   - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:96-101` and `113-116`.
   - **Problem:** `systemFiles` enumerates `/system/fonts`, `/product/fonts` and `SystemFonts.getAvailableFonts()`, then calls `systemFontFamily()` for every file. `collectionFaces` calls `SystemFonts.getAvailableFonts()` again and groups all faces. Every `FontLibrary` instance repeats this work.
   - **Fix:** create a shared `SystemFontIndex` object that enumerates once and lazily builds both family→files and file→faces views; reuse it from `deviceFonts()`, `choices()` and `systemFont()`.
   - **Impact:** high. **Effort:** M.

4. **Memoize `localFile` resolution per name and revision**
   - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:157-168`.
   - **Problem:** each call walks `bundledAsset` (string candidates), checks `cachedFile(...).isFile`, calls `systemFont()` (face list plus locale), then probes three hard-coded `/system/fonts` paths. `prepareText` reaches this for every text layer on every preparation.
   - **Fix:** store resolved and negative results in a `ConcurrentHashMap<String, File?>` keyed by `font.xml`, invalidated by `revision`; do the actual resolution once on `Dispatchers.IO`.
   - **Impact:** high. **Effort:** M.

5. **Memoize `renderFile` output and the Unicode-copy target**
   - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:169-178`.
   - **Problem:** every call repeats `localFile()`, builds a `path:length:lastModified` key, stats the cached Unicode copy with `takeIf { it.isFile }`, and increments the `fileLookups` volatile even on a hit. The 64-entry map is also cleared wholesale.
   - **Fix:** cache `(sourceFile, unicodeFile)` by font name and source stamp; compute the cache filename hash only when the source stamp changes; make `fileLookups` debug-only and non-volatile.
   - **Impact:** high. **Effort:** M.

6. **Probe the Typeface cache before doing file work**
   - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:186-194`.
   - **Problem:** `renderFile(name)` and the stamp concatenation at lines 188-189 run before the cache lookup at line 190. A pure cache hit still pays the whole `localFile` stat chain, and a miss additionally calls `fontIndex()` inside the builder.
   - **Fix:** add a fast path `faces[name]` keyed by name plus a font revision epoch; only resolve `renderFile`/`fontIndex` and rebuild the stamp on a miss.
   - **Impact:** high. **Effort:** S.

7. **Replace the clear-all Typeface cache with an LRU plus revision epoch**
   - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:182` and `200-201`.
   - **Problem:** when `faces.size > 128` the entire map is cleared. Weight/italic variants of a few families exceed 128 quickly, so fonts still in use are re-decoded and previously failed fallbacks are forgotten.
   - **Fix:** use an access-ordered LRU sized by entries or estimated bytes, evict the least recently used entry, pin the current scene's fonts, and clear only on a revision-epoch change.
   - **Impact:** medium. **Effort:** M.

8. **Stop recomputing locale and candidate face lists in `systemFont`/`fontIndex`**
   - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:118-132` (locale at 123, `minByOrNull` at 129, `fontIndex` at 132).
   - **Problem:** the locale is computed on every call (`currentLanguage()` reads prefs on API < 33), the cache key includes that locale, and each miss builds and sorts all faces. `fontIndex()` calls `systemFont()` and `localFile()` again.
   - **Fix:** resolve the locale tag once per library, precompute a `(family, weight, italic) → (file, ttcIndex)` map when the system index is built, and have `fontIndex()` consult it.
   - **Impact:** medium. **Effort:** M.

9. **Extract bundled assets once at startup and avoid the PackageManager check per access**
   - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:137-156`.
   - **Problem:** the first use inside composition or the engine does a synchronized temp-file copy and rename. `builtinCurrent` calls `getPackageInfo()` and, after an app update, deletes every builtin file; each new `FontLibrary` repeats the check.
   - **Fix:** extract bundled fonts on app startup/IO (or open the asset descriptor directly with `Typeface.Builder`), cache the extracted file per asset, and keep the package stamp in a process-wide static checked once.
   - **Impact:** high. **Effort:** M.

10. **Avoid SHA-256 plus `"%02x".format` for every cache filename**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:94-95`, used from `cachedFile` at lines 95, 174 and 221.
    - **Problem:** each `cachedFile` call hashes the full font name and formats 32 bytes with `String.format`, creating 32 intermediate strings. `choices()` performs nine of these per invocation, and UI code calls it on font/revision changes.
    - **Fix:** memoize the digest per name in a `ConcurrentHashMap` and convert bytes with a hex lookup table or a manual loop; alternatively derive the cache key from `FontName` fields without hashing.
    - **Impact:** medium. **Effort:** S.

11. **Cache `choices()` per font and revision**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:204-227` (filters at 219-220, nine `cachedFile` probes at 221, face construction at 222-224).
    - **Problem:** every call filters `bundledNames`, scans all `FontCatalog` entries, probes nine cache names with hash plus stat, and builds a `Font.Builder` for every system font file. It is recomputed from `produceState` on each font/download change.
    - **Fix:** memoize `FontChoices` keyed by `font.xml`, `revision` and the face-info stamp; compute on IO and derive system weights from metadata already in the shared system index instead of rebuilding faces.
    - **Impact:** medium. **Effort:** M.

12. **Stream ZIP imports instead of buffering the archive and every font**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:231-239`; `shared/kotlin/app/absentmotion/fonts/FontFile.kt:27-51`.
    - **Problem:** `read(uri, MAX_ZIP_BYTES)` holds up to 50 MB of archive, `zipFonts` materializes every decompressed font in `found` (up to 50 MB total), and only then does `store()` process them. Peak memory is archive plus all entries plus per-font parsing copies, which can OOM low-memory devices.
    - **Fix:** iterate `ZipInputStream` and pass each entry to `store()` as a temporary file, deleting it after processing; keep per-entry and total caps but never hold all font byte arrays at once.
    - **Impact:** high. **Effort:** L.

13. **Deduplicate imports by size and digest instead of reading every existing font**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:258-261`.
    - **Problem:** for each incoming font, the code lists the imported directory and runs `file.readBytes().contentEquals(bytes)` for every file with a matching size. Importing a 50-font ZIP against N existing fonts reads up to N × 32 MB from disk.
    - **Fix:** persist a `(size, SHA-256)` index for imported fonts, compare size then digest, and only read a file once when a size match needs a digest; update the index inside `store()`.
    - **Impact:** high. **Effort:** S.

14. **Validate an imported font once, not three times**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontFile.kt:92`; `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:267` and `292`; `shared/cpp/text.cpp:1348-1353`.
    - **Problem:** `checkedFont` calls `engineOpensFont`, which copies the whole byte array with `SkData::MakeWithCopy` and builds every face of a TTC. `store()` then builds another `Typeface` from the temporary file, and the download path calls `checkFont` again.
    - **Fix:** use `SkData::MakeWithoutCopy`/mmap or a header-only validation in `FontOpens`, reuse the `Typeface` built during `store()`, and remove the extra `checkFont` from the download path.
    - **Impact:** medium. **Effort:** M.

15. **Invalidate font caches when an imported font is deleted**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:84-91`; caches at lines 169, 182 and 204.
    - **Problem:** `deleteImported` removes the file and prefs entries but leaves `faces[name]`, `unicodeCopies` and `faceInfo` entries for the deleted font. Native Typefaces and font data stay alive, and `renderFile` can keep returning a cached Typeface until the 128-entry clear.
    - **Fix:** add `invalidate(name)` that removes the name from `faces`, `faceInfo`, `unicodeCopies`, deletes the derived Unicode copy, and bumps `revision`; call it from `deleteImported`.
    - **Impact:** medium. **Effort:** S.

16. **Pre-index bundled files instead of building candidate strings in `BundledFonts.pick`**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/BundledFonts.kt:8-13`.
    - **Problem:** every call builds two candidate paths, including `Folder-Folder-null.ttf` for weights other than 400/700, and the non-exact fallback filters all bundled names and scans them with `minByOrNull`. It is called from `localFile`/`renderFile` for every text layer.
    - **Fix:** build once `Map<folder, Map<styleKey, asset>>` from `bundledNames`, normalize a requested weight to the nearest available face, drop the `null` candidate, and look up by `(folder, weight, italic)`.
    - **Impact:** high. **Effort:** S.

17. **Store `FontName.xml` instead of rebuilding and escaping it on every access**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontName.kt:7-8`, escaping at line 19.
    - **Problem:** the getter runs `escape()` over the family and concatenates a new string every time. This string is used as a map key, Compose list key, favourites membership test and cache key, so it is allocated repeatedly during scrolling and text preparation.
    - **Fix:** make `xml` a `by lazy` property (or compute it once in the class body) and keep `parse`/format symmetric; the data class remains copyable with a recomputed value.
    - **Impact:** medium. **Effort:** S.

18. **Memoize parsed `FontName` in hot lookup paths**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontName.kt:26-33`; callers `android/src/main/kotlin/app/absentmotion/fonts/TextLayout.kt:61`, `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:158` and `188`.
    - **Problem:** `parse` allocates a `HashMap`, splits with the `Next` regex and decodes escapes for the same font string on every `localFile`, `typeface` and layout call. Text preparation reparses the same names per layer per frame.
    - **Fix:** add a bounded process-wide `ConcurrentHashMap<String, FontName>` memo, or change the internal APIs to accept `FontName` once and pass it down instead of reparsing XML.
    - **Impact:** medium. **Effort:** S.

19. **Keep the parsed Google font list in memory and stop per-font blocking fetches**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/GoogleFonts.kt:76-82`; `shared/kotlin/app/absentmotion/library/Importer.kt:500`.
    - **Problem:** `load()` rereads and reparses the cached JSON on every call. The importer calls `googleFonts()` inside `runBlocking` for each missing font, so a project with many missing fonts repeats file reads, JSON parsing and potentially network requests per font while blocking.
    - **Fix:** cache the parsed `List<GoogleFamily>` in `GoogleFonts` keyed by cache path and modification time; load it once per import session and pass a pure lookup lambda to the importer instead of `runBlocking` per font.
    - **Impact:** high. **Effort:** M.

20. **Read font tables as slices instead of copying every table**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontFile.kt:119-125`; `339-364`.
    - **Problem:** `tables()` copies each table with `copyOfRange`. `withUnicodeCmap` calls `tables(font)` for the cmap lookup and again inside `withTable`, and `sfnt` then copies every table into the output. A 32 MB font can be held in three full copies at once.
    - **Fix:** make `Table` hold `(offset, length)` views over the source array and copy only the tables that are rewritten; have `withUnicodeCmap` reuse one table-directory parse and pass the cmap slice to `cmapFormat4`.
    - **Impact:** high. **Effort:** M.

21. **Replace format-12 range enumeration with binary search**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontFile.kt:229-230`.
    - **Problem:** every `cmapGlyph` call for a format-12 subtable allocates a list of all group offsets (up to 65,536 ints) and scans it linearly. CJK fonts contain large group arrays, and uppercase checks/imports call this repeatedly.
    - **Fix:** binary-search the sorted group records directly with `u32` reads and no intermediate list; reuse a small lookup object per cmap instead of rebuilding group offsets per glyph.
    - **Impact:** high. **Effort:** S.

22. **Remove per-record set allocation and linear segment scans in cmap format 4**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontFile.kt:166-189`, `306`, `333-335`.
    - **Problem:** `unicodeMapped` allocates `setOf(1, 10)` for every encoding record; `unicodeGlyph` builds filtered ranges and calls `cmapGlyph` per candidate; `cmapGlyph` scans segments linearly and `cmapCodes` builds a boxed `HashMap<Int, Int>` with a 0x20000 budget.
    - **Fix:** precompute encoding subtable offsets once, binary-search format-4 segments, use a primitive `SparseIntArray`/`IntArray` pair for codes, and replace the set with direct platform/encoding comparisons.
    - **Impact:** medium. **Effort:** M.

23. **Compute uppercase-only once per face instead of opening the file per preview**
    - **Evidence:** `shared/kotlin/app/absentmotion/fonts/FontFile.kt:234-241`, `333-335`.
    - **Problem:** every browser preview calls `uppercaseOnly`, which opens a `RandomAccessFile`, reads the cmap, and performs 52 `unicodeGlyph` calls, each rescanning encodings. The cache clears entirely at 128 entries, and line 239 does two glyph lookups per letter range.
    - **Fix:** compute the flag when the font is loaded/imported and store it with `FontFace` in `info()`; inspect the cmap once for `'A'` and `'a'` using a single glyph lookup each; use an LRU instead of `clear()`.
    - **Impact:** medium. **Effort:** M.

24. **Key prepared text by identity plus explicit settings, not a deep XmlNode hash**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/fonts/TextLayout.kt:13-20`, `52-54`; `shared/kotlin/app/absentmotion/model/XmlNode.kt:33-46`.
    - **Problem:** `TextInput` is a data class containing the whole `XmlNode`, a `Typeface` and a `LocaleList`. Its `hashCode` walks the node's name, attrs, children and text on every text layer every frame, and equality can deep-compare different nodes.
    - **Fix:** key the cache by node identity (`===` or an identity hash) plus a compact settings record (font xml, weight, variation, spacing, wrap width, font stamp); exclude `XmlNode` and `Typeface` from data-class equality.
    - **Impact:** high. **Effort:** S.

25. **Resolve typeface, file and index once per layer per preparation**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/fonts/TextLayout.kt:49-54`.
    - **Problem:** each call performs `typeface(layer.font)`, `renderFile(layer.font)` and `fontIndex(layer.font)` separately. Each repeats `localFile`, system font and locale work, even when the layout cache is hit.
    - **Fix:** add `FontLibrary.resolveForText(name)` returning a cached record `(typeface, file, ttcIndex, fellBack)` keyed by name plus the resolved file stamp; use that record for both the cache key and internal lookups, invalidated on `revision`.
    - **Impact:** high. **Effort:** M.

26. **Make prepared-text caches revision-aware and multi-scene**
    - **Evidence:** `android/src/main/kotlin/app/absentmotion/fonts/TextLayout.kt:16-31`.
    - **Problem:** `lastPrepared` remembers only one scene, so alternating preview/export or thumbnail scenes thrashes it. Neither `lastPrepared` nor `preparedTexts` is cleared on a font download/import, while `TextInput` contains the old `Typeface`, so stale layouts survive a font change.
    - **Fix:** clear both caches on `FontLibrary.revision`; keep a small LRU of scene node identity to prepared tree (2–4 entries); include a font epoch in `TextInput` rather than the `Typeface` object.
    - **Impact:** medium. **Effort:** S.

27. **Reuse one ICU `SkUnicode` per shaping context**
    - **Evidence:** `shared/cpp/text.cpp:254`, also `1066`.
    - **Problem:** `paragraph()` constructs `SkUnicodes::ICU::Make()` for every paragraph, including every line and every `Natural()`/`Spread()` measurement. That initializes ICU line and word breakers repeatedly, and `EmojiRuns` allocates another code-point vector per call.
    - **Fix:** expose a process-wide thread-safe `const sk_sp<SkUnicode>& Unicode()` singleton, pass it to every `ParagraphBuilder`, and reuse it in `WordBreaks`/`EmojiRuns`.
    - **Impact:** high. **Effort:** M.

28. **Lay out the block once instead of building a paragraph per line plus measurement paragraphs**
    - **Evidence:** `shared/cpp/text.cpp:272-297`, `316`, `328`, `443`, `451`, `501`.
    - **Problem:** `Natural()` builds a full paragraph per overflow/spread check, `Spread()` calls `Natural()` per line, `Respace`/`Rewrapped` rebuild paragraphs, and `Stack()` then builds one paragraph per line. A justified wrapped block can shape three to four times per line.
    - **Fix:** derive widths from the already-built paragraph's `LineMetrics`/`getLineWidth`, compute justify spacing from those measurements, and build one block paragraph (keeping per-line paragraphs only for differently styled lines) with each line's paragraph cached.
    - **Impact:** high. **Effort:** L.

29. **Remove the per-call stat and lock copy in `TextFace`**
    - **Evidence:** `shared/cpp/text.cpp:110-150` (stat at 111-125, cached copy at 135-142).
    - **Problem:** every layout call stats the font file (`_wstat64`/`stat`), builds a new stamp string, takes a mutex and copies the `Cached` struct (axis vector plus `sk_sp`) even on a cache hit. This happens per text layer per frame.
    - **Fix:** cache by path and TTC index only, invalidate via an explicit engine font revision set from Kotlin on download/import, memoize the resolved face in `TextLayout`, and return a `const` reference instead of copying the cached value.
    - **Impact:** high. **Effort:** M.

30. **Avoid rebuilding the whole native scene and `TextLayout` for text-only time changes**
    - **Evidence:** `shared/cpp/text.cpp:470-504`; `android/src/main/kotlin/app/absentmotion/engine/EngineThread.kt:627-650`; `pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:461-465`.
    - **Problem:** animated spacing/weight calls `setScene` every frame. Native `ParseScene` creates a new `TextLayout`, a new `FontCollection`, a new asset font provider and re-shapes every text layer, even when Kotlin's prepared XML is unchanged for most layers.
    - **Fix:** add a JNI `updateTextTime`/`updateLayerText` path that patches only animated text attributes, or cache `TextLayout` by node identity and reuse its `FontCollection` and paragraphs; diff the Kotlin prepared tree against the installed one.
    - **Impact:** high. **Effort:** L.

31. **Batch glyph painting instead of per-glyph paint, filter and save/restore**
    - **Evidence:** `shared/cpp/text.cpp:1181-1215`.
    - **Problem:** `DrawGlyphs` creates an `SkPaint`, an `SkColorFilter` and often an `SkImageFilter` for every glyph, then calls `canvas->save/concat/restore` per glyph. Animated text redraws every frame, producing thousands of allocations and state changes; the plain color filter is identical for all untinted glyphs.
    - **Fix:** group glyphs by color/tint/blur/alpha bucket and issue one `drawGlyphs` per group with a shared paint and precomputed filter; only fall back to per-glyph transforms when a glyph's matrix differs.
    - **Impact:** high. **Effort:** M.

32. **Build the shown string without quadratic concatenation and bound the paragraph cache by generation**
    - **Evidence:** `shared/cpp/text.cpp:731-745` (concatenation and cache clear at 732).
    - **Problem:** every frame `Pieces()` appends each line to `all` with `+=`, repeatedly growing and copying the string, then splits it again per line. Countup/timecode/textrandomizer generate new content, so `shown` fills to 16 + 2 × lines and is cleared entirely, discarding still-valid paragraphs.
    - **Fix:** reserve the total line length and join once (or keep the joined string in `TextLayout`), and replace `shown.clear()` with a small LRU keyed by line index plus content that retains the base paragraphs.
    - **Impact:** medium. **Effort:** S.

33. **Add a desktop prepared-layout cache and stop serializing the whole scene per text frame**
    - **Evidence:** `pc/src/standins/kotlin/app/absentmotion/fonts/DeskTextLayout.kt:8-27`; `pc/src/standins/kotlin/app/absentmotion/engine/DeskEngineThread.kt:461-465`, `632-633`; `pc/src/main/kotlin/app/absentmotion/pc/engine/DesktopEngine.kt:43-44`.
    - **Problem:** desktop `prepareText` only attaches attributes; when text is timed, `installScene` runs every frame, `DesktopEngine.prepare` recurses the whole node tree, `setScene` serializes the full scene to XML and native code reparses and lays out all text. There is no prepared-layout or prepared-tree cache equivalent to Android's.
    - **Fix:** share the Android prepared-layout cache (at minimum a content+settings cache) in `DeskTextLayout`, add a native incremental text update, and cache the serialized scene XML by node identity so only text attributes are reserialized.
    - **Impact:** high. **Effort:** L.

34. **Do not construct a `FontLibrary` and resolve fonts on the composition thread in `UiFontHost`**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/theme/UiFont.kt:54-59`.
    - **Problem:** `remember(name)` creates a new `FontLibrary(context)` and calls `renderFile` twice (regular and bold) inside composition. Constructor I/O, first-use asset extraction, hashing and Typeface building can all run on the main thread when the UI font changes or on first display.
    - **Fix:** use the shared application `FontLibrary`, resolve the UI font files in `produceState`/`LaunchedEffect` on `Dispatchers.IO`, and keep the previous `FontFamily` until the new one is ready; prefetch on settings change.
    - **Impact:** high. **Effort:** M.

35. **Reduce per-cell font I/O in the browser grid**
    - **Evidence:** `shared/kotlin/app/absentmotion/ui/editor/FontBrowser.kt:161-163`, `306-321`.
    - **Problem:** each visible cell runs `needsDownload` (a `localFile` on IO), `rememberFontFamily` (`resolve`/`renderFile`/`typeface`) and `FontPreview` (`renderFile` plus `uppercaseOnly`) as separate coroutines. Every `downloads` revision restarts all three effects for every visible cell, even when only one font changed.
    - **Fix:** resolve all visible entries in one batched IO pass per revision, pass the results (file/typeface/uppercase flag) down, derive uppercase from the already-loaded typeface, and key cell effects by the font name rather than the global revision flow.
    - **Impact:** medium. **Effort:** M.
