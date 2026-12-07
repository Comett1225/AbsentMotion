# SkSL Effect Shaders: Sampling and Loop Optimizations

1. **Make the streak tap count adaptive instead of a flat 48 (and drop the dead 256-tap path)**
   - **Evidence:** `shared/assets/effects/linearstreaks.json:69` (`sksl` L16-26), effect `linearstreaks`.
   - **Problem:** In the default *Spaced* mode `n` is hard-coded to `48.0`, so a 1 px reach still performs 48 `image.eval` taps; *Every Pixel* raises `n` to `ceil(reach)` clamped at 256. The `copies > 1.5` branch is unreachable with the two shipped options, yet it is compiled and the loop is declared with a 256-iteration bound. Each tap also evaluates a `mix` for the sample position and, in *Darken* mode, a divide for `lo`.
   - **Fix:** Derive `n` from projected reach in pixels (`clamp(ceil(reach), 8, 64)`), declare the loop with a 64 bound, and increment `t` by `1/(n-1)` instead of dividing per tap. Remove the unreachable `copies > 1.5` branch. Gate the `lo` accumulation behind `mode == Darken` so *Lighten*/*Average* skip it.
   - **Impact:** High · **Effort:** M

2. **Skip the per-tap `pow` in long shadow when solidity is 1 and cap the 512-iteration bound**
   - **Evidence:** `shared/assets/effects/longshadow.json:81` (`sksl` L17-23), effect `longshadow`.
   - **Problem:** `samples` defaults to 64 but the loop is declared `i <= 512`, and every iteration calls `image.eval` plus `pow(1 - solidity, 1.35 + 4.15*(1-t))`. With the default `solidity = 1.0`, `pow(0, …)` is evaluated on every tap and always contributes 1, so a full transcendental is paid for no visual effect.
   - **Fix:** Add a uniform branch for `solidity >= 0.999` that uses the plain `max` shadow loop without `pow`; otherwise replace `pow` with `exp2(exponent * log2(1 - solidity))` precomputed once per pixel plus an incremental multiply. Clamp the loop to 128 and take 2 taps per iteration when `n > 128`.
   - **Impact:** High · **Effort:** S

3. **Collapse radial blur's four 64/128-tap loops into one 32-tap kernel**
   - **Evidence:** `shared/assets/effects/radialblur.json:48` (`sksl` L17-45), effect `radialblur`.
   - **Problem:** The shader contains four separate constant-bound loops (64 adaptive, 128 non-adaptive zoom, 64 adaptive zoom, 128 zoom). The default style *Standard* with *Adaptive* on executes 64 taps per pixel, each with a `clamp` to the screen rectangle and a `float4` widening of the sampled `half4`.
   - **Fix:** Compute one direction/scale pair from `style` and `adaptive`, then run a single 32-tap loop. Clamp only when the sample leaves `screen` (or rely on the sampler's decal addressing), accumulate in `half4`, and scale the step by `zoom` so small zooms use fewer effective taps.
   - **Impact:** High · **Effort:** M

4. **Split directional blur's 128-bound loop so the default one-side path is a real 32-iteration loop**
   - **Evidence:** `shared/assets/effects/directionalblur.json:36` (`sksl` L12-19), effect `directionalblur`.
   - **Problem:** `spread` defaults to *One Side*, which sets `n = 32.0`, but the only loop is declared `for (i < 128)` with `if (float(i) >= n) break`. Every iteration keeps the bound check and the `float(i)/(n-1)` division, and a compiler that unrolls constant-bound loops carries 96 dead bodies.
   - **Fix:** Write two explicit branches: `if (both) { for (int i=0;i<128;++i) ... } else { for (int i=0;i<32;++i) ... }`. Hoist `1.0/(n-1)` and the base offset, then advance `sampleCoord` with a precomputed `-dir*step` instead of multiplying by `t` each tap.
   - **Impact:** Medium · **Effort:** S

5. **Cut the 96-eval chromatic zoom "Rays" path to 12 samples**
   - **Evidence:** `shared/assets/effects/chromaticzoomblur.json:53` (`sksl` L46-56), effect `chromaticzoomblur`.
   - **Problem:** The *Rays* sampling branch loops 32 times and performs three separate `image.eval` calls per iteration (R, G, B at different zoom factors) = 96 texture fetches per pixel, plus three alpha loads for `coverage`. There is no clamp and no reuse between channels.
   - **Fix:** Reduce to 12 iterations with a Gaussian/Rayleigh weight, keeping three channel fetches (36 taps). Compute coverage from the green tap's alpha only, and accumulate RGB in one `float3` to avoid three scalar conversions. For the default *Linear* style this path is not taken, so gate it behind `sampling > 0.5` at the top.
   - **Impact:** High · **Effort:** M

6. **Compute one alpha in the chromatic zoom band pass instead of three**
   - **Evidence:** `shared/assets/effects/chromaticzoomblur.json:53` (`sksl` L10-22 and L30-32), effect `chromaticzoomblur`.
   - **Problem:** `band()` runs 24 taps for each of R, G, B (72 `image.eval` calls), and each call accumulates `alpha` and `total` as well as the channel sum, even though `main` only keeps `max(r.y, max(g.y, b.y))`. The 24-tap count is fixed for all amounts.
   - **Fix:** Make `band()` return a scalar channel and write alpha in only one band (green); compute `max` alpha from that. Drop to 10 taps with cosine weights, and hoist `(hi-lo)`, `lo`, and `1/total` out of the loop.
   - **Impact:** Medium · **Effort:** M

7. **Specialize zoom streaks for the all-`Max` default instead of maintaining min, max, sum and average**
   - **Evidence:** `shared/assets/effects/zoomstreaks.json:116` (`sksl` L31-47), effect `zoomstreaks`.
   - **Problem:** All four channel modes default to `Max`, but the loop updates `hi`, `sum` and `lo` on every one of 48 taps (96 in standard mode) and then computes `avg = sum/48`. The `lo` and `sum` results are discarded by `pick()` for every default channel.
   - **Fix:** Read the four channel modes once and branch to a max-only loop when `r/g/b/a` are all `>0.5 && <1.5`; keep the general loop for mixed modes. Reduce standard mode from 96 to 48 taps and average with a precomputed reciprocal.
   - **Impact:** High · **Effort:** M

8. **Hoist palette quantization out of the 200-step Omino diffusion loop**
   - **Evidence:** `shared/assets/effects/ominodiffusion.json:145` (`sksl` L76-83, `quant()` at L27-63), effect `ominodiffusion`.
   - **Problem:** `steps` defaults to 35 and can reach 200; each step calls `colour()` (one `image.eval`), recomputes `pow(1-falloff, far-1)`, and calls `quant()`, whose branch chain selects palette mode and can run four `nearest()` distance tests per step. The same `quant()` is then called again after the loop.
   - **Fix:** Select the palette variant once per pixel into a specialized loop (or pass precomputed palette constants), replace the `pow` with an iterative `propagation *= (1-falloff)`, cap the loop at 64 steps, and skip the error-diffusion loop entirely when `weight <= 0` or `alpha <= 0`.
   - **Impact:** High · **Effort:** M

9. **Hoist lens blur's `blur > 0.5` branch and replace per-tap trigonometry with a rotation recurrence**
   - **Evidence:** `shared/assets/effects/lensblur.json:74` (`sksl` L18-20), effect `lensblur`.
   - **Problem:** The 48-iteration loop evaluates the uniform ternary `blur > 0.5` on every tap and computes `cos(a)`/`sin(a)` for each sample. It also clamps every sample even when `blur <= 0.5`, where the unclamped rotated coordinate is required anyway.
   - **Fix:** Branch once outside the loop into a zoom path and a rotation path. In the rotation path, precompute `cos(span/47)` and `sin(span/47)` and rotate `d` with a complex multiply per tap; drop the clamp in the non-blur path and use 24 taps when `abs(span) < 0.5`.
   - **Impact:** Medium · **Effort:** S

10. **Replace spin blur's 48 sine/cosine pairs with an incremental rotation**
   - **Evidence:** `shared/assets/effects/spinblur.json:46` (`sksl` L16-19), effect `spinblur`.
   - **Problem:** Each of the 48 taps recomputes `cos(a)` and `sin(a)` from `span * (i/47 - 0.5)`, plus a per-tap `clamp` when `style > 0.5`. The sampled position only rotates by a constant increment.
   - **Fix:** Precompute `cs = cos(span/47)`, `sn = sin(span/47)` and start at `-0.5*span`, then update the rotated vector with `(x*cs - y*sn, x*sn + y*cs)` each iteration. Keep the clamp bounds as two `float2` uniforms already computed at L13-14.
   - **Impact:** Medium · **Effort:** S

11. **Move vortex blur's aberration branch outside the loop and halve its 144 taps**
   - **Evidence:** `shared/assets/effects/vortexblur.json:58` (`sksl` L26-39), effect `vortexblur`.
   - **Problem:** With `aberration > 0` the loop performs three `image.eval` calls per iteration for 48 iterations = 144 fetches; the uniform `aberration` test and a `pow(t, 1.594)` are evaluated inside the loop. The zero-aberration path also re-evaluates `1.0 - pull*t` per tap.
   - **Fix:** Branch on `aberration` before the loop and write two loops. In the aberration loop use 24 iterations, precompute the per-channel turn/zoom triple outside, and replace `pow(t, 1.594)` with a 4-entry weight table or `t*sqrt(t)` approximation. In the normal loop, increment `t` and its multiplier instead of recomputing.
   - **Impact:** High · **Effort:** M

12. **Use a compile-time golden-angle table in mask blur instead of 64 `cos`/`sin`/`sqrt` calls**
   - **Evidence:** `shared/assets/effects/maskblur.json:25` (`sksl` L16-20), effect `maskblur`.
   - **Problem:** The 64-tap disc evaluates `sqrt(k)`, `cos(a)`, and `sin(a)` inside the loop for every pixel; `a` is `i*2.3999632 + spin`, so the trigonometry is a fixed table rotated by one per-pixel angle.
   - **Fix:** Replace the loop body with a constant `const float2 kDisc[64]` of unit-circle golden-angle offsets and rotate the accumulated offset once per pixel, or reduce to 32 taps with 2 samples per iteration. Precompute `sqrt((i+0.5)/64)` into the same table.
   - **Impact:** Medium · **Effort:** M

13. **Reduce unsharp mask's 64-tap in-shader blur to the 12 taps its default radius actually needs**
   - **Evidence:** `shared/assets/effects/unsharpmask.json:69` (`sksl` L28-40), effect `unsharpmask`.
   - **Problem:** `blurRadius` defaults to `0.02`, producing `sigma ≈ 1.2 px` at 1080p, yet the shader runs a 64-tap Poisson-disc blur out to `2.5*sigma` with `exp` and `cos`/`sin` per tap. The declared `blurred` child is not a usable blur here: the host sets its sigma to 0 except in red-mask mode (`shared/cpp/effects.cpp:1766-1767`).
   - **Fix:** Cap the tap count by sigma (12 taps for `sigma <= 2`, 24 for `<= 8`, 64 above), or add a real blur pass at `blurRadius*62.5*min(size)/1080` and read `blurred.eval(coord)` instead of rebuilding the kernel. Precompute the golden-angle unit vectors as constants.
   - **Impact:** High · **Effort:** S

14. **Cut denoise from 25 double-`exp` taps to a preweighted 13-tap kernel**
   - **Evidence:** `shared/assets/effects/denoise.json:36` (`sksl` L18-35), effect `denoise`.
   - **Problem:** The 5×5 loop calls `image.eval` 25 times and evaluates two `exp` functions per tap (spatial and range), plus `dot` for `d2` and `cd2`, while skipping transparent taps with `continue`. `radius` is clamped to 6, so the kernel can cover 25 large steps.
   - **Fix:** Precompute the 25 spatial weights for the fixed integer offsets (they depend only on `s`), keep one range weight but use the rational approximation `1/(1 + cd2*inv2r2)` or `exp2`, and use a 13-tap (center + 4 cardinal + 8 diagonal) kernel for `radius <= 2`. Skip the center tap when `strength < 1`.
   - **Impact:** Medium · **Effort:** S

15. **Make light glow's 5×5 soften pass separable**
   - **Evidence:** `shared/assets/effects/lightglow.json:90` (`sksl` L29-35), effect `lightglow`.
   - **Problem:** When `soften > 0`, the shader performs 25 `image.eval` calls and 25 `exp` evaluations per pixel, computing a symmetric Gaussian weight separately for each of the 25 offsets only to average them.
   - **Fix:** Run two 5-tap passes (horizontal then vertical) or use a 9-tap symmetric kernel with three precomputed weights. Since `soften` is uniform, branch once and skip the entire block when `soften <= 0` (the default).
   - **Impact:** Medium · **Effort:** M

16. **Read one texel in mosaic's default Cell mode instead of averaging 16**
   - **Evidence:** `shared/assets/effects/mosaic.json:53` (`sksl` L12-21), effect `mosaic`.
   - **Problem:** With `average = Cell` (the default), `clear` is false, so the guard `!clear || (...)` is always true and all 16 taps execute; the result is then divided by 16. The 16-tap average is therefore paid even when the user did not ask for averaging, and `count` up to 500 makes each tap a large jump.
   - **Fix:** Branch on `average`: in *Cell* mode return `image.eval(o + (n + 0.5)*dims)` (one tap); in *Corner* mode use a 2×2 or 4-tap pattern. Only use the 16-tap average when a future explicit "Average" option is selected.
   - **Impact:** Medium · **Effort:** S

17. **Merge broken glass's 3×3 nearest pass and 5×5 edge pass into one hash cache**
   - **Evidence:** `shared/assets/effects/brokenglass.json:218` (`sksl` L40-58), effect `brokenglass`.
   - **Problem:** The 3×3 loop computes `hash22(id + 3.17)` for 9 cells to find the nearest piece; the following 5×5 loop recomputes `hash22` for 25 cells, including all 9 already hashed, plus `mod` and vector arithmetic for the edge distance. That is 34 hash evaluations per pixel in *Classic* mode.
   - **Fix:** Fill a local `float2 h[25]` once in a 5×5 loop and reuse it in both passes, or track the nearest and second-nearest distances (`F1`/`F2`) in a single 5×5 pass; derive the edge from `F2-F1` instead of the 25-cell normal test.
   - **Impact:** Medium · **Effort:** M

18. **Compute Voronoi sites once and remove animated trig from the 9+25 cell search**
   - **Evidence:** `shared/assets/effects/voronoicells.json:67` (`sksl` L36-52), effect `voronoicells`.
   - **Problem:** The first loop calls `site()` for 9 cells and the second calls it for 25 cells, re-evaluating the overlapping 9. Each `site()` performs two `hash22` calls plus two `sin`/`cos` pairs, so the shader evaluates 68 hashes and up to 68 trig operations per pixel.
   - **Fix:** Run a single 5×5 loop, store `site()` results in a local array, track `d1` and `d2` for the edge term, and delete the second pass. Replace the sine/cosine animation with hash-based offsets or a few fixed rotation vectors; if animation is required, precompute the phase rotation once per pixel.
   - **Impact:** High · **Effort:** M

19. **Replace inner glow's 8-ray, 136-tap square-corner trace with 4 rays and 2 bisection steps**
   - **Evidence:** `shared/assets/effects/innerglow.json:78` (`sksl` L16-44, call at L49-50), effect `innerglow`.
   - **Problem:** In *Square* corners mode, `squareDistance()` casts 8 rays; each `exitAt()` performs up to 12 linear `image.eval` probes plus 5 binary-refinement probes = 136 evaluations per pixel. Diagonal rays also scale the radius by 1.414 and then multiply the result by 0.707.
   - **Fix:** Use the 4 cardinal rays only and take the minimum of adjacent cardinal distances for diagonals, reduce `exitAt()` to 6 linear probes plus 2 bisection steps (32 taps total), and early-out when the first probe is already outside. Alternatively threshold `blurred.eval(coord).a` for a one-tap distance estimate.
   - **Impact:** High · **Effort:** L

20. **Remove the nested golden-section search from contour lines/gradient `apart()`**
   - **Evidence:** `shared/assets/effects/contourlines.json:95` (`sksl` L71-101) and `shared/assets/effects/contourgradient.json:80` (`sksl` L70-100), effects `contourlines`/`contourgradient`.
   - **Problem:** In *Distance* spread mode, `apart()` probes 5 angles with `hit()`, then runs 2 golden-section seeds plus 8 refinement iterations, each calling `hit()` again. Each `hit()` performs up to 12 linear `image.eval` probes + 5 bisection probes, so a pixel can issue roughly 15 × 17 ≈ 255 texture fetches.
   - **Fix:** Replace the 5-probe + 10-`hit()` search with one gradient step from `blurred` alpha and a single `hit()`; reduce `hit()` to 8 linear + 2 bisection probes and return early when `hi < 0`. This brings the worst case to ~20-30 taps with the same isoline estimate.
   - **Impact:** High · **Effort:** L

21. **Bound contour strips by the visible strip count and cache slope samples**
   - **Evidence:** `shared/assets/effects/contourstrips.json:138` (`sksl` L80-98), effect `contourstrips`.
   - **Problem:** The loop is declared with 48 iterations and calls `heightAt()` (one `image.eval` + luma) on every strip until `base < r.y`; for a lit strip it calls `heightAt(at + ax*2)` and `heightAt(at - ax*2)` again (L90), and mask mode adds another `image.eval(coord)` at L98. With `count` up to 200 and tall `height`, many strips are processed before the return.
   - **Fix:** Derive the first visible strip index from `(r.y + tall)/gap` and iterate only `min(count, 8..16)` candidates; reuse the current and previous strip heights to compute the slope instead of two extra `heightAt` calls; read the mask alpha from the current `pixel` when `at` is the same coordinate.
   - **Impact:** Medium · **Effort:** M

22. **Cache alpha samples between raster extrude's linear march and bisection**
   - **Evidence:** `shared/assets/effects/rasterextrude.json:231` (`sksl` L97-116 and L129-130), effect `rasterextrude`.
   - **Problem:** The shader marches 64 equal steps from `t0` to `tEnd`, calling `alpha()` each time; `alpha()` -> `pic()` -> `look()` -> `image.eval` also applies `fromLayer`, divides by `unitPx`, clamps and converts. After a hit it runs 6 more `alpha()` probes, then 4 more for the normal, for up to 74 evaluations per pixel, with no empty-space rejection.
   - **Fix:** Reject `t0 >= tEnd` earlier (already present) and skip the march when the ray misses the box; cache the two alpha values straddling the hit and reuse them for the normal's X/Y derivatives; reduce to 32 steps with a 2× stride and 4 refinement probes.
   - **Impact:** High · **Effort:** M

23. **Shorten torus's 96-step march and replace its 4-map normal with an analytic or 2-sample normal**
   - **Evidence:** `shared/assets/effects/torus.json:373` (`sksl` L172-179, L211-218, L226-234, L137-140), effect `torus`.
   - **Problem:** The standard path runs 96 `map()` steps, then a 64-step back-face march when alpha < 0.996, then evaluates `map()` four more times in `normal()`. `map()` itself calls `length()` twice per step. Up to 164 SDF evaluations per pixel.
   - **Fix:** Use the analytic torus normal (`normalize(float3(p.xy*(len-radius)/len, p.z))`) instead of four `map()` calls; raise the step factor from 0.9 to 1.2 for the convex torus; cap the primary march at 48 and the back-face march at 24, and skip the back-face pass when `lighting > 0.5` (already partially gated).
   - **Impact:** High · **Effort:** L

24. **Raise box's under-relaxed 0.9 march step and remove the per-iteration `max(t, 0.0001)`**
   - **Evidence:** `shared/assets/effects/box.json:421` (`sksl` L199-206 and L238-245), effect `box`.
   - **Problem:** Both the 128-step (alight) and 96-step marches advance by only `h * 0.9`, wasting ~10% of the available step size, and evaluate `max(t, 0.0001)` plus a divide on every iteration. The standard path can also run a 64-step back-face search (L253-261).
   - **Fix:** Use `t += h * 1.2` (or `1.0` when `h` can be negative near the surface), drop `max(t, 0.0001)` because `t` starts at `max(-b - sqrt(disc), 0)`, and precompute `px` once (already done). Reduce the primary bound to 64 and the back-face bound to 32.
   - **Impact:** High · **Effort:** M

25. **Use 4 edge taps, not 16, for cube's Standard-style edge antialiasing**
   - **Evidence:** `shared/assets/effects/cube.json:430` (`sksl` L53-62), effect `cube`.
   - **Problem:** In *Standard* style with `f >= 1.5`, `pic()` performs a 4×4 grid of `look()` calls per shaded pixel (16 `image.eval` fetches), each reapplying the `fromLayer` matrix, dividing by `unitPx`, clamping to `frame()`, and averaging. Default `edge = 0.7` and `scale = 1` make `f` exceed 1.5, so this is the normal Standard path.
   - **Fix:** Use a 2×2 (4-tap) rotation-aware pattern or one center tap plus an analytic edge-distance fade from screen-space derivatives; precompute the scaled inverse matrix once and reuse it for all taps.
   - **Impact:** Medium · **Effort:** M

26. **Precompute the 3D rotation matrix instead of calling `turn()`'s six trig functions per pixel**
   - **Evidence:** `shared/assets/effects/box.json:421` (`sksl` L189, `turn()` at L33-38) and `shared/assets/effects/torus.json:373` (`sksl` L163, `turn()` at L42-47); the same function exists in the other 13 3D effects.
   - **Problem:** `turn()` evaluates `radians`, `cos`/`sin` for X, Y and Z (six transcendentals) and multiplies two 3×3 matrices on every pixel, even though `rotX`, `rotY`, `rotZ` and `orient` are uniforms constant for the whole frame.
   - **Fix:** Build `orient * turn()` on the host and pass it as a `float3x3` uniform (or pass the three axis matrices as uniforms). The shader then performs one matrix-vector multiply and no trig per pixel.
   - **Impact:** Medium · **Effort:** S

27. **Hoist star prism's polygon constants out of the raymarch `map()`**
   - **Evidence:** `shared/assets/effects/starprism.json:425` (`sksl` L135-145, called from `map()` at L160), effect `starprism`.
   - **Problem:** Every `map()` call (up to 112-128 per pixel) invokes `star()`, which recomputes `an = PI/n`, `cos(an)`, `sin(an)`, the edge vector `e`, and `dot(e,e)`, and uses `atan(p.x, -p.y)`. All polygon parameters are uniforms; only `p` changes per step.
   - **Fix:** Compute `an`, `cos(an)`, `sin(an)`, `e`, and `invDotEE` once per pixel (or on the host as uniforms) and pass them to `map()`. Replace `atan` with a wedge projection using `dot(p, edgeNormal)`/`cross`, or keep one `atan` per pixel and rotate into the wedge before marching.
   - **Impact:** High · **Effort:** M

28. **Reduce starfield's 7-layer, 8-hash-per-layer noise stack**
   - **Evidence:** `shared/assets/effects/starfield.json:49` (`sksl` L40-56), effect `starfield`.
   - **Problem:** The 7-layer loop calls `vnoise` (8 `hash13` + 7 `mix`), one `hash22`, one `hash12`, `pow(zoom, 0.25)`, `pow(b, 6)`, and two `exp` per layer, totaling roughly 70 hash evaluations per pixel. `pow(zoom, 0.25)` is loop-invariant.
   - **Fix:** Hoist `pow(zoom, 0.25)` and the layer-independent constants; use 2D value noise (4 hashes) for the dust veil instead of 3D `vnoise`; replace `pow(b,6)` with three multiplies; reduce to 4 layers when `darkMatter < 0.5` and skip the dust term when `darkMatter <= 0.5`.
   - **Impact:** Medium · **Effort:** M

29. **Sample liquid glass's frost once per pixel and reuse it for all three dispersion channels**
   - **Evidence:** `shared/assets/effects/liquidglass.json:84` (`sksl` L19-36), effect `liquidglass`.
   - **Problem:** `frosted()` is called once for `mid` and twice more inside the `float4(...)` constructor, and each call performs 1 + 8 `backdrop.eval` taps when `frost >= 0.5` (27 backdrop fetches), plus `main` performs 4 `blurred.eval` calls for the gradient.
   - **Fix:** Compute the frosted RGB once, then apply the dispersion as three channel offsets on that single result (or re-sample only the missing channels with 1 tap each). Reduce the frost ring from 8 to 4 taps, and skip the loop entirely when `dispersion == 0` and `frost == 0`.
   - **Impact:** High · **Effort:** M

30. **Replace glitch's four 2D value-noise fields with one 1D row hash and two decorrelated hashes**
   - **Evidence:** `shared/assets/effects/glitch.json:35` (`sksl` L28-32), effect `glitch`.
   - **Problem:** `noise()` is called four times, each evaluating four `hash()` corners (16 hashes). `glitchNoise` is a function of a single row scalar but is computed with 2D value noise, and the R/G/B offsets are three more full 2D noises differing only by +100 in x.
   - **Fix:** Use a 1D hash for the row offset and derive the three channel offsets from one `hash(float2(coord.x*0.1 + t*50, block*10))` plus three decorrelation constants; keep the 2D noise only if the visual blockiness requires it. This removes ~12 hash evaluations per pixel.
   - **Impact:** Medium · **Effort:** S

31. **Trim VHS's smear/bleed taps and compute YIQ once**
   - **Evidence:** `shared/assets/effects/vhs.json:87` (`sksl` L53-65), effect `vhs`.
   - **Problem:** The smear loop adds 4 `image.eval` taps and the bleed loop adds 4 more (8 extra fetches), then `toYiq()` is called twice (6 dot products each) and `plain()` divides by alpha for base, smeared and bleed separately.
   - **Fix:** Reduce smear and bleed to 2 taps each, compute `plain(base)` once and reuse it, and compute the YIQ luma only from `smeared` while taking `I/Q` from `bleed` (the current mix already discards most of the base chroma). Precompute the YIQ matrix rows as constants.
   - **Impact:** Low · **Effort:** S

32. **Hoist CMYK halftone's cell geometry and per-channel rotation constants**
   - **Evidence:** `shared/assets/effects/cmykhalftone.json:80` (`sksl` L18-46, calls at L51-54), effect `cmykhalftone`.
   - **Problem:** `screenDot()` is called four times; each call recomputes `cell`, `radians(angle + turn)`, `cos(a)`, `sin(a)`, the half-size center and `p`, then calls `inks()` (one `image.eval`) and computes `pow`/`sqrt` per channel. The four rotation angles are uniforms.
   - **Fix:** Compute `cell`, the center, and the four `(cos, sin)` pairs once per pixel (or pass them as uniforms), pass the pre-rotated `p`/`m` into a slimmer `screenDot`, and move the `strength` gain out of the per-channel path. The four `inks()` fetches remain, but the trig and geometry are removed.
   - **Impact:** Low · **Effort:** S

33. **Test the cheap hash gate before computing dots' animated cell position**
   - **Evidence:** `shared/assets/effects/dots.json:131` (`sksl` L37-53), effect `dots`.
   - **Problem:** The 3×3 cells × 3 candidates loop computes `hash22(g + seed*9.7 + k*41.3)` and the `chance` expression at L41-42 before the gate at L43 (`hash12(...) >= chance`). Most candidates fail the gate, so the 2-hash `hash22` and the later `cos`/`sin` are wasted.
   - **Fix:** Evaluate the `hash12` gate first (and `continue` on failure), then compute `hash22` and the dot position only for surviving candidates. Hoist `density`, `seed*9.7` and `slack*0.6` out of the loop; this cuts the common path from 27 to roughly 9 hash22 evaluations.
   - **Impact:** Medium · **Effort:** S

34. **Use deep glow's already-bound `wide`/`wider` blurs instead of 48 in-shader taps**
   - **Evidence:** `shared/assets/effects/deepglow.json:225` (`sksl` L27-35 and L73-79), effect `deepglow`.
   - **Problem:** The *Classic* path performs 48 `pick()` calls, each doing `blurred.eval` plus, when `limit > 0.5`, a luma divide and two `smoothstep`s. The shader also declares `wide` and `wider`, which the host computes unconditionally (two extra blur passes), but the Classic path never reads them.
   - **Fix:** Replace the 48-tap radial average with a 3-scale mix of `blurred`, `wide`, and `wider` (already blurred at `blur/3` and `blur`), weighted by `falloff`; if the loop is kept, use 12 taps and hoist the `limit`/`softness` branch out. This also removes the unused host blur cost.
   - **Impact:** High · **Effort:** S

35. **Halve rays' classic tap count and skip transparent taps**
   - **Evidence:** `shared/assets/effects/rays.json:104` (`sksl` L19-25), effect `rays`.
   - **Problem:** The classic path performs 48 `image.eval` taps per pixel but divides the accumulated `sum` by 24, so it is effectively averaging two identical passes' worth of samples. Each tap also does a divide for premultiplied luma and a `max`/`smoothstep` normalization, with no early exit for fully transparent samples.
   - **Fix:** Use 24 taps and keep the `/24` normalization (the 2× brightness is intentional), or use 24 taps with a 2× weight and accumulate `half`. Skip the luma work when `s.a <= 0` and precompute `1/(1-threshold)` and the falloff weight incrementally.
   - **Impact:** Medium · **Effort:** S
