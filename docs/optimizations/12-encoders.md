1. **Replace the compressor's per-sample `log10`/`pow` with precomputed gain math**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:419`, `shared/cpp/audio_dsp.cpp:425`, `shared/cpp/audio_dsp.cpp:27-29`
   - **Problem:** `Compressor::process` computes `20.0 * std::log10(std::max(envelope_, 1.0e-20))` for every frame and then calls `dbGain(reduction + makeup)`, which is `std::pow(10.0, db * 0.05)`. That is two libm transcendental calls per frame per compressor, and the result is only used to scale two samples.
   - **Fix:** Convert static threshold, knee, ratio and makeup to linear values in `configure`, compute the gain reduction directly in the linear domain, and replace `dbGain` with `std::exp2(reduction * 0.1660964)` or a 512-entry interpolated gain table; skip the reduction math entirely while `envelope_` is below the linear threshold.
   - **Impact:** high
   - **Effort:** M

2. **Stop ticking every biquad coefficient ramp on every sample**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:136-138`, `shared/cpp/audio_dsp.cpp:234-235`, `shared/cpp/audio_dsp.cpp:273-274`
   - **Problem:** `Equalizer::process` calls `tick()` on five biquads and `Filters::process` calls it on four, so each frame advances 25 or 20 `Ramp` objects even after every coefficient has settled. `Biquad::run` then reads `coefficients[i].value` per sample. The branch, write and reload are pure overhead for static settings.
   - **Fix:** Add an `int active` counter to `Biquad`, set it to the ramp length when `set()` changes coefficients, and make `tick()` return immediately when `active == 0`; decrement `active` only while ramping. Alternatively interpolate coefficients over 32-sample sub-blocks and keep the last values in local variables for the inner loop.
   - **Impact:** high
   - **Effort:** M

3. **Skip the dry-buffer copy and mix loop for unity-mix effects**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:786`, `shared/cpp/audio_dsp.cpp:788-793`
   - **Problem:** `Chain::process` unconditionally copies `2 * block` floats into `dry_` and then runs a scalar per-sample/per-channel mix, even when `slot.mix == 1` and `slot.bypass == false`. A 16-effect chain copies the entire block 16 times for no signal change.
   - **Fix:** In `Chain::process`, detect `!slot.bypass && slot.amount` being settled at 1.0 and call `slot.processEffect(slot.effect, current, block)` directly, bypassing `dry_` and the mix loop. Track a per-slot `needsMix` flag in `nativeSet`/`Chain::reset` so the decision is O(1) per block.
   - **Impact:** high
   - **Effort:** S

4. **Apply a constant chain mix as a block gain rather than a per-sample ramp**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:782`, `shared/cpp/audio_dsp.cpp:789`, `shared/cpp/audio_dsp.cpp:792`
   - **Problem:** `slot.amount.set(...)` runs every block and `slot.amount.next()` runs every frame even when the mix value never changes. The inner loop then performs `dry + amount * (current - dry)` one float at a time, which blocks auto-vectorization.
   - **Fix:** When `slot.amount.remaining == 0`, read `amount` once for the block and apply `out[i] = dry[i] + a * (out[i] - dry[i])` over the contiguous `2 * block` span with a vectorizable loop; only call `next()` in the ramping case.
   - **Impact:** medium
   - **Effort:** M

5. **Store the reverb pre-delay as a mono ring, not a stereo double ring**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:301`, `shared/cpp/audio_dsp.cpp:328-329`, `shared/cpp/audio_dsp.h:35-43`
   - **Problem:** `preDelay_` is a `StereoBuffer` (`std::vector<std::array<double, 2>>`), but the reverb writes only `(left + right) * 0.015` into channel 0 and reads only channel 0. The second double of every frame is dead storage, doubling the ring's memory and cache footprint and doubling `clean` work in `write`.
   - **Fix:** Replace `preDelay_` with a mono `std::vector<float>` ring (or a new `MonoBuffer` with `write/read/advance`), keeping the fractional delay logic; store one float per frame and use `float` for the pre-delay tap.
   - **Impact:** medium
   - **Effort:** S

6. **Move reverb wet/dry/width and pre-delay control math to control rate**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:326`, `shared/cpp/audio_dsp.cpp:336-339`
   - **Problem:** Six `Ramp` objects are advanced per sample, and `same`/`cross` are recomputed from `wet`, `width` and `dry` for every frame even though those parameters change only when the user moves a slider.
   - **Fix:** Advance `controls_` once per 32 or 64 samples, compute `same`/`cross` only when `wet` or `width` changes, and keep per-sample interpolation only while a control is actually ramping. The pre-delay read can use the block-start value when the pre-delay ramp is settled.
   - **Impact:** medium
   - **Effort:** M

7. **Convert the reverb comb/allpass rings to float with power-of-two masking**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:186-192`, `shared/cpp/audio_dsp.cpp:199-205`, `shared/cpp/audio_dsp.h:45-58`
   - **Problem:** Each `Comb` and `Allpass` stores `std::vector<double>`, calls `clean()` on every feedback write, indexes through a vector, and wraps with `if (++position == data.size())`. Two channels times eight combs and four allpasses means 24 such state machines per frame in double precision.
   - **Fix:** Use `std::vector<float>` rings sized to the next power of two, replace the wrap branch with `position = (position + 1) & mask_`, and remove `clean()` from the inner taps after enabling FTZ/DAZ. Process the two channel arrays in one loop so the input and damping values are loaded once.
   - **Impact:** medium
   - **Effort:** M

8. **Read both delay channels from one computed fractional index**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:376-377`, `shared/cpp/audio_dsp.cpp:165-174`
   - **Problem:** `Delay::process` calls `buffer_.read(..., 0)` and `buffer_.read(..., 1)`; each call recomputes `index = position - delay`, performs two wrap comparisons, computes `first/second/fraction`, and loads the stereo pair separately.
   - **Fix:** Add `StereoBuffer::readStereo(double delay, double& left, double& right)` that computes `index`, `first`, `second` and `fraction` once, then performs both interpolations. `Delay` becomes one call per frame instead of two.
   - **Impact:** medium
   - **Effort:** S

9. **Hoist the limiter ceiling conversion and replace per-sample modulo in the gain window**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:741`, `shared/cpp/audio_dsp.cpp:731`, `shared/cpp/audio_dsp.cpp:733`
   - **Problem:** `std::nextafter(static_cast<float>(ceiling), 0.0f)` is evaluated for every frame, and the sliding gain sum uses `% size` twice per frame. `size` is a runtime value, so each modulo is a full 64-bit division.
   - **Fix:** Compute `safeCeiling` once per block before the frame loop. Size `gains_` to a power of two and replace `% size` with `& (size - 1)`; maintain the write index and a separate read index, wrapping each with a conditional subtract.
   - **Impact:** medium
   - **Effort:** S

10. **Only run the limiter's cubic inter-sample search when limiting is possible**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:705-712`
   - **Problem:** For every frame the limiter evaluates three cubic phases for each of two channels, six cubic evaluations (roughly 100 scalar operations), even when the integer sample peak is far below the ceiling. The interpolation result only affects `peak`, which usually cannot change `desired = 1.0`.
   - **Fix:** Compute the integer peak first; if `peak * 1.05 < ceiling`, skip the phase loop entirely. When interpolation is needed, evaluate only the midpoint cubic (phase 2) and use linear interpolation for phases 1 and 3, or use a small true-peak filter only on blocks that approach the ceiling.
   - **Impact:** medium
   - **Effort:** M

11. **Read both pitch-shifter channels with one position calculation**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:556-557`, `shared/cpp/audio_dsp.cpp:499-505`
   - **Problem:** Each head calls `read(head.position, 0)` and `read(head.position, 1)`. Each call floors the position, computes the Catmull-Rom coefficients, and loads four taps, so the same `base` and `t` are computed twice per head and eight taps are loaded from two separate arrays.
   - **Fix:** Add `readStereo(double position, double& left, double& right)` that computes `base`, `t` and the four weights once and loads `ring_[index][0]` and `ring_[index][1]` together. Keep a linear-interpolation variant for `speed > 0`.
   - **Impact:** medium
   - **Effort:** S

12. **Replace AutoPan's three trig calls per sample with a quadrature oscillator**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:627`, `shared/cpp/audio_dsp.cpp:631-632`
   - **Problem:** `AutoPan::process` computes `std::sin(phase_)` for the pan position, then `std::cos(angle)` and `std::sin(angle)` for the equal-power gains, every frame. When `depth == 0` the pan position is constant but the trig still runs.
   - **Fix:** Maintain `sinPhase` and `cosPhase` with the standard recurrence (`s += step*c; c -= step*s`) and derive the pan gains from them, or use a 1024-entry sin/cos table. Add an early path for `depth == 0` that writes the input through unscaled.
   - **Impact:** medium
   - **Effort:** S

13. **Use a wavetable or quadrature oscillator for the ring modulator**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:658-663`
   - **Problem:** `RingModulator::process` calls `std::sin(phase_)` for every frame, then advances `step_.next()` and wraps at `2*pi`. The carrier frequency is constant except while ramping, so the sine is recomputed from scratch each sample.
   - **Fix:** In `prepare`, fill a 2048-entry float sine table for one period; in `process`, keep a normalized phase accumulator and linearly interpolate two table entries, or use a quadrature recurrence and skip the table. Both replace the libm call with a few multiplies.
   - **Impact:** medium
   - **Effort:** S

14. **Enable FTZ/DAZ per audio thread and stop sanitizing every intermediate sample**
   - **Evidence:** `shared/cpp/audio_dsp.cpp:20`, `shared/cpp/audio_dsp.cpp:142-147`, `shared/cpp/audio_dsp.cpp:188-202`, `shared/cpp/audio_dsp.cpp:237-239`
   - **Problem:** `clean()` calls `std::isfinite` and `std::abs` for every input sample, every biquad output, every comb/allpass feedback write and every stage output. In a multi-effect chain this repeats the same denormal/NaN check dozens of times per sample.
   - **Fix:** Set flush-to-zero and denormals-are-zero once when `Chain::prepare` runs on an audio thread (`_MM_SET_FLUSH_ZERO_MODE` and `_MM_SET_DENORMALS_ZERO_MODE` on x86; FPCR FZ on ARM), then sanitize only block boundaries and parameter changes. Remove `clean()` from `Biquad::run`, `Comb::run` and `Allpass::run` inner loops.
   - **Impact:** medium
   - **Effort:** M

15. **Pass export frames through a direct ByteBuffer instead of copying the Java array**
   - **Evidence:** `pc/native/media_ffamp.cpp:486-487`
   - **Problem:** `exportFrame` resizes `x.pixels` and calls `GetByteArrayRegion` for `width * height * 4` bytes on every frame. At 4K30 that is roughly 1 GB/s of JNI copying before the encoder sees a pixel.
   - **Fix:** Add `exportFrameDirect(long handle, ByteBuffer pixels)` and use `GetDirectBufferAddress` plus `GetDirectBufferCapacity`, passing the address straight to `x.frame()`; keep the array overload as a fallback. The Java caller should allocate one reusable direct buffer per export.
   - **Impact:** high
   - **Effort:** M

16. **Feed audio in 1024/960-frame blocks instead of once per video frame**
   - **Evidence:** `pc/native/media_ffamp.cpp:196-201`, `pc/native/media_ffamp.cpp:176-191`
   - **Problem:** `Export::frame` calls `feed(frames * rate / fps)`, so at 48 kHz and 30 fps the audio encoder receives 1600-frame blocks. `MfAac::encode` then sends an irregular sample and pulls after every call; Opus accumulates and drains with the same cadence. `fread` and `writer->write` also run at video rate.
   - **Fix:** Decouple audio cadence: accumulate PCM into a ring and call `AacEncoder::encode` with exactly 1024-frame blocks (960 for Opus), or run audio feeding on its own thread with a bounded queue. This also lets the encoder's output packet PTS advance in fixed steps.
   - **Impact:** high
   - **Effort:** M

17. **Reuse fixed PCM/mono buffers and vectorize the mono downmix**
   - **Evidence:** `pc/native/media_ffamp.cpp:178`, `pc/native/media_ffamp.cpp:183-184`
   - **Problem:** `pcm.resize(want * 2)` and `mono.resize(got)` run on every feed call, and the mono path averages `(pcm[2*i] + pcm[2*i+1]) / 2` one sample at a time. The allocation/resize logic is repeated even though the maximum block is known.
   - **Fix:** Allocate `pcm` and `mono` once in `exportOpened` for `rate * channels` frames and pass `std::span` slices to `fread`/`encode`; downmix eight stereo pairs at a time with `_mm256_add_epi16` + `_mm256_srai_epi16`, then store.
   - **Impact:** medium
   - **Effort:** S

18. **Avoid `GetByteArrayElements` and per-frame `memcpy` in `soundWrite`**
   - **Evidence:** `pc/native/media_ffamp.cpp:518-540`
   - **Problem:** `soundWrite` may copy the Java array through `GetByteArrayElements`, then for every frame performs a 4- or 8-byte `memcpy`, an `int16_t` to float division, and an optional scalar downmix. `ReleaseByteArrayElements(..., JNI_ABORT)` is also called per chunk.
   - **Fix:** Accept a direct `ByteBuffer` and read `float*`/`int16_t*` directly, or use `GetFloatArrayRegion`/`GetShortArrayRegion` into member buffers. Convert int16 to float with `_mm256_cvtepi16_epi32` + `_mm256_cvtepi32_ps`, and downmix with the same vector path as point 17.
   - **Impact:** medium
   - **Effort:** S

19. **Reuse the int16 scratch vector and vectorize `pcmRead` conversion**
   - **Evidence:** `pc/native/media_ffamp.cpp:319-321`, `pc/native/media_ffamp.cpp:323`
   - **Problem:** `pcmRead` allocates `std::vector<int16_t> shorts` on every call, then converts each sample with `std::lrintf` and a clamp; the gain multiply loop is scalar. UI scrubbing and export preview call this repeatedly.
   - **Fix:** Keep `std::vector<int16_t> shorts` in `Pcm` and resize it in place. Apply gain with `_mm256_mul_ps`, convert with `_mm256_cvtps_epi32`, and saturate-pack with `_mm256_packs_epi32`; add a scalar tail for non-multiples of eight.
   - **Impact:** medium
   - **Effort:** S

20. **Drain encoder packets in batches**
   - **Evidence:** `pc/native/media_ffamp.cpp:159-168`, `third_party/FFamp/src/desktop/video_encode.cpp:104-109`
   - **Problem:** `VideoEncoder::take` locks a mutex and moves one packet per call; `Export::drain` loops over it, then each `writer->write` copies the packet again. With B-frames or a multi-packet output there is one lock/unlock and one writer call per packet.
   - **Fix:** Add `VideoEncoder::take(std::vector<Packet>&)` that swaps the internal `std::deque` under one lock, and have `Export::drain` write the batch. Combine this with the move-write path from point 22 so packets are not copied after being dequeued.
   - **Impact:** medium
   - **Effort:** M

21. **Cache the FFamp encoder capability list**
   - **Evidence:** `pc/native/media_ffamp.cpp:121-129`, `third_party/FFamp/src/encoders.cpp:22-61`
   - **Problem:** `ListedSoftware` calls `absent::encoders()` for every `OpenNamed`. `encoders()` constructs a fresh vector and probes `nvencAvailable()`, `systemVideoEncoder()` and Media Foundation encoder enumeration each time. `encoderWorks` also opens a full encoder for a two-frame test.
   - **Fix:** Make `encoders()` cache its result in a function-local static and expose an explicit refresh for device changes; cache `OpenNamed`/`encoderWorks` results per codec/software pair in `media_ffamp.cpp`.
   - **Impact:** low
   - **Effort:** S

22. **Move packet data into the MP4 writer instead of copying it**
   - **Evidence:** `third_party/FFamp/src/mp4_write.cpp:883-891`, `third_party/FFamp/src/mp4_write.cpp:785`
   - **Problem:** `Mp4Writer::write` creates a `Queued` and calls `packet.data.assign(data, data + size)` for every packet. A video keyframe or a PCM block is copied once before `put` writes it; at 4K keyframe sizes this is a significant extra memory pass.
   - **Fix:** Add an rvalue overload such as `Writer::write(..., std::vector<uint8_t>&& data, ...)` or `writeQueued(Queued&&)`; have `VideoOut`/`Export` pass `std::move(packet.data)`; `Mp4Writer::put` then writes the owned buffer directly. Keep the pointer overload for copied audio paths.
   - **Impact:** high
   - **Effort:** M

23. **Build the MP4 `moov` once, not twice**
   - **Evidence:** `third_party/FFamp/src/mp4_write.cpp:947-953`
   - **Problem:** `Mp4Writer::finish` calls `movie(0, wide)` to measure the `moov` size and then calls `movie(base, wide)` again. Each build serializes `stsz`, `stco`/`co64`, `stsc`, `stts` and `ctts` entries for every sample, so long exports pay the full table-generation cost twice.
   - **Fix:** Serialize `moov` once with placeholder chunk offsets, record the byte offsets of each `stco`/`co64` entry, then add `base` in place before writing. Alternatively reserve the exact `probe` size and patch the offset table without rebuilding the sample tables.
   - **Impact:** medium
   - **Effort:** M

24. **Reuse Media Foundation AAC output samples and stream info**
   - **Evidence:** `third_party/FFamp/src/windows/mf_audio.cpp:138-149`, `third_party/FFamp/src/windows/mf_audio.cpp:152-163`
   - **Problem:** `MfAac::pull` calls `GetOutputStreamInfo` on every invocation and, when the MFT does not provide samples, allocates a new `IMFMediaBuffer` plus `IMFSample` for every output. `encode` calls `pull` after each input block, so this runs at the audio block rate.
   - **Fix:** Store `MFT_OUTPUT_STREAM_INFO` in `MfAac` after `openPlatformAac`, allocate a ring of two to four output samples/buffers sized to `max(info.cbSize, 8192)`, and reuse them; only reallocate if `cbSize` changes.
   - **Impact:** medium
   - **Effort:** M

25. **Reuse NV12 input samples in the Media Foundation video encoder**
   - **Evidence:** `third_party/FFamp/src/windows/mf_video.cpp:560-583`
   - **Problem:** `frameSample` allocates a fresh aligned `IMFMediaBuffer` and `IMFSample` for every frame, copies all luma rows, and interleaves U and V scalar per pixel before `ProcessInput`. Hardware encoding still pays this CPU copy and allocation per frame.
   - **Fix:** Keep a pool/ring of three `IMFSample` objects and buffers in `MfVideoEncoder`, sized once to `w*h + 2*cw*ch + alignment`, and recycle each sample after `ProcessInput` returns. Vectorize the UV interleave with `_mm256_unpacklo_epi8`/`_mm256_unpackhi_epi8`, or have the encoder accept the I420 planes directly where the MFT supports it.
   - **Impact:** high
   - **Effort:** M

26. **Use a ring buffer for Opus pending PCM**
   - **Evidence:** `third_party/FFamp/src/opt/opus_encode.cpp:25-36`, `third_party/FFamp/src/opt/opus_encode.cpp:58-61`
   - **Problem:** `OpusEncoder::Impl::drain` calls `pending.erase(pending.begin(), pending.begin() + at)` after every encode, shifting the unencoded tail. `encode` appends with `pending.insert`, which can reallocate as the feed block size varies.
   - **Fix:** Store a power-of-two `std::vector<int16_t>` with `read` and `write` indices; advance `read` per 960-frame packet and compact only when `read > capacity / 2`. Reserve `2 * kFrame * channels` at open so normal operation never reallocates.
   - **Impact:** medium
   - **Effort:** S

27. **Avoid re-splitting MP3 input into L/R scratch on every chunk**
   - **Evidence:** `third_party/FFamp/src/opt/mp3_write.cpp:37-49`
   - **Problem:** Each 32K-frame chunk resizes `left` and `right`, fills them sample by sample, resizes `coded`, and calls `lame_encode_buffer_ieee_float`; the mono case still builds two identical arrays. The same buffers are reallocated/resized for every block.
   - **Fix:** Allocate `left`, `right` and `coded` once in `Mp3File::open` for `part` frames, reuse them across `write` calls, and use LAME's interleaved float entry point (or pass the same pointer for both channels when mono) to avoid the split.
   - **Impact:** medium
   - **Effort:** S

28. **Reuse FLAC block study buffers**
   - **Evidence:** `third_party/FFamp/src/flac_encode.cpp:471-497`, `third_party/FFamp/src/flac_encode.cpp:552-569`
   - **Problem:** Every 4096-sample FLAC block constructs `std::vector<Study> lanes` plus four full-length sample vectors, then `chosen`; `flush` also allocates `vector<vector<uint8_t>> made` per batch and `digestOf` allocates a fresh packed vector. At 48 kHz stereo this happens roughly 12 times per second.
   - **Fix:** Put reusable per-lane sample buffers and output buffers in `FlacEncoder::Impl`, sized to `kBlock`, and pass a `Scratch&` into `frame()`; reuse `made` across flushes and reuse the `packed` buffer inside `digestOf`.
   - **Impact:** medium
   - **Effort:** S

29. **Share a vectorized float-to-PCM conversion between WAV and packet targets**
   - **Evidence:** `third_party/FFamp/src/audio_write.cpp:119-136`, `third_party/FFamp/src/audio_write.cpp:252-255`
   - **Problem:** `WaveTarget::write` and `PacketTarget::write` each run scalar `toShort`/`toDeep` conversion (float multiply, int64 clamp, shift) for every sample. AAC and Opus payloads pay the same conversion through `PacketTarget`.
   - **Fix:** Add shared `floatToS16`/`floatToS24` helpers using SSE2/AVX2 (`_mm256_cvtps_epi32`, `_mm256_packs_epi32`, shuffle for 24-bit) with a scalar tail, and call them from both targets. Keep `toFixed` only for the scalar fallback.
   - **Impact:** medium
   - **Effort:** M

30. **Convert RGB24 directly to I420 in `FrameWriter`**
   - **Evidence:** `third_party/FFamp/src/frames_write.cpp:297-311`
   - **Problem:** The RGB24 path expands every pixel to BGRA in `w.planar` (4 bytes per pixel), then `VideoEncoder::encodeBGRA` converts BGRA to I420. Each frame is converted twice and the temporary is 33% larger than the source.
   - **Fix:** Add `rgb24ToI420` or extend `layoutToI420` to accept `PixelLayout::Rgb24`, and call `encodeI420` directly; size `w.planar` to the I420 frame and reuse it. This removes the BGRA expansion and one full conversion pass.
   - **Impact:** medium
   - **Effort:** M

31. **Make `halfPlanes` use a persistent scratch buffer**
   - **Evidence:** `third_party/FFamp/src/avcenc/dsp.cpp:659-664`, `third_party/FFamp/src/avcenc/encoder.cpp:474`, `third_party/FFamp/src/avcenc/encoder.cpp:495`
   - **Problem:** `halfPlanes` allocates `std::vector<int16_t> scratch` on every call. `Encoder::Impl::settle` calls it after each deblocked macroblock row, producing dozens of heap allocations per encoded frame.
   - **Fix:** Add a `std::vector<int16_t> halfScratch` member to `Encoder::Impl`, resize it once to `config.width + 2 * (pad - 4) + 16`, and change `halfPlanes` to take `int16_t* scratch` instead of allocating. This also keeps the scratch hot in cache.
   - **Impact:** medium
   - **Effort:** S

32. **Write the H.264 NAL header and emulation prevention without a second full-frame copy**
   - **Evidence:** `third_party/FFamp/src/avcenc/encoder.cpp:440-441`, `third_party/FFamp/src/avcenc/encoder.cpp:518`, `third_party/FFamp/src/avcenc/stream.cpp:105-118`
   - **Problem:** `encodeFrame` moves the slice header into `rbsp`, CABAC appends the payload, then `nalUnit` allocates a new vector and copies every RBSP byte while inserting `0x03` after two zero bytes. The whole frame payload is duplicated at the end of encoding.
   - **Fix:** Reserve the NAL header bytes before CABAC starts and write the header in place after the payload, or make `nalUnit` append into the final `Packet::data` buffer with `reserve`. Perform emulation-prevention insertion while CABAC emits bytes so no intermediate `job.nal` copy is needed.
   - **Impact:** high
   - **Effort:** M

33. **Cap the H.264 lookahead by memory, not only by FPS**
   - **Evidence:** `third_party/FFamp/src/avcenc/encoder.cpp:677-684`, `third_party/FFamp/src/avcenc/encoder.cpp:699-703`
   - **Problem:** `depth = std::clamp(int(std::lround(fps)), 4, 40)` and every `Input` owns a full `Source` plus `Lowres`. `inputs` retains all of them. At 4K30 this is roughly 30 x 15 MB = 450 MB for inputs, and the recon `frames` also hold three full-resolution half-planes each, pushing the encoder past 1 GB.
   - **Fix:** Cap `depth` with a byte budget: `depth = min(depth, budget / (sourceBytes + lowresBytes))`. Release `Input::src` and `Input::low` when the input leaves the lookahead window, and pool `Lowres` buffers or store them at half resolution.
   - **Impact:** high
   - **Effort:** M

34. **Replace the 8x8 matrix DCT with a separable butterfly transform**
   - **Evidence:** `third_party/FFamp/src/avcenc/dsp.cpp:434-449`
   - **Problem:** `forward8x8` performs two full 8x8 matrix multiplies, 2 * 8 * 8 * 8 = 1024 multiply-adds per block, while `inverse8x8` already uses the factored `inverse8Line`. Every inter and intra 8x8 candidate pays this cost.
   - **Fix:** Implement the H.264 8-point forward transform as the transpose/factorization of `inverse8Line` using butterfly adds and shifts, or use a precomputed separable integer DCT. Keep `forward8Matrix` only for table generation and validation.
   - **Impact:** high
   - **Effort:** M

35. **Avoid decoding the last frame just to measure the clip**
   - **Evidence:** `third_party/FFamp/src/tools_encode.cpp:258-267`, `third_party/FFamp/src/desktop/video_decode.cpp:622-632`
   - **Problem:** `compress` decodes `decoder.frame(first)` and `decoder.frame(last)` before encoding. `VideoDecoder::frame(last)` restarts at the preceding keyframe and feeds every sample through `last`, so the final GOP is decoded twice; `look` is used only for color and `probe` only for the final frame duration.
   - **Fix:** Use `track->samples[last].duration` or `decoder.pts(last)` plus the sample duration for `finish`, and take color from `track->color` when known or reuse `look`'s color. Decode only `first` when needed, and skip the `decoder.frame(last)` probe entirely.
   - **Impact:** high
   - **Effort:** S
