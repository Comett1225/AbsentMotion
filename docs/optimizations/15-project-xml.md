# Project XML parsing, saving and model copying

1. **Drop indentation-only text and allocate parse buffers lazily** — `shared/kotlin/app/absentmotion/model/XmlNode.kt:158-168`
   - Problem: `read()` allocates an `ArrayList` and a `StringBuilder` for every element, including leaves with neither children nor text. `write()` pretty-prints with two spaces per level, so every reopened project feeds those indent runs back as `TEXT` events; they are appended to the parent builder and stored in `XmlNode.text`, which `write()` ignores for containers. Near the 2,000,000-node `PROJECT_NODES` limit this means millions of throwaway builders plus a per-node indentation string.
   - Fix: make `text` and `children` nullable/lazy, create the text builder on the first `TEXT` event, and discard whitespace-only runs once a child `START_TAG` has been seen (and at `END_TAG` when `children.isNotEmpty()`), keeping only real leaf text.
   - Impact: high. Effort: M.

2. **Fuse the three post-parse tree rewrites** — `shared/kotlin/app/absentmotion/model/Scene.kt:224`
   - Problem: `Scene.parse` runs `withoutAnyValueLinks()`, `withoutStrayBlends()`, then `uniqueIds()`. The first walks every node; the second walks every root/nested-scene child; `uniqueIds()` first runs `duplicateLayerIds()` (a full id walk) and, on duplicates, `withUniqueLayerIds()` walks the ids again and maps children twice. Even a clean project pays two full traversals before the scene is usable.
   - Fix: one normalising post-order pass that drops `valueLink` children, clears blending on `audio`/`camera`/`nullobj`/`light`, and checks/dedupes ids with the same `seen`/`used` sets, returning `this` for unchanged subtrees. Longer term, build the final tree directly from `XmlNode.read()` flags.
   - Impact: high. Effort: M.

3. **Add a header-only scene read** — `shared/kotlin/app/absentmotion/model/Scene.kt:224` / `XmlNode.kt:130-137`
   - Problem: `Scene.parse(Reader)` always calls `read()` and consumes to `END_DOCUMENT`, yet project metadata needs only root attributes. `ProjectStore.info()` uses `file.projectScene()` on every cache miss, so listing a library reparses every full project just to read title/width/height/fps/totalTime/type.
   - Fix: add `XmlNode.parseRoot(reader)` that advances to the first `START_TAG` and returns name+attrs without descending, plus `Scene.header(reader)`; use it in `ProjectStore.info` and other metadata-only call sites.
   - Impact: high. Effort: S.

4. **Discard indentation text in the native builder** — `shared/cpp/xml.cpp:57-60`
   - Problem: `OnText` appends every character run, including whitespace between elements. Because `writeXml()` indents its output, every loaded project gives every element an indent string in `XmlNode::text`; for millions of nodes this is a large resident-memory increase plus extra append calls during parse.
   - Fix: in `OnEnd`, if `!children.empty()` and `text` consists only of spaces/tabs/CR/LF, clear it; also skip appending such runs once a child has been started. Keep leaf text verbatim.
   - Impact: high. Effort: S.

5. **Index attributes instead of rescanning the vector** — `shared/cpp/xml.cpp:19-24`
   - Problem: `attr()` is a linear scan comparing `std::string` against `const char*`, and `ParseLayer`/`ParseAnim` issue dozens of lookups per layer (`id`, `label`, `startTime`, `fillType`, `fillImage`, `value`, `t`, `v`, …). Lookup is O(attrs × lookups) and each compare runs `strlen`.
   - Fix: build a tiny open-addressed index (e.g. 32 slots keyed by FNV-1a of the name) in `OnStart`, or sort the attr vector once and binary-search; keep the index next to `attrs`.
   - Impact: medium. Effort: M.

6. **Cache child-name lookup in XmlNode** — `shared/cpp/xml.cpp:26-31`
   - Problem: `child()` scans the child vector and compares names. `ParseLayer` asks for `transform`, `path`, `fillColor`, `path-stroke`, `speedMap`, `frame`; `ParseAnim` asks for `p`/`in`/`out`; camera parsing asks for more. Each lookup re-walks children, and effect/property nodes may hold hundreds of keyframes or properties.
   - Fix: record a small first-child-per-name index in each `XmlNode` after parsing (children are immutable), or pass a cursor/array of child pointers through the layer parser so each child is visited once.
   - Impact: high. Effort: M.

7. **Cut per-node allocation and vector growth** — `shared/cpp/xml.cpp:49-53`
   - Problem: one `make_unique<XmlNode>` per element (millions), and `attrs.emplace_back` grows geometrically with no reserve, moving pairs of strings repeatedly; `children.push_back` does the same. Allocator traffic dominates parse time and fragmentation for large projects.
   - Fix: allocate `XmlNode` from a block arena owned by `Builder` (64K chunks), pre-count the NULL-terminated attrs array so `attrs.reserve(n)` is exact, and consider an intrusive first-child/next-sibling list to avoid child-vector regrowth.
   - Impact: medium. Effort: L.

8. **Intern element and attribute names** — `shared/cpp/xml.cpp:50-51`
   - Problem: every node copies its tag into a `std::string` and every attribute copies its name. The vocabulary is tiny (`kf`, `property`, `valueLink`, `transform`, `effect`, …), so a 2M-node project stores the same few names millions of times (32 bytes each even with SSO).
   - Fix: intern names per parse into a string→`uint32` table and store ids (or `string_view` into the parse arena); `child()`/`attr()` can intern query literals and compare ids. Values stay owned strings.
   - Impact: medium. Effort: L.

9. **Feed the engine string through the streaming parser** — `shared/cpp/scene.cpp:750-757`
   - Problem: `ParseScene(const std::string&)` calls `ParseXml(text)` and materialises the entire `XmlNode` tree before parsing layers. The stream overload at `759-773` already parses and frees one top-level child at a time, but string callers (JNI `setScene` at `jni.cpp:107`, `desktop_jni.cpp:298`) take the full-tree path.
   - Fix: implement the string overload with a custom `std::streambuf` over the existing buffer (no copy) that calls the streamed path, or add a SAX mode that invokes `ReadSceneChild` on `END_TAG` without retaining the tree.
   - Impact: high. Effort: S.

10. **Parse each property's children once** — `shared/cpp/scene.cpp:295-337`
   - Problem: `ParseAnim` loops over `node->children` twice, once for `valueLink` (299) and once for `kf` (329); additionally `attr("kind")` and `attr("property")` are each called twice at 312-313, and each call is a linear scan.
   - Fix: one loop switching on `c->name`, read `kind`/`property` pointers into locals once, and stop the valueLink branch after three links.
   - Impact: medium. Effort: S.

11. **Sort keyframes only when out of order** — `shared/cpp/scene.cpp:329-335`
   - Problem: keys are pushed then `std::stable_sort`ed unconditionally. Saved projects are already ordered, so every animated property pays a stable sort and its temporary buffer allocation for nothing.
   - Fix: track the last time while pushing and sort only when a decrease is seen; reserve `keys` when the child list is dominated by `kf` nodes.
   - Impact: medium. Effort: S.

12. **Parse `<transform>` in one pass** — `shared/cpp/scene.cpp:612-621`
   - Problem: seven `ParseAnim` calls each re-scan the transform's children, and each `ParseAnim` scans its own children twice, so one transform is traversed dozens of times per layer.
   - Fix: iterate `t->children` once, dispatch on name into the seven `Anim` members, and add a `ParseAnim` overload that consumes a single already-located child; cache the `child("transform")` pointer.
   - Impact: medium. Effort: M.

13. **Read `property value` and the first keyframe once** — `shared/cpp/scene.cpp:647-653`
   - Problem: for each effect property the code builds `StrAttr(*p,"value")`, scans children with `find_if` when absent, then builds the same value string again at line 653 and calls `ParseAnim(p.get())`, which rescans the same children for `kf`/`valueLink`.
   - Fix: read the value pointer once, pass the already-found first-keyframe text into `ParseAnim`, and avoid the temporary `std::string` unless the value is stored.
   - Impact: medium. Effort: S.

14. **Build SkPath outlines lazily** — `shared/cpp/scene.cpp:393-427`
   - Problem: `ParseOutline` converts every contour to `SkPath` (`SkParsePath::FromSVGString` or `KnotsPath` at t=0) and runs `Combine` (path ops for multi-contour outlines) during parse, even for hidden, off-screen, or layer-panel-only layers. Vector-heavy projects pay full path construction at load.
   - Fix: keep the `d` string and knot data in `PathContour`, mark the outline dirty, and build `layer->outline` on the first `OutlineAt()`/shape draw, caching it in the `Layer`.
   - Impact: high. Effort: L.

15. **Check layer tags before constructing Layer** — `shared/cpp/scene.cpp:712-721`
   - Problem: `ReadSceneChild` constructs a full `Layer` (dozens of vectors/strings, `SkPath`, seven `Anim`s) for every root child, including `<media>` and `<bookmark>`, then `ParseLayer` rejects non-layer tags and the object is destroyed. Media-heavy scenes pay repeated heavy construction.
   - Fix: test `node.name` against the layer tag set before constructing, or make `ParseLayer` return `std::optional<Layer>`/`unique_ptr` created after validation.
   - Impact: medium. Effort: S.

16. **Stop copying every layer into LinkContext** — `shared/cpp/scene.cpp:483-498`
   - Problem: when any `valueLink` exists, `BindLinks` deep-copies the whole `std::vector<Layer>` for that level into `context->layers` (each `Layer` owns strings, eight `Anim`s with key/value vectors, effects, `SkPath`) and then walks the original vector a second time to attach the context. Load memory and time roughly double for linked scenes.
   - Fix: have `LinkContext` hold `const std::vector<Layer>*` plus a shared owner of the scene storage (e.g. move layers into a `shared_ptr` that both `Scene` and the context keep), or store `std::vector<const Layer*>`; attach in the same pass that sets `linked`.
   - Impact: high. Effort: M.

17. **Avoid repeated StrAttr temporaries and the duplicate fillImage lookup** — `shared/cpp/scene.cpp:556-607`
   - Problem: every string field goes through `StrAttr`, which returns a new `std::string` (`label`, `shape`, `outlineShape`, `fillType`, `mediaFillMode`, …); `fillImage` is fetched at 581 and again at 596 only to test emptiness; `kind` is copied into a string (561) and compared repeatedly. These small allocations multiply by layers × attributes.
   - Fix: keep `const char*` from `attr()` and assign directly, compare with `strcmp`, replace `kind`/`fillType`/`mediaFillMode`/`blending` with enums or interned ids, and reuse the `fillImage` pointer from the first lookup.
   - Impact: medium. Effort: M.

18. **Pre-size the save buffer instead of growing a String** — `shared/kotlin/app/absentmotion/model/XmlNode.kt:97`
   - Problem: `toXml()` uses `buildString` with the default 16-char capacity. For a 50–60 MB project the builder repeatedly doubles and copies, producing on the order of 100 MB of transient garbage and a large peak; engine bridges and package export all call it.
   - Fix: stream to the destination (`writeXml(Writer/OutputStream)`) in save/export/engine paths; where a `String` is unavoidable, cache the last serialized byte count on `Scene` and pass it as the `buildString` capacity.
   - Impact: high. Effort: S.

19. **Write indentation in one append** — `shared/kotlin/app/absentmotion/model/XmlNode.kt:104-105`
   - Problem: each start and end tag calls `repeat(depth) { out.append("  ") }`, i.e. 2×depth single-character appends per element; at depth 6 that is 12 appends per node and millions of calls for a large project.
   - Fix: keep a shared spaces string and append `spaces, 0, depth*2` in one call; or skip indentation for engine/export output, whose reader ignores whitespace.
   - Impact: medium. Effort: S.

20. **Fast-path unescaped attribute values** — `shared/kotlin/app/absentmotion/model/XmlNode.kt:171-190`
   - Problem: `escape()` walks every character and evaluates a seven-branch `when` even though most values (ids, colours, floats, URIs) need no escaping, then still calls `appendRange`.
   - Fix: precompute a 128-entry "needs escape" table, scan for the first hit, and when there is none append the whole string once; enter the per-character path only after a hit.
   - Impact: medium. Effort: S.

21. **Write UTF-8 bytes directly with a larger buffer** — `shared/kotlin/app/absentmotion/model/XmlNode.kt:207-213`
   - Problem: `writeUtf8` wraps the stream in `BufferedWriter(OutputStreamWriter)`, so every token from `write()` becomes a synchronised `Writer.append`, passes through an 8K char buffer, then through a `CharsetEncoder` with another buffer. Saving tens of MB means millions of synchronised calls and double buffering.
   - Fix: add `writeXml(OutputStream)` that emits ASCII structure as bytes, encodes only attribute values/text through a reusable `CharsetEncoder` into a 256K `BufferedOutputStream`, and batches a whole start tag before writing.
   - Impact: high. Effort: M.

22. **Stop rewriting the root for modifiedTime** — `shared/kotlin/app/absentmotion/model/Scene.kt:217`
   - Problem: `savedNode()` always creates a new root `XmlNode` with a fresh timestamp. Every `toXml()`/`writeXml()`/`xmlBytes()` call therefore builds a new node, discards root-level caches, and makes two serializations of the same scene differ, so callers must strip `modifiedTime`.
   - Fix: pass an explicit timestamp (or a `touch: Boolean`) to `savedNode`, compute it once per save operation, and let packaging/export reuse the same saved node.
   - Impact: medium. Effort: S.

23. **Count bytes while writing instead of serializing twice** — `shared/kotlin/app/absentmotion/model/XmlNode.kt:222`
   - Problem: `xmlBytes()` performs a complete `writeUtf8` traversal to count output, and export paths then serialize again to write the file/package; each call also re-runs `savedNode()`. For large projects this doubles save time and encoding work.
   - Fix: make the writer count as it writes (have `writeXml` return a `Long` or accept a counting sink) and expose `writeXmlCounting(out): Long`; callers use the returned count for progress/size and keep the written stream.
   - Impact: high. Effort: M.

24. **Share unchanged subtrees in copyLayers** — `shared/kotlin/app/absentmotion/model/LayerCopies.kt:13-21`
   - Problem: `remap()` does `result.copy(children = node.children.map(::remap))` for every node, so duplicating one layer duplicates its whole subtree — transforms, hundreds of keyframes, path data, embedded scenes — even though only layer/`valueLink` nodes with ids need changing.
   - Fix: during `collect`, mark the nodes and ancestors that contain an id, parent, sibling ref, or `valueLink` (identity set); `remap` returns `this` for unmarked subtrees and rebuilds only marked paths.
   - Impact: high. Effort: S.

25. **Batch per-layer attribute rewrites** — `shared/kotlin/app/absentmotion/model/LayerCopies.kt:16-18`
   - Problem: id, parent, and `withSiblingRefs` each call `XmlNode.with()`, and each `with()` copies the whole attribute map; a copied layer allocates three or more full attribute maps and intermediate `XmlNode`s.
   - Fix: build one attribute-map copy for the layer, apply all remapped attributes in place, and return a single `copy`; combine with subtree sharing so unchanged layers are not rebuilt at all.
   - Impact: medium. Effort: S.

26. **Skip motion parsing when the layer has no transition** — `shared/kotlin/app/absentmotion/model/LayerCopies.kt:68-74` / `Motions.kt:19`
   - Problem: `withSiblingRefs` parses `genIn`/`genOut`/`genLoop` for every copied layer; `MotionRecord.parse` does `trim().split(Regex("\\s+"))`, constructing the regex on each call. Transition records are the minority (`t …`), yet copies pay the regex and list allocation for all three slots.
   - Fix: read the attr once, return null unless it starts with `t ` (only transitions carry a partner), use a top-level precompiled regex or a manual whitespace splitter, and skip missing slots before calling `parse`.
   - Impact: low. Effort: S.

27. **Avoid rebuilding every layer node in withUniqueLayerIds** — `shared/kotlin/app/absentmotion/model/LayerCopies.kt:42-65`
   - Problem: the function always builds `used` and `seen` from a full `layerIds()` walk, allocates `owners` and `was` maps per scene, and maps the children list twice (renumber, then parent/sibling pass), copying lists even when every id is already unique.
   - Fix: first pass only tests `seen.add(old)`; if there is no zero/duplicate id and no parent/sibling ref, return `this`. Otherwise allocate the maps lazily and fold the parent/sibling pass into the first (parents are known in document order).
   - Impact: medium. Effort: M.

28. **Append pasted effects once per layer** — `shared/kotlin/app/absentmotion/model/Effects.kt:16-19`
   - Problem: `withEffectsPasted` folds effect by effect: each `addEffect` copies the layer's children list and each `scene.update` maps all root children and runs `withChildren` (identity sets + media scan). Pasting E effects onto L layers is E×L layer copies and E×L root scans.
   - Fix: build one new children list per target (`node.children + effects`) and apply it to all targets in one pass (`updateAll` or a new `updateEach`), avoiding the fold.
   - Impact: medium. Effort: S.

29. **Do not allocate an extra-attrs map per keyframe** — `shared/kotlin/app/absentmotion/model/Keyframes.kt:104-107`
   - Problem: `n.attrs - KnownKeyAttributes` creates a new map for every `<kf>`, although almost all keyframes have only `t`/`v`/`e`/`gen`; keyframes are the most numerous elements in animated projects, so this allocates an empty/duplicate map per key.
   - Fix: when `n.attrs.size <= 4` and all keys are known, pass `emptyMap()` without subtraction; otherwise copy only the unknown keys.
   - Impact: high. Effort: S.

30. **Avoid String.format when rewriting keyframes** — `shared/kotlin/app/absentmotion/model/Keyframes.kt:111-120`
   - Problem: `withKeyframes` rebuilds every `<kf>` and formats every time with `String.format(Locale.US, "%.6f", …)`; one keyframe drag rewrites and reformats all keys of the property, and `Formatter` allocation is far costlier than the fixed-point conversion used elsewhere.
   - Fix: reuse unchanged `Keyframe`/`XmlNode` objects, rebuild only the edited key, and format times with the hand-rolled six-decimal formatter already used by `formatFloats`/`floatText`.
   - Impact: medium. Effort: M.

31. **Rebuild model materials in one pass** — `shared/kotlin/app/absentmotion/model/ModelLooks.kt:3-13`
   - Problem: `withMaterial()` calls `material(index)` (a reverse child scan) and then copies the whole children list via `map`/`filterNot`/append for one material change. Applying a look to a model layer with M materials invokes this M times: M full scans and M child-list copies.
   - Fix: add `withMaterials(Map<Int, (XmlNode) -> XmlNode>)` that walks children once, updates/creates all requested materials, and shares other children; let `material()` use a cached index map.
   - Impact: medium. Effort: S.

32. **Cache NestedClock instead of rebuilding it per time query** — `shared/kotlin/app/absentmotion/model/NestedScenes.kt:87-91`
   - Problem: every `nestedTime`/`nestedHostTime` call constructs `NestedClock`, which re-reads `layer.nested` (child scan + `Scene`), `retime`, `speedMap`/`speed`, `retimeLength`, and recomputes eight timing fields. These calls happen multiple times per frame per nested layer (`shownFrame`, `pickedFrame`, `mapTimedLayers`, track building), and each edit creates a new node.
   - Fix: store a `NestedClock` per host fps in the layer node's `SceneCache`, or have callers construct one clock and pass it; invalidate only when the parent node changes.
   - Impact: high. Effort: M.

33. **Reuse one URI walk for all media/font/model queries** — `shared/kotlin/app/absentmotion/model/Media.kt:44-107`
   - Problem: `mediaUris()`, `storedMediaUris()`, `imageUris()`, `modelUris()`, and `walkForEngine()` are five separate full-tree walkers, each allocating builders/sets and recursing; import, save cleanup, and engine sync call several of them over the same scene.
   - Fix: implement one walker returning a small result object (fonts, images, videos, models, `ai`/`facepath` URIs, media declarations) and have the existing functions expose fields from it; cache the result on `SceneCache` while the node is unchanged.
   - Impact: medium. Effort: M.

34. **Incrementally maintain media and end time in withChildren** — `shared/kotlin/app/absentmotion/model/Scene.kt:201-208`
   - Problem: every structural edit builds two identity sets (2×n), calls `mediaUris()` for each removed/added child (each builds its own set), then serialises the whole new tree via `node.copy(children).mediaUris()` just to subtract URIs; line 202 separately scans all children and constructs a `Layer` per layer to compute the max `endTime`. Inserting or moving one layer is O(scene).
   - Fix: collect removed/added URIs into one `HashSet`, derive the remaining set as oldAll − removed + added (no full re-walk), and have callers pass the new max end time or maintain it in `SceneCache`; fall back to the full scan only when the edit cannot prove the invariant.
   - Impact: high. Effort: M.

35. **Reuse VideoTiming across copies and use primitive samples** — `shared/kotlin/app/absentmotion/model/VideoTiming.kt:44-67,111-121`
   - Problem: the timing cache is keyed by the whole layer-node identity, so any attribute write or layer copy causes a miss and resamples the speed map into up to 250 boxed `Pair`/`Point` objects per segment; lookups then scan the list linearly with `indexOfFirst`. Dragging or duplicating a speed-ramped video layer repeats this work.
   - Fix: key the cache by the `speedMap`/`timeRemap` child node plus the numeric fields it depends on (`startTime`/`endTime`/`inTime`), share that cache across copies that reuse the child node, and store samples in parallel `DoubleArray`s with binary search.
   - Impact: medium. Effort: M.
