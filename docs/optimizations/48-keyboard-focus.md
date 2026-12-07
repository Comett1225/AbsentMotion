# Keyboard Shortcuts and Focus Handling

Read-only audit of shortcut dispatch and focus management in the desktop and Android UI. Line numbers refer to the current tree.

## 1. Held keys never auto-repeat repeating actions

**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskKeys.kt:20-21, 41-45, 76`

**Problem:** `fresh()` overwrites the timestamp on every key-down and returns false when the previous down for that key was less than 2.5 s earlier. OS key repeat sends key-down events without key-up, so `first` stays false forever during a hold. Actions with `repeats = true` (frame step, scrub, nudge, timeline zoom, undo/redo) therefore run once and then do nothing until the key is released.

**Fix:** Use the platform repeat flag (`KeyEvent.nativeKeyEvent.repeatCount` on desktop, as the Android handler already does) instead of elapsed time. Run when `repeatCount == 0`, and when `repeatCount > 0` only if `action.repeats` is true. Keep key-up tracking only for lost-key recovery.

**Impact:** Holding Left/Right cannot scrub, and held nudge/zoom keys feel dead. The existing `heldKeysActOnce` test hides this because it sends a release between every press.

**Effort:** S

## 2. Freshness is tracked per key code, not per chord

**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskKeys.kt:71-76`

**Problem:** `down` is keyed by `event.key.keyCode` and is populated before the modal, bindable and typing guards. Two actions that share a key with different modifiers share one timestamp. Holding K for `NextKeyframe` and then pressing Alt makes the `AddKeyframe` key-down look like a repeat (`first == false`); because `AddKeyframe` has `repeats = false`, line 76 consumes the event without running it.

**Fix:** Key the map by the full `MenuKey`/chord and only record eligible events (after the guard, or using the native repeat flag). Add a regression test that holds K and then presses Alt+K.

**Impact:** Modifier-changed shortcuts are silently swallowed while another shortcut on the same physical key is held.

**Effort:** S

## 3. Global shortcuts repeat on key hold

**File:** `pc/src/standins/kotlin/app/absentmotion/desk/Desk.kt:104-116`, `pc/src/main/kotlin/app/absentmotion/pc/Main.kt:112`

**Problem:** `DeskGlobalKeys.handle` has no repeat filter. Every OS repeat of Ctrl+Q calls `app.requestQuit()` again, and every repeat of Ctrl+N increments `newProjectTick`. `requestQuit` starts another shutdown coroutine each time.

**Fix:** Read `nativeKeyEvent.repeatCount` and ignore repeats for one-shot globals (Settings, NewProject, Quit). Only the scale actions should repeat, and they should still coalesce through `DeskScale.set`.

**Impact:** Holding Ctrl+Q can queue duplicate quit/save work; Ctrl+N can fire several project-open requests before the first one finishes.

**Effort:** S

## 4. Media viewer keys are unreachable or repeat-strobed

**File:** `pc/src/standins/kotlin/app/absentmotion/ui/export/DeskMediaViewer.kt:91-104`, `pc/src/standins/kotlin/app/absentmotion/desk/DeskKeys.kt:60-61`

**Problem:** The viewer installs `DeskKeys.viewer` and relies on the main window's preview handler, but its `Popup(focusable = true)` owns focus and there is no `onPreviewKeyEvent` or `focusRequester` inside the popup. On desktop the main-window handler can be bypassed, leaving Space and arrow keys dead. Where the main window does see the keys (Android/DeX), the viewer has no repeat guard, so holding Space toggles playback at the OS repeat rate.

**Fix:** Attach a focused key handler directly to the viewer popup (`focusRequester`, `focusable`, `onPreviewKeyEvent`) and ignore repeats for Space. Let the global `viewer` slot remain only as an Android fallback.

**Impact:** Full-screen preview keyboard controls are unreliable on desktop and can strobe playback on keyboard-equipped Android devices.

**Effort:** S

## 5. Holding Escape pops several UI levels

**File:** `pc/src/main/kotlin/app/absentmotion/pc/Main.kt:111`

**Problem:** The window preview handler calls `DeskBack.back()` for every Escape key-down, including OS repeats. One held Escape can dismiss a dialog, close a panel and step the editor back several times.

**Fix:** Require `nativeKeyEvent.repeatCount == 0` before calling `DeskBack.back()`, or route Escape through the same repeat gate used for shortcuts.

**Impact:** A held Escape skips past the intended UI level and can close work unexpectedly.

**Effort:** S

## 6. Escape is disabled while typing and several fields have no Escape handler

**File:** `pc/src/main/kotlin/app/absentmotion/pc/Main.kt:111`, `shared/kotlin/app/absentmotion/ui/editor/TextEditor.kt:247-259`, `shared/kotlin/app/absentmotion/ui/editor/EditorTopBar.kt:216-228`, `shared/kotlin/app/absentmotion/ui/editor/SearchField.kt:104-114`

**Problem:** Escape only reaches `DeskBack` when `DeskTyping.active == 0`. While a field has an active IME session the window skips the back stack, `DeskKeys.handle` does not handle Escape, and the fields above have no Escape handler. The result is that Escape does nothing until focus is moved with the mouse. `TextEditor` (multi-line text), the top-bar name field and every `SearchField` are affected; `DeskNameField` is the exception.

**Fix:** Give these fields an explicit Escape path (revert or clear focus and consume), or in the window preview clear focus from the editable first and let a second Escape reach `DeskBack`. Do not rely on a focused text field consuming Escape.

**Impact:** Keyboard users cannot leave search or text editing with Escape and cannot dismiss a field-containing dialog without a pointer.

**Effort:** S

## 7. Text focus is inferred from the IME session, not the focus tree

**File:** `shared/kotlin/app/absentmotion/desk/DeskTyping.kt:11-23`, `pc/src/standins/kotlin/app/absentmotion/desk/DeskKeys.kt:73`

**Problem:** All shortcut guards use `DeskTyping.active`, an integer incremented by `InterceptPlatformTextInput`. A field can be focused before its input session starts, and platforms or custom input paths can bypass the interceptor. In those windows, single-letter shortcuts (Q/W/Delete/Space/digits) run while the caret is in a field.

**Fix:** Track editable focus independently (`onFocusChanged`/`FocusManager` into a counter or snapshot state) and block shortcuts when either the editable-focus counter or the IME counter is non-zero. Keep the IME counter for keyboard-show/hide decisions only.

**Impact:** A fast keystroke right after clicking a field can trim, split or delete project content instead of typing. The failure mode is data-changing.

**Effort:** M

## 8. Desktop and Android modal guards have drifted apart

**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskKeys.kt:47-50`, `android/src/main/kotlin/app/absentmotion/platform/DeskKeys.kt:14-17`, `shared/kotlin/app/absentmotion/ui/editor/EditorScreen.kt:158-166`

**Problem:** Each platform maintains a hand-written modal list, and they already disagree. The Android list includes `toolOpen` but omits `userTool`, `pointsAsk`, `captionsOpen` and `recordOpen`; the desktop list includes `easingHint` but not `pointsAsk`. An overlay added in shared UI only blocks shortcuts if someone remembers to edit both lists.

**Fix:** Add one shared `EditorState.blocksShortcuts()` (or an explicit modal-depth snapshot) used by both handlers and by `DeskWorkspace`. Cover every overlay flag in `EditorState` and add a test that compares the shared predicate against the flags.

**Impact:** With a hardware keyboard, shortcuts can act on the editor behind a sheet or alert that the current platform list does not know about.

**Effort:** S

## 9. Effect browser consumes keys before the modal guard

**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskKeys.kt:70-73`

**Problem:** `DeskDrop.browserKey` is invoked before `modal(state)` is checked. The effect browser stays composed while a nested `DeskDialog`/confirm is open, so arrow keys and Ctrl+Tab are still consumed by the hidden browser instead of the top dialog.

**Fix:** Move the `browserKey` branch after the modal/typing/bindable guard, or put the same guard inside the callback.

**Impact:** Keys disappear behind a confirm, and the underlying browser page changes while the user is interacting with the dialog.

**Effort:** S

## 10. Global shortcuts ignore every modal

**File:** `pc/src/standins/kotlin/app/absentmotion/desk/Desk.kt:104-116`

**Problem:** `DeskGlobalKeys.handle` checks typing and bindability but never `DeskModals.open` or editor modal state. Ctrl+Plus/Minus/0 changes the entire UI scale while a dialog is open; Ctrl+, pushes a Settings modal on top of the current modal; Ctrl+Q starts quitting from inside a modal.

**Fix:** Guard global actions with the shared modal predicate. If zoom must work everywhere, allow only the three scale actions and suppress Settings/NewProject/Quit while a modal owns focus.

**Impact:** The whole app remeasures and changes scale behind a modal, and modal stacks can be opened unintentionally.

**Effort:** S

## 11. Android never maps Escape to the Back stack

**File:** `android/src/main/kotlin/app/absentmotion/MainActivity.kt:904-910`

**Problem:** `dispatchKeyEvent` calls `DeskKeys.handle` and `DeskKeys.global`, neither of which handles Escape; `androidx.activity.compose.BackHandler` observes the system back gesture, not `KEYCODE_ESCAPE`. On DeX and external keyboards, Escape therefore does not close dialogs, sheets or panels unless a particular popup has its own Escape handler.

**Fix:** In `dispatchKeyEvent`, translate `KEYCODE_ESCAPE` key-down into the same action as back (call `DeskBack.back()` on desktop-aligned code, or `onBackPressedDispatcher.onBackPressed()` on Android) and consume it when handled.

**Impact:** Escape is a dead key on Android with a keyboard, which breaks parity with the desktop UI and the keyboard shortcuts help page.

**Effort:** S

## 12. Panel chords ignore Meta and the bindability rules

**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskWorkspace.kt:157-160`, `shared/kotlin/app/absentmotion/desk/DeskShortcuts.kt:231-240`, `shared/kotlin/app/absentmotion/ui/editor/DeskDrop.kt:30-33`

**Problem:** The workspace's local preview handler calls `DeskDrop.panelChord(event)` without `DeskShortcuts.bindable(event)`, and `chord()` has no Meta field. On Windows, Win+Ctrl+1 is rejected by `DeskKeys.handle` as unbindable but still reaches this handler, where it becomes the same `MenuKey` as Ctrl+1 and toggles the Library. Foreign modifiers can therefore trigger panel shortcuts.

**Fix:** Require `DeskShortcuts.bindable(event)` in this handler, or add Meta to `MenuKey`/`chord()` so foreign-modifier chords cannot collide. Cover it with a test for Win+Ctrl+1 and Ctrl+Alt+1.

**Impact:** OS-level shortcuts can unexpectedly open or close the editor panels.

**Effort:** S

## 13. Shortcut capture accepts Tab, Enter and OS-reserved chords

**File:** `pc/src/standins/kotlin/app/absentmotion/desk/DeskKeys.kt:30-31`, `shared/kotlin/app/absentmotion/ui/editor/desk/ShortcutMenu.kt:46-54`, `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskSettings.kt:249-259`

**Problem:** `bindable()` only rejects the foreign command modifier and AltGr. Tab, Enter, F1/F10 and system chords such as Alt+F4 or Alt+Space are captured as normal shortcuts. Once Tab is bound, the window preview consumes it globally and focus traversal stops working; Enter can no longer activate dialog buttons.

**Fix:** Reject navigation and system keys in `bindable()` (Tab, Enter, Escape, F1, F10, Alt+F4, Alt+Space, and the platform window-menu keys) and show a short reason in the capture row instead of silently staying in capture mode.

**Impact:** A single rebinding can make the rest of the app unusable by keyboard, with no obvious way to recover except resetting bindings from the still-clickable settings page.

**Effort:** S

## 14. Hidden macOS Quit still owns Cmd+Q

**File:** `shared/kotlin/app/absentmotion/desk/DeskShortcuts.kt:126, 130, 136, 152-153`

**Problem:** `shown` hides `Shortcut.Quit` on macOS, but `keys()`, `find()` and `conflict()` still use its default `Cmd+Q`. Assigning Cmd+Q to another action reports a conflict with an action the settings page does not display, and the hidden action keeps the chord after a reset.

**Fix:** Exclude hidden actions from default conflict claims on macOS, or show Quit in the list with a note that the OS owns the key. Keep the registry and the visible list consistent.

**Impact:** Users cannot understand or cleanly reuse Cmd+Q, and the conflict message names an invisible action.

**Effort:** S

## 15. One malformed saved shortcut drops every custom binding

**File:** `shared/kotlin/app/absentmotion/desk/DeskShortcuts.kt:249-260`

**Problem:** `decode()` wraps the entire map in one `runCatching`. A single non-array value, non-string entry or malformed key in the `shortcuts` preference throws, the whole decode returns `emptyMap()`, and every custom binding silently reverts to defaults on startup.

**Fix:** Decode each action in its own `runCatching`, keep valid entries, drop only the bad one, and log the broken action/key. A corrupted preference should never reset unrelated bindings.

**Impact:** A partial write or hand edit silently discards all user customization, which is difficult to notice until a shortcut does the wrong thing.

**Effort:** S

## 16. Hard-coded drawing keys bypass the shortcut registry

**File:** `shared/kotlin/app/absentmotion/ui/editor/DrawingKeys.kt:28, 39-59`

**Problem:** Drawing mode handles Alt+=/Alt+-/Alt+0, B/P/F/E and the digit row directly, before `DeskShortcuts.find`. These chords are not `Shortcut` entries, so the conflict checker lets users bind the same chords to other actions; in drawing mode the hard-coded handler wins and the custom action never runs. Alt+= is typical for canvas zoom, so this collision is easy to create.

**Fix:** Register the drawing-only actions in `Shortcut` with a drawing scope, or at minimum consult `DeskShortcuts.find(chord)` and decline the hard-coded action when the chord is already claimed.

**Impact:** Settings promises a binding that is silently ignored in drawing mode, and the same chord has two different meanings.

**Effort:** M

## 17. Effect browser Ctrl+Tab ignores RTL and collides with custom bindings

**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:354-361`

**Problem:** The Ctrl+Tab page switch is hard-coded, passes `rtl = false` to `keyPage` while the arrow keys pass the real `rtl` value, and is absent from the shortcut registry. In RTL it pages in the wrong direction, and a user can bind Ctrl+Tab to another action without any conflict warning.

**Fix:** Pass `rtl` to `keyPage`, and either register the page shortcuts as scoped `Shortcut` entries or check the registry before consuming Ctrl+Tab.

**Impact:** RTL keyboard paging feels reversed, and Ctrl+Tab means one thing inside the browser and another everywhere else.

**Effort:** S

## 18. Shortcut labels come from AWT English key names, not the active layout

**File:** `pc/src/standins/kotlin/app/absentmotion/platform/ShortcutPlatform.kt:13`, `shared/kotlin/app/absentmotion/desk/DeskShortcuts.kt:47-62, 132, 245-256`

**Problem:** Only a handful of keys are translated in `shortcutText`; everything else goes through `KeyEvent.getKeyText(nativeKeyCode)`. That produces labels such as "Open Bracket", "Quote" or "Semicolon" for punctuation, and the label can differ from the character printed on a non-US keyboard. The capture path stores only the key code, so the produced `utf16CodePoint` is lost.

**Fix:** Capture and store a display character when one exists, use a complete symbol table for punctuation, and fall back to `Key` only for non-printing keys. Apply the same formatter to menus and tooltips.

**Impact:** Rebinding or reading a punctuation shortcut on a localized keyboard shows a different character than the user pressed, which makes conflict diagnosis unreliable.

**Effort:** M

## 19. There is no visible focus indication

**File:** `shared/kotlin/app/absentmotion/ui/theme/Motion.kt:250-306`, `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:572`

**Problem:** `PressIndication` animates `PressInteraction` and `HoverInteraction` only. It ignores `FocusInteraction`, and this indication is installed app-wide. Buttons, icon bars, cards, tabs and the custom `clickable` surfaces therefore look identical whether or not they have keyboard focus; only text fields show a caret.

**Fix:** Handle `FocusInteraction.Focus`/`Unfocus` in `PressNode` and draw a focus ring or tint. Also add focus handling to the custom hover/press modifiers (`hoverFill`, `deskPress`) used outside the indication system.

**Impact:** Sighted keyboard users cannot tell what Enter or Space will activate. This makes the rest of the keyboard support effectively undiscoverable.

**Effort:** M

## 20. In-window modals do not trap focus

**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskChrome.kt:106-123`, `shared/kotlin/app/absentmotion/ui/home/DeskKit.kt:111-131`

**Problem:** `DeskDialog` and `DeskModal` render a scrim and a focus target inside the main composition, but the editor content remains in the same focus tree and stays focusable. After the last control in the dialog, Tab wraps back to controls behind the scrim; Enter can activate them.

**Fix:** Put the modal content in a focus group and disable focus on the background while it is open (`focusProperties { canFocus = false }` on the host content), or render desktop modals in a real focus-scoped window. Add a test that Tabs past the last dialog control.

**Impact:** Keyboard users can operate invisible editor controls while a modal is open, sometimes changing project state behind a confirmation.

**Effort:** M

## 21. `DeskSheetHost` never takes or returns focus

**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskChrome.kt:147-161`

**Problem:** `DeskSheetHost` registers `BackHandler` and draws a scrim, but unlike `DeskDialog` it has no `FocusRequester`, no `focusable`/`focusTarget`, and no focus restoration. Focus remains on the editor control behind the sheet, so Tab and Enter continue to target the background.

**Fix:** Give the sheet root a focus requester and focus target, request focus when it enters, and restore the invoking control on dismiss. Use the same focus-trap mechanism as `DeskDialog`.

**Impact:** Voice, stretch, record, loop and other sheets are keyboard-hostile: opening one leaves focus behind it, so the first Tab or Enter acts on the editor instead.

**Effort:** S

## 22. Closing dialogs clears focus without restoring the previous target

**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskChrome.kt:101-104, 148-151`, `shared/kotlin/app/absentmotion/ui/home/DeskKit.kt:90-108`

**Problem:** `DeskDialog`/`DeskSheetHost` call `focus.clearFocus()` in `onDispose`, clear it again in `close()`, and never save the control that opened the surface. `DeskModal` does not restore focus at all. Depending on effect ordering, the dispose-time clear can also wipe focus that a successor surface has just requested.

**Fix:** Capture the current focus target/requester before opening, restore it on dispose, and clear focus only if it is still inside the surface being disposed. For nested transitions, hand focus to the successor explicitly.

**Impact:** After every dialog, focus is either nowhere or at the start of the window; keyboard users must re-Tab through the whole UI and may type into the wrong place.

**Effort:** M

## 23. Workspace focus restoration tracks an incomplete modal set and always steals focus

**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskWorkspace.kt:145-146`

**Problem:** `modal` covers Settings, the effect browser, presets, drawing, color and embedding, but not `DeskModals.open`, `exportOpen`, `historyOpen`, `cameraOpen`, `keypad` or `ungroupAsk`. Closing Export or History does not refocus the workspace; closing a tracked modal always calls `focusRequester.requestFocus()`, even if a library search field or another control had focus.

**Fix:** Include the full modal predicate (the shared one from point 8) and restore the last workspace focus target instead of unconditionally focusing the root. Skip the request when focus is already inside the workspace subtree.

**Impact:** Focus is lost after Export/History, and can be stolen from a field after Settings/the effect browser closes.

**Effort:** M

## 24. Home grid selection moves without moving focus

**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:379-391, 424-428, 483-484`

**Problem:** Cards are focusable via `combinedClickable`, but arrow handling lives on the pane's `onKeyEvent`. Pressing Right/Left/Down/Up changes `selected` while focus stays on the old card. Pressing Enter then activates the old card's `combinedClickable` (select), not the pane's `onOpen`, so the newly selected project is not opened. The pane's `onSelect` also requests pane focus, so mouse and keyboard take different paths.

**Fix:** Make the focused card own arrow/Enter handling (or move focus to the newly selected card on each arrow). When the pane handles arrows, call `focusRequester.requestFocus()` only if the pane itself is the intended focus owner, and open the current `selected` id on Enter.

**Impact:** Keyboard navigation shows one selection but activates another, and Enter often only reselects instead of opening.

**Effort:** S

## 25. Search fields have no Escape or focus shortcut

**File:** `shared/kotlin/app/absentmotion/ui/editor/SearchField.kt:104-114`, `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:277-281`

**Problem:** `SearchField` has no key handler. On desktop, Escape while the field is focused is suppressed by the `DeskTyping.active` gate and does nothing; clearing the query requires clicking the clear button. There is also no shortcut to move focus into search (Cmd/Ctrl+F or similar), so home/effect search is pointer-first.

**Fix:** Add an `onPreviewKeyEvent` Escape handler that clears the query and focus (consuming the event), and bind a search-focus action (or `/`) at the window level. Let the second Escape fall through to `DeskBack`.

**Impact:** Keyboard users get stuck in search and cannot reach it without the mouse.

**Effort:** S

## 26. Per-control shortcut editing is pointer-only

**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskChrome.kt:206-215`, `shared/kotlin/app/absentmotion/ui/editor/desk/ShortcutMenu.kt:100-109`

**Problem:** `rightClick` listens only for a secondary pointer press. `ShortcutMenuBox` and context menu entries use it as the only way to open Change/Remove/Reset shortcut. There is no key handling for Shift+F10 or the Menu key.

**Fix:** Add a key handler for the platform context-menu key on the same focusable node and open the same menu; or expose a focusable "Shortcut…" button in each menu row.

**Impact:** Keyboard-only users cannot reach the per-control rebinding UI and must fall back to the settings page.

**Effort:** S

## 27. Tooltips are hover-only

**File:** `pc/src/standins/kotlin/app/absentmotion/platform/DesktopPlatform.kt:308-315`

**Problem:** `Hint` wraps Compose Desktop's `TooltipArea`, which shows on pointer hover after 450 ms. It never reacts to keyboard focus. Icon-only controls in the top bar, transport and inspector therefore give a sighted keyboard user no label or shortcut hint.

**Fix:** Show the same hint on `FocusInteraction.Focus` (or add a focus-driven label) and keep the pointer behavior. Icon-only controls should expose the shortcut text as part of that focus hint.

**Impact:** Keyboard users must guess what icon buttons do, which negates the focus ring and shortcut discoverability work.

**Effort:** S

## 28. Menus lose focus and start with no active item

**File:** `shared/kotlin/app/absentmotion/desk/DeskMenu.kt:175-190, 207-211, 260-261`

**Problem:** The burger menu opens a focusable popup; when it closes, focus is not returned to the burger button. `path` starts at `[-1]`, so no item is active until an arrow key is pressed, and Enter immediately after opening does nothing.

**Fix:** Save the burger's focus target and restore it on dismiss. Initialize `path` to the first enabled item (or render a clear active item) so Enter activates it immediately, and support Tab/Shift+Tab traversal.

**Impact:** Every menu use restarts keyboard navigation from the window root, and the first Enter is wasted.

**Effort:** S

## 29. Timeline clips are not keyboard-focusable

**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:374-393, 544-573`

**Problem:** The timeline is a canvas with `pointerInput`; the row overlays only carry semantics actions (`semantics { onClick(...) }`) and are not focusable. There is no focus target per row or clip, so keyboard users cannot select a clip, trim it, or move between rows. Shortcuts operate only on an existing mouse selection.

**Fix:** Add one focusable semantics node per row/clip (or a focusable overlay synchronized with `TimelineView` hit testing) with Left/Right/Enter/Delete actions and focus-driven playback reveal. Apply the focus ring from point 19.

**Impact:** The core editing surface is unreachable by keyboard; the shortcut system can only act on whatever the mouse selected.

**Effort:** L

## 30. Panel dividers are pointer-only

**File:** `shared/kotlin/app/absentmotion/ui/editor/desk/DeskWorkspace.kt:242-283`

**Problem:** `DeskDivider` uses `pointerInput`, `hoverable` and a resize cursor; it has no focus target, key handler or semantics value. The library/inspector/timeline proportions cannot be changed without a pointer.

**Fix:** Make the divider focusable with a `RangeInfo`/value semantics node, handle Left/Right (or Up/Down) to adjust by a fixed step, and make Home/Enter restore the default split.

**Impact:** Keyboard users cannot reclaim preview space or resize panels, which is especially limiting at small window sizes.

**Effort:** M

## 31. Most menu items do not pass their shortcut keys

**File:** `shared/kotlin/app/absentmotion/desk/DeskMenu.kt:87, 113, 139-164, 283`, `pc/src/standins/kotlin/app/absentmotion/desk/DeskMenus.kt:10`

**Problem:** `DeskMenuItem` has a `keys` field, but `deskMenus` only sets it for New Project, Settings, Export, Close Project, Quit and the bookmark items. Undo, Redo, Cut, Copy, Paste, Duplicate, Split, Trim, Delete, Play/Pause and Go Start/End pass only `action`. The custom popup renders a shortcut only when `item.keys != null`, and the macOS native `MenuBar` builds `KeyShortcut` from the same nullable field.

**Fix:** Derive `keys` from `action` in the `DeskMenuItem` constructor (or a `menuItem(...)` helper) whenever `action != null` and `keys == null`. Add a menu test that asserts every action item has a shortcut label.

**Impact:** Menus show no shortcut hints for most commands, and the macOS menu bar lacks accelerators for them, hurting discoverability and platform parity.

**Effort:** S

## 32. The shortcut settings page is a long Tab maze

**File:** `pc/src/standins/kotlin/app/absentmotion/ui/home/DeskSettings.kt:274-291, 299-318`

**Problem:** Every action row exposes up to three separate focus stops (key chip, remove, reset), on top of the sidebar links. With roughly 45 actions that is well over a hundred Tab presses to reach a row near the bottom, and there is no arrow-key/roving navigation inside the list.

**Fix:** Use a roving-focus list: one tab stop per row, Up/Down to move rows, Enter to start capture, and a row menu for remove/reset. Collapse the remove/reset buttons into that menu or make them reachable from the active row.

**Impact:** Rebinding a shortcut with the keyboard is so slow that users will use the pointer or give up, undermining the feature's accessibility.

**Effort:** M

## 33. Home arrow navigation is O(n) and restarts a scroll animation per repeat

**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:346-376`

**Problem:** Each arrow key press calls `cards.indexOfFirst` over all projects and updates `selected`, which recomposes the pane. A `LaunchedEffect(selected)` then calls `grid.animateScrollToItem` on every selection. With a large library and key repeat, this repeats an O(n) search plus a restarting scroll animation on the UI thread for every repeat.

**Fix:** Keep an `id -> index` map alongside `cards`, use it in `move`, and use `scrollToItem` while a key is held (or debounce the reveal) instead of restarting `animateScrollToItem`. Keep the selection callback stable to avoid recomposing every card.

**Impact:** Holding an arrow key in a large project library causes visible jank and a stuttering scroll, exactly when keyboard navigation should be fastest.

**Effort:** M

## 34. Card pointer input restarts on recomposition and selects twice

**File:** `shared/kotlin/app/absentmotion/ui/home/DeskHome.kt:427, 483-484`

**Problem:** The card receives `pointerInput(onSelect)`, where `onSelect` is a new lambda on every recomposition (`{ onSelect(info.id); focus.requestFocus() }`). The gesture loop is cancelled and recreated constantly. The same click also hits `combinedClickable(onClick = onSelect)` and `onSecondaryPress { ...; onSelect() }`, so one press can request focus and write selection two or three times.

**Fix:** Key the pointer input on `Unit` and read the latest callback through `rememberUpdatedState`, and remove the duplicate select path (use one gesture/click source of truth). Only request focus when the pane is not already the focus owner.

**Impact:** Extra focus requests and state churn on every card click; gestures can be cancelled mid-press during recomposition.

**Effort:** S

## 35. Every key event linearly scans the shortcut table

**File:** `shared/kotlin/app/absentmotion/desk/DeskShortcuts.kt:130-136`, `pc/src/standins/kotlin/app/absentmotion/desk/DeskKeys.kt:74`, `shared/kotlin/app/absentmotion/ui/editor/desk/DeskWorkspace.kt:158`

**Problem:** `find` allocates a `MenuKey` and scans `Shortcut.entries` with `chord in keys(it)` for every key-down; unhandled keys can be scanned again by the workspace panel handler. Once point 1 is fixed, held-arrow scrubbing generates this work at the OS repeat rate on the UI thread. There is no lookup index.

**Fix:** Build a `Map<MenuKey, Shortcut>` (plus separate global/non-global maps) whenever bindings are published, and have `DeskKeys`/`panelChord` do one map lookup. Keep the current list form only for settings rendering and conflict checks.

**Impact:** Low absolute cost, but it is avoidable work on the input hot path and allocates on every keystroke; an index is a small, low-risk change.

**Effort:** S
