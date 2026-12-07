# Optimization audit

Sixty read-only audits of AbsentMotion, one per area, each with the same
format: a concrete finding, file and line evidence, the fix, impact and
effort. Together they hold **2100 points**. Nothing in this folder changes
the app; it is the backlog for the performance work.

Impact is the expected user-visible payoff. Effort is **S** (under half a
day), **M** (1-2 days) or **L** (3+ days).

Start with the areas that touch every frame and every export:

- [Render graph and filter chain](06-render-graph.md) - property lookups,
  prefix surfaces and per-uniform allocations in the effect loop.
- [Audio DSP](08-audio-dsp.md) - ramp ticks, denormal guards and the reverb
  network; the first bypass fix is already in the audio branch.
- [Project XML](15-project-xml.md) - indent text, repeated tree walks and a
  header-only project summary.
- [Android export](11-export-android.md) and
  [encoders](12-encoders.md) - MediaCodec surface handling and the software
  fallback.
- [Timeline](03-timeline.md) and [Compose UI](01-compose-ui.md) -
  recomposition and draw batching.

## Areas

| # | Area | Points |
|---|------|--------|
| 01 | [Compose UI Recomposition & Layout — Performance Audit](01-compose-ui.md) | 35 |
| 02 | [Effect Browser & Effect Tiles — Performance Audit](02-effect-browser.md) | 35 |
| 03 | [Timeline optimization audit](03-timeline.md) | 35 |
| 04 | [Preview and playback — 35 optimization points](04-preview.md) | 35 |
| 05 | [Native engine frame loop and scene evaluation — optimization audit](05-engine-loop.md) | 35 |
| 06 | [Render Graph and Filter Chain Optimizations](06-render-graph.md) | 35 |
| 07 | [SkSL Effect Shaders: Sampling and Loop Optimizations](07-shaders.md) | 35 |
| 08 | [Native audio DSP — 35 optimization points](08-audio-dsp.md) | 35 |
| 09 | [Audio Playback, Mixing and Buffering — 35 Optimizations](09-audio-playback.md) | 35 |
| 10 | [10-export-desktop.md](10-export-desktop.md) | 35 |
| 11 | [Android Export Pipeline and MediaCodec Optimizations](11-export-android.md) | 35 |
| 12 | [12-encoders.md](12-encoders.md) | 35 |
| 13 | [13-decoders.md](13-decoders.md) | 35 |
| 14 | [Media import, proxies, thumbnails and file access — optimization audit](14-media-proxy.md) | 35 |
| 15 | [Project XML parsing, saving and model copying](15-project-xml.md) | 35 |
| 16 | [Asset loading, effect catalog and i18n performance audit](16-assets-i18n.md) | 35 |
| 17 | [Font loading, shaping and font cache](17-fonts.md) | 35 |
| 18 | [AbsentMotion — Memory, Bitmap Pooling and Allocation Audit](18-memory.md) | 35 |
| 19 | [Threading, coroutines, locks and native queues — optimization audit](19-threading.md) | 35 |
| 20 | [Startup, home screen, and first-frame optimizations](20-startup.md) | 35 |
| 21 | [Library, Community Packs, and Added Effects — Performance Audit](21-library-community.md) | 35 |
| 22 | [AI tools, model loading and preprocessing — optimization audit](22-ai-tools.md) | 35 |
| 23 | [Drawing and Brush Engine — Optimization Audit](23-drawing.md) | 35 |
| 24 | [Shape Rendering and Shape Parameter Evaluation — Optimization Audit](24-shapes.md) | 35 |
| 25 | [Text Rendering, Effects and Layout — Optimization Audit](25-text.md) | 35 |
| 26 | [AbsentMotion — 3D Layers, Pieces and Camera Performance Audit](26-3d.md) | 35 |
| 27 | [App size, packaged resources, assets and startup I/O](27-app-size.md) | 35 |
| 28 | [Build, R8 and Packaging Optimizations](28-build-r8.md) | 35 |
| 29 | [Test suite, CI jobs and flakiness: 35 optimization points](29-tests-ci.md) | 35 |
| 30 | [Network, WebDAV, downloads, updates and sync — optimization audit](30-network-sync.md) | 35 |
| 31 | [Android phone/tablet screens and navigation - optimization audit](31-android-screens.md) | 35 |
| 32 | [Desktop screens and window layout](32-desktop-screens.md) | 35 |
| 33 | [Effect Settings Panel & Parameter Rows — Performance Audit](33-effect-settings.md) | 35 |
| 34 | [Layers Panel and Tree/Layer List — Optimization Audit](34-layers-panel.md) | 35 |
| 35 | [Inspector Panels and Tool Sheets: 35 Optimization Points](35-inspector.md) | 35 |
| 36 | [Colour Picker & Colour Sheets — Performance Audit](36-color-picker.md) | 35 |
| 37 | [Menus, Popups & Context Menus — Performance Audit](37-menus-popups.md) | 35 |
| 38 | [Dialogs, Bottom Sheets and Modal State — Performance Audit](38-dialogs-sheets.md) | 35 |
| 39 | [Onboarding, tutorial and help-page performance audit](39-onboarding-help.md) | 35 |
| 40 | [Search Performance Audit — Effects, Media, Fonts, Community](40-search.md) | 35 |
| 41 | [Project list, templates and recent projects — performance audit](41-project-list.md) | 35 |
| 42 | [Export dialog, capability probing, and estimates — optimization audit](42-export-dialog.md) | 35 |
| 43 | [Audio Editor Panels, Audio Effects UI & Keyframe Editing — Performance Audit](43-audio-editor.md) | 35 |
| 44 | [Waveform extraction, caching and drawing — 35 optimization points](44-waveform.md) | 35 |
| 45 | [45 — Keyframe editing, selection and interpolation](45-keyframes.md) | 35 |
| 46 | [Easing Presets, Curve Editor and Evaluated Easing — Optimization Audit](46-easing.md) | 35 |
| 47 | [Undo/Redo, Clipboard and Selection Snapshots — Optimization Audit](47-undo-clipboard.md) | 35 |
| 48 | [Keyboard Shortcuts and Focus Handling](48-keyboard-focus.md) | 35 |
| 49 | [49 — Drag-and-drop: media, layers and files](49-drag-drop.md) | 35 |
| 50 | [50 — Touch gestures, pointer input and gesture conflicts](50-gestures.md) | 35 |
| 51 | [Accessibility audit — semantics, contrast, touch targets and screen readers](51-accessibility.md) | 35 |
| 52 | [Localization, RTL layout and language-pack loading audit](52-localization-rtl.md) | 35 |
| 53 | [53 — Android services, notifications and foreground work](53-services-notifications.md) | 35 |
| 54 | [Storage, SAF/Document Access, Temp Files and Caches](54-storage-files.md) | 35 |
| 55 | [Settings, shared preferences and state persistence — optimization audit](55-settings-preferences.md) | 35 |
| 56 | [Theme, colour system and icon/vector loading](56-theme-icons.md) | 35 |
| 57 | [57 — Thumbnails, image decode and image cache](57-thumbnails-images.md) | 35 |
| 58 | [58 — Local databases, indexes, JSON stores and preference reads](58-databases.md) | 35 |
| 59 | [59 — Profiling hooks, frame timing, crash notes and performance telemetry](59-profiling.md) | 35 |
| 60 | [Architectural hotspots: state, scene model and UI entry points](60-architecture.md) | 35 |

Total: **2100** points across **60** reports.
