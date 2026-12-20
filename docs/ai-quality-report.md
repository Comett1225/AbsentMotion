# AbsentMotion AI Quality Report — Phase 0 Baseline

Date: 2026-12-20. Branch: `feat-ai-benchmark` (from `feat-mcp-server`). Repo baseline: `origin/main` (`69db0ce94`, v5.7.0).

## 1. Benchmark Methodology

Reproducible synthetic matting & temporal suite exposed via MCP pack `benchmark.*` (`tools/mcp/amcp/benchmark_ops.py`):
- **24 image scenarios** (128x128): hair strands (4), fur/feathers (4), translucent glass/veil/smoke (4), low contrast (4), fine mesh/lace/branches (4), hard/soft edges (4).
- **5 video clips** (12 frames, 96x96): camera pan, moving hair subject, fast hand wave, low-light static background, translucent veil pan.
- **Metrics:** `sad`, `mse`, `grad_error`, `conn_error`, `transition_width`, `jaggedness`, `ssim`, `flicker_l1`.
- Raw JSON and generated reports are stored under `build/mcp/work/bench/`.

## 2. Measured Baseline vs Guided-Refine Prototype

`baseline_bilinear` models the current 4x downsampled alpha + bilinear upsample path without temporal filtering.
`guided_refine` models higher-res alpha (2x) + RGB-guided edge-aware filter (`r=2, eps=0.0015`) + 3-frame motion-gated temporal smoothing.

| Metric | `baseline_bilinear` | `guided_refine` | Delta | Delta % |
| --- | --- | --- | --- | --- |
| `sad` | 0.647 | 0.344732 | -0.302268 | **-46.72%** |
| `mse` | 0.008707 | 0.002318 | -0.006389 | **-73.38%** |
| `grad_error` | 0.234058 | 0.068939 | -0.165119 | **-70.55%** |
| `conn_error` | 0.103162 | 0.00834 | -0.094822 | **-91.92%** |
| `transition_width` | 4.957554 | 4.724733 | -0.232821 | -4.70% |
| `jaggedness` | 0.0 | 0.056546 | +0.056546 | — |
| `ssim` | 0.96854 | 0.992089 | +0.023549 | **+2.43%** |
| `flicker_l1` | 0.011369 | 0.003248 | -0.008121 | **-71.43%** |

## 3. Acceptance Gates (Phase 0 Prototype)

- Phase 1 gate (`sad` reduced >= 25%): **PASS** (`-46.72%`)
- Phase 1 gate (`grad_error` reduced >= 25%): **PASS** (`-70.55%`)
- Phase 2 gate (`flicker_l1` reduced >= 40%): **PASS** (`-71.43%`)

**Diagnostic note:** `jaggedness` is `0.0` on `baseline_bilinear` because heavy bilinear blur washes out sharp strands, whereas `guided_refine` restores sharp Laplacian transitions (`0.056546`). In Phase 1 (`shared/cpp/cutout.cpp`), tune guided-filter regularization (`eps`) and gradient-adaptive feathering (1–2 px) so thin strands stay crisp without stair-stepping.

## 4. Feature Roadmap Table

| Feature | Current Baseline (v5.7.0) | Planned Upgrade | Status |
| --- | --- | --- | --- |
| Background removal (image) | `absent-cutout` (768/1024) + bilinear upsample + `lowFuse` decontam, default `Standard` | Phase 1: RGB-guided filter in `cutout.cpp`, default `Best`, tiled 4K option | Phase 0 measured |
| Background removal (video) | `MatteSides=[360,540,720]`, static 3-frame average | Phase 2: motion-compensated temporal smoothing / RVM evaluation | Phase 0 measured |
| Noise Reduction | DPDFNet `dpdfnet2_48khz_hr` (10.3 MB) | Phase 3: synthetic SNR/PSNR/SSIM bench + parameter tuning | Pending |
| AI Enhance | Real-ESRGAN (`x4v3`, `x4plus`, `anime`) | Phase 3: blur-to-sharp sharpness/artifact bench | Pending |
| AI Smooth / ClipSmooth | RIFE (`v4.25-lite`, `v4.25`, `v4.26-large`) | Phase 3: held-out middle-frame PSNR bench | Pending |
| Captions | Whisper (`small` / `large-v3 turbo`) + SRT | Phase 3: WER bench + punctuation/case post-pass | Pending |
| Object Removal | MI-GAN 512 / LaMa `big-lama` | Phase 3: masked SSIM bench | Pending |
| Split Layers / Reverse | MobileSAM / deterministic ops | Phase 3: edge-case unit tests | Pending |
