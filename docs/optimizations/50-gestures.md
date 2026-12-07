# 50 — Touch gestures, pointer input and gesture conflicts

Read-only audit of the shared Compose gesture/pointer code (preview, drawing, timeline, effect browser, home navigation, desktop chrome and panel sliders). No source files were changed; nothing was built or run. Line numbers refer to the working tree at audit time (2026-12-07); paths are repo-relative.

Effort scale: **S** < 0.5 day · **M** 1–2 days · **L** 3+ days.

---

### 1. `fingers` is a high-water mark, so one pinch poisons the rest of the gesture
**File:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:399`
**Problem:** `fingers = maxOf(fingers, event.changes.size)` never decreases. Once a second finger has touched, `fingers` stays ≥ 2 until the whole gesture ends. Single-pointer branches guard on `fingers == 1` (crop drag at `:475`, point drag at `:427`), so after a pinch the remaining finger can no longer drag a crop edge or a point; multi-pointer branches such as `!(canvasGesture && fingers > 1)` still treat the single remaining finger as a pinch.
**Fix:** Replace the high-water mark with the current count, `event.changes.count { it.pressed }`, and keep the primary pointer as `down.id`. Use the live count in the handle, crop, point and canvas branches.
**Impact:** Pinch-then-drag is a normal editing sequence; today it silently disables crop/point/handle manipulation until the user lifts and starts again.
**Effort:** S

### 2. The preview samples the first pointer change, not the pointer that started the gesture
**File:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:398`
**Problem:** `val position = event.changes.first().position` is used for every single-finger branch, while all deltas are measured from the original `down.position`. When the first pointer lifts and a second remains, or when change ordering changes, `position` comes from a different pointer and the layer/handle/crop jumps by the distance between the fingers.
**Fix:** For single-pointer branches use `event.changes.firstOrNull { it.id == down.id }?.position ?: continue`; for multi-pointer branches use `calculateCentroid()`/`calculatePan()` only, never `position`.
**Impact:** Visible jumps when a second finger touches the preview; worst while resizing a handle or dragging a crop edge.
**Effort:** S

### 3. Preview gesture state is never cleaned up if the pointer stream is cancelled
**File:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:393-535`
**Problem:** The `do { … } while (pressed)` body has no `try/finally`. The cleanup that resets `gesture`, `multiMoving`, `snapGuides` and calls `state.endGesture()` at `:534-555` runs only on the normal exit. A pointer-input cancellation (window focus loss, node detach, a parent taking the stream) skips it, leaving a handle highlighted, the multi-select box hidden, snap guides on screen, and a coalesced edit key such as `"preview-gesture"` open.
**Fix:** Wrap the gesture body in `try { … } finally { state.cancelGesture(...); state.endGesture(); state.snapGuides = emptyList(); gesture = IDLE; multiMoving = false }`, and make the cancellation branch idempotent.
**Impact:** Stuck selection/handle visuals and an unclosed undo coalescing group after a system back gesture or panel change; next edits can merge into the interrupted one.
**Effort:** S

### 4. A second finger on a resize handle performs a single-finger resize instead of a pinch
**File:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:446-462`
**Problem:** The `handle >= 0` branch has no `fingers == 1` guard. If the user already grabbed a corner and then puts down a second finger, the branch still calls `handleScale(handle, …, position + handleGrab, …)` using `position` from the first change; `calculateZoom()` is ignored. The layer is resized from one finger while the user expects a two-finger scale.
**Fix:** Require one pressed pointer for `handleScale`; when a second pointer arrives, cancel the handle edit (`state.cancelGesture("preview-handle")`) and switch to the existing layer pinch path, or ignore the second pointer.
**Impact:** Unintended resize/skew when a second finger is added to a corner grip; one of the most common ways to hold a tablet while editing.
**Effort:** S

### 5. System gesture exclusion rects are rebuilt and republished on every drag frame
**File:** `shared/kotlin/app/absentmotion/ui/editor/Preview.kt:269-274`
**Problem:** `edgePoints` is rebuilt in composition from `quad`, and `DisposableEffect(view, edgePoints, origin)` restarts whenever the list changes. Dragging a handle edits the scene at pointer rate, so `layerQuad` refreshes, `edgePoints` changes, and every frame calls `view.systemGestureExclusionRects = GestureEdges.bands(...)` plus a fresh list and Android `Rect` allocations. `setSystemGestureExclusionRects` crosses into `ViewRootImpl` and is not free.
**Fix:** Derive the bands in a `remember`/`derivedStateOf` keyed by quantised handle positions, skip assignment when the rect list is equal, and preferably update exclusions only at gesture start/end (or at a 10–15 Hz throttle) instead of every frame.
**Impact:** Avoids per-frame allocations and view-hierarchy calls while resizing, which shows up as handle-drag jank on Android 10+ devices.
**Effort:** M

### 6. A vanished pointer is treated as a completed freehand stroke
**File:** `shared/kotlin/app/absentmotion/ui/editor/DrawingEditor.kt:463`, `:397`
**Problem:** Both live-stroke loops do `changes.firstOrNull { it.id == down.id } ?: break`. If the change disappears (pointer cancel, node detach, window focus loss), `dropped` remains `false`, and the `finally` calls `finish(live, live.raw.isNotEmpty() && !dropped)`, committing the stroke. The smart-stroke loop at `:397-410` has the same shape and commits its mask areas.
**Fix:** Set `dropped = true` on the null branch and on `!change.pressed && change.isConsumed`; only commit when an explicit, unconsumed up for `down.id` was observed. Guard the smart-stroke commit with the same flag.
**Impact:** Stray brush/mask strokes after an interrupted gesture; hard to notice until undo, and they pollute the layer history.
**Effort:** S

### 7. Every mouse move redraws the whole live-stroke overlay
**File:** `shared/kotlin/app/absentmotion/ui/editor/DrawingEditor.kt:325-333`
**Problem:** The hover tracker writes `cursor` for every pointer event, including mouse moves with no button pressed. `cursor` is read by the same `Canvas` that draws all live strokes and smart-stroke outlines (`:510-517`), so every mouse sample invalidates and redraws that canvas even when idle; on a 1000 Hz mouse this is far more work than the actual stroke.
**Fix:** Draw the brush cursor in a separate small `Canvas` (or a `drawWithCache` overlay) that only depends on the cursor, and throttle cursor updates to one per frame via `withFrameNanos`/`snapshotFlow`. Do not write state when the position is unchanged.
**Impact:** Removes idle desktop redraws and reduces drawing latency when the brush is large or many smart-stroke loops are visible.
**Effort:** S

### 8. The freehand canvas does not exclude the Android back edge
**File:** `shared/kotlin/app/absentmotion/ui/editor/DrawingEditor.kt:321-334`
**Problem:** `FreehandOverlay` is a full-screen `Canvas` with no `systemGestureExclusionRects`. The `Preview` underneath only excludes the selection-handle bands (`Preview.kt:269-274`), which are unrelated to the drawing surface. A stroke that starts within the system back edge (left or right ~20–24 dp) is stolen by the OS and the first part of the stroke is lost.
**Fix:** While a freehand/point drawing session is active, publish exclusion bands along the left and right edges via `LocalView.current.systemGestureExclusionRects` (API 29+, within the 200 dp/edge limit), or around the active stroke; clear them on exit.
**Impact:** Strokes near the canvas edge stop dead or navigate back; this is a common place to start a brush stroke, especially on wide phones.
**Effort:** M

### 9. Any timeline drag direction starts a timeline gesture and blocks the parent scroll
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2148-2153`
**Problem:** When movement exceeds `touchSlop`, `timelineGestures` calls `view.beginDrag(hit, moved, down.position)`. For a vertical drag on a row this returns `Drag.Scroll` (`Timeline.kt:1483`) and consumes subsequent changes, so the timeline’s own row list scrolls. When the lower panel is compressed it is also wrapped in `verticalScroll(scroll, enabled = lower < wanted)` (`EditorScreen.kt:260`); the inner timeline always wins the vertical gesture, so the outer lower-panel scroll cannot be reached from the timeline area.
**Fix:** Make the two vertical scrolls cooperate: when `lower < wanted`, forward vertical drags over the timeline to the outer scroll until the timeline’s own scroll reaches its boundary (a `NestedScrollConnection` or a shared `ScrollState`), or disable the timeline’s internal row scroll while the outer scroll is enabled.
**Impact:** Restores scrolling the editor’s lower half on compact screens, where the timeline otherwise occupies most of the touch area.
**Effort:** M

### 10. Timeline long-press fires while a second finger is down
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:2095-2114`
**Problem:** The long-press wait only tracks `down.id` inside `withTimeoutOrNull`. A second finger does not cancel the timer; when the timeout expires, the branch calls `view.lift`, `view.grabKey` or `view.longPress` even though the gesture is now a two-finger one.
**Fix:** Cancel the long-press wait as soon as `event.changes.count { it.pressed } > 1` (or any non-`down` pointer is pressed), and restart the wait only after returning to one pointer.
**Impact:** A two-finger tap/zoom on the timeline can lift and select a layer at 500 ms, which then also breaks the zoom gesture.
**Effort:** S

### 11. Boundary pages still capture and shift an edge swipe that cannot navigate
**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:324-327`, `:979`
**Problem:** `swipeStart` always returns `true`. On the first/last category, `EffectSwipe.page(pageAt(), listed.size, pull, rtl)` returns `null`, but `effectSwipe` has already consumed the direction change and `swipeDrag` shifts the content by `pull * 0.08`; `swipeEnd` then always animates back. The user gets a rubber-band with no possible destination.
**Fix:** Make `swipeStart` return whether an adjacent page exists (e.g. `pageAt() > 0` / `< listed.lastIndex`, respecting RTL) and let `effectSwipe` return without consuming when `begin` is `false`.
**Impact:** Removes dead edge-swipe tracking and misleading page motion at category boundaries.
**Effort:** S

### 12. `DragArea` never closes the edit when its pointer input is cancelled
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/ColorFillPanel.kt:411-429`
**Problem:** `ended()` runs after `drag(down.id)`, not in a `finally`. `DragArea` is used by the colour wheel, RGB sliders and effect colour pickers (`FullColorPicker.kt:237`, `:293`, `EffectSettings.kt:378`). If the picker/sheet is dismissed mid-drag, the pointer-input coroutine is cancelled, `ended()` is skipped, and the editor’s coalesced edit key is never closed; the next colour change can merge into the interrupted undo group.
**Fix:** Wrap the drag in `try { … } finally { ended() }`, and make the colour-commit path idempotent so a cancelled drag can also restore the value at gesture start if desired.
**Impact:** Prevents an unclosed undo group after dismissing a colour picker while dragging; consecutive colour edits stay individually undoable.
**Effort:** S

### 13. Edge detection uses the root width, not the panel width
**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:971`
**Problem:** `EffectSwipe.fromEdge(at.localToRoot(down.position).x, at.findRootCoordinates().size.width.toFloat(), …)` measures against the root window. On a wide mobile/tablet window the browser is a centred 720 dp sheet; its right edge is far from the window’s right edge, so a swipe from the sheet’s right edge is never recognised, while the geometry for the left edge is also shifted by the sheet’s root offset.
**Fix:** Use node-local coordinates and `at.size.width`: `fromEdge(down.position.x, size.width.toFloat(), edge)`. Keep the root conversion only for gestures that must start at the physical screen edge.
**Impact:** Edge-swipe navigation works on phones but silently fails on the right edge of wide tablet sheets.
**Effort:** S

### 14. Once chosen horizontal, an edge swipe consumes vertical movement too
**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:974-990`
**Problem:** Direction is decided once, at the first event that crosses `touchSlop`. After `begin`, the loop reads at `PointerEventPass.Initial` and consumes every subsequent change, with no re-check of `dx`/`dy`. A diagonal gesture that begins horizontally and then turns vertical keeps dragging the page and blocks the list’s scroll.
**Fix:** Use `awaitHorizontalTouchSlopOrCancellation` with an orientation lock for the commit phase, and cancel the swipe if `abs(dy)` dominates after the start.
**Impact:** A user trying to scroll from near the edge gets a page drag instead, and the list stays put.
**Effort:** S

### 15. Drag-and-drop from a library tile steals touch scrolling
**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskLibrary.kt:213-218`
**Problem:** `deskDrag` uses `detectDragGestures`, which starts on any drag past touch slop and consumes it. In desk layout on a touch tablet, dragging the library grid to scroll starting on a tile starts `DeskDrop` instead; the parent grid never receives the scroll.
**Fix:** Use `detectDragGesturesAfterLongPress` for `PointerType.Touch`/`Stylus`, and keep immediate `detectDragGestures` only for `PointerType.Mouse` (wrap both in one `pointerInput` that checks `down.type`).
**Impact:** Touch users can no longer scroll the media/object library by dragging over tiles; every scroll attempt arms a drop.
**Effort:** M

### 16. `holdToPick` opens the menu after 300 ms without checking whether the finger moved
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:845-852`
**Problem:** The wait is `withTimeoutOrNull(HoldMs) { waitForUpOrCancellation() }`; `waitForUpOrCancellation` only cancels when a change is consumed or leaves bounds. During the 300 ms hold the code never compares `change.position` to `down.position`, so a slow drift (or a scroll that has not crossed slop yet) still opens the menu; the post-timeout loop then consumes movement, blocking the scroll that was starting.
**Fix:** Replace the timeout with a loop that records the start position and aborts if either the pointer lifts or `(change.position - down.position).getDistance() > viewConfiguration.touchSlop`, before calling `open()`. Use the same helper as `BottomBar`/`PageDots`.
**Impact:** Prevents accidental “hold to pick” menus during slow scrolling on the project list and New Project sheet.
**Effort:** S

### 17. The opening overlay blocks input for 250 ms while still fully transparent
**File:** `shared/kotlin/app/absentmotion/ui/home/ProjectSafetyUi.kt:96`
**Problem:** `OpeningOverlay` puts `pointerInput { detectTapGestures { } }` on a full-screen box immediately; `shown` only becomes `true` after `delay(250)` (`:94`), and the background is transparent until then. Every tap during the first 250 ms is consumed by an invisible overlay, including taps on the screen that opened the project.
**Fix:** Apply the tap-blocking modifier only when `shown` is true (or delay composition of the overlay until `shown`), and keep the cancel button’s own interaction outside that block.
**Impact:** Removes a quarter-second of dead input at every project open, which currently looks like the app ignoring taps.
**Effort:** S

### 18. Desktop project cards select on every press, including scrolls and right-clicks
**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:483`
**Problem:** `.pointerInput(onSelect) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = Initial); onSelect() } }` runs on the down of every button and every drag. Scrolling the `LazyVerticalGrid` by dragging a card selects that card before the scroll starts; right-click and middle-click also select. The same click is then handled again by `combinedClickable(onClick = onSelect)`.
**Fix:** Remove the extra pointerInput and let `combinedClickable` handle selection/open; if selection must happen on press, check `event.buttons.isPrimaryPressed`, `down.type`, and that the gesture has not moved past slop before selecting. Key the modifier on a stable value (`rememberUpdatedState(onSelect)`) instead of the freshly allocated lambda.
**Impact:** Scrolling the desktop project grid no longer changes selection, and right-click no longer triggers the primary action. Also stops the pointer node from being torn down on every recomposition due to the unstable lambda key.
**Effort:** S

### 19. The desktop scrollbar’s 14 dp edge hit zone swallows clicks intended for content
**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskScrollbar.kt:99-104`
**Problem:** The scrollbar modifier wraps the scroll container and reads at `PointerEventPass.Initial`. Any primary press in the rightmost 14 dp (when the scroll range is non-null) is consumed (`change.consume()`) and begins a scrollbar drag, before the child row/button ever sees a `Main` pass. A control in that strip cannot be clicked; the press also jumps the scroll position because `wanted - now.position` is dispatched from the press point.
**Fix:** Activate the scrollbar only when the press is on the thumb (or after a horizontal/vertical movement threshold), add a hover cursor, and skip the edge claim for presses whose hit target is a child control. At minimum, shrink the hot zone and do not scroll on the initial press.
**Impact:** Restores clickability of right-edge buttons and stops accidental scroll jumps in desk lists.
**Effort:** S

### 20. Scrollbar range metadata is rebuilt on every pointer event, including hover
**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskScrollbar.kt:94-100`
**Problem:** `val r = measure(size.height.toFloat())` runs before the `near` test. For `LazyListState`/`LazyGridState` this reads `layoutInfo.visibleItemsInfo`, computes row counts, grouping and spacing on every mouse move over the scroll area, even when the pointer is nowhere near the right edge.
**Fix:** Test `change.position.x >= size.width - reach` and the pointer type first, then call `measure` only while hovering/pressing the edge. Cache the `Range` in a `derivedStateOf` or `snapshotFlow` keyed by `firstVisibleItemIndex`/offset.
**Impact:** Removes per-move layout-info scans from all desk scroll surfaces, which is noticeable in large grids and during hover.
**Effort:** S

### 21. Blank areas inside desk sheets dismiss the sheet
**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskChrome.kt:153-158`
**Problem:** `DeskSheetHost` puts `detectTapGestures { close() }` on the full-screen scrim and gives the sized content `Box` only `size`/`clip` — no pointer-input swallower. A tap on an empty part of the sheet (between controls, padding, a gap in a form) reaches the scrim and closes the sheet. `DeskDialog` avoids this with `.pointerInput(Unit) { detectTapGestures { } }` on its card (`:110`), but `DeskSheetHost` does not.
**Fix:** Add the same empty `detectTapGestures` to the sheet content box, or move the outside-dismiss handler to a scrim sibling that sits behind the card and does not receive taps through it.
**Impact:** Stops sheets from closing while users tap empty space inside them, a frequent cause of lost form state.
**Effort:** S

### 22. The global hover counter drives every modal’s cursor and recomposes all hosts
**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskChrome.kt:67-68`
**Problem:** `deskCursor()` reads `HoverTargets.count`, a process-wide `globalState` incremented by every `PressIndication` hover (`Motion.kt:246-248`, `:271`). `DeskCursorHost` wraps every desk dialog/sheet, so any hover enter/exit anywhere recomposes all open hosts, and all of them switch to the hand cursor whenever any one hover target exists — including over blank modal areas.
**Fix:** Use per-node `Modifier.hoverable`/`pointerHoverIcon` on the controls that actually need the hand cursor, or provide the cursor through a local interaction source instead of a global count. Do not read a global hover count in a composable modifier.
**Impact:** Removes global recompositions on every hover and fixes the cursor showing a hand over non-interactive modal background.
**Effort:** M

### 23. Double-tap reset fires on the second press-down, before the user can turn it into a drag
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:306-312`
**Problem:** `holdAndDoubleTap` detects the second tap on its down, calls `down.consume()`, waits for a single `PointerEventPass.Final`, and then invokes `onDoubleTap()` while the finger is still down. A second touch that was intended to start a drag resets opacity/rotation/pivot immediately, and because the down was consumed the companion slider/dial gesture never gets a chance to start.
**Fix:** Treat the second tap as a candidate until its up: use `waitForUpOrCancellation` (or a loop) and require no movement beyond `slop` before consuming and invoking `onDoubleTap`. Do not consume the down until the reset is committed.
**Impact:** Removes accidental resets from double-touch/drag sequences and makes the second tap cancellable by moving.
**Effort:** M

### 24. `typeOnDoubleTap` treats any unconsumed press-and-release as a tap
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:360-369`
**Problem:** The pointerInput waits for `waitForUpOrCancellation(PointerEventPass.Initial)` and records a tap whenever an up arrives, without comparing the position to the down. In panels that are not inside a scroll container, a press-drag-release over a number field counts as a tap; the `TapPair` then selects or opens the keypad, and a drag can also prime a double tap for the next gesture.
**Fix:** Track the down position and set a `moved` flag when the distance exceeds `viewConfiguration.touchSlop`; only call `taps.released`/`taps.cancelled` for an unmoved, unconsumed up. Consume the down once the field claims the gesture.
**Impact:** Dragging across a numeric field no longer selects it or opens the keypad; number entry becomes predictable on touch.
**Effort:** S

### 25. A cancelled ruler gesture is recorded as a tap and primes the next tap as a double tap
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:236-237`
**Problem:** After `awaitHorizontalTouchSlopOrCancellation` returns `null`, the code does `lastTap[0] = currentEvent.changes.firstOrNull()?.uptimeMillis ?: down.uptimeMillis`. That `null` also happens when the parent consumed the gesture or the pointer was cancelled, not only on a clean tap, so a scroll/cancel writes a tap timestamp. The next genuine tap on the ruler is then inside `doubleTapTimeoutMillis` and resets the value.
**Fix:** Record `lastTap` only when the pointer actually went up without slop and without any consumed change; use a `tapped` flag set in the up branch instead of treating every `null` result as a tap.
**Impact:** Stops a single tap from resetting a value after an interrupted ruler drag, which is hard to attribute and reproducible on sheets with scrolling parents.
**Effort:** S

### 26. Any ruler disposal stops every other ruler’s fling
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:191`
**Problem:** `DisposableEffect(Unit) { onDispose { Glide.stop(); … } }` calls the process-global `Glide.stop()`. `Glide` holds one job (`EditorState.kt:49-67`), so leaving a panel/tab while another `RulerSpinner` is flinging cancels that slider’s animation, invokes its `end` callback, and leaves its `running[0]` flag describing a job that no longer exists. Starting a second ruler’s fling while the first is active has the same effect.
**Fix:** Give each `RulerSpinner` its own small glide controller (remembered job + end action) and only cancel that controller on dispose; keep `Glide` for a single app-wide wheel/scrub if needed, but do not let a slider dispose it.
**Impact:** Prevents values stopping mid-fling and prevents a slider being left in a “running” state after a sibling panel is closed.
**Effort:** M

### 27. Ruler fine mode ignores a second pointer and is entered after multi-touch
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:217-234`
**Problem:** The long-press wait tracks only `down.id`; a second finger does not cancel it. At the timeout `fine = true` and `horizontalDrag(down.id)` consume the first pointer’s movement, while the second finger is never assigned. A two-finger touch on a value ruler therefore enters fine mode and edits the value instead of being rejected or forwarded.
**Fix:** Abort the wait/fine path when `event.changes.count { it.pressed } > 1` (or when a non-`down` pointer is present), and do not start `horizontalDrag` unless exactly one pointer remains.
**Impact:** Removes accidental 0.1× value edits when a second finger touches the panel, and leaves the gesture available for the parent.
**Effort:** S

### 28. Ruler double-tap reset ignores where the taps landed
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:208-213`
**Problem:** The double-tap test is time-only: `down.uptimeMillis - lastTap[0] < doubleTapTimeoutMillis`. Two independent taps at opposite ends of the ruler (for example, trying two values quickly) count as a double tap and reset the parameter, even though `holdAndDoubleTap` has a `slop` parameter precisely for this case.
**Fix:** Store the last tap position and require `(down.position - lastTapPosition).getDistance() <= 24.dp.toPx()` in addition to the timeout, matching `holdAndDoubleTap(timing, FlipSlop, …)`.
**Impact:** Stops accidental resets when users inspect or compare two values on the same ruler.
**Effort:** S

### 29. The PointEditor trackpad turns taps on its own buttons into point placement
**File:** `shared/kotlin/app/absentmotion/ui/editor/PointEditor.kt:337-360`, `:381-388`
**Problem:** The pointerInput is on the whole `Trackpad` box, which also contains the Angle/Distance `LockButton`s and the Prev/Next `ContourArrow`s. On a quick up in `Handle.Add` mode it calls `state.placePoint`/`state.closePath` without checking `change.isConsumed`; a tap on a lock/arrow is handled by the child clickable and then again by the trackpad, adding or closing a point.
**Fix:** Move the gesture modifier to an inner `Canvas`/background layer beneath the controls, or check `change.isConsumed` and hit-test the control areas before acting on the up. The controls should be siblings above the gesture surface, not descendants of it.
**Impact:** Fixes duplicate actions (toggle lock + add point) and removes stray points from contour navigation.
**Effort:** M

### 30. Audio FX sliders capture vertical scroll and change value on the initial press
**File:** `shared/kotlin/app/absentmotion/ui/editor/AudioEffectsPanel.kt:248-262`
**Problem:** The slider does `down.consume()`, `move(down.position.x)` immediately, then consumes every move in a loop. Its parent is a `deskVerticalScroll` (`:205`). A vertical scroll starting on any FX slider moves the value instead of scrolling the effect card; there is no horizontal slop or direction check, so even a slight diagonal drag edits the parameter.
**Fix:** Wait for `awaitHorizontalTouchSlopOrCancellation` before consuming or changing the value (as `EffectSlider` does in `EffectSettings.kt:412-423`), and only then start the horizontal drag. Keep the down unconsumed so a vertical parent can win.
**Impact:** Restores vertical scrolling inside expanded audio effects and prevents accidental parameter changes while scrolling.
**Effort:** S

### 31. TemplateEditor’s seek track hijacks vertical scroll and follows the wrong pointer
**File:** `shared/kotlin/app/absentmotion/ui/home/TemplateEditor.kt:426-433`
**Problem:** `Track` calls `onSeek` on the down and consumes every move, inside a `verticalScroll` controls column (`:377`). A vertical drag over the 32 dp track scrubs instead of scrolling. The loop also uses `event.changes.first()` rather than `down.id`; after the first finger lifts, the second becomes the seek source and only that change is consumed.
**Fix:** Require horizontal slop before the first seek, track `changes.firstOrNull { it.id == down.id }`, and stop when that pointer lifts. Do not consume the initial down.
**Impact:** Template preview trimming no longer fights the scroll container, and multi-touch no longer jumps the playhead.
**Effort:** S

### 32. The trim strip changes the range on touch-down and blocks scrolling
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolRange.kt:118-135`
**Problem:** The 60 dp range strip calls `place(which, …)` on the down and then `drag(down.id) { place(...); consume() }` for every movement. It sits in the tools body, which is a `verticalScroll` (`ToolsTab.kt:445`). A vertical scroll starting on the strip immediately moves the trim handle and prevents the page from scrolling.
**Fix:** Capture only after horizontal slop (or when the down is within the edge/thumb grab zone), do not move the handle on a bare down, and forward vertical-dominant gestures to the parent.
**Impact:** Prevents accidental trim changes while scrolling the Tools screen; trimming still works from a deliberate horizontal drag.
**Effort:** M

### 33. Export preview’s scrubbing flag is never cleared when the gesture is cancelled
**File:** `shared/kotlin/app/absentmotion/ui/export/ExportPreview.kt:389-397`
**Problem:** `SeekBar` calls `done()` after `drag(down.id)`. If the pointer input is cancelled (window focus loss, node detach, a parent taking the stream), `drag` exits by cancellation and `done()` never runs; `scrubbing` stays `true` (`:340-347`), so the preview stops applying position updates even though the finger is gone.
**Fix:** Wrap the drag in `try { … } finally { done() }`, and make `onSeek`/`onDone` idempotent so a cancellation can also restore the last confirmed position.
**Impact:** Removes a stuck-scrub state that makes the export preview appear frozen after an interrupted seek.
**Effort:** S

### 34. SquareChooser switches from pinch back to corner resize without re-anchoring
**File:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:2128-2137`
**Problem:** `corner` is computed once from the initial down and never invalidated. If the user starts a pinch with a finger near a corner, the two-pointer branch scales; when one finger lifts, `pressed.size == 1` and the `corner >= 0` branch immediately calls `now.dragged(corner, remainingFingerPosition, …)`. There is no grab offset, so the grabbed corner jumps to the remaining finger and the crop square snaps/resizes abruptly. `event.changes.first()` also does not ensure the remaining pointer is the one that was being tracked.
**Fix:** Track the pointer id that owns the corner drag and a grab offset; after a pointer-count change (pinch → one finger), re-anchor or require a fresh down before allowing corner resize. Use the change for the active pointer id, not `first()`.
**Impact:** Prevents large crop-square jumps after a pinch in the community thumbnail picker.
**Effort:** M

### 35. Bottom-bar long press is not cancelled by a second finger
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:998-1024`
**Problem:** The 500 ms wait only watches `down.id`; a second finger does not end it. Once the timeout expires, the bar enters slide mode, consumes the first pointer at `PointerEventPass.Initial`, and uses the finger’s x position to change tabs while the second finger remains free to hit another tab. A resting hand or a second touch can therefore change pages and start a competing tab action.
**Fix:** Abort the long-press wait as soon as any other pointer is pressed (or `event.changes.count { it.pressed } > 1`), and require exactly one pointer to enter slide mode.
**Impact:** Removes accidental page switches from multi-touch on the bottom navigation bar.
**Effort:** S
