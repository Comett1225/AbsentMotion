# Text Rendering, Effects and Layout — Optimization Audit

Static, read-only review of `shared/cpp/text.cpp`, `shared/cpp/textanim.cpp`, the text draw callers in `shared/cpp/styles.cpp`, and the Android/desktop text preparation plus text model/editor code. Line numbers refer to the current working tree. Impact and effort are engineering estimates, not benchmark results.

## `textanim.cpp` — per-frame effect math

### 1. Cache the built-in scramble character pools
**File:** `shared/cpp/textanim.cpp:294-298`
**Problem:** `Scramble` creates a fresh `std::vector<uint32_t> pool` on every call and, for the six built-in charsets, calls `CodePoints` on a static string literal. `Scramble` runs once per randomizer layer per rendered frame, so even the "letters" preset repeatedly allocates and decodes the same 52 codepoints.
**Fix:** Make the six built-in pools `static const std::vector<uint32_t>` (or constexpr arrays) initialized once, and run `CodePoints(custom)` only for `kCustom`. Keep the fallback to the letters pool when a custom pool is empty.
**Impact:** Medium — removes one allocation and 10–62 UTF-8 decodes per randomizer layer per frame.
**Effort:** S

### 2. Decode each scramble cluster without a substring and vector allocation
**File:** `shared/cpp/textanim.cpp:307-310`
**Problem:** The eligibility loop calls `CodePoints(text.substr(clusters[k].first, ...))[0]` for every cluster. Each iteration allocates a temporary `std::string` and a `std::vector<uint32_t>`, even though `Split(text)` already decoded the whole string and computed character boundaries.
**Fix:** Call `CodePoints(text, &starts)` once, keep the codepoint array, and derive the first codepoint of each cluster from the byte start index (for example by walking `starts` together with `clusters`, or by storing the first codepoint while building the clusters). Do not call `substr` in this loop.
**Impact:** High for long randomizer text — O(n) temporary allocations per frame become O(1).
**Effort:** M

### 3. Precompute rank hashes before sorting in random `Ranks()`
**File:** `shared/cpp/textanim.cpp:166`
**Problem:** The random branch uses `std::stable_sort` with a comparator that evaluates `Mix(seed ^ Mix(a + 1)) < Mix(seed ^ Mix(b + 1))` on every comparison. That is four `Mix` evaluations per comparison, roughly `4·n·log n` hash calls; the same per-index hashes are recomputed for each comparison.
**Fix:** Build a decorated array of `{key, index}` once (`key = Mix(seed ^ Mix(i + 1))`), sort it by `key` with the original index as the tie-breaker, and assign `ranks[order[k]] = k`. That preserves the stable order while computing only `n` hashes.
**Impact:** Medium–High — for 200 characters, roughly 6,000 `Mix` calls drop to 200; used by textrandomizer and random-order transforms.
**Effort:** S

### 4. Remove the repeated `random(step, axis)` call in smooth `Shake()`
**File:** `shared/cpp/textanim.cpp:405-413`
**Problem:** The smooth interpolation path calls `random(step, axis)` twice in one expression — once as the leading sample and once inside the delta. Each `random` performs three `Mix` operations, so the duplicate call wastes three `Mix` operations per axis (nine per glyph) every frame.
**Fix:** Store both samples before interpolating: `const float a = random(step, axis), b = random(step + 1, axis); return a + (b - a) * s;`. Also hoist the `step`/`s` computation out of the three axis calls.
**Impact:** Medium — cuts the smooth-shake hash work by about one third on dense textshake layers.
**Effort:** S

### 5. Reuse the codepoint pass from `Firsts()` in `Split()`
**File:** `shared/cpp/textanim.cpp:340-343`
**Problem:** `Firsts()` calls `CodePoints(text, &starts)` and then `Split(text)`, and `Split` internally calls `CodePoints` again. Every `TypeTimes`/`BlipTimes` invocation therefore decodes the same UTF-8 string twice and allocates two starts arrays.
**Fix:** Add an overload `Split(text, points, starts, breaks)` that consumes the codepoint table already produced by `Firsts`, or have `Split` return the codepoints/starts to the caller. Use the same overload from `Animate` where an earlier decode exists.
**Impact:** Medium — removes one full UTF-8 decode and one vector allocation per timing-table build.
**Effort:** S

### 6. Cache typewriter and blip timing tables per shown text
**File:** `shared/cpp/textanim.cpp:381-393` (called every frame at `shared/cpp/text.cpp:867`)
**Problem:** `TypeTimes` rebuilds `Firsts` (two decodes plus `Split` allocations) and the full timing vector on every frame of a textblips/typewriter effect. Only the `shown` string, `speed`, and `pause` determine the result, and those are usually static for many frames.
**Fix:** Store the resulting `std::vector<float>` on `TextLayout` in a small cache keyed by `(shown, speed, pause, every)`, or on the effect state keyed by the same values. Invalidate when the text or the animated speed/pause changes.
**Impact:** High — removes Unicode segmentation and vector allocation from every rendered frame of typewriter/blip effects.
**Effort:** M

### 7. Avoid building unused split arrays
**File:** `shared/cpp/textanim.cpp:123-128`
**Problem:** `Split` always allocates `character` and `word` arrays sized to the UTF-8 byte length, plus `starts` and a codepoint vector. Most call paths need only character units, and `starts` is only used internally for byte-range mapping.
**Fix:** Add flags or overloads so `word` is built only when word units/letters are requested and `starts` only when a caller needs byte ranges. Reserve the codepoint vector from `text.size()` to avoid growth, and let callers that already decoded the text pass in the codepoints.
**Impact:** Medium — halves the large-array allocation for effects that do not use word boundaries.
**Effort:** S

### 8. Reserve and append ranges in `CountNumbers()`
**File:** `shared/cpp/textanim.cpp:236-250`
**Problem:** Count-up text is regenerated every frame. The digit accumulator uses `digits += text[j++]`, grouped digits use `text.substr(j + 1, 3)` temporaries, and `out` grows without reservation. `Format` then builds several more temporary strings for grouping.
**Fix:** Reserve `out` and `digits` up front, parse digits and grouped ranges by index (`append(text, pos, count)`), and have `Format` append into a caller-provided buffer or string instead of returning a fresh string for every number.
**Impact:** Low–Medium — fewer allocations and copies per count-up layer per frame.
**Effort:** S

### 9. Replace the linear punctuation lookup in `Typed()`
**File:** `shared/cpp/textanim.cpp:330-332` (used at line 362)
**Problem:** `Stop` runs `std::find` across a 14-element array for every character while building typewriter timings. Each character pays up to 14 comparisons before the normal clock advance.
**Fix:** Classify ASCII punctuation with a `switch` or a 128-bit lookup mask, and compare only the seven non-ASCII stop codepoints explicitly. Keep the existing `Stop` API as a thin wrapper.
**Impact:** Low–Medium — removes the per-character linear scan in type/blip timing builds.
**Effort:** S

### 10. Build scramble output without per-cluster temporaries
**File:** `shared/cpp/textanim.cpp:313-324`
**Problem:** The output string is not reserved, unchanged clusters use `out += text.substr(...)` (creating a temporary `std::string` per cluster), and replaced clusters use `Utf8(pool[...])` (another temporary). Long scrambled text therefore does two allocations per cluster plus repeated output reallocation.
**Fix:** `out.reserve(text.size())`, append unchanged ranges with `out.append(text, from, len)`, and add an `AppendUtf8(std::string&, uint32_t)` helper that writes the 1–4 bytes directly into `out`.
**Impact:** Medium–High — removes roughly 2·n temporary allocations and the growth reallocations per scramble call.
**Effort:** S

## `text.cpp` — layout, glyph collection and drawing

### 11. Share one ICU `SkUnicode` across paragraph builds
**File:** `shared/cpp/text.cpp:254`
**Problem:** `paragraph()` creates a new ICU-backed `SkUnicode` with `SkUnicodes::ICU::Make()` for every Paragraph. `paragraph()` is called once per line by `Stack`, once per `Natural` measurement, and repeatedly during `Respace`; a multi-line text therefore constructs many equivalent ICU wrappers during one layout.
**Fix:** Keep one `thread_local sk_sp<SkUnicode>` (or cache it on `TextLayout`/`FontCollection`) and pass it into `ParagraphBuilder::make` and `EmojiRuns`. Check whether the Skia build returns a shared singleton; if not, the cached instance avoids repeated construction.
**Impact:** High for layout — removes ICU object construction and allocator traffic from every paragraph and measurement.
**Effort:** S

### 12. Skip `EmojiRuns` for text with no emoji candidates
**File:** `shared/cpp/text.cpp:259` (implementation at lines 205-232)
**Problem:** `paragraph()` always calls `EmojiRuns`, which decodes the entire content into `starts` and codepoint vectors and then runs ICU emoji predicates on every codepoint. Plain ASCII text pays both allocations and a full ICU scan for no runs.
**Fix:** Before calling `EmojiRuns`, scan the bytes for any value >= 0x80 (or for known emoji lead ranges such as 0x1F, 0x26, 0x27, 0xFE). If none are present, call `builder->addText` once with the whole content. Optionally let `EmojiRuns` accept the already-decoded codepoints.
**Impact:** High for Latin text — removes two allocations and a complete ICU pass per paragraph.
**Effort:** S

### 13. Memoize natural widths instead of building a Paragraph per measurement
**File:** `shared/cpp/text.cpp:272-274`
**Problem:** `Natural()` constructs a complete Paragraph — text style, builder, ICU, emoji runs, and layout — just to read `getMaxIntrinsicWidth()`. `Overflows`, `Spread`, and `Respace` call it for prefixes and full lines, so wrapped/justified layout repeatedly shapes the same substrings.
**Fix:** Cache `(content, rtl) → width` in a bounded map on `TextLayout`, or store the width alongside each `TextLine` when its paragraph is built and reuse it. For text without emoji or complex shaping, an `SkFont` measurement fast path is possible, but the cached paragraph width is the safer first step.
**Impact:** High — removes repeated shaping from wrapped and justified text layout.
**Effort:** M

### 14. Compute each line's natural width once during `Respace`
**File:** `shared/cpp/text.cpp:342-349`
**Problem:** For an overflowing line, `Overflows` calls `Natural(prefix)`, then `Respace` calls `Natural(before)` for the same prefix and `Natural(full)` for the whole line. Up to three Paragraph layouts are built for one candidate line.
**Fix:** Inline the overflow test into `Respace`: compute `full = Natural(end)` and `before = Natural(run)` once, then test `full > text.width + 0.5f` and derive the per-space width as `(full - before) / count`.
**Impact:** High for wrapped justified text — cuts measurement work by roughly 3× per overflowing line.
**Effort:** M

### 15. Rebuild `lines`/`spans` in one pass instead of erase+insert per row
**File:** `shared/cpp/text.cpp:388-391`
**Problem:** Every expanded overflowing line erases a range and inserts the replacement rows into both `std::vector<TextLine>` and `std::vector<Span>`. Each mutation shifts all following elements, making the loop O(n²) for documents with many wrapped rows, and repeated insertions can reallocate the vectors.
**Fix:** Reserve output vectors sized to the old line count plus expected rows, move the unchanged prefix, append the new rows, then move the unchanged suffix, and swap the completed vectors in at the end.
**Impact:** Medium–High — removes quadratic shifting and repeated reallocation for long multi-line text.
**Effort:** M

### 16. Slice progress text by byte range instead of re-encoding codepoints
**File:** `shared/cpp/text.cpp:703-709`
**Problem:** The textprogress reveal style decodes the whole string to codepoints, then appends `Utf8(points[i])` for each codepoint in the visible range. This runs every frame, does O(n) decode plus O(n) encode, and grows `kept` without reservation.
**Fix:** Use `CodePoints(text, &starts)` and take one byte range: `kept.assign(text, starts[from], starts[to] - starts[from])` (handle `to == n` with `text.size()`). Alternatively erase the hidden byte ranges in a single copy.
**Impact:** High for per-frame reveal on long text — removes the encode loop and repeated string growth.
**Effort:** S

### 17. Replace the `shown` Paragraph map key with a compact key
**File:** `shared/cpp/text.cpp:726`
**Problem:** `Laid()` builds `std::to_string(index) + (tabular ? "t" : "p") + content` for every line on every frame, copying the entire line content into the key, then performs a `std::map` lookup with string comparisons. Long lines multiply the copy and comparison cost.
**Fix:** Use an `unordered_map` keyed by a small struct `{int line; bool tabular; uint64_t contentHash}` and verify the stored content on a hash hit, or keep a last-used Paragraph per line and compare `content` directly before falling back to the map.
**Impact:** Medium — removes per-line content copies and O(log n) string comparisons in animated text.
**Effort:** S

### 18. Reserve glyph storage and hoist per-run font setup in `Collect()`
**File:** `shared/cpp/text.cpp:748-764`
**Problem:** Each visited run allocates temporary `bounds` and `widths` vectors, the output `glyphs` vector has no reservation, and every glyph copies an `SkFont` and calls `setBaselineSnap(false)`/`setSubpixel(true)` individually. Bounds are computed into a temporary array and then copied into the new `Glyph`.
**Fix:** Reserve `glyphs` from the total glyph count (sum of run counts or a paragraph line-metric estimate), configure baseline-snap/subpixel on a local `SkFont` once per run, push the `Glyph`, and fill `bounds`/`advance` in place. Reuse per-thread scratch arrays for bounds and widths.
**Impact:** High for animated text — fewer allocations, copies, and per-glyph calls on every frame.
**Effort:** M

### 19. Avoid sort plus lower_bound per effect in `Units()`
**File:** `shared/cpp/text.cpp:770-795`
**Problem:** For every effect, `Units` builds a `unit` vector, copies it, sorts the copy, deduplicates it, and then runs `lower_bound` for every glyph. With E effects this is O(E·G log G), plus repeated allocations for vectors that are often already densely ordered.
**Fix:** When the raw ids are non-negative and densely increasing (character/word unit kinds), map with a single running counter. Otherwise build a `maxId + 1` lookup table or cache the remapped unit vector on `TextLayout` keyed by the current `Segments`, `kind`, and `letters` flag.
**Impact:** High with two or more text effects; Medium with one.
**Effort:** M

### 20. Hoist effect property evaluation out of the per-unit loop
**File:** `shared/cpp/text.cpp:917-920` (functions at lines 804-856)
**Problem:** `Progress`, `Transform`, and `AlightWeight` are called once per unit and each calls `LayerEffect::value`/`prop` several times. Those helpers linearly scan `props` with string comparisons and evaluate keyframes via `Anim::get`, so a 100-glyph text with a few effects performs thousands of property lookups and `upper_bound` searches per frame.
**Fix:** Resolve the effect's `const Property*` values once per effect/frame into a small parameter struct (`ProgressParams`, `TransformParams`, `AlightParams`), then run only rank/weight arithmetic in the unit loop. Reuse `Anim::steady` to skip per-frame re-evaluation when the property is static.
**Impact:** High — likely the largest CPU reduction for textprogress/texttransform/textshake on dense text.
**Effort:** M

### 21. Reuse per-effect scratch vectors in `Apply()`
**File:** `shared/cpp/text.cpp:889-908`
**Problem:** Each effect allocates `unit`, `rank`, `box`, `fallback`, `looks`, and `matrices` vectors every frame. `looks` and `matrices` are value-initialized per unit, and `matrices` is 48+ bytes per glyph, so the allocator and zero-fill cost repeat for every effect pass.
**Fix:** Keep a per-`TextLayout` (or per-layer) `ApplyScratch` struct with these vectors; clear/resize while retaining capacity. Derive the fallback anchor from the first glyph in `box` instead of maintaining a second array, and skip matrix construction entirely for identity looks.
**Impact:** Medium–High — reduces allocator traffic and memory writes in every animated text frame.
**Effort:** M

### 22. Cache simplified glyph contours for cut text
**File:** `shared/cpp/text.cpp:1143-1155`
**Problem:** When a texttransform effect uses version 1 with the "cut" unit, `Cut` calls `SkFont::getPath`, `Simplify`, and `Contours` for every glyph on every frame. Path ops and contour extraction are expensive and the geometry is invariant for a given typeface, size, and variation position.
**Fix:** Cache simplified contour pieces keyed by `(typeface uniqueID, glyph id, font size, variation coordinates)` in a bounded LRU. Copy the cached `SkPath` pieces per frame (SkPath copies are copy-on-write) and only regenerate on a cache miss or font/size change.
**Impact:** High for cut animations — removes path ops from the per-frame hot path for every glyph.
**Effort:** M

### 23. Replace tree maps in `OnPath()` with indexed storage
**File:** `shared/cpp/text.cpp:1029-1044`
**Problem:** Each glyph inserts into `std::map<int, Extent> lines` and `std::map<std::pair<int, int>, Extent> clusters`, then the second loop performs two tree lookups per glyph. Every map node is a separate allocation, and the work repeats on every textpath frame.
**Fix:** Store line extents in a `std::vector<Extent>` indexed by line (line ids are small and contiguous), and cluster extents in a reserved `std::unordered_map<uint64_t, Extent>` keyed by `(line << 32) | offset`, or collect cluster records in a vector and sort once. Build both in a single pass.
**Impact:** Medium–High for textpath layers — removes O(G log G) tree operations and node allocations per frame.
**Effort:** M

### 24. Cache the static text-path guide and contour samples
**File:** `shared/cpp/text.cpp:989-1013`
**Problem:** `OnPath` rebuilds the guide path, runs `SkContourMeasureIter` over every curve, and for closed guides samples 256 positions and runs `warp::TopStart` on every frame. None of this changes while the guide shape, center/points, and radius are unkeyed.
**Fix:** Resolve the guide parameters once and cache `Guide`, contour parts, total length, and `TopStart` keyed by those resolved values (plus a timestamp/source-layer identity for the below-layer shape). Rebuild only when a guide property is keyed or its value changes.
**Impact:** High for static textpath layers — removes contour flattening and 256 sample evaluations per frame.
**Effort:** M

### 25. Reuse paints and skip matrix state changes in `DrawGlyphs()`
**File:** `shared/cpp/text.cpp:1186-1214`
**Problem:** Every glyph constructs an `SkPaint`, sometimes creates a new `SkColorFilter`, calls `save()`/`concat()`/`restore()`, and issues a one-glyph `drawGlyphs` call. Glyphs with an identity matrix still pay the full state change, and adjacent glyphs sharing paint state are not batched.
**Fix:** Prebuild paint variants keyed by `(alpha bucket, tint, colored, blur)` and reuse them. When `g.matrix` is identity and `g.part < 0`, draw the glyph directly without save/concat/restore, and batch consecutive such glyphs into one `drawGlyphs` call with shared positions.
**Impact:** High — reduces CPU paint construction and GPU state changes for animated text.
**Effort:** M

### 26. Cache blur filters by radius in `DrawGlyphs()`
**File:** `shared/cpp/text.cpp:1203-1204`
**Problem:** A new `SkImageFilter::Blur` or `SkMaskFilter::MakeBlur` is created for every glyph with `g.blur > 0.05f`. Blur-based reveal effects give many glyphs the same radius, so the same filter is rebuilt and potentially recompiled per glyph per frame.
**Fix:** Add a small LRU keyed by `(colored, quantized blur radius)` for `sk_sp<SkImageFilter>`/`sk_sp<SkMaskFilter>` and reuse the filter on the paint. Quantize to a sensible precision to avoid a cache per float bit pattern.
**Impact:** Medium — removes per-glyph filter allocation/compilation in blur appearances.
**Effort:** S

### 27. Cache Unicode segmentation for the shown text
**File:** `shared/cpp/text.cpp:1163`
**Problem:** `Animate` calls `WordBreaks(shown)` and then `textanim::Split(shown, ...)` on every frame. `WordBreaks` decodes all codepoints, constructs a fresh ICU `SkUnicode`, and may run ICU word segmentation; `Split` then decodes again and allocates byte-length arrays.
**Fix:** Cache the `Segments` result and word-break vector on `TextLayout`, keyed by the shown string (last value plus hash, with an equality check). Reuse the cached segmentation for `Type`, `Apply`, and `Units`; share the ICU instance from point 11.
**Impact:** High for textblips/typewriter/textshake — removes full segmentation and several allocations per frame.
**Effort:** M

### 28. Compute animated glyphs once per frame instead of per draw pass
**File:** `shared/cpp/text.cpp:1283-1284` (callers `shared/cpp/styles.cpp:809` and `828`)
**Problem:** For a text layer with media or gradient fill, `DrawLayerBody` calls `DrawText(..., TextPart::kPlain)` and later `DrawText(..., TextPart::kColor)`. Each call detects `TextAnimated` and runs `Animate` (Collect, Cut, Apply, OnPath) independently. `TextGlyphPath` callers for masks, strokes, or bounds can run it yet again, so one frame may compute the same glyphs three or four times.
**Fix:** Add a per-frame memo on `TextLayout` keyed by `(layer id, t, fps)` that stores the collected/transformed glyph list and segmentation, invalidated when the key changes. Alternatively refactor `DrawLayerBody` to call `Animate` once and pass the result to both fill parts and path builders.
**Impact:** High for animated text with media/gradient fill, stroke, or masking — removes duplicate effect work per frame.
**Effort:** M

### 29. Cache glyph outlines used by `TextGlyphPath()`
**File:** `shared/cpp/text.cpp:1234` (also line 1240)
**Problem:** Both the animated and non-animated path builders call `SkFont::getPath(g.id)` or `font.getPath(glyph)` for every glyph every time the path is requested. Outline extraction is expensive and is repeated for media masks, strokes, bounds, hit paths, and drawing-progress effects.
**Fix:** Cache `SkPath` outlines keyed by `(typeface uniqueID, glyph id, font size, variation coordinates, hinting/edging state)` in a bounded thread-local LRU, or store the outline on `Glyph` during collection when a path consumer is active. `SkPath` copies are copy-on-write, so returning a cached path by value is cheap.
**Impact:** High for media-masked/outlined text; Medium for ordinary path queries.
**Effort:** M

## Text UI and model

### 30. Return cached prepared text before resolving typeface and spacing
**File:** `android/src/main/kotlin/app/absentmotion/fonts/TextLayout.kt:49-54`
**Problem:** `typeface(layer.font)`, `renderFile`/`fontIndex`, `layer.textWeight`, `layer.fontVariation`, and both `textSpacing` calls are evaluated before `preparedTexts[input]` is consulted. When text spacing or weight is keyframed, `prepareTextTime` re-prepares every frame, so even a cache hit pays font resolution, file lookups, and property scans.
**Fix:** Build a cheap lookup key first from the text node identity plus layout-affecting values (content, size, wrap width, align, letter/line spacing, font string, weight, variation). Return the cached prepared node on a hit and resolve the `Typeface` and font file only on a miss.
**Impact:** High for animated text spacing/weight; Medium for ordinary editing.
**Effort:** M

### 31. Cache emoji font paths instead of reading preferences and stat-ing files per prepare
**File:** `android/src/main/kotlin/app/absentmotion/fonts/TextLayout.kt:39-40`
**Problem:** `emojiFile()` is called twice per text preparation. Each call reads the `androidEmoji` preference and, when bundled emoji are enabled, enters `bundledFile`'s synchronized block to check the target file (`isFile`, `length`, and possibly an asset copy), although the result changes only when the emoji setting changes.
**Fix:** Cache the emoji and flag paths in `FontLibrary` in volatile fields, invalidated when the setting changes. Alternatively resolve them once per `prepareText` call outside `mapTimedLayers`.
**Impact:** Medium — removes preference reads and synchronized file checks from every frame of animated text.
**Effort:** S

### 32. Use StaticLayout's measured line widths for justification
**File:** `android/src/main/kotlin/app/absentmotion/fonts/TextLayout.kt:86-87`
**Problem:** `paint.measureText(line)` re-measures and potentially re-shapes every line that `StaticLayout` has already laid out, solely to compute justified word spacing. For a long justified paragraph this duplicates the text measurement pass.
**Fix:** Use `layout.getLineWidth(index)` (or `layout.getLineRight(index) - layout.getLineLeft(index)`) as the line width and compute `(wrapWidth - width) / spaces`. StaticLayout already computes these widths during layout.
**Impact:** Medium–High for justified text — removes a second measurement pass over all line glyphs.
**Effort:** S

### 33. Scan text-spacing properties once per layer
**File:** `shared/kotlin/app/absentmotion/model/Text.kt:19-22`
**Problem:** `textSpacing` linearly scans `node.children` for the effect, then scans the effect's children for the named property, and evaluates `valueAt(t)` on each call. Android and desktop prepare call it twice per text layer (letterspacing and linespacing), every frame when the spacing is animated.
**Fix:** Add `Layer.textSpacings(): Pair<Float, Float>` that finds the effect once and extracts both properties in a single child loop, with an optional cached result on the node when neither property is keyframed.
**Impact:** Medium — halves effect/property scans and keyframe evaluations per text layer per prepare.
**Effort:** S

### 34. Hoist the font-axes map out of the axis row loop
**File:** `shared/kotlin/app/absentmotion/ui/editor/TextEditor.kt:339-340`
**Problem:** Inside `others.forEach`, `layer.fontAxes[axis.tag]` invokes the `fontAxes` getter for every axis. That getter filters children, maps properties, and builds a new `Map` each time, so an N-axis variable font rebuilds the same map N times per recomposition.
**Fix:** Read `val axes = layer.fontAxes` once before the loop and index it by `axis.tag`; better, remember the map keyed by the layer node so recompositions reuse it.
**Impact:** Medium for variable-font UI — O(N²) map builds and allocations become O(N).
**Effort:** S

### 35. Debounce text-field commits instead of updating the whole scene per keystroke
**File:** `shared/kotlin/app/absentmotion/ui/editor/TextEditor.kt:248-254`
**Problem:** Every `BasicTextField` change calls `state.editSelected("text-content")`, which runs `EditorState.edit`, copies the scene, and calls `engine.setScene`; the engine then re-prepares and re-parses the whole scene. Typing cost therefore scales with document size and text length, not with the edited string.
**Fix:** Update the local `TextFieldValue` immediately and debounce/coalesce the `withContent` commit (for example 50–100 ms, or commit on IME action/focus loss). If live preview is required, add an engine path that swaps only the active text layer's content and avoids a full scene parse.
**Impact:** High typing latency improvement on large projects; removes one full scene parse per character.
**Effort:** M
