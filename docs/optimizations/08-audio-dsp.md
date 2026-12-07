# Native audio DSP — 35 optimization points

Scope: `shared/cpp/audio_dsp.cpp`, `shared/cpp/audio_dsp.h`, `shared/cpp/audio_fx_jni.cpp`, `shared/kotlin/app/absentmotion/audio/FxRack.kt`.

1. **Replace per-sample `Ramp::next()` branching with block-linear coefficient interpolation** — `shared/cpp/audio_dsp.cpp:66-72`, `:136-138`, `:234-235`, `:273-275`
   - **Problem:** Every processor ticks each control ramp once per sample. `Equalizer::process` alone runs 25 `Ramp::next()` calls per frame (5 filters × 5 coefficients), each with a `remaining` branch and a dependent double add; `Filters` adds 23 more per frame. At 48 kHz that is over 2.3 million branchy ramp calls per second before any filtering math.
   - **Fix:** Update ramps once per block (or per 32-sample sub-block) and compute coefficient values as `start + step * i` inside the frame loop. Keep one shared `remaining`/`step` bank per processor instead of one per coefficient, and skip the update entirely when `remaining == 0`. A branchless `value += step; remaining -= (remaining > 0)` is a smaller fallback change.
   - **Impact:** High · **Effort:** M

2. **Remove per-sample `clean()` NaN/denormal guards from biquad and feedback inner loops** — `shared/cpp/audio_dsp.cpp:19-21`, `:142-147`, `:237`, `:285`, `:338-339`
   - **Problem:** `clean()` performs `std::isfinite` plus `std::abs` on every sample at every filter input and output. The EQ executes 20 such guards per frame (5 filters × 2 channels × input/output), and reverb/delay feedback paths add more. Denormal protection is being paid for with branches in the hottest loops.
   - **Fix:** Sanitize the input block once with a vectorized `isfinite` pass, run the DSP without per-sample guards, and enable flush-to-zero/denormals-are-zero in the audio thread (MXCSR on x86, `FPCR.FZ` on ARM64). Reset state only when the block scan actually finds a non-finite value.
   - **Impact:** High · **Effort:** S

3. **Clamp and finite-check once at the chain boundary instead of after every effect** — `shared/cpp/audio_dsp.cpp:23-25`, `:239`, `:285`, `:338-339`, `:385-386`, `:426-427`, `:464-465`, `:561-562`
   - **Problem:** `output()` calls `std::isfinite`, `std::clamp` to ±1e12, and a double→float conversion for every sample of every effect. A 10-effect chain performs 40 guard/clamp operations per frame, and the ±1e12 bound provides no meaningful protection for audio.
   - **Fix:** Let effects write raw `float` samples. Perform one `isfinite`/`clamp` pass at the end of `Chain::process()` (and once at the JNI boundary), using a branchless float clamp. Per-effect protection is only needed for unstable feedback states, which can be checked once per block.
   - **Impact:** High · **Effort:** S

4. **Use float32 for sample state and arithmetic, reserving double for coefficients and phase** — `shared/cpp/audio_dsp.h:25-26`, `:35-36`, `shared/cpp/audio_dsp.cpp:140-149`, `:331-339`, `:415-427`
   - **Problem:** All sample history, ring buffers, and intermediate math are `double`, while the JNI buffer is `float`. Delay's 2-second stereo ring is 96,002 frames × 16 B ≈ 1.54 MB instead of 768 KB; every effect boundary pays float↔double conversions, and NEON processes half as many lanes.
   - **Fix:** Template the DSP core on sample type or switch sample state and buffers to `float`; keep `double` only for coefficient calculation, LFO phase, and sample-position accumulation. This also removes the `static_cast<float>` in `output()` and makes the SIMD work in item 6 viable.
   - **Impact:** High · **Effort:** L

5. **Bypass EQ bands whose gain is exactly 0 dB** — `shared/cpp/audio_dsp.cpp:216-223`, `:234-240`, `:88-126`
   - **Problem:** The EQ always runs five biquads. A peaking or shelving biquad with 0 dB gain reduces to `H(z) = 1`, yet it still costs five multiply-adds and four state updates per channel per frame. With the default parameters (all gains 0), the entire EQ burns ten biquad passes per frame for an identity operation.
   - **Fix:** In `configure()`, mark a band inactive when `|gainDb| < 1e-4` and its frequency/Q are unchanged; skip inactive bands in `process()`. Freeze the band's history while inactive (or crossfade over one ramp when it re-enters) so the identity transition is click-free.
   - **Impact:** High · **Effort:** M

6. **Process the two stereo channels as SIMD lanes instead of a scalar channel loop** — `shared/cpp/audio_dsp.h:26`, `shared/cpp/audio_dsp.cpp:140-149`, `:236-239`
   - **Problem:** `Biquad::run()` is called inside a per-channel loop, reloading the same five coefficients for L and R. History is stored as `std::array<std::array<double,4>,2>` and indexed by a runtime channel, so the compiler cannot vectorize across channels; the loop remains scalar double math.
   - **Fix:** Store history structure-of-arrays (`h0[2]`, `h1[2]`, `h2[2]`, `h3[2]`) and process both channels with a 2-lane vector (`float64x2_t`, or `float32x4_t` with two biquads after item 4). Hoist coefficient values into locals before the frame loop and use transposed direct form II to shorten the dependency chain.
   - **Impact:** Medium · **Effort:** M

7. **Stop computing both 12 dB filter stages when slope is 12 or a filter is disabled** — `shared/cpp/audio_dsp.cpp:250-262`, `:273-287`
   - **Problem:** `Filters::process()` unconditionally runs `high_[0]`, `high_[1]`, `low_[0]`, and `low_[1]` and ticks all four biquads. With slope 12, `secondMix_` is 0 but the second stage is still computed; with `lowPass == false` or `highPass == false`, the corresponding pair is still fully processed. A low-pass-only preset wastes two to four biquad passes per sample.
   - **Fix:** After `configure()`, branch once per block on the settled ramp targets: skip the low pair when `lowMix == 0`, skip the high pair when `highMix == 0`, and skip `low_[1]`/`high_[1]` when `second == 0`. Run the full path while a ramp is active, then switch to the reduced path when `remaining == 0`.
   - **Impact:** High · **Effort:** M

8. **Block-process reverb combs and allpasses instead of one sample at a time** — `shared/cpp/audio_dsp.cpp:186-205`, `:322-341`
   - **Problem:** The reverb runs 8 combs and 4 allpasses per channel inside the frame loop. Each `Comb::run()`/`Allpass::run()` executes a wrap branch and jumps between 24 different delay lines, producing 24 poorly predicted branches per frame and preventing vectorization of the wet sum.
   - **Fix:** Invert the loops: write the input block to a scratch buffer, then for each comb run a contiguous loop over the whole block with a local write index and a single wrap check per block; repeat for allpasses, then mix L/R. This turns 24 branchy per-sample operations into 24 tight loops and enables SIMD on the wet accumulation.
   - **Impact:** High · **Effort:** L

9. **Round reverb delay-line lengths to powers of two and use masks for wrap** — `shared/cpp/audio_dsp.cpp:293-300`, `:190`, `:203`
   - **Problem:** Comb lengths (1116, 1188, …, 1617) and allpass lengths (556, 441, 341, 225) are arbitrary, so every `run()` uses `if (++position == data.size()) position = 0`, a branch that mispredicts once per line period and blocks mask-based addressing.
   - **Fix:** Allocate each line at the next power of two, keep a `mask`, and use `position = (position + 1) & mask`. Preserve the intended tunings by adjusting the read offset or by rounding all lengths consistently; the small length change is inaudible in a Freeverb-style network.
   - **Impact:** Medium · **Effort:** S

10. **Store the reverb pre-delay as a mono float ring rather than stereo doubles** — `shared/cpp/audio_dsp.h:35-43`, `shared/cpp/audio_dsp.cpp:301`, `:328-330`
   - **Problem:** `preDelay_` is a `StereoBuffer` of `std::array<double,2>`. The reverb writes the mono sum `(left + right) * 0.015` to channel 0 and `0.0` to channel 1, then only ever reads channel 0. At 0.2 s/48 kHz this streams 154 KB to carry a single mono signal and calls `clean()` twice per write.
   - **Fix:** Replace it with a dedicated `std::vector<float>` mono ring (77 KB at 0.2 s), one `write()` and one interpolated `read()`. This also removes the dead right-channel store and its guard.
   - **Impact:** Medium · **Effort:** S

11. **Skip the reverb network entirely when wet is 0 and dry is 1** — `shared/cpp/audio_dsp.cpp:306-313`, `:322-340`
   - **Problem:** The reverb still runs the pre-delay and all 24 delay lines when `wet = 0, dry = 1`, where the output equals the input. The chain's per-slot mix handles effect bypass, but not the reverb's own dry/wet controls, so a "reverb off" preset pays the full cost.
   - **Fix:** After `configure()`, if the settled wet target is 0 and the dry target is 1, copy input to output without touching comb/allpass state. On the first non-zero wet block, reset or fade in the network to avoid replaying a stale tail. Check `remaining == 0` so the bypass only engages after the ramp completes.
   - **Impact:** High · **Effort:** S

12. **Replace per-frame wet-array zeroing and width math with hoisted block constants** — `shared/cpp/audio_dsp.cpp:331-339`
   - **Problem:** Each frame constructs `std::array<double,2> wet{}` (zero-initialized), recomputes `same` and `cross` from `controls_[2]` and `controls_[4]`, and reads `controls_[3].value` twice. These values are constant whenever no ramp is active, yet they are recomputed 48,000 times per second.
   - **Fix:** Compute `same`, `cross`, and the dry gain once before the frame loop (or once per sub-block while ramping), use two scalar doubles instead of an array, and bind `controls_[3].value` to a local. Explicit locals also prevent the compiler from reloading through aliasing pointers across the `output()` calls.
   - **Impact:** Medium · **Effort:** S

13. **Allocate reverb delay lines from one contiguous arena instead of 24 vectors** — `shared/cpp/audio_dsp.cpp:290-304`
   - **Problem:** `prepare()` calls `assign()` 24 times (16 comb vectors and 8 allpass vectors), producing 24 separate heap allocations with independent lifetimes and poor TLB/cache locality. Re-preparing at a new sample rate frees and reallocates all of them.
   - **Fix:** Allocate one `std::vector<double>` sized to the sum of all line lengths plus padding, carve it into fixed offsets, and give each `Comb`/`Allpass` a pointer + length + mask. This also makes it trivial to align each line to a cache line.
   - **Impact:** Low · **Effort:** M

14. **Read both delay channels from one interpolated index** — `shared/cpp/audio_dsp.cpp:376-377`, `:165-174`
   - **Problem:** `Delay::process()` calls `buffer_.read(delay, 0)` and `buffer_.read(delay, 1)` separately. Each call recomputes `position - delay`, both wrap conditions, the integer cast, the next-index ternary, the fraction, and then performs two loads. Roughly 15 scalar operations per frame are duplicated.
   - **Fix:** Add `StereoBuffer::readStereo(double delay, double& left, double& right)` that computes the index and fraction once and loads both channels. Use the same helper in `Limiter::process()` at `:738-739`, which also reads L/R separately.
   - **Impact:** Medium · **Effort:** S

15. **Replace branchy `StereoBuffer::read()` wrapping with a masked, normalized position** — `shared/cpp/audio_dsp.cpp:165-174`, `:346`
   - **Problem:** `read()` performs two conditional wraps (`index < 0`, `index >= size`) and a conditional next index (`first + 1 == size ? 0 : first + 1`). Delay's buffer is `2 s + 2` frames, not a power of two, so masks cannot be used. For all current callers the upper wrap is also unreachable because delay is at least one sample.
   - **Fix:** Allocate ring buffers at the next power of two, keep `position` normalized, and compute `index = (position - delaySamples) & mask`; use `first = floor(index)` and `second = (first + 1) & mask`. Drop the upper-bound branch after proving `delay <= size`.
   - **Impact:** Medium · **Effort:** S

16. **Specialize the delay feedback path for ping-pong disabled** — `shared/cpp/audio_dsp.cpp:380-383`
   - **Problem:** Every frame evaluates the ping-pong feedback formula even when `ping == 0`: `left + ping * ((left + right) * 0.5 - left) + feedback * (feedbackL + ping * (feedbackR - feedbackL))`, plus the mirrored right expression. That is six extra multiplies and four adds per frame, and it obscures the simple independent L/R path.
   - **Fix:** Branch once per block on the settled `controls_[3]` target. Use a normal path that writes `left + feedback * feedbackL` and `right + feedback * feedbackR`, and a separate ping-pong path that only then pays the cross-feed arithmetic.
   - **Impact:** Medium · **Effort:** S

17. **Load delay controls once per block and avoid repeated `.value` reads** — `shared/cpp/audio_dsp.cpp:373-381`
   - **Problem:** The frame loop calls six `Ramp::next()` methods, then reads `controls_[0].value` twice, `controls_[4].value` twice, and `controls_[5].value` twice. The compiler cannot keep these in registers across `StereoBuffer::read()` calls because the buffer methods may alias the control array.
   - **Fix:** Load each settled control into a local before the loop; while ramping, compute `c = start + i * step` once per frame and reuse it. Read `controls_[0]`, `[1]`, `[2]`, `[3]`, `[4]`, and `[5]` exactly once per frame.
   - **Impact:** Low · **Effort:** S

18. **Replace the compressor's per-sample `log10()` with a linear-domain threshold and knee test** — `shared/cpp/audio_dsp.cpp:419-420`
   - **Problem:** The compressor computes `20 * log10(max(envelope_, 1e-20))` every frame, even when the signal is far below threshold. That is a libm call (or a multi-instruction sequence) 48,000 times per second, followed by a subtraction and two comparisons.
   - **Fix:** Precompute `thresholdLinear = 10^(thresholdDb / 20)`, `kneeLow = thresholdLinear * 10^(-kneeDb / 40)`, and `kneeHigh = thresholdLinear * 10^(kneeDb / 40)` per block. Compare `envelope_` against those values first; only compute a dB value (or a fast `log2` approximation) inside the knee and above-threshold regions.
   - **Impact:** High · **Effort:** M

19. **Replace the compressor's per-sample `pow()` gain conversion with `exp2` approximation or a table** — `shared/cpp/audio_dsp.cpp:425`, `:27-29`
   - **Problem:** `dbGain(reduction + controls_[5].value)` calls `std::pow(10, x * 0.05)` every frame to convert the computed reduction to linear gain. `pow` costs dozens of cycles and the exponent changes smoothly, so this dominates compressor CPU.
   - **Fix:** Precompute the makeup gain separately as a linear constant per block, and compute only the reduction gain with `exp2(reduction * 0.166096)` using a polynomial or a 256-entry table with linear interpolation. Alternatively update the gain only when `reduction` changes by more than 0.01 dB.
   - **Impact:** High · **Effort:** M

20. **Precompute the soft-knee denominator and ratio slope once per block** — `shared/cpp/audio_dsp.cpp:420-424`
   - **Problem:** The soft-knee branch evaluates `(over + knee * 0.5)^2 / (2.0 * knee)` per sample, and `slope = 1.0 / controls_[1].value - 1.0` at line 421 is also recomputed per sample. Both `knee` and `ratio` are constant while their ramps are settled.
   - **Fix:** Hoist `slope` and `invTwoKnee = 1.0 / (2.0 * knee)` into locals per block. Express the knee as `t = clamp((over + knee * 0.5) * invKnee, 0, 1)` with a branchless quadratic, or use a small precomputed gain curve indexed by `over`.
   - **Impact:** Low · **Effort:** S

21. **Precompute the gate hold length in samples instead of calling `ceil()` per frame** — `shared/cpp/audio_dsp.cpp:458`
   - **Problem:** Whenever the gate is above threshold it executes `static_cast<int>(std::ceil(controls_[2].value))`. `controls_[2]` holds the hold time in samples and changes only when the parameter or its 15 ms ramp changes, so `ceil` runs per sample while the gate is open.
   - **Fix:** Convert hold milliseconds to an integer sample count in `configure()` when the target changes, store it in `int holdSamples_`, and use that directly. During a ramp, refresh it at most once per block.
   - **Impact:** Medium · **Effort:** S

22. **Move the pitch-shifter correlation search out of the audio callback** — `shared/cpp/audio_dsp.cpp:507-536`, `:553`
   - **Problem:** When a grain head wraps, `restart()` runs a normalized cross-correlation over ±288 samples in stride 4, then a ±3 refine, with a 384-sample window. That is roughly 28,000 correlation iterations (about 55,000 multiply-adds) plus 150 `sqrt` calls in a single sample, every ~1,680 samples (35 ms), producing periodic CPU spikes that can cause dropouts.
   - **Fix:** Accumulate correlation bins incrementally during the preceding grain, compute the search on a worker thread and apply the result at the next wrap, or use a coarse FFT-based correlation. Also reuse partial power sums between adjacent shifts instead of recomputing `power` for every score.
   - **Impact:** High · **Effort:** L

23. **Read both pitch-shifter channels from one interpolation calculation** — `shared/cpp/audio_dsp.cpp:556-557`, `:499-504`
   - **Problem:** For each of the two heads, `read(head.position, 0)` and `read(head.position, 1)` each compute `floor(position)`, the fraction, four masked indices, and a full Hermite polynomial. The index math and polynomial weights are identical for both channels.
   - **Fix:** Add `readStereo(position, &left, &right)` that computes `base`, `t`, the four masked indices, and the Hermite weights once, then loads both channel values for each tap. This roughly halves the read cost per head.
   - **Impact:** Medium · **Effort:** S

24. **Represent pitch-shifter head positions as 32.32 fixed point instead of double plus `floor()`** — `shared/cpp/audio_dsp.cpp:499-505`, `:552-560`
   - **Problem:** `head.position` is a `double`; every read calls `std::floor`, converts to `std::int64_t`, and masks the index. Two heads × two channels means four `floor`/int64 conversions per frame, plus repeated `std::clamp` on the double position.
   - **Fix:** Keep each head position as a 64-bit fixed-point value (`uint64_t`, 32 fractional bits). The integer part is `position >> 32` and the fraction is `(position & 0xFFFFFFFF) * 2^-32`; mask the integer part directly. Advance by a fixed-point ratio to avoid double accumulation drift.
   - **Impact:** Medium · **Effort:** M

25. **Replace per-sample `sin()`/`cos()` in Vibrato and RingModulator with a shared recursive oscillator or wavetable** — `shared/cpp/audio_dsp.cpp:593`, `:658`
   - **Problem:** Vibrato evaluates `std::cos(phase_)` per frame for the delay modulation, and RingModulator evaluates `std::sin(phase_)` per frame for the carrier. Both are libm calls at 48 kHz for slowly varying signals (0.5–12 Hz LFO; carrier up to 5 kHz), and both already maintain a phase accumulator.
   - **Fix:** Implement one shared oscillator helper: either a coupled-form/magic-circle recursion (`cos`/`sin` updated by a rotation) or a 1,024-entry sine table with linear interpolation. Advance the phase once per sample or per 32-sample block and interpolate the control value; renormalize the recursive form every 1,024 samples to bound drift.
   - **Impact:** Medium · **Effort:** S

26. **Derive AutoPan gains from one `sin`/`cos` pair and an equal-power formula** — `shared/cpp/audio_dsp.cpp:622-635`
   - **Problem:** AutoPan evaluates `std::sin(phase_)`, then `std::cos(angle)` and `std::sin(angle)` where `angle = (pan + 1) * pi * 0.25`. That is three transcendentals per sample (144,000 per second), plus two multiplications by `sqrt(2)`.
   - **Fix:** Compute `s = sin(phase_)` and `c = cos(phase_)` once (or use the oscillator helper from item 25), set `pan = depth * s`, and derive equal-power gains as `gL = sqrt((1 - pan) * 0.5)` and `gR = sqrt((1 + pan) * 0.5)`. Replace the two `sqrt` calls with a 1,025-entry quarter-wave table if needed.
   - **Impact:** High · **Effort:** M

27. **Gate limiter intersample peak detection on proximity to the ceiling** — `shared/cpp/audio_dsp.cpp:704-713`
   - **Problem:** For every sample and both channels the limiter evaluates a cubic Hermite at three fractional phases — six polynomial evaluations per frame — just to find intersample peaks. When the signal is far below the ceiling, none of those interpolated values can affect the gain.
   - **Fix:** First test the linear peak against a cheap guard, e.g. `peak * 1.05 < ceiling`; skip the interpolation entirely in that case. Only run the three-phase search when the linear peak is within a few dB of the ceiling, or replace it with 2× oversampling using a short polyphase FIR over the lookahead window.
   - **Impact:** Medium · **Effort:** M

28. **Use a power-of-two gain ring and a running sum in the limiter instead of modulo indexing** — `shared/cpp/audio_dsp.cpp:724-734`
   - **Problem:** `gains_` is a `std::vector<double>` of arbitrary size (`ceil(sr * 0.005) + 3`). The exact recompute path uses `(gainPosition_ + size - i) % size` for every element in the window (about 240 modulo operations) every `width` samples. `%` on `size_t` compiles to a division and prevents vectorization.
   - **Fix:** Allocate `gains_` at the next power of two and use `& (size - 1)`. Maintain the running sum incrementally with masked indices (`old = gains_[(position - width) & mask]`), and use a monotonic deque if a true sliding minimum is required instead of a box average. This removes the periodic exact-recompute loop.
   - **Impact:** Medium · **Effort:** M

29. **Skip the dry-buffer copy and wet/dry lerp when chain mix is 1.0** — `shared/cpp/audio_dsp.cpp:778-798`
   - **Problem:** For every slot and sub-block, `Chain::process()` copies `2 * block` floats into `dry_`, then loops over every frame and channel to compute `dry + amount * (wet - dry)` and `output()`. For the common `mix = 1, bypass = false` case this copy and lerp are pure overhead and evict audio data from cache.
   - **Fix:** Once `slot.amount` settles at 1.0, call `processEffect()` directly on `data` with no dry copy or mix loop. Only copy to `dry_` when `amount < 1.0` or a ramp is active. Add the symmetric fast path for bypass: when the settled amount is 0, skip the effect call entirely.
   - **Impact:** High · **Effort:** M

30. **Replace chain slot function pointers with a variant or compile-time dispatch** — `shared/cpp/audio_dsp.h:315-326`, `:336-338`, `shared/cpp/audio_dsp.cpp:787`
   - **Problem:** Each slot stores `void* effect`, `prepareEffect`, `resetEffect`, and `processEffect` function pointers, and calls `slot.processEffect(slot.effect, current, block)` indirectly. The indirect call blocks inlining of the effect loop into the chain, prevents type-based constant propagation, and costs an indirect branch per effect per sub-block.
   - **Fix:** Store a `std::variant<Equalizer, Filters, Reverb, …>` plus a tag, and dispatch with `std::visit`/`switch` in `Chain::process()`; or make `Chain` a template over an effect list and use `if constexpr`. This lets the compiler inline and vectorize the per-effect loops.
   - **Impact:** Medium · **Effort:** L

31. **Avoid `GetPrimitiveArrayCritical`/`Release` on every audio callback** — `shared/cpp/audio_fx_jni.cpp:183-194`, `:189-192`
   - **Problem:** Every `nativeProcess()` call takes a JNI critical section for the float array, processes, and releases it. With 1,024-frame blocks this happens about 47 times per second per clip; critical sections pin the array, can block GC, and add JNI transition overhead. `GetArrayLength()` is also called per callback.
   - **Fix:** Allocate a direct `ByteBuffer`/`FloatBuffer` once in Kotlin and pass its address via `GetDirectBufferAddress()`, caching the capacity and pointer in the native `Rack`. If arrays must be used, hold one critical section across a batch of blocks rather than reacquiring per block.
   - **Impact:** Medium · **Effort:** M

32. **Avoid re-validating and rewriting every unit's parameters on each `nativeSet`** — `shared/cpp/audio_fx_jni.cpp:163-181`, `:170-177`
   - **Problem:** `nativeSet` validates the array length, enters a critical section, then for every unit re-runs `paramCount(unit.kind)` (a switch) and `apply()` (another switch), writing all parameters even when only one value changed. `FxRack` calls it whenever `spec.values` identity changes (`FxRack.kt:130`), which can be per block for animated parameters.
   - **Fix:** Cache `paramCount` in `Unit`, add a per-unit dirty flag or a cheap hash of that unit's slice, and apply only changed units. Split `apply()` by kind so only the affected effect's parameters are written; reuse the critical-section pointer for the whole set without recomputing the layout.
   - **Impact:** Medium · **Effort:** S

33. **Remove the redundant `chain.reset()` from the first `nativeSet`** — `shared/cpp/audio_fx_jni.cpp:179`, `:144-161`, `shared/cpp/audio_dsp.cpp:760-776`
   - **Problem:** `nativeCreate` calls `chain.prepare()`, which already calls `reset()` at `audio_dsp.cpp:767`. The `fresh` flag then makes the first `nativeSet` call `chain.reset()` again, clearing the full delay ring (1.5 MB), all reverb lines, and the pitch-shifter ring. If the first set happens while audio is running, this is an unnecessary dropout.
   - **Fix:** Drop the `fresh` flag and the reset in `nativeSet`; perform all state clearing during `nativeCreate` before the handle is published. If a reset is needed after parameter changes, do it only for effects whose parameters require it and schedule it at a block boundary.
   - **Impact:** Medium · **Effort:** S

34. **Move FxRack's tail fade, peak scan, and accumulation out of the Kotlin per-frame loop** — `shared/kotlin/app/absentmotion/audio/FxRack.kt:100-105`, `:136-149`
   - **Problem:** `target()` zero-fills `scratch` for `2 * frames` samples on every call; `finish()` then runs a Kotlin loop over every frame computing the fade, two multiplies, `abs`, and `maxOf`, followed by another loop that adds `scratch[i]` into `out[i]`. At 48 kHz this is 48,000 Kotlin iterations per second per clip with bounds checks, on the audio thread, on top of the native DSP.
   - **Fix:** Extend `nativeProcess()` with zero/fade/accumulate flags and perform all three operations in C++ (SIMD-friendly, no per-element Kotlin bounds checks). As an interim step, precompute a fade table, skip the entire loop when `slot.tail <= 0`, and use `System.arraycopy` for the zero fill.
   - **Impact:** Medium · **Effort:** M

35. **Replace FxRack's `HashMap<Long, Slot>` with an index-addressed slot table** — `shared/kotlin/app/absentmotion/audio/FxRack.kt:93`, `:109`, `:118`, `:152-158`
   - **Problem:** Every `finish()` does `slots[clip.id]`, boxing the `Long` key and hashing it per block; `sweep()` allocates a `HashMap` iterator and walks buckets. With many clips this adds allocation and cache misses on the audio thread.
   - **Fix:** Key slots by a stable small integer clip index and store them in a preallocated array (or Android `LongSparseArray`) with a generation stamp for `sweep()`. Reuse the iterator-free scan over the array and avoid per-block boxing entirely.
   - **Impact:** Low · **Effort:** S
