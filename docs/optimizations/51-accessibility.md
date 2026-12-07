# Accessibility audit — semantics, contrast, touch targets and screen readers

Read-only inspection of the shared Compose Multiplatform UI under `shared/kotlin/app/absentmotion/ui`. No source files were modified. There are exactly 35 concrete findings. Contrast ratios were calculated from the palette constants with the WCAG relative-luminance formula; 4.5:1 is used as the AA threshold for normal text, 3:1 for large text and graphical controls.

## Contrast

### 1. About-page links use the editor accent on a light sheet
**File:** `shared/kotlin/app/absentmotion/ui/home/AboutScreen.kt:170`

**Problem:** `Link()` paints the URL in `Am.Accent` (`#FF8F66` in the default palette) on the `Am.SheetBg` (`#E9E6E1`) About page. That pair measures approximately 1.80:1 at 14sp. `HomeScreen.kt:777` repeats the same pairing for the damaged-project hint against a white card, where it is 2.24:1.

**Fix:** Introduce a theme-semantic link/warning color that is verified against light home surfaces (for example `#A12A00`, about 7.3:1 on `SheetBg`) or use `Am.HomeInk` with an underline. Reserve `Am.Accent` for the dark editor chrome where it was designed to work.

**Impact:** Low-vision users cannot read the project homepage/website links or the only explanation of why a project opened in recovery.

**Effort:** S

### 2. Downloader prompt on tool cards is 2.24:1
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:397`

**Problem:** The "Download add-on" call-to-action is 15sp bold `Am.Accent` on the white `Am.Card` background, giving 2.24:1. It is the only text explaining why the card cannot be opened.

**Fix:** Use `Am.Navy` or an accessible dark orange for the label. If emphasis is needed, add an accent icon or a filled background rather than painting the text in the editor accent.

**Impact:** This is the first-run action for installing the downloader; low-vision users may not see that the tool is available after a download.

**Effort:** S

### 3. "Add more tools" label is 3.13:1
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:323`

**Problem:** The 17sp bold label uses `Am.HomeAccent` (`#DB5322`) on a 10% `HomeAccent` tint over `HomeBg`, measuring about 3.13:1. 17sp bold does not qualify as large text, so it needs 4.5:1.

**Fix:** Darken the foreground on light surfaces (for example `#A12A00`) or use `Am.HomeInk`. Enlarging the text to at least 18.66sp bold would make it large text, but darkening is safer for the current layout.

**Impact:** The only route to restore hidden tools is low-contrast in the default light theme.

**Effort:** S

### 4. Export-blocking warnings are 3.98:1
**File:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1924`

**Problem:** "Bundle folder lost" and the community-size warning at line 1967 use 13sp `Am.HomeAccent` on a white `Am.Card`; the ratio is 3.98:1, below 4.5:1. Both messages explain why export may fail or be blocked.

**Fix:** Use a dedicated error color such as `#A12A00`, add a warning icon so color is not the only signal, and set `liveRegion = LiveRegionMode.Polite` when the message appears.

**Impact:** Export failures and 20 MB limits can be skipped by low-vision users, leading to repeated failed exports.

**Effort:** S

### 5. The LightGreen built-in theme's accent fails text contrast
**File:** `shared/kotlin/app/absentmotion/ui/theme/Am.kt:466`

**Problem:** `LightGreen` sets `HomeAccent = #009965`. On its `HomeBg` (`#F6F6F6`) that is 3.38:1, and on a white card it is 3.66:1. The color is used as text, for example the lost-folder warning at `SettingsDrawer.kt:474` and the theme help link at `ThemeMaker.kt:162`.

**Fix:** Darken the text accent to around `#007A50` (4.98:1 on `HomeBg`, 5.39:1 on white), or split the token into `HomeAccentFill` and `HomeAccentText` and use the latter for text.

**Impact:** One of the four built-in themes makes primary home text and warnings hard to read for the whole session.

**Effort:** S

### 6. The linked/unlinked proportions icon is 1.69:1
**File:** `shared/kotlin/app/absentmotion/ui/home/DeskNewProject.kt:226`

**Problem:** When "keep proportions" is off, the enabled `DeskIconButton` is tinted `Am.HomeFaint` (`#B8B2A9`) on the light new-project sheet (`#E9E6E1`), measuring 1.69:1. The icon conveys the current toggle state, so it is not decorative.

**Fix:** Use `Am.HomeDim` or `Am.HomeMid` for both states and rely on the link icon shape/fill for on/off. Keep `HomeFaint` for genuinely decorative art.

**Impact:** Low-vision users cannot locate the control; it also falls below the 3:1 graphical-object requirement in WCAG 1.4.11.

**Effort:** S

### 7. Text-layer placeholder is 1.77:1
**File:** `shared/kotlin/app/absentmotion/ui/editor/TextEditor.kt:258`

**Problem:** The empty text layer shows "Enter your text here" as `Am.OnDark.copy(alpha = 0.19f)` over `Am.TimelineBg`. The effective color is about `#45464C` on `#1C1E24`, measuring 1.77:1 at 18sp. It is instructional text, not disabled content.

**Fix:** Use `Am.OnDarkDim` (7.31:1) or at least 50% alpha (4.75:1), and expose the hint as the text field's placeholder semantics.

**Impact:** First-time and low-vision users cannot see where to type when adding a text layer.

**Effort:** S

### 8. Lost-folder warning in settings is under 3:1
**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:474`

**Problem:** The 12sp `Am.HomeAccent` warning is painted on `OpenColor`, the 6%-darkened home panel used by the settings rows. That measures approximately 2.86:1, so even the large-text threshold is missed.

**Fix:** Use the accessible error color (`#A12A00` is about 7:1 there) or `Am.HomeInk`, add a warning icon, and announce the message with `liveRegion = Polite` when a folder becomes unreachable.

**Impact:** Users may not understand why imported media disappeared from their projects.

**Effort:** S

## Screen-reader semantics and state

### 9. Timeline clips are visible but not operable through accessibility
**File:** `shared/kotlin/app/absentmotion/ui/editor/Timeline.kt:561`

**Problem:** `RowSemantics` exposes the row name, selection, hidden/locked state and two custom actions (hide and lock). Clip timing, trim handles, keyframes and the playhead are painted on a Canvas and driven by `timelineGestures` at line 390; TalkBack and Switch Access cannot select a clip range, trim either edge, move it to the playhead or split it. `stateDescription` also omits the clip's start and end time.

**Fix:** Extend `RowSemantics` with clip timing in `stateDescription` and custom actions such as "Trim start to playhead", "Trim end to playhead", "Split at playhead" and "Move to playhead". Add a ruler semantics node with `progressBarRangeInfo` and `setProgress` that maps frames to time.

**Impact:** The core editing workflow is unavailable to screen-reader users even though the layer list itself is reachable.

**Effort:** M

### 10. RulerSpinner is invisible to the accessibility tree
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:192`

**Problem:** `RulerSpinner` is a bare `Canvas` with wheel/drag `pointerInput` and no semantics. It is the main surface for scrubbing scale, rotation, tilt and light values (`MoveTransformPanel.kt:490, 543, 589, 752`, `CameraPanel.kt:255`, `EditShapePanel.kt:196, 222`). TalkBack has nothing to focus.

**Fix:** Add `label`, current `value`, `range` and `onSet` parameters, then apply `Modifier.semantics { contentDescription = label; progressBarRangeInfo = ProgressBarRangeInfo(value, range); setProgress { onSet(it); true } }` plus arrow-key handling for keyboards. Keep the existing drag behavior as the sighted path.

**Impact:** Blind users have no practical way to rotate, scale or tilt a layer precisely; the tiny NumberBox above is the only fallback and has its own issues.

**Effort:** M

### 11. ThinSlider announces a percentage with no parameter name
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/StyleParts.kt:98`

**Problem:** `sliderSemantics` sets only `progressBarRangeInfo` and `setProgress`. `ThinSlider` has no label, and callers place the parameter name in a separate sibling `Caption` or `Text`. TalkBack therefore reads "50 percent, adjustable" without saying whether it is opacity, volume, hue, weight or blur.

**Fix:** Add a `label: String?` to `ThinSlider`/`sliderSemantics`, set `contentDescription` on the same semantics node, and merge the visible caption into that node where possible.

**Impact:** Users cannot tell which parameter they are changing; effect and style panels become guesswork.

**Effort:** S

### 12. NumberBox is an unlabeled 25dp target with hidden double-tap editing
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/PanelParts.kt:121`

**Problem:** `NumberBox` is a `Box` containing one `Text` and `typeOnDoubleTap` at line 132. It has no `contentDescription`, role or single-tap action, so a screen reader sees only a number. The common `177.px × 70.px` size is approximately 63dp × 25dp, and the first tap only selects the value; typing requires a double tap.

**Fix:** Accept a `label`, apply `semantics { contentDescription = "$label, $text"; role = Role.Button; onClick(label = edit) }`, expose "Edit value" as a custom action, and make the hit area at least 48dp high. Prefer a single tap to open the existing keypad and keep drag on the adjacent spinner.

**Impact:** Motor-impaired users miss the 25dp target, and screen-reader users cannot discover which transform value is editable.

**Effort:** M

### 13. InlineValue text field has no field label
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/InlineValue.kt:197`

**Problem:** The `BasicTextField` is positioned over the value box. The parameter label is drawn only when `boxes == null && fields.size > 1` at line 196, so normal panel fields announce the number and unit but not the property being edited.

**Fix:** Set `Modifier.semantics { contentDescription = fields[active].label }` (and a `stateDescription` containing the unit and range) on the text field, or attach the visible label through a merged semantics node.

**Impact:** With two adjacent transform boxes, TalkBack users cannot tell whether they are editing width, height, rotation or skew.

**Effort:** S

### 14. Keypad keys are 39.8dp and lack button semantics
**File:** `shared/kotlin/app/absentmotion/ui/editor/LayerTools.kt:777`

**Problem:** `h = 39.8.dp` with 5dp gaps produces keys below the 48dp target used elsewhere. `KeyCap` at line 798 adds only `clickable`; there is no `Role.Button`. The "±" and "." keys are raw glyphs with no accessible names.

**Fix:** Raise the grid to at least 48dp per key with at least 8dp gaps, add `role = Role.Button`, and give "±" the label "Change sign" and "." the label "Decimal point"; keep the existing Backspace and Done descriptions.

**Impact:** Motor-impaired users mis-hit adjacent digits, and TalkBack users hear ambiguous punctuation instead of actions.

**Effort:** S

### 15. Color wheel hue ring has no semantics
**File:** `shared/kotlin/app/absentmotion/ui/editor/panels/FullColorPicker.kt:237`

**Problem:** The hue ring is painted on a Canvas, and interaction comes from `DragArea` with no `sliderSemantics`. The only accessible hue input is the separate `TypedValue` text at line 245, which requires discovering a numeric field outside the wheel.

**Fix:** Add `contentDescription` for hue, `progressBarRangeInfo = 0f..360f`, `setProgress` and keyboard arrow handling to the DragArea. Keep the typed value as a secondary editor, not the only accessible route.

**Impact:** Screen-reader users cannot explore hue, and motor users lose the large circular target.

**Effort:** S

### 16. Home bottom navigation never exposes the selected tab
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:1068`

**Problem:** `BarItem` uses plain `clickable` and relies on two icon variants for on/off. There is no `Role.Tab` and no `selected` semantics. The `lit` parameter is true only while the long-press slide gesture is held, not for the current page, so callers at lines 1029–1039 cannot communicate selection.

**Fix:** Pass `selected = page == index`, use `Modifier.selectable(selected, role = Role.Tab)`, and let the visible text be the accessible label while the icon keeps a null description.

**Impact:** TalkBack announces four generic buttons and cannot say which of Projects, Community, Templates or Tools is current.

**Effort:** S

### 17. Home and template chips are 36–40dp and lack tab state
**File:** `shared/kotlin/app/absentmotion/ui/home/TemplatesTab.kt:199`

**Problem:** The shared `Chip` used for Projects/Assets and My templates/My presets is 36dp high when `crisp` and 40dp otherwise. `clickable` has no `Role.Tab`, and `selected` only changes colors.

**Fix:** Raise the clickable area to at least 48dp while keeping the visible pill smaller, and use `selectable(selected, role = Role.Tab)` with `selected` semantics.

**Impact:** Top-level segmentation is hard to hit for motor users, and TalkBack cannot tell which list is displayed.

**Effort:** S

### 18. Project cards hide multi-select behind an unlabeled long press
**File:** `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:768`

**Problem:** `combinedClickable(onLongClick = onChoose, onClick = ...)` has no role, `onClickLabel` or `onLongClickLabel`. The selected border/check at lines 783–790 is visual only, and `selected` is never set on the card. A TalkBack user can long-press but is not told that this enters selection mode.

**Fix:** Add `role = Role.Button`, `onClickLabel` ("Open project"), `onLongClickLabel` ("Select project"), and `semantics { selected = selected }`. Expose "Select"/"Deselect" as a custom action and keep the overflow menu as a separate 48dp target.

**Impact:** Bulk export, delete, duplicate and send are effectively undiscoverable without sight.

**Effort:** S

### 19. Effect tiles hide detail and options behind long press
**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectBrowser.kt:746`

**Problem:** `combinedClickable` maps tap to "add effect" and long press to the detail screen or the added-effect menu, but supplies no role, `onClickLabel`, `onLongClickLabel` or custom action. Favourite and "added" states are icon-only, and the tile caption can be as small as 8sp.

**Fix:** Add `role = Role.Button`, "Add effect" / "Effect details" labels, a custom action for details, and `stateDescription` for favourite/added. Raise the caption to a readable size and keep the favourite star as its own 48dp toggle.

**Impact:** Screen-reader users can add effects but cannot reach presets, help or added-effect management.

**Effort:** S

### 20. Media tiles hide multi-pick behind long press
**File:** `shared/kotlin/app/absentmotion/ui/editor/MediaTab.kt:355`

**Problem:** The tile already sets `contentDescription = file.name` and `selected` when part of a pick at line 354, but `combinedClickable` has no role or `onLongClickLabel`. Long press is the only way to add a file to the multi-pick set.

**Fix:** Add `role = Role.Button`, labels for "Add" and "Select", and a custom action "Add to selection"/"Remove from selection". Keep the existing `selected` semantics.

**Impact:** Selecting several photos or videos for one layer is not discoverable to screen-reader users.

**Effort:** S

### 21. Playback settings are only on a long press
**File:** `shared/kotlin/app/absentmotion/ui/editor/PlaybackControl.kt:51`

**Problem:** The play button passes `onLongClick = { open = true }` to open count-in, speed and loop settings. The shared `BarButton` at `ChromeIcons.kt:50` uses `combinedClickable` without a role or `onLongClickLabel`. Keyboard and switch users have no path to the menu.

**Fix:** Add a visible playback-settings control or a labelled custom action, pass `onLongClickLabel`, and give `BarButton` a default `Role.Button`.

**Impact:** Count-in, playback speed and loop are hidden from non-touch users, and long press is not discoverable even for touch users.

**Effort:** S

### 22. Template-copy switch is unlabeled
**File:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1068`

**Problem:** The Material `Switch` is a sibling of the label text inside a non-toggleable Row. The switch has no content description, so TalkBack announces only "Switch, off" without "Also keep a copy as a template". The adjacent info button is a 36dp target at line 1063.

**Fix:** Make the whole row `toggleable(checked, role = Role.Switch, onValueChange = onChange)` and clear the switch's duplicate semantics. Enlarge the info button to at least 48dp.

**Impact:** Users cannot tell what the switch controls before toggling it, and the info target is hard to hit.

**Effort:** S

### 23. Export format rows expose a painted radio with no selected state
**File:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1103`

**Problem:** The row is a plain `clickable`, and the radio is a Canvas at line 1128 with no semantics. `selected` is only drawn. TalkBack reads the card as a button but never says "radio button" or "selected"; the right-hand settings target is only 38dp wide at line 1113.

**Fix:** Apply `selectable(selected, enabled = enabled, role = Role.RadioButton)` to the row, clear semantics on the painted radio, and widen the settings target to 48dp with a label.

**Impact:** Screen-reader users cannot tell which export kind is active or that the cards form a single-choice group.

**Effort:** S

### 24. Resolution dropdown doesn't expose expanded or current value
**File:** `shared/kotlin/app/absentmotion/ui/export/ExportScreen.kt:1152`

**Problem:** A 44dp `Box.clickable { open = true }` wraps the current label and chevron. It has no role, no `expanded`/`collapsed` state and no `stateDescription`. TalkBack sees an ordinary clickable row.

**Fix:** Use `clickable(role = Role.Button)` plus `semantics { stateDescription = resolutionLabel(shortSide); expanded = open }`, or switch to `ExposedDropdownMenuBox`, which supplies these semantics.

**Impact:** Users cannot tell that the row is a dropdown or what resolution is currently selected.

**Effort:** S

### 25. QR code has no text alternative
**File:** `shared/kotlin/app/absentmotion/ui/home/DeviceSend.kt:521`

**Problem:** `QrCode` draws the matrix on a bare Canvas with no `contentDescription`. The surrounding copy only instructs the user to scan, and no copyable address or link is exposed.

**Fix:** Add `Modifier.semantics { contentDescription = ... }`, render the server address/code as selectable text, and provide "Copy link"/"Share" as non-visual alternatives.

**Impact:** Device-to-device transfer is impossible for blind users even though an equivalent text channel exists.

**Effort:** S

### 26. ChoiceRow's custom radio is not selectable
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsTab.kt:494`

**Problem:** `ChoiceRow` draws a radio circle at lines 497–499 and uses a plain `clickable`. There is no `Role.RadioButton` and no `selected` semantics, and callers do not wrap the rows in `selectableGroup()`. It is used across tool and settings choice lists.

**Fix:** Use `Modifier.selectable(selected, enabled, role = Role.RadioButton, onClick = onClick)`, mark the painted dot `clearAndSetSemantics {}`, and wrap each group in `selectableGroup()`.

**Impact:** TalkBack cannot announce which option is chosen; repeated choice lists sound like unrelated buttons.

**Effort:** S

### 27. Settings page title is not a heading
**File:** `shared/kotlin/app/absentmotion/ui/home/SettingsPage.kt:173`

**Problem:** `Header` renders the screen title as a plain `Text`. The same pattern appears in `DrawerTitle` at `SettingsDrawer.kt:155` and in `AboutScreen`'s `TitleBar` at line 187. None call `semantics { heading() }`, so TalkBack heading navigation skips the screen title even though other screens such as `ProjectSafetyUi.kt:176` do use headings.

**Fix:** Add `Modifier.semantics { heading() }` to page titles and section labels, and make the back button the first focus target after a page transition.

**Impact:** Screen-reader users cannot jump between settings pages or sections efficiently; long lists require many swipes.

**Effort:** S

### 28. Tutorial step changes are silent
**File:** `shared/kotlin/app/absentmotion/ui/tutorial/TutorialHost.kt:503`

**Problem:** `CoachCard` replaces its title and body as the `Tour` advances, but nothing announces the new step. The card is a plain Column with `.pointerInput(Unit) {}`; only the title at line 518 uses `heading()`. Steps can advance automatically when the task completes.

**Fix:** Put `Modifier.semantics { liveRegion = LiveRegionMode.Polite }` on the title/body container, announce the step count and title together, and move focus to the card title on step changes.

**Impact:** Blind users do not know that the instruction changed, which makes the guided tutorial unusable after the first step.

**Effort:** S

### 29. New-project Project/Asset toggle has no tab semantics
**File:** `shared/kotlin/app/absentmotion/ui/home/NewProjectSheet.kt:444`

**Problem:** `Segment` is a plain clickable Box inside a 44dp `TypeToggle`; `selected` is passed only as a float used for text color. There is no `Role.Tab`, no `selected` semantics and no `selectableGroup`, so the moving white pill is purely visual.

**Fix:** Use `selectable(selected = form.element == isAsset, role = Role.Tab)` for each segment, wrap them in `selectableGroup()`, and raise the row to at least 48dp.

**Impact:** TalkBack users cannot tell whether they are creating a project or an asset, which changes the result of the Create action.

**Effort:** S

### 30. New-project name field is unlabeled
**File:** `shared/kotlin/app/absentmotion/ui/home/NewProjectSheet.kt:452`

**Problem:** The `BasicTextField` has no `contentDescription` or associated label; only its current value is announced. There is no visible label for the empty field either, and the row is 40dp high.

**Fix:** Add a label string (for example `newproject_name_label`) and expose it through `Modifier.semantics { contentDescription = ... }` or a merged visible label. Increase the row to 48dp and set `ImeAction.Done`.

**Impact:** Screen-reader users cannot identify what to type, and motor users get a short target on the first form in the app.

**Effort:** S

### 31. Text formatting toolbar uses 38–42dp cells with no roles or state
**File:** `shared/kotlin/app/absentmotion/ui/editor/TextEditor.kt:163`

**Problem:** The alignment button is 38dp × 42dp, the size control 80dp × 42dp, and the color control 38dp × 42dp. Only the color control has `buttonLabel`; font and size rows are raw `clickable` without `Role.Button` or `expanded`, and alignment cycles through four values with no `stateDescription`. Font-chip labels can be 9sp at line 285.

**Fix:** Make every toolbar cell at least 48dp, add `role = Role.Button`, expose alignment with `stateDescription`, expose `expanded` for the font/size popovers, and raise chip labels to at least 11–12sp.

**Impact:** Formatting text is inaccessible to switch and TalkBack users and error-prone for motor users, despite text being a primary feature.

**Effort:** M

### 32. Tool-customization grip has no semantic reorder action
**File:** `shared/kotlin/app/absentmotion/ui/home/ToolsCustomize.kt:241`

**Problem:** `DragGrip` is a 44dp Box with only `pointerInput` long-press drag. It has a `testTag` but no `contentDescription`, role, keyboard handler or custom actions. Reordering tools and quick settings is impossible without a precise long drag.

**Fix:** Add `semantics { contentDescription = "Reorder $label"; customActions = listOf(Move up, Move down) }` and handle DPAD up/down when focused. Make the visual grip at least 48dp and keep it in the row's focus order.

**Impact:** Blind, switch and keyboard users cannot reorder their most-used tools, making the customization feature pointer-only.

**Effort:** M

### 33. Search field has no accessible name and a 32dp clear target
**File:** `shared/kotlin/app/absentmotion/ui/editor/SearchField.kt:104`

**Problem:** `BasicTextField` has no `contentDescription`. The `hint` is painted only in the decoration box at line 110 and disappears as soon as text is entered, so TalkBack announces a text field with no purpose. The clear control is 32dp at line 115 and contains a 16dp icon.

**Fix:** Add `Modifier.semantics { contentDescription = hint }` (or a `stateDescription` for the current query) and make the clear target at least 48dp.

**Impact:** Search is the main way to find projects, effects and assets; screen-reader users cannot identify the field or reliably clear it.

**Effort:** S

### 34. Effect pager dots are 40×22dp
**File:** `shared/kotlin/app/absentmotion/ui/editor/effects/EffectPages.kt:129`

**Problem:** The Recent/Favourites page controls are `Box(Modifier.size(40.dp, 22.dp).clickable...)`. At 22dp high they fall below the 24dp WCAG 2.5.8 minimum and far below the 48dp app target. They also lack `Role.Tab` and `selected`, so the active page is indicated only by color.

**Fix:** Keep the 12dp icons but wrap each in a 48dp × 48dp selectable target with `role = Role.Tab` and `selected` semantics; add accessible page labels.

**Impact:** Motor-impaired users miss the strip, and TalkBack users cannot tell whether Recent or Favourites is showing.

**Effort:** S

### 35. Community share card nests a Hide action inside a card-wide link
**File:** `shared/kotlin/app/absentmotion/ui/home/CommunityTab.kt:267`

**Problem:** The whole card is `clickable` at line 253 to open the external share form, and the "Hide" text at line 267 is another `clickable` inside it. Nested interactive semantics can merge the inner action into the outer node or leave it unreachable, the hit areas overlap, and the card-wide link has no label.

**Fix:** Remove the parent clickable. Make "Share yours" an explicit 48dp button and "Hide" a separate 48dp button with `Role.Button` and a content description, each with its own focus node.

**Impact:** TalkBack users may open the external form while trying to dismiss the card, and "Hide" may not be focusable at all.

**Effort:** S
