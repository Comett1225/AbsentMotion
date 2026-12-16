# AbsentMotion MCP Server

One agent-agnostic Model Context Protocol server for the AbsentMotion repository. It exposes 193 typed tools across 9 groups over stdio and Streamable HTTP so any coding agent can inspect, edit, build, render and release the project from a reference alone.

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
| repo | 26 | file/symbol index, call graph, xrefs, module ownership, diffs |
| build | 22 | gradle/CMake plans, log parsing, host checks, source inventory |
| effects | 23 | 921-effect registry, params, validation, shader stats, lint |
| scene | 43 | Alight scene XML parse/emit, layers, keyframes, easing, blend, effects |
| reference | 18 | video info, stills, shot list, keyframes, SSIM/PSNR, diff heatmaps |
| render | 14 | effect frames, scene frames, sheets, mp4/gif export, sweeps |
| codegen | 15 | effect/amtool/Kotlin/C++/i18n scaffolds and generators |
| release | 17 | version bump, changelog, manifests, checksums, packaging |
| discovery | 15 | capabilities search, recipes, runtime info and audit |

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
