# AbsentMotion MCP Server

One agent-agnostic Model Context Protocol server for the AbsentMotion repository. It exposes 4447 typed tools across 57 groups over stdio and Streamable HTTP so any coding agent can inspect, edit, build, render and release the project from a reference alone.

## Install

From the repository root:

```
python tools/mcp/install.py
```

This writes ready-to-use configs for Codex (`.codex/config.toml`), Claude Code (`.mcp.json`), Cursor (`.cursor/mcp.json`), OpenCode (`opencode.json`) and Gemini CLI (`.gemini/settings.json`), then verifies the registry.

```
python tools/mcp/install.py --check
python tools/mcp/install.py --verify
```

`--check` verifies without writing. `--verify` also runs the full tool test suite.

## Run

stdio (default, used by agent configs):

```
python tools/mcp/server.py --root .
```

## Desktop launcher

Build the standalone single-file executable (`absentmotion-mcp.exe`):

```
python tools/mcp/build_exe.py
```

CLI:

```
absentmotion-mcp.exe serve --root <path> [--http --port 8787]
absentmotion-mcp.exe install [--root <path>] [--agent all|claude|cursor|opencode|codex|gemini]
absentmotion-mcp.exe verify [--root <path>]
absentmotion-mcp.exe doctor [--json]
absentmotion-mcp.exe version
```

See [docs/mcp-exe-guide.md](../../docs/mcp-exe-guide.md) for human and AI agent setup guides.

Streamable HTTP:

```
python tools/mcp/server.py --root . --http --host 127.0.0.1 --port 8787
```

HTTP endpoints: `POST /mcp` for JSON-RPC (`Mcp-Session-Id` session header, protocol `2025-06-18`) and `GET /health`.

## Requirements

Python 3.11+. Optional packages unlock extra tools: `Pillow`, `numpy`, `opencv-python`, `skia-python`, `PyYAML`. Write output, caches and audit logs only under the ignored `build/mcp/` directory.



## Tool Groups

| Group | Tools | Scope |
| --- | --- | --- |
| benchmark | 3 | synthetic matting and temporal benchmark run, compare, markdown report |
| ai_rt | 12 | local AI runtime model registry (SHA-256) and subprocess-isolated cutout/enhance/denoise/interpolate/inpaint/captions |
| audio | 16 | stdlib WAV peak/RMS/clipping stats, silence detection, waveform buckets |
| build | 43 | gradle/CMake plans, log parsing, host checks, manifest and plist config, LOC stats |
| capabilities | 10 |  |
| ci | 4 | GitHub Actions workflow_dispatch, run status, PR checks, artifacts via gh CLI |
| codegen | 36 | effect/amtool/Kotlin/C++/i18n/vector scaffold and generators |
| discord | 8 | Discord clips config, channel scan, search, MediaFire resolve, local index, download |
| docs | 19 | outline, toc, links, checklists, numbered counters, front matter, split/concat |
| effects | 52 | registry, params, validation, shader stats and scans, CSV export/import, scene usage, SkSL lint |
| image | 17 | resize/crop/rotate, filters, composite, dominant colors, grid split, ssim |
| json | 20 | dotted get/set, deep merge/diff, yaml/csv conversion, schema inference |
| kotlin | 1 |  |
| locale | 5 | placeholder parity, missing keys, and coverage across values-* locales |
| model | 4 | model file size/SHA-256 probe and AiModels.kt pin parser |
| project | 29 | kotlin inventory, compose screens, packages, strings usage, cpp and assets |
| recipe | 5 |  |
| reference | 33 | video info, stills, palettes, offsets, shot boundaries, similarity scores |
| release | 37 | version bump, changelog, manifests, checksums, packaging, rollout plans |
| render | 39 | effect frames, scene frames, charts, GIF assembly, batch convert, vignette |
| repo | 79 | file/symbol index, call graph, xrefs, git ops, JSONL notes, file ops |
| runtime | 18 | tool help, schema dump, self test, markdown reports, cache cleanup, repo checks |
| scene | 109 | Alight scene XML parse/emit, layers, keyframes, easing, camera, audio, batching |
| search | 3 | unified search across repo/docs/effects, xml/yaml/toml/json parse checks |
| srt | 8 | parse, validate, shift, merge, and diff SRT subtitle cues |
| stress | 4 | synthetic extreme scene generation (8192 layers, 1000 SVG), bench, report, degenerate fuzz |
| text | 70 | regex replace, diff, line edits, case, hash, base64, csv columns |
| toml | 1 |  |
| xml | 5 |  |
| yaml | 1 |  |
| anim | 24 |  |
| asset | 1 |  |
| batch | 20 |  |
| bench | 2 |  |
| changelog | 1 |  |
| content | 3 |  |
| convert | 7 |  |
| crash | 1 |  |
| device | 12 |  |
| director | 7 |  |
| export | 54 |  |
| fx | 791 |  |
| fxp | 2499 |  |
| git | 3 |  |
| github | 13 |  |
| grade | 72 |  |
| img | 112 |  |
| import | 2 |  |
| live | 13 |  |
| media | 19 |  |
| net | 6 |  |
| perf | 1 |  |
| qa | 29 |  |
| security | 2 |  |
| settings | 1 |  |
| store | 1 |  |
| template | 60 |  |
| **total** | **4447** | 57 groups |

## Discovery

- `capabilities.manifest` lists every tool with schema and group.
- `capabilities.search` finds tools by task text.
- `capabilities.for_task` recommends tools and recipes for a goal.
- `capabilities.agents_configs` returns config snippets for each agent.
- `runtime.ping`, `runtime.info`, `runtime.stats`, `runtime.audit_tail` cover health.

## Recipes

Recipes chain tools into end-to-end plans:

- `recreate_reference`: reference image/video → effect match → param search → render → SSIM diff
- `video_storyboard`: video → shots → keyframes → contact sheet
- `scene_preview`: scene XML → rendered frames → sheet/export
- `scene_effect_edit`: add or tune a layer effect in a scene and render it
- `effect_scaffold`: scaffold a full effect (JSON, SkSL, thumb, tests) and verify
- `reference_compare`: render an effect against a reference and report diff metrics

List and inspect with `recipe.list`, `recipe.get`, `recipe.plan`; execute with `recipe.run`.

### End-to-end example

`recipe.run` with `name: "recreate_reference"` and args:

```
{
  "key": "vignette",
  "reference": "build/mcp/ref/vignette.png",
  "source": "build/mcp/ref/source.png",
  "param": "strength",
  "threshold": 0.85,
  "budget": 8,
  "size": 128
}
```

The recipe renders the starting frame, samples the chosen parameter within its schema bounds, refines the best bracket with a ternary search, renders candidates, scores SSIM against the reference, and returns the best parameters with pass/fail against `threshold`.

## Tests

```
python -m unittest discover -s tools/mcp/tests -p "test_*.py"
```

The suite contains one test per registered tool plus schema, path-scope, stdio, HTTP and install contract checks.

## Checks

Run before every push:

```
python tools/comment_check.py
python tools/parity_check.py
python tools/ui_contract_check.py
python tools/remaining_contract_check.py
python tools/effect_lint.py
python tools/mcp/install.py --check
```
