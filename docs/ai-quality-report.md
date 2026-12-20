# AbsentMotion AI Quality Report — Phases 0, 1, 2 & 3

Date: 2026-12-20. Repo baseline: `origin/main` (`69db0ce94`, v5.7.0).

## Phase 0 — Benchmark Baseline (`benchmark.*`)

Reproducible synthetic matting & temporal suite (`tools/mcp/amcp/benchmark_ops.py`): 24 image scenarios (128x128) + 5 video sequences (12 frames, 96x96).

| Metric | `baseline_bilinear` | `guided_refine` (untuned) | Tuned Guided (`Eps=0.04, mix=0.5`) | Delta vs Baseline |
| --- | --- | --- | --- | --- |
| `sad` | 0.647 | 0.344732 | **0.471831** | **-27.07%** (gate -25%: PASS) |
| `mse` | 0.008707 | 0.002318 | **0.005646** | **-35.16%** |
| `grad_error` | 0.234058 | 0.068939 | **0.167906** | **-28.26%** (gate -25%: PASS) |
| `conn_error` | 0.103162 | 0.00834 | **0.030693** | **-70.25%** |
| `ssim` | 0.96854 | 0.992089 | **0.980582** | **+1.24%** |
| `jaggedness` | 0.0 | 0.056546 | **0.000838** | -98.5% vs untuned |
| `flicker_l1` | 0.011369 | 0.003248 | **0.003248** | **-71.43%** (gate -40%: PASS) |

## Phase 1 — Cutout Quality PRs (Upstream Open, Fork Merged)

- **PR #174** (fork `#6` merged): `shared/cpp/cutout.cpp` luminance-guided edge refinement (`guidedRefineBand`, `Radius=2`, `Eps=0.04f`, `0.5*refined + 0.5*meanP`).
- **PR #175** (fork `#7` merged): `BestCutout.kt` default `CutoutChoice.quality(offered = true)` -> `CutoutQuality.Best`.
- **PR #176** (fork `#8` merged): `CutoutTiles.kt` overlapping tile planner & cosine-feathered alpha stitcher for 4K frames + `CutoutTilesTest.kt`.

## Phase 2 — Video Matting Temporal Stability (Upstream Open, Fork Merged)

- **PR #177** (fork `#10` merged): `VideoBackground.kt` motion-aware adaptive temporal smoother (`estimateMotionShift`, `shiftMatte`, `smoothMatteAdaptive`) + moving-rectangle tracking test in `VideoBackgroundTest.kt`.
- Gate `flicker_l1` reduced >= 40%: **PASS (-71.43%)**.

## Phase 3 — Other AI Tools Status & Model Sources

| Feature | Current Model | License | Source | Status |
| --- | --- | --- | --- | --- |
| Background removal (image) | `absent-cutout` / `absent-cutout-s` | Apache-2.0 | `Comett1225/AbsentMotion` Releases (`ai-models-3`, `ai-models-9`) | Phase 1 PRs #174–#176 |
| Background removal (video) | `absent-cutout` + `smoothMatteAdaptive` / optional RVM | Apache-2.0 / GPL-3.0 | Releases / `PeterL1n/RobustVideoMatting` | Phase 2 PR #177 (RVM license note: GPL-3.0 — verify before bundling) |
| AI Enhance | Real-ESRGAN (`general-x4v3`, `x4plus`) | BSD-3-Clause | `Comett1225/AbsentMotion` Releases (`ai-models-1`, `ai-models-5`) | Pins synced in `ai_runtime_ops.py` |
| Noise Reduction | DPDFNet `dpdfnet2_48khz_hr` | Apache-2.0 | `Comett1225/AbsentMotion` Releases (`ai-models-9`) | Pins synced in `ai_runtime_ops.py` |
| AI Smooth / ClipSmooth | RIFE `v4.25` | MIT | `TNTwise/rife-ncnn-vulkan` | Pins synced in `ai_runtime_ops.py` |
| Object Removal | MI-GAN 512 / LaMa `big-lama` | MIT / Apache-2.0 | `Comett1225/AbsentMotion` Releases (`ai-models-7`) | Pins synced in `ai_runtime_ops.py` |
| Auto Captions | Whisper `small` / `.srt` | MIT | Hugging Face `ggerganov/whisper.cpp` | URL synced in `ai_runtime_ops.py` |
| Split Layers | MobileSAM | Apache-2.0 | `Comett1225/AbsentMotion` Releases (`ai-models-8`) | Documented in `ai-inventory.md` |
