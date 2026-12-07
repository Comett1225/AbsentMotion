# 49 — Drag-and-drop: media, layers and files

Read-only performance audit of the drag/drop handlers and import paths. No source files were changed and nothing was built or run. Line numbers refer to the working tree at audit time (2026-12-07); paths are repo-relative.

Effort scale: **S** < 0.5 day · **M** 1–2 days · **L** 3+ days.

---

## Desktop external file drops

### 1. The whole editor body accepts every drag
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:581`
**Problem:** `dragAndDropTarget(shouldStartDragAndDrop = { true }, target = drop)` claims every drag that crosses the editor — text selections, colour/asset drags, internal drags — so Compose routes every drag-over through `DeskDrop.onMoved` and calls `onDrop` for transfers the editor cannot use.
**Fix:** Gate acceptance on the transferable: accept only `javaFileListFlavor`, `imageFlavor`, or a URL/string flavor that `mediaLinks` can parse, and only while `!app.opening`. Reuse one predicate function between `shouldStartDragAndDrop` and `onDrop`.
**Impact:** Removes per-move work and swallowed drops for unrelated drags; the OS shows "no drop" where the editor would do nothing.
**Effort:** S

### 2. File transfer data is read twice inside the drop callback
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:730`, `:733`
**Problem:** `event.droppedFiles()` calls `getTransferData(javaFileListFlavor)` and runs `isFile` on every entry; when the list is empty (URL/text/image drop) `DeskTransfer.read(event.fileTransfer(), …)` reads the same `Transferable` again, flavor by flavor. Both run synchronously in the AWT drop callback.
**Fix:** Read the transferable once into a small result type (files / links / inline picture) and share it between the branches. Move the `isFile` and extension checks to the IO coroutine that performs the import.
**Impact:** One OLE/COM read instead of two, and no N filesystem stat calls on the drop thread.
**Effort:** S

### 3. Palette parsing, effect sniffing and library bookkeeping run on the drop path
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:737`, `:740`, `:743`
**Problem:** `takePalettes` reads each palette file completely; `takeEffectFiles` performs provider calls; `DeskLibrary.remember` performs synchronous preference writes. `remember` runs inside the `run { }` coroutine on the Compose main dispatcher, before `queueMedia`.
**Fix:** Move palette parsing and `DeskLibrary.remember` into the IO portion of the import and batch the library write (see #4). Only the `takePalettes` extension/size test belongs on the drop path.
**Impact:** Removes file IO and preference rewrites from the frame immediately after a drop.
**Effort:** M

### 4. `DeskLibrary.remember` rewrites the preferences file twice per drop
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskLibrary.kt:70-75` (write at `:22-26`)
**Problem:** `remember` calls `write("hidden", …)` and then `write("recent:$project", …)`. Each `write` serialises the entire properties file to a temp file, moves it into place, bumps `revision`, and calls `notifyLibraryChanged()`.
**Fix:** Apply both keys through one `edit()`/one `commit()`, bump `revision` once, and notify once. Ideally queue the write so callers never block on it.
**Impact:** Halves preference IO and library-refresh notifications for every dropped file.
**Effort:** S

### 5. Every drop triggers a full linked-media library walk
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskGallery.kt:48-51`, `pc/src/standins/kotlin/app/absentmotion/desk/DeskLibrary.kt:107-113`
**Problem:** A drop bumps `DeskLibrary.revision`; `AddLibrary` reloads `deviceMedia`, whose image and video queries each call `DeskGallery.query` → `scan` → `DeskLibrary.files`, walking every linked folder to depth 8 with a 4000-file cap. Video queries additionally probe duration for every file not already cached.
**Fix:** Cache the folder listing keyed by directory mtime, and update the recent list incrementally from `remember` instead of invalidating the whole media model.
**Impact:** A dropped file appears without a full filesystem walk and duration probe; the cost stops growing with the size of linked folders.
**Effort:** M

### 6. Effect sniffing makes two resolver calls per dropped file
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:469`, `shared/kotlin/app/absentmotion/effects/AddedEffects.kt:225-229`
**Problem:** `takeEffectFiles` calls `readAddedEffectUri` for every dropped URI; that function queries `OpenableColumns.DISPLAY_NAME` and calls `getType` before the name/path test can reject an `.mp4`, `.png` or `.project` file.
**Fix:** Test `lastPathSegment`/display-name suffixes first and only call `getType`/open the stream for names that could be effects (`.json`, `.abmfx`).
**Impact:** Removes two binder round-trips per file from large media drops.
**Effort:** S

### 7. Drops are silently discarded while another import is running
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:523-525`, `:739`
**Problem:** `run { }` returns immediately when `app.opening` is true, but `DeskDrop.onDrop` has already returned `true`. A second drop during an import does nothing and shows nothing.
**Fix:** Queue the dropped files in the same way `MediaPicks.drops` is queued, or check `app.opening` inside `onDrop`, show a toast, and return `false`.
**Impact:** No lost drops or repeated attempts while a long import is running.
**Effort:** S

---

## Transferable and clipboard reading

### 8. `DeskTransfer.read` probes every flavor separately and encodes images synchronously
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskTransfer.kt:41-49`, `:52-59`
**Problem:** Each candidate flavor (`javaFileList`, URL, HTML, uri-list, string, image) triggers its own `getTransferData`; an image drop is decoded and re-encoded as PNG through `ImageIO.write` inside the read path. On the drop path this runs on the AWT callback thread.
**Fix:** Resolve supported flavors once in priority order, and hand the `Image` to a worker for decode/PNG write (or keep only the file list and defer image handling to the import coroutine).
**Impact:** Fewer cross-process transfer reads and no multi-megapixel PNG encode on the drop thread.
**Effort:** M

### 9. Dropped files are probed and copied one at a time
**File:** `shared/kotlin/app/absentmotion/ui/editor/MediaInbox.kt:151`, `shared/kotlin/app/absentmotion/ui/editor/MediaTab.kt:189-205`, `shared/kotlin/app/absentmotion/editor/KeepMedia.kt:25`
**Problem:** `receive` loops `addPicked` per URI. Each call re-runs `getType`, `mediaDeclaration` (demuxer + `MediaMetadataRetriever` probe) and `keepCopy`, which constructs a new `MediaKeeper` and copies the file. A 50-file drop is 50 sequential probe-and-copy cycles, and layers appear one by one.
**Fix:** Batch the drop: resolve types/metadata with bounded parallelism, create one `MediaKeeper` for the batch, copy in parallel, then add the resulting declarations in one edit pass.
**Impact:** Large drops finish proportionally faster and the editor is not fed layers one at a time.
**Effort:** M

### 10. Layer-clipboard detection assumes "true" when the clipboard is unavailable
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskTransfer.kt:34`, `android/src/main/kotlin/app/absentmotion/platform/AndroidPlatform.kt:688`
**Problem:** Both probes fall back to `true` when they cannot read the clipboard (`?: true`, `?: return true`). `pasteClipboard` then takes the `pasteLayer()` path and skips media paste, doing work for a copy that does not exist.
**Fix:** Treat an unreadable clipboard as "no layer copy" and fall through to media paste.
**Impact:** Avoids a wrong and failing paste path on locked/remote clipboards.
**Effort:** S

---

## Home screen drops

### 11. Home drops write the library before the import coroutine starts
**File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/HomeFileDrop.kt:56-58`
**Problem:** `DeskLibrary.remember(files)` runs synchronously in `onDrop` (AWT thread), then `scope.launch` runs the import. This is the two-write path from #4 on the drop thread.
**Fix:** Move `remember` into the launched coroutine, or drop it entirely for files that are about to be imported (the project/media store records what it needs).
**Impact:** Removes preference IO plus a library refresh from the drop callback.
**Effort:** S

### 12. Home import pills serialise every import behind one mutex
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeImport.kt:102-108`
**Problem:** `receive` holds `lock` for the whole `importFiles` call and only publishes pills afterwards. A second drop waits on the mutex with no visible feedback, and a large batch produces no progress until it finishes.
**Fix:** Run imports on a shared background worker with a per-batch id; release the mutex around the import and publish a "importing N files" pill immediately, updating it per file.
**Impact:** Drops no longer appear frozen, and queued drops start as soon as the worker is free.
**Effort:** M

### 13. Dropped media is probed twice when it creates a new project
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:406-411`, `shared/kotlin/app/absentmotion/ui/editor/MediaTab.kt:201`
**Problem:** `newProjectFor` calls `contentResolver.getType` for each file and `mediaDeclaration` for the first visual to size the scene; then `queueMedia` → `addPicked` → `mediaDeclaration` probes the same file again. Both probes open the demuxer and metadata retriever.
**Fix:** Keep the declaration produced by `newProjectFor` and pass it into the first `addPicked` (or cache declarations by `uri+lastModified` for the duration of the drop).
**Impact:** Halves decoder/metadata setup for the file that defines a new project — usually the largest file in the drop.
**Effort:** M

### 14. Drop delivery is a serial loop that also clears other projects' pastes
**File:** `shared/kotlin/app/absentmotion/ui/editor/MediaPicks.kt:98`, `:100-103`
**Problem:** `pastes.toList().also { pastes.clear() }` discards pastes queued for other projects. `while (drops.isNotEmpty())` awaits each `receive`, including link downloads capped at 512 MB, so later drops and pastes wait behind the first one.
**Fix:** Filter pastes by `projectId` instead of clearing the list, and dispatch each drop to its own coroutine with a small concurrency limit.
**Impact:** Other projects' pastes are not lost, and a large download no longer stalls unrelated drops.
**Effort:** M

---

## Library tile → canvas drag

### 15. Tile drag and tile click share one pointer handler with no intent gate
**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskLibrary.kt:213-217`
**Problem:** `detectDragGestures` starts after the default touch slop and then consumes every change. On desktop with a mouse, a slightly shaky click becomes a ghost drag, cancels the tile's `clickable`, and runs `finishDeskDrop` on release; the same slop is also used for touch, so the threshold is wrong for both input types.
**Fix:** Require the pointer to leave the tile bounds by a larger, pointer-type-aware margin before starting the ghost, and keep the click path untouched below that margin.
**Impact:** Fewer accidental ghost drags and cancelled clicks when selecting media.
**Effort:** S

### 16. Drag position is published through three global snapshot states
**File:** `shared/kotlin/app/absentmotion/ui/editor/DeskDrop.kt:22-24`
**Problem:** `item`, `at` and `outside` are process-global `mutableStateOf` values; `at` is written on every pointer move and read by the ghost's layout, the preview outline draw, the library outline draw and the drop test. One write invalidates all of them.
**Fix:** Keep `at` in a state holder owned by the drag gesture and read it only by a small overlay; expose a `derivedStateOf` hit-test result (`overPreview`/`overLibrary`) for the outlines.
**Impact:** Per-move invalidation is limited to a small overlay instead of the preview and the whole library column.
**Effort:** M

### 17. Library drop outline is drawn inside the scrolling grid
**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskMedia.kt:129-133`
**Problem:** `Modifier.libraryDropZone()` is applied to the root `Column` of `DeskMedia`/`DeskAudio` and uses `drawWithContent` that reads `DeskDrop.at`/`outside`, so every drag move invalidates the draw of the whole lazy grid and its scrollbars.
**Fix:** Hoist the rectangle to a non-scrolling sibling overlay (`Box(Modifier.matchParentSize().drawBehind { … })`) whose only input is the hover booleans.
**Impact:** No full-panel re-rasterisation while dragging over the library.
**Effort:** S

### 18. Preview drop outline is drawn inside the preview subtree
**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskWorkspace.kt:185-186`
**Problem:** The `drawWithContent` that paints the drop outline is on the same `Box` that hosts `Preview(state)`, so each drag move invalidates the composable that owns the rendered scene surface.
**Fix:** Add a `Box(Modifier.matchParentSize())` overlay above the preview and draw the outline there, reading only `DeskDrop.outside` and a cached rect.
**Impact:** The preview subtree is not invalidated per drag move.
**Effort:** S

---

## Layer drag in the timeline

### 19. Reordering a layer group rebuilds the scene twice per row change
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1739`
**Problem:** `state.scene.reorderBlock(group, id, index)` is evaluated to compare ids and then `state.edit("reorder") { it.reorderBlock(group, id, index) }` evaluates it again — two full `Scene`/layer-list reconstructions for every row the pointer crosses.
**Fix:** Compute `val next = state.scene.reorderBlock(...)` once, compare the resulting id list with the current one, and pass `next` into the edit.
**Impact:** Halves scene rebuild work during multi-select layer drags.
**Effort:** S

### 20. Rubber-band selection rebuilds the id and locked lists on every move
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1450`
**Problem:** `layers.asReversed().map { it.id }` and `layers.filter { it.locked }.map { it.id }.toSet()` allocate two collections and box every id on each pointer move, then assign a new `MultiSelect.ids` set.
**Fix:** Cache the reversed id list and the locked-id set in a `derivedStateOf` keyed by the layers list, and compute the selection range arithmetically.
**Impact:** Removes O(layers) allocation and state writes from every move of a rubber-band drag.
**Effort:** S

### 21. The lift animation requests a frame for the entire drag, even when nothing moves
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1852-1855`
**Problem:** `liftLoop` runs `withFrameNanos` from `lift()` until the drop animation ends and assigns `frameMs` every frame. `frameMs` is read by `shownTop`/`liftAmount`, so the whole timeline is redrawn at display rate while a layer is simply held still.
**Fix:** End the loop (or suspend it) when there are no slides, no drop animation and the pointer is not in an auto-scroll zone; restart it from `liftDrag`/`liftScroll`/`drop`.
**Impact:** Drops a continuous full-timeline redraw for a static held layer.
**Effort:** M

### 22. Snap targets are built on pointer-down
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:1470`, `:1700`
**Problem:** Both grip drags and layer lifts call `sceneSnapTargets`, which walks every layer and every keyframe time (plus bookmarks and the playhead) before the user has moved. It allocates a `Set<Int>` that is often discarded immediately.
**Fix:** Build the set lazily on the first move past slop, or cache it per scene node and playhead frame.
**Impact:** Faster press response and less garbage on keyframe-heavy scenes.
**Effort:** S

---

## Reorder drags in the effect panels

### 23. Reorder drag spins a per-frame loop for its whole duration
**File:** `shared/kotlin/app/absentmotion/ui/editor/Reorder.kt:132-141`
**Problem:** `push()` calls `withFrameNanos` in a loop while a row is held, computing edge speed every frame; when the pointer is in the middle of the list the speed is zero but the loop keeps running.
**Fix:** Exit the loop when `RowDrag.liftedScroll` returns 0 and restart it from pointer/scroll events, or drive auto-scroll from a `NestedScrollConnection`.
**Impact:** Removes idle display-rate wakeups during long-press reorder drags.
**Effort:** M

### 24. Every reorder drop rebuilds the whole row list through `key(generation)`
**File:** `shared/kotlin/app/absentmotion/ui/editor/Reorder.kt:118`, `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:146`, `shared/kotlin/app/absentmotion/ui/editor/panels/EffectsPanel.kt:180`, `shared/kotlin/app/absentmotion/ui/editor/panels/BorderShadowPanel.kt:392`
**Problem:** `generation++` at the end of a drop changes the `key` around the row loop, disposing and recreating every row and its `remember` state (colour pickers, previews, expanded sections), then remeasuring the list.
**Fix:** Key rows by effect identity and apply the new order to the existing list; remove `generation` once the reorder no longer needs a composition restart.
**Impact:** Avoids a full row recreation/relayout after every reorder.
**Effort:** M

### 25. Reorder animates every row through `drawWithContent` transforms
**File:** `shared/kotlin/app/absentmotion/ui/editor/Reorder.kt:145-158`
**Problem:** Each row runs `animateFloatAsState` and a custom `drawWithContent` that translates and scales only the held row or shifts the others. While a drag is active all rows animate, so every frame re-records their draw commands.
**Fix:** Use `Modifier.graphicsLayer`/`offset` (layout-independent) and animate one shared progress value for the shift, invalidating only rows whose shift changed.
**Impact:** Fewer row draw invalidations per frame during reorder.
**Effort:** M

---

## Android drop targets

### 26. Editor drop filter rejects project and effect files and allocates per check
**File:** `android/src/main/kotlin/app/absentmotion/ui/editor/EditorDrop.kt:49-52`
**Problem:** `shouldStartDragAndDrop` accepts only `image/*`, `video/*` and `text/*`; a project `.zip`, an `.abmfx` effect or a `.json` effect shows no drop on Android although the desktop import path accepts them. Each evaluation also calls `toAndroidDragEvent()` and allocates a three-element `listOf`.
**Fix:** Include `application/zip`, `application/octet-stream`, `application/x-abmfx` and `text/uri-list`, and hoist the mime array to a constant. Cache the `DragEvent` wrapper per event.
**Impact:** Consistent drop behaviour with desktop and less garbage per drag event.
**Effort:** S

### 27. Home drop accepts any clip, then rejects most of them
**File:** `android/src/main/kotlin/app/absentmotion/ui/home/HomeFileDrop.kt:43-45`, `:56`
**Problem:** Acceptance is only `clipDescription != null`, so a plain-text or unsupported drag highlights the home screen as a valid target; `onDrop` then builds the URI list, filters schemes, and returns `false`, producing no result.
**Fix:** Accept only clips whose description has a media/archive MIME type or whose items have `content:`/`file:` URIs, and reject text with no parseable link before showing the target.
**Impact:** No misleading drop affordance and no wasted item mapping for text drags.
**Effort:** S

---

## Import pipeline

### 28. A package import decompresses the archive three times
**File:** `shared/kotlin/app/absentmotion/library/Importer.kt:155`, `:183`, `:235`
**Problem:** `eachEntry` opens a fresh `ZipInputStream` for the manifest pass, the scene pass and the copy pass. A 1 GB package is decompressed three times and every entry is walked three times.
**Fix:** Extract once to a temp directory (or a single pass that records needed entries) and operate on the extracted files; keep the same entry/byte limits.
**Impact:** Roughly one third of the archive IO for every dropped package.
**Effort:** L

### 29. The importer opens the input stream twice before choosing a parser
**File:** `shared/kotlin/app/absentmotion/library/Importer.kt:118`, `:126`
**Problem:** `val head = stream().use { it.readAtMost(4096) }` opens the source, and then `stream()` is opened again for the XML path (and once more per `eachEntry` for packages). On Android each open is a content-provider round-trip.
**Fix:** Read the head from a buffered stream that stays open and pass the same handle to `readText`/`ZipInputStream`.
**Impact:** One fewer provider/file open per import; on remote providers this can be tens of milliseconds each.
**Effort:** M

### 30. Duplicate media targets re-read the first copy from disk, and the byte budget is charged twice
**File:** `shared/kotlin/app/absentmotion/library/Importer.kt:239`
**Problem:** For every target after the first, `targets.first().inputStream()` is reopened and copied again. `written` is decremented for each duplicate, so shared media counts multiple times against `limits.unpacked` and can falsely reject a valid package.
**Fix:** Copy the entry into the first target, then `Files.copy` it to the remaining targets, charging the byte count once.
**Impact:** Removes redundant reads for multi-scene packages and stops the unpacked-limit false positive.
**Effort:** S

### 31. Font deduplication reads every existing font in full
**File:** `shared/kotlin/app/absentmotion/library/Importer.kt:409`
**Problem:** For each bundled font, `dir.listFiles()?.firstOrNull { it.length() == size && it.readBytes().contentEquals(checked) }` reads candidates in full until one matches, so importing a package with many fonts re-reads most of the font directory.
**Fix:** Index existing fonts by size and compare bytes only for equal-size candidates; keep a content hash index after the first scan.
**Impact:** Avoids O(fonts × bytes) disk reads on packages with bundled fonts.
**Effort:** M

### 32. The Google font catalogue is re-parsed once per missing font
**File:** `shared/kotlin/app/absentmotion/library/Importer.kt:500`, `shared/kotlin/app/absentmotion/fonts/GoogleFonts.kt:77`
**Problem:** The `googleFont` callback runs `runBlocking { fonts.googleFonts() }` for every missing font, and `googleFonts()` re-reads and re-parses `google-fonts.json` on every call (the network is only skipped while the cache is fresh). The callback is invoked in a per-font loop inside `add`.
**Fix:** Resolve the family list once per `Importer`, build a `family → FontName` map, and pass that to `add`. Cache the parsed catalogue in memory.
**Impact:** Turns N full JSON parses plus N `runBlocking` hops into one per import; avoids a possible network call on the import thread.
**Effort:** S

### 33. Post-import thumbnails render serially before the import returns
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:458-461`, `android/src/main/kotlin/app/absentmotion/MainActivity.kt:649-652`
**Problem:** After the import loop, every report is loaded and rendered through `engine.stillPng` in a `for` loop. A drop of N projects does N full scene setups/renders before `importFiles` completes, delaying the first open and the home pill.
**Fix:** Enqueue thumbnail jobs on a background render queue with limited concurrency and return from `importFiles` after saving the projects.
**Impact:** Drop completion no longer scales with the number of imported projects.
**Effort:** M

### 34. XFL folders are zipped into a temporary archive before import
**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskOpen.kt:33-53`
**Problem:** `xflZip` walks the dropped XFL folder (up to 4000 entries, no byte cap), writes every file into a temp zip, and the importer then opens that zip three times. A folder drop therefore doubles disk writes and IO before anything is parsed.
**Fix:** Let the importer walk the folder directly (an `eachEntry` variant over `File.walkTopDown()`), or stream folder entries through a pipe instead of a temp file.
**Impact:** Removes the zip-write phase and the extra copy of the whole XFL project.
**Effort:** L

### 35. Every import creates and deletes a marker directory per scene
**File:** `shared/kotlin/app/absentmotion/library/Importer.kt:202`, `:244`
**Problem:** `ids.forEach { File(store.mediaDir(it), ImportMarker).apply { parentFile?.mkdirs(); createNewFile() } }` performs two filesystem operations per scene before parsing/relinking, and the same directories are removed afterwards. A 1000-scene package pays 2000 extra syscalls even when no media is copied.
**Fix:** Create the media directory/marker lazily when the first media file is actually written, or track the temporary ids in memory and only materialise directories on success.
**Impact:** Fewer filesystem operations on large multi-scene imports; less churn in the media folder.
**Effort:** S
