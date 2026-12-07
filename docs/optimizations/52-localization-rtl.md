# Localization, RTL layout and language-pack loading audit

Read-only audit. Scope: `shared/kotlin/app/absentmotion/i18n`, the Android/desktop language wrappers, `LanguagePacks`, `EffectCatalog` translation loading, `shared/res/values*`, the help language packs and the RTL branches in Compose. Measured inputs: 26 app languages, 3,126 English strings, 8,190 help files (39.7 MB) with 312 HTML pages per language, one gzip pack per language (~1.2–2.1 MB of help HTML each), and 25 `effects/i18n/*.json` files. No source code was changed and no build or test was run.

## Language-pack loading

1. **Do not unpack the whole help site to load effect names** — `shared/kotlin/app/absentmotion/effects/EffectCatalog.kt:117`
   - **Problem:** `EffectCatalog.read` calls `LanguagePacks.prepare`, which extracts the complete language pack: 312 localized help pages plus `effects/i18n/<tag>.json` (about 1.2–2.1 MB of help HTML and one 200–300 KB JSON per language). The catalog only needs the JSON. First use of any non-English language pays for the entire help site on disk, even if the user never opens Help.
   - **Fix:** Split the pack into `langpacks/effects/<tag>.pack` and `langpacks/help/<tag>.pack`, or keep the effects JSON as a single non-packed asset. Extract help lazily when `HelpScreen` opens.
   - **Impact:** medium-high first-run I/O, CPU and storage for every non-English user. **Effort:** M

2. **Never call `LanguagePacks.prepare` from composition** — `android/src/main/kotlin/app/absentmotion/ui/home/HelpScreen.kt:63-65`
   - **Problem:** `remember(context, tag)` executes `prepare` inline during composition. On the first help open this gzip-decompresses and writes 312 files on the main thread. `prepare` is also `@Synchronized`, so the UI can wait behind the engine's background extraction.
   - **Fix:** Move extraction to `LaunchedEffect(tag)` on `Dispatchers.IO`, show a loading/error state, and use a per-tag lock instead of one object lock.
   - **Impact:** visible jank or ANR on first Help open. **Effort:** M

3. **Batch the 312 file writes during unpack** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:25-35`
   - **Problem:** Every extracted file does `parentFile.mkdirs()` and `target.writeBytes(bytes)`, opening, writing and closing one file at a time. A pack has 312 HTML files plus the effects JSON, with no buffering and no progress callback.
   - **Fix:** Store the language content as one zip/tar-like archive and read entries on demand, or extract through a buffered stream with a reused buffer. At minimum, create directories once and write files with `BufferedOutputStream`.
   - **Impact:** slow first language switch and unnecessary flash wear. **Effort:** M

4. **Make pack replacement atomic** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:37-40`
   - **Problem:** `mark.delete()` and `done.deleteRecursively()` run before `check(temp.renameTo(done))`. If the rename fails (disk full, permission, interruption), the previously working pack and its stamp are already gone, and the next call repeats the whole extraction.
   - **Fix:** Extract to `$tag.part`, rename the old directory to a backup, rename the new directory into place, write the stamp last, then delete the backup. Use an fsync/atomic marker write.
   - **Impact:** localized help and effects disappear after a failed update or full disk. **Effort:** S

5. **Surface pack-preparation failures instead of ignoring them** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:43`
   - **Problem:** `prepare` catches every exception and returns `false`. `EffectCatalog.read` (`EffectCatalog.kt:117-119`) and `HelpScreen` (`HelpScreen.kt:64`) ignore the result, so a failed extraction silently falls back to English or leaves effect names untranslated; nothing is logged and no retry is offered.
   - **Fix:** Return a result object (ready/extracting/failed with cause), log the failure, show a localized retry message in Help/settings, and do not write a stamp on failure.
   - **Impact:** users cannot tell whether a language pack failed or the language is simply incomplete. **Effort:** S

6. **Keep a real fallback for packed effect translations** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:14`
   - **Problem:** `open` falls back to `context.assets.open(path)`, but `PackLanguages` excludes `effects/i18n/` from the base assets. If a pack is missing or its extraction failed, the fallback file does not exist, `EffectCatalog.parse` catches the error and the catalog silently stays English. Only help pages have an English asset fallback.
   - **Fix:** Ship `effects/i18n/<tag>.json` in the base assets as a fallback (it is small), or add a dedicated effects pack with an explicit English fallback and report when it is used.
   - **Impact:** English effect names and categories after a pack problem. **Effort:** S

7. **Bound the extractor's per-file length** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:28-33`
   - **Problem:** `ByteArray(input.readInt())` trusts a 32-bit length from the gzip stream. A corrupt or malicious pack can request a multi-gigabyte allocation or declare millions of files; there is no per-file or total extraction cap.
   - **Fix:** Reject lengths above a fixed limit (for example 4 MB per file, 32 MB total), validate against the compressed pack size, read with a capped `readNBytes`, and stop after a maximum file count.
   - **Impact:** OOM or crash on a corrupted pack, not a localized error. **Effort:** S

8. **Apply the canonical-path check in `file()` and `open()`** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:12-14`
   - **Problem:** `prepare` checks `target.canonicalPath.startsWith(inside)`, but `file()` builds `File(root, "$tag/$path")` and returns it if `isFile`, with no containment check. A `..` or absolute path from a pack manifest, cached URL or future caller can read outside `filesDir/lang`.
   - **Fix:** Resolve the candidate canonically, require it to start with the canonical language root plus separator, and reject absolute or `..` segments before opening.
   - **Impact:** path-traversal/read outside the language directory. **Effort:** S

9. **Validate extracted contents, not just the stamp text** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:24`
   - **Problem:** "prepared" means `done` is a directory and `$tag.stamp` matches. If individual files are later deleted, truncated or replaced, the stamp still matches and the app serves missing pages/translations.
   - **Fix:** Store a manifest of paths, sizes and hashes in the stamp (or rely on a single immutable archive), verify it on prepare, and re-extract on mismatch. Keep the last known-good directory until verification succeeds.
   - **Impact:** incomplete help/effects after a crash, cleanup tool or partial restore. **Effort:** M

10. **Trim packs and stop recompressing all 25 every build** — `android/build.gradle.kts:169-188`
   - **Problem:** Every APK variant bundles all 25 language packs. The task deletes the whole output (`to.deleteRecursively()`) and regenerates every pack from scratch with `Deflater.BEST_COMPRESSION` whenever any asset changes. The 8,190 help files total 39.7 MB before compression, and each language has 312 pages.
   - **Fix:** Use Android App Bundle asset/language splits, Play Asset Delivery or an on-demand help download; pack only pages referenced by the current help index; use default compression; make the task incremental per language with separate inputs/outputs.
   - **Impact:** larger APK/download, slow local builds and CI. **Effort:** L

11. **Prune unpacked languages that are no longer selected** — `shared/kotlin/app/absentmotion/i18n/LanguagePacks.kt:10`
   - **Problem:** `filesDir/lang/<tag>` is created for every language ever selected and there is no sweep or size cap. A user who tries several languages accumulates one full help tree per language (roughly 1.2–2.1 MB each; all 25 would be tens of MB).
   - **Fix:** On successful switch or app start, delete language directories other than the current one (optionally keep one previous for quick switching), and expose the cache size/reset in settings.
   - **Impact:** unbounded storage growth. **Effort:** S

12. **Parse desktop strings once, off the UI thread** — `pc/src/standins/kotlin/app/absentmotion/desk/Strings.kt:24-31`
   - **Problem:** The first `Strings` access DOM-parses `values/strings.xml` (~247 KB) and the selected locale file (up to ~389 KB), builds two hash maps and discards the DOM. This happens on the Compose UI thread during the first frame that needs a string.
   - **Fix:** Generate a Kotlin string table at build time, or parse on `Dispatchers.IO` before showing the window with a loading state. Load only the selected language file in addition to English.
   - **Impact:** desktop startup jank on cold start. **Effort:** M

13. **Reload desktop `Strings` instead of requiring a restart** — `pc/src/standins/kotlin/app/absentmotion/i18n/I18n.kt:117-119`
   - **Problem:** `applyLanguage` only writes the preference. `Strings` initializes its maps, `language`, `loaded` and `rtl` once in `Strings.kt:13-31`; the running UI keeps the old language until the process restarts, so the language screen has to say "restart".
   - **Fix:** Make `Strings` reloadable (volatile maps/locale/rtl plus a revision state) and trigger recomposition after `applyLanguage`; or explicitly restart the Compose window once the preference is written.
   - **Impact:** language selection appears broken until restart. **Effort:** M

14. **Format desktop numbers with the selected locale** — `pc/src/standins/kotlin/app/absentmotion/desk/Strings.kt:117-125`
   - **Problem:** `get` and `plural` use `String.format(Locale.ENGLISH, text, *args)` for every argument. Decimal separators, grouping and digits never follow German, French, Russian, Arabic or Persian conventions; `1.5` stays `1.5` instead of `1,5`.
   - **Fix:** Use `String.format(Strings.locale, ...)` (set from the chosen language) or preformat numeric arguments with `NumberFormat.getNumberInstance(locale)`. Keep fixed technical strings on `Locale.ROOT` only where intentionally machine-readable.
   - **Impact:** visibly wrong numeric formatting across desktop UI. **Effort:** S

15. **Fix the Arabic dual/plural rule for values above 100** — `pc/src/standins/kotlin/app/absentmotion/desk/Strings.kt:41-56`
   - **Problem:** Arabic maps only `n == 2` to `two`; `pluralCategory("ar", 102)` computes `hundreds = 2`, skips the `n == 2` branch and falls through to `other`, although CLDR requires `n % 100 == 2` to use the dual form. The custom rules also approximate CLDR for many edge cases.
   - **Fix:** Use a CLDR/ICU plural-rules implementation, or at minimum use `n % 100` for the Arabic one/two/few/many branches and add table tests for 0–111.
   - **Impact:** wrong dual wording for 102, 202, 302… **Effort:** S

## Translation completeness and shared language data

16. **Tighten the language-completeness tests** — `android/src/test/kotlin/app/absentmotion/i18n/AppLanguageTest.kt:126`
   - **Problem:** Missing keys are allowed up to 5% (about 156 strings), so a language can ship with whole screens untranslated. Plural checks (lines 146-160) only compare the `other` form against English and only require a subset of placeholders in the other quantities, so a malformed `one`/`few`/`many` form can pass.
   - **Fix:** Require zero missing keys for shipped languages, reject long English-equal strings with an explicit allowlist, and validate every plural form's placeholders, non-empty text and required quantities for that locale.
   - **Impact:** incomplete or malformed translations reach users unnoticed. **Effort:** S

17. **Translate the Filipino hardware-encoding hint** — `shared/res/values-fil/strings.xml:3282`
   - **Problem:** `export_hardware_interpolation_hint` is still the full English sentence ("NvOFFRUC doubles the frame rate with NVIDIA Optical Flow…") in Filipino, while all other 24 locales translate it. It is shown in the export options sheet.
   - **Fix:** Translate the string into natural Filipino and add this key to the English-equal check added in point 16.
   - **Impact:** an English technical sentence in the Filipino export UI. **Effort:** S

18. **Keep one source for language tags and matching** — `android/src/main/kotlin/app/absentmotion/i18n/AppLanguage.kt:20-77`
   - **Problem:** The enum, `match`, `canonical`, `region` parsing and `chineseRegion` are duplicated in `pc/src/standins/kotlin/app/absentmotion/i18n/I18n.kt:48-105`; `android/src/main/res/xml/locales_config.xml:3-28` is a third copy of the tags and is checked only by an Android unit test. Adding a locale requires editing all three, and the desktop copy has no parity test.
   - **Fix:** Move the enum and matching logic into shared Kotlin with platform adapters for `LocaleList`, generate `locales_config.xml` from that source, and add a desktop/Android parity test.
   - **Impact:** phone, desktop and system language pickers can drift. **Effort:** M

## Runtime localization

19. **Do not fsync the language preference on the main thread** — `android/src/main/kotlin/app/absentmotion/i18n/AppLanguage.kt:111`
   - **Problem:** The API<33 path calls `commit()` (synchronous disk write and fsync) on the UI thread before `recreate()`, so picking a language can visibly hitch on slow storage.
   - **Fix:** Use `apply()` and recreate after the write is queued, or write on `Dispatchers.IO` and recreate on the main thread; SharedPreferences applies are ordered.
   - **Impact:** jank when changing language. **Effort:** S

20. **Use the app locale for font fallback on Android 13+** — `shared/kotlin/app/absentmotion/fonts/FontLibrary.kt:123`
   - **Problem:** On API>=33 the code uses `Locale.getDefault()` (system locale), while older APIs use `currentLanguage(context).tag`. If the app language is German on an English phone, font fallback and preview ordering still use English.
   - **Fix:** Always resolve the app locale (`currentLanguage(context).tag` or the activity configuration's `locales[0]`) regardless of API level.
   - **Impact:** wrong font faces and previews for multilingual projects. **Effort:** S

21. **Initialize `AppText` outside `MainActivity`** — `android/src/main/kotlin/app/absentmotion/i18n/UiText.kt:39-45`
   - **Problem:** `AppText.context` is installed only in `MainActivity` (`MainActivity.kt:222`). An export/update service process that starts without the Activity leaves it null; `AppText.get` then returns `#id`, and plural `UiText` returns `#0`.
   - **Fix:** Install the application context in a custom `Application` class or every service entry point, and make `get` fall back to the English resource via a context rather than a debug ID.
   - **Impact:** debug-looking IDs in background errors and notifications. **Effort:** S

22. **Stop concatenating raw exception messages into localized UI** — `android/src/main/kotlin/app/absentmotion/i18n/UiText.kt:48-51`
   - **Problem:** `failureText` appends `failure.message` directly to the localized summary; exception messages are usually English, technical and may contain file paths. Callers such as `CaptionsSheet.kt:194`, `VoiceSheet.kt:98` and `EffectSettings.kt:634` show the result in dialogs. The desktop copy does the same at `pc/src/standins/kotlin/app/absentmotion/i18n/I18n.kt:43-46`.
   - **Fix:** Map known failures to localized resources, show only the localized summary in the UI, and put the raw detail in the crash/report log.
   - **Impact:** mixed-language error dialogs and leaked internal paths. **Effort:** M

23. **Use locale skeletons for dates and times** — `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:182-184`
   - **Problem:** English always uses `DateTimeFormatter.ofPattern("d MMMM yyyy")`, so en-US shows day-before-month, and `ProjectSafetyUi.kt:351` always formats `HH:mm`, so en-US shows a 24-hour clock. Other locales get a localized date but still the fixed 24-hour time.
   - **Fix:** Use `DateTimeFormatter.ofLocalizedDate(LONG).withLocale(locale)` and `ofLocalizedTime(SHORT)`, or ICU skeletons `yMMMd`/`jm`, for all locales including English variants.
   - **Impact:** unnatural date order and clock convention for en-US and other 12-hour locales. **Effort:** S

24. **Localize `formatBytes`** — `shared/kotlin/app/absentmotion/export/ExportOptions.kt:276-283`
   - **Problem:** The function uses `Locale.ROOT` and hardcoded `KB`/`MB`/`GB`, so German/French/Spanish show `1.5MB` instead of `1,5 MB`, Arabic does not get locale digits or spacing, and there is no space before the unit.
   - **Fix:** Use `NumberFormat.getNumberInstance(locale)` with locale-appropriate maximum fraction digits and localized unit resources/plurals; take the locale from the current configuration rather than `ROOT`.
   - **Impact:** visible numeric formatting across export, share, backup and settings screens. **Effort:** S

25. **Move unit suffixes into resources** — `shared/kotlin/app/absentmotion/ui/home/SettingsDrawer.kt:726`
   - **Problem:** `${settings.defaultLayerDuration}s` and `${seconds}s` (line 737) hardcode the Latin second suffix, and `HomeScreen.kt:886` hardcodes `fps`. Arabic, Persian, Urdu, Japanese and Chinese users see untranslated units, and the Latin suffix can bidi-order incorrectly next to RTL text.
   - **Fix:** Use plural/quantity resources such as `%1$d s` and `%1$d fps` (or localized unit words with `pluralStringResource`), and reuse them in every duration/rate label.
   - **Impact:** untranslated units and awkward RTL number/unit order. **Effort:** S

26. **Resolve voice-language labels in the app locale** — `shared/kotlin/app/absentmotion/ui/editor/VoiceSheet.kt:80-82`
   - **Problem:** The voice list is sorted and the default voice is selected with `Locale.getDefault().displayName`. When the in-app language differs from the system language, the picker is ordered and defaulted in the system language, not the language the user chose.
   - **Fix:** Compare against the app locale from `LocalConfiguration.current.locales[0]` or `currentLanguage(context)`, and localize the displayed language names with that locale; keep the engine voice IDs separate from display names.
   - **Impact:** mixed-language voice picker and an unexpected default voice. **Effort:** S

27. **Do not subscribe every localized string to the whole Configuration** — `android/src/main/kotlin/app/absentmotion/i18n/UiText.kt:29-33`
   - **Problem:** `UiText.text()` reads `LocalConfiguration.current` only to force recomposition on locale changes. Every `UiText` therefore tracks all configuration fields (orientation, UI mode, font scale, density, colors), so unrelated configuration changes invalidate every localized text.
   - **Fix:** Read only `LocalConfiguration.current.locales` (or expose a small `localeVersion` composition local) and resolve with `LocalContext`; use `stringResource` for literal string resources.
   - **Impact:** extra recompositions in screens with many `UiText` values. **Effort:** S

## RTL layout and bidi

28. **Scope the editor's forced LTR to the canvas** — `android/src/main/kotlin/app/absentmotion/MainActivity.kt:387`
   - **Problem:** The entire `EditorScreen` is wrapped in `Ltr`, so Arabic, Persian and Urdu users get a left-to-right top bar, panels, menus and lists. All `LocalLayoutDirection == Rtl` branches inside the editor (`EffectsPanel.kt:322`, `StructureUi.kt:510`, `AddPopup.kt:159`, `InlineValue.kt:87`) are dead code.
   - **Fix:** Wrap only the preview, timeline and other spatial canvases in `Ltr`; let the top bar, panels, sheets, lists and menus follow `LocalLayoutDirection`.
   - **Impact:** major RTL UX regression and missing mirrored controls. **Effort:** M

29. **Apply the same LTR scoping on desktop** — `pc/src/standins/kotlin/app/absentmotion/desk/DeskApp.kt:617`
   - **Problem:** The desktop `EditorScreen` is also wrapped in `Ltr`. `DeskApp.kt:507` makes the rest of the desktop RTL from `Strings.rtl`, but the editor stays LTR, including localized Arabic/Persian/Urdu labels and inspector rows.
   - **Fix:** Remove the outer `Ltr` and place it around the preview/timeline only, as on phone.
   - **Impact:** inconsistent direction between desktop home and editor. **Effort:** M

30. **Stop forcing absolute `TextAlign.Left` in `Ltr`** — `android/src/main/kotlin/app/absentmotion/i18n/AppLanguage.kt:125-128`
   - **Problem:** `Ltr` copies `LocalTextStyle` with `textAlign = TextAlign.Left`. Every `Text` inside a `Ltr` section is left-aligned even when its content is Arabic; `TextAlign.Left` is absolute, not start-relative. The same code exists at `pc/src/standins/kotlin/app/absentmotion/i18n/I18n.kt:124-128`.
   - **Fix:** Provide only `LocalLayoutDirection = Ltr`; leave the text style alone or use `TextAlign.Start`, and let bidi resolve each paragraph.
   - **Impact:** ragged or wrongly aligned Arabic text in export, media and trim sections. **Effort:** S

31. **Make `MenuPosition` direction-aware** — `shared/kotlin/app/absentmotion/ui/home/HomeScreen.kt:1098-1104`
   - **Problem:** `RefMenu` always right-aligns the popup to `anchorBounds.right`. In RTL the anchor is at the end (visually left), so the menu is pushed off-screen and clamped to `x = 0`, detaching it from the card/button. `TransformOrigin(1f, 0f)` also scales from the wrong corner.
   - **Fix:** Choose `anchorBounds.left` in RTL and `TransformOrigin(0f, 0f)`, or replace the custom provider with an RTL-aware `DropdownMenu`/`Popup` position provider.
   - **Impact:** project, template and settings menus misplaced in Arabic/Persian/Urdu. **Effort:** S

32. **Make `BelowAnchor` direction-aware** — `shared/kotlin/app/absentmotion/ui/home/DeskKit.kt:195-200`
   - **Problem:** With `alignEnd = true` the provider uses `anchorBounds.right - popupContentSize.width` regardless of `layoutDirection`. On desktop RTL, end-aligned import/project buttons sit on the left, so the menu opens leftward and is clamped to zero.
   - **Fix:** Use `anchorBounds.left` when `layoutDirection == LayoutDirection.Rtl`; select the edge from the direction rather than hardcoding the right edge.
   - **Impact:** desktop RTL menus detached from their buttons or clipped. **Effort:** S

33. **Keep only window buttons LTR in the desktop title bar** — `pc/src/standins/kotlin/app/absentmotion/desk/DeskTitleBar.kt:253`
   - **Problem:** `CompositionLocalProvider(LocalLayoutDirection provides Ltr)` wraps the entire title bar, including the app menu, title, undo/redo and localized content. In RTL the OS window buttons stay physically correct, but the app chrome is laid out in the opposite direction from the rest of the app.
   - **Fix:** Wrap only the OS-drawn window button row (`chrome.drawn`) in `Ltr`; keep the app menu and title content in the app's `LocalLayoutDirection`.
   - **Impact:** mixed-direction desktop title bar. **Effort:** S

34. **Fix the RTL trim-range controls** — `shared/kotlin/app/absentmotion/ui/home/ToolRange.kt:138-163`
   - **Problem:** The frame strip is wrapped in `Ltr`, but the canvas maps times to `x = us / duration * width` from the left and the drag handler uses raw `position.x`; the RTL `Row` puts the "Earlier" stepper on the right and `ExportIcons.Prev` auto-mirrors to point right. The arrow therefore points right while the start handle is at the left, and dragging feels inverted.
   - **Fix:** Put the whole range editor (canvas and steppers) in one LTR scope, or invert the x mapping, drag delta and stepper icons together when in RTL.
   - **Impact:** confusing trim adjustment in Arabic/Persian/Urdu. **Effort:** S

35. **Mirror floating help figures in RTL CSS** — `shared/assets/help/assets/site.css:128`
   - **Problem:** Desktop help floats `figure` and `.fx-thumb` to `right` with `margin-left`; `rtl.css` mirrors callouts, tables and code but not these floats. Arabic/Persian/Urdu pages therefore put screenshots on the right and wrap text on the wrong side.
   - **Fix:** Add `[dir=rtl] body.app figure, [dir=rtl] body.app .fx-thumb { float: left; clear: left; margin: .4rem 2rem 1rem 0 }` and mirror the `@supports not (inset)` physical margins and the skip-link focus side.
   - **Impact:** RTL documentation layout. **Effort:** S
