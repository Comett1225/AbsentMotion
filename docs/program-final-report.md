# AbsentMotion Program Final Report

Date: 2026-12-20.

## 1. MCP Server Summary (`feat-mcp-server`)

- **HEAD:** `feat-mcp-server` (pushed to `fork/feat-mcp-server`)
- **Registry:** **547 typed tools across 30 groups**
- **Checks:** `comment_check.py`: 0 comments, `install.py --check`: `problems: []`, `ok: true`
- **Upstream PR:** [Comett1225/AbsentMotion#153](https://github.com/Comett1225/AbsentMotion/pull/153) — title/body updated, maintainer comment posted (**awaiting maintainer**).

### Fork PRs Merged into `krutkrutaya/AbsentMotion`

| Fork PR | Branch | Target | Status |
| --- | --- | --- | --- |
| #1 | `feat-ai-benchmark` | `feat-mcp-server` | MERGED |
| #2 | `feat-discord-clips-mcp` | `feat-mcp-server` | MERGED |
| #3 | `feat-ai-runtime` | `feat-mcp-server` | MERGED |
| #4 | `feat-mcp-exe` | `feat-mcp-server` | MERGED |
| #5 | `feat-mcp-gaps` | `feat-mcp-server` | MERGED |
| #6 | `feat-cutout-guided-refine` | `main` | MERGED |
| #7 | `feat-cutout-default-best` | `main` | MERGED |
| #8 | `feat-cutout-tiled-hires` | `main` | MERGED |
| #9 | `feat-mcp-tools2` | `feat-mcp-server` | MERGED |
| #10 | `feat-video-matting-v2` | `main` | MERGED |

### Upstream PRs on `Comett1225/AbsentMotion`

| Upstream PR | Branch | Status |
| --- | --- | --- |
| [#153](https://github.com/Comett1225/AbsentMotion/pull/153) | `krutkrutaya:feat-mcp-server` | OPEN (awaiting maintainer) |
| [#174](https://github.com/Comett1225/AbsentMotion/pull/174) | `krutkrutaya:feat-cutout-guided-refine` | OPEN (awaiting maintainer) |
| [#175](https://github.com/Comett1225/AbsentMotion/pull/175) | `krutkrutaya:feat-cutout-default-best` | OPEN (awaiting maintainer) |
| [#176](https://github.com/Comett1225/AbsentMotion/pull/176) | `krutkrutaya:feat-cutout-tiled-hires` | OPEN (awaiting maintainer) |
| [#177](https://github.com/Comett1225/AbsentMotion/pull/177) | `krutkrutaya:feat-video-matting-v2` | OPEN (awaiting maintainer) |

## 2. AI Model Registry (`ai_runtime_ops.py`)

All URLs and SHA-256 pins are populated from `shared/kotlin/app/absentmotion/ai/AiModels.kt` (no restricted/auth URLs):

| Model | License | Size (bytes) | SHA-256 (pinned) | Source |
| --- | --- | --- | --- | --- |
| `cutout-s` | Apache-2.0 | 16,815,884 | `7f7faf28...e51a2` | `ai-models-9/absent-cutout-s.bin` |
| `cutout` | Apache-2.0 | 64,875,088 | `14d86bb8...acff7` | `ai-models-3/absent-cutout.bin` |
| `realesrgan-x2` | BSD-3-Clause | 2,435,272 | `01450f4a...28a1` | `ai-models-1/realesr-general-x4v3.bin` |
| `realesrgan-x4` | BSD-3-Clause | 33,424,520 | `713ee713...cddf` | `ai-models-5/realesrgan-x4plus.bin` |
| `dpdfnet` | Apache-2.0 | 10,327,188 | `fb1e7758...e65` | `ai-models-9/dpdfnet2_48khz_hr.bin` |
| `rife` | MIT | 11,360,684 | `10de487a...583f` | `TNTwise/rife-ncnn-vulkan` |
| `migan-512` | MIT | 16,166,264 | `0ffaf6b3...fcdb` | `ai-models-7/migan-512.bin` |
| `big-lama` | Apache-2.0 | 102,172,944 | `9aade5ef...1e2` | `ai-models-7/big-lama.bin` |
| `whisper-small` | MIT | — | external | `huggingface.co/ggerganov/whisper.cpp` |
| `rvm` | GPL-3.0 | — | external | `PeterL1n/RobustVideoMatting` (review GPL-3.0 license before bundling) |

## 3. Standalone `.exe` Launcher

- Source & build scripts: `tools/mcp/launcher.py`, `tools/mcp/build_exe.py`, `docs/mcp-exe-guide.md`.
- CI job: `mcp-exe` added to `.github/workflows/build.yml` (`windows-latest`, PyInstaller onefile + smoke test).
- Local build note: blocked on this machine solely by the obsolete `pathlib` backport in Python 3.11 (`python -m pip uninstall pathlib` unblocks local `pyinstaller` builds).

## 4. Remaining Manual Actions / Open Decisions

1. Wait for `Comett1225` to review & merge upstream PRs `#153`, `#174`, `#175`, `#176`, `#177`.
2. Decide whether to accept `GPL-3.0` for `rvm` (or keep MIT/Apache-2.0 alternatives only).
3. Run `workflow_dispatch` on `build.yml` (`mcp-exe` job) and attach the built `absentmotion-mcp.exe` to a fork release `mcp-exe-v1` (or run `python -m pip uninstall pathlib && python tools/mcp/build_exe.py` locally).
4. Optional cleanup: remove the abandoned half-created locked worktree `C:\Users\varenya\AbsentMotion-video` (`git worktree unlock` + `git worktree remove --force`).
