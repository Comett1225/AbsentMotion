# AbsentMotion AI Inventory (origin/main v5.7.0)

Survey date: 2026-12-20. Baseline commit: `origin/main` (`69db0ce94`).

Every AI feature in AbsentMotion runs **on-device** without uploading user media. All neural models are downloaded on demand from GitHub Releases (or Hugging Face for Whisper) and verified against pinned SHA-256 checksums before use. No second ML runtime is required: image/video networks run via **ncnn** (CPU + optional safe-listed Vulkan GPU).

## 1. Cutout / Background Removal (Images)

| Component | Path | Model / Algorithm | Size | Resolution / Input | Runtime |
| --- | --- | --- | --- | --- | --- |
| Best cutout | `shared/kotlin/app/absentmotion/ai/BestCutout.kt` | `absent-cutout` (`cutout-2`, Apache-2.0) | 64.9 MB | 768 px (default), 1024 px (`gpu && RAM >= 11 GB`) | ncnn (CPU/Vulkan) |
| Small cutout | `shared/kotlin/app/absentmotion/ai/BestCutout.kt` | `absent-cutout-s` (`cutout-s1`, Apache-2.0) | 16.8 MB | 512 px | ncnn (CPU/Vulkan) |
| FOSS fallback | `android/src/foss/kotlin/app/absentmotion/ai/BackgroundRemoval.kt` | `absent_bg.abg` | 2.94 MB | Native `amengine` (`nativeMatte`) | Native C++ |
| Native post-process | `shared/cpp/cutout.cpp` | `clean()` speck removal, `lowFuse()` + band-pass `refine()` color decontamination, bilinear alpha upsample | — | Full image RGBA + low-res alpha | C++ |
| Kotlin matte edit | `shared/kotlin/app/absentmotion/ai/MatteRefine.kt` | `Cutout`, `matteParts`, `clearUnpicked`, `bakeEdge` (softness/grow smoothstep), `PartFollower` | — | ByteArray alpha | Kotlin |

**Key gaps vs PhotoRoom target:**
1. `CutoutChoice.quality(offered)` defaults to `CutoutQuality.Standard` instead of `Best`.
2. `cutout.cpp:refine()` upsamples alpha strictly with **bilinear interpolation** (512/768/1024 -> 4K), blurring thin hair strands.
3. No **RGB-guided filter** (edge-aware joint alpha refinement) or **gradient-adaptive feathering** in `cutout.cpp`.
4. No **tiled high-resolution inference** for 4K frames.

## 2. Background Removal (Video)

| Component | Path | Model / Algorithm | Max Matte Size | Temporal Handling |
| --- | --- | --- | --- | --- |
| Video matte | `shared/kotlin/app/absentmotion/ai/VideoBackground.kt` | Per-frame `BackgroundRemoval` / `BestCutout` + `MatteSmoother` | `MatteSides = [360, 540, 720]` | 3-frame static average `(p + 2*c + n + 2) / 4` when `abs(p - n) < 64` |

**Key gaps:**
1. No optical flow alignment and no recurrent temporal matting (e.g. RVM).
2. Static `abs(p - n) < 64` gating leaves visible flicker on fast hair/hand motion.
3. Max matte resolution capped at 720p short side.

## 3. Other AI Tools

| Feature | Kotlin Path | Model(s) | Size | Licence | Runtime |
| --- | --- | --- | --- | --- | --- |
| **AI Enhance** | `AiEnhance.kt` | Real-ESRGAN `general-x4v3` (2.4 MB), `general-wdn-x4v3` (2.4 MB), `animevideov3` (1.2 MB), `x4plus` (33.5 MB), `x4plus-anime` (9.0 MB) | 1.2–33.5 MB | BSD-3-Clause | ncnn |
| **AI Smooth** | `AiSmooth.kt` | RIFE `v4.25-lite` (11.3 MB), `v4.25` (11.4 MB), `v4.26-large` (11.5 MB) | ~11.4 MB/level | MIT | ncnn |
| **Reduce Noise** | `NoiseReduction.kt` | DPDFNet `dpdfnet2_48khz_hr` | 10.3 MB | Apache-2.0 | ncnn |
| **Remove Object** | `ObjectRemoval.kt` | MI-GAN 512 (Light, 16.2 MB), LaMa `big-lama` (Strong, 102.3 MB) | 16.2 / 102.3 MB | MIT / Apache-2.0 | ncnn |
| **Split Layers** | `SplitLayers.kt` | MobileSAM (`encoder` + `decoder`) | 24.6 MB | Apache-2.0 | ncnn |
| **Auto Captions** | `Captions.kt` | Whisper `small` (~264 MB), `large-v3 turbo` (~874 MB) + `.srt` import | 264 / 874 MB | MIT | Native Whisper |
| **Clip Reverse / Smooth** | `ClipReverse.kt`, `ClipSmooth.kt` | Deterministic frame/time ops + RIFE hook | — | — | Kotlin / native |

## 4. UI Entry Points & Settings

- **Effects Library -> AI category:** Remove Background, Remove Background (video), Reduce Noise, Enhance, Remove Object.
- **Add Menu (`+ > Captions`):** Auto captions (Whole project or selected clip) + Import SRT.
- **Before/After Compare:** `EnhanceCompare` (`state.enhanceCompare`) reused across Enhance and AI marks.
- **GPU Toggle:** Settings -> Projects and media -> "Use the graphics chip for AI" (CPU fallback on failure).
- **Storage:** `context.filesDir/models/ai/<folder>` (with `ai_models` SharedPreferences SHA-256 stamp cache).
- **Tests:** 20+ JVM tests in `android/src/test/kotlin/app/absentmotion/ai/` and `android/src/testFoss/kotlin/app/absentmotion/ai/BackgroundRemovalTest.kt`.

## 5. Priority Upgrade Order

1. **Phase 0 (this branch):** `benchmark.*` MCP pack + reproducible synthetic matting/edge/temporal benchmark suite + baseline report.
2. **Phase 1 (`feat-cutout-quality`):**
   - RGB-guided filter + adaptive edge feathering in `shared/cpp/cutout.cpp`.
   - Default `CutoutQuality` to `Best` (with clean fallback to `Standard`).
   - Tiled high-res inference option for large frames.
3. **Phase 2 (`feat-video-matting`):** Motion-compensated temporal smoothing / RVM evaluation for `VideoBackground.kt`.
4. **Phase 3 (`feat-ai-<tool>`):** Targeted benchmark -> upgrade loops for NoiseReduction, AiEnhance, ClipSmooth, Captions, ObjectRemoval.
