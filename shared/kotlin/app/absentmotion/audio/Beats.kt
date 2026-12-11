package app.absentmotion.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class BeatBand { All, Bass, Mid, High }

enum class BeatMode { Beats, Hits }

data class BeatHit(val atMs: Double, val strength: Float)

class BeatAnalysis internal constructor(
    val durationMs: Double,
    val bpm: Double,
    val periodicity: Double,
    val hopMs: Double,
    val windowMs: Double,
    val waveform: FloatArray,
    private val envelopes: Map<BeatBand, FloatArray>,
    private val frameRms: FloatArray,
    private val globalPeakRms: Float,
) {
    fun pick(
        band: BeatBand = BeatBand.All,
        mode: BeatMode = BeatMode.Beats,
        sensitivity: Float = 0.5f,
    ): List<BeatHit> {
        val env = envelopes[band] ?: return emptyList()
        if (env.size < 4 || globalPeakRms < 1e-5f) return emptyList()
        val s = sensitivity.coerceIn(0f, 1f)
        return when (mode) {
            BeatMode.Hits -> Beats.pickHits(env, frameRms, globalPeakRms, hopMs, windowMs, durationMs, s)
            BeatMode.Beats -> Beats.pickBeats(env, frameRms, globalPeakRms, hopMs, windowMs, durationMs, s)
        }
    }
}

object Beats {
    const val ANALYSIS_RATE = 24000
    private const val HOP_SECONDS = 0.0106666667
    private const val BAND_COUNT = 48
    private const val MIN_HZ = 35.0
    private const val MAX_HZ = 11500.0
    private const val BASS_MAX_HZ = 180.0
    private const val MID_MAX_HZ = 2500.0
    private const val MIN_BPM = 55.0
    private const val MAX_BPM = 210.0
    private const val CENTRE_BPM = 118.0
    private const val WAVEFORM_BARS = 160
    private const val ATTACK_OFFSET_RATIO = 0.62

    fun detect(
        pcm: FloatArray,
        rate: Int,
        band: BeatBand = BeatBand.All,
        mode: BeatMode = BeatMode.Beats,
        sensitivity: Float = 0.5f,
    ): List<Double> = analyze(pcm, rate).pick(band, mode, sensitivity).map { it.atMs }

    fun analyze(pcm: FloatArray, rate: Int): BeatAnalysis = Stream(rate).also { it.add(pcm, pcm.size) }.analyze()

    class Stream(private val rate: Int) {
        private val windowSize = when {
            rate <= 18000 -> 512
            rate <= 32000 -> 1024
            else -> 2048
        }
        private val hop = (rate * HOP_SECONDS).roundToInt().coerceAtLeast(1)
        private val window = DoubleArray(windowSize) { 0.5 - 0.5 * cos(2 * PI * it / windowSize) }
        private val norm = 2.0 / window.sum()
        private val cosines = DoubleArray(windowSize / 2) { cos(2 * PI * it / windowSize) }
        private val sines = DoubleArray(windowSize / 2) { -sin(2 * PI * it / windowSize) }
        private val filter = MelFilter(windowSize, rate, BAND_COUNT, MIN_HZ, min(MAX_HZ, rate * 0.48))
        private val re = DoubleArray(windowSize)
        private val im = DoubleArray(windowSize)
        private val pending = FloatArray(windowSize)
        private var have = 0
        private var skip = 0
        private var totalSamples = 0L
        private var bandData = FloatArray(BAND_COUNT * 256)
        private var rmsData = FloatArray(256)
        private var peakData = FloatArray(256)
        private var frames = 0
        private var energySqSum = 0.0

        fun add(pcm: FloatArray, count: Int) {
            var i = 0
            while (i < count) {
                if (skip > 0) {
                    val dropped = min(skip, count - i)
                    skip -= dropped
                    i += dropped
                    totalSamples += dropped
                    continue
                }
                val take = min(windowSize - have, count - i)
                System.arraycopy(pcm, i, pending, have, take)
                have += take
                i += take
                totalSamples += take
                if (have < windowSize) continue
                frame()
                if (hop >= windowSize) {
                    skip = hop - windowSize
                    have = 0
                } else {
                    System.arraycopy(pending, hop, pending, 0, windowSize - hop)
                    have = windowSize - hop
                }
            }
        }

        private fun frame() {
            var sq = 0.0
            var pk = 0f
            for (i in 0 until windowSize) {
                val sample = pending[i]
                val a = abs(sample)
                if (a > pk) pk = a
                sq += sample * sample
                re[i] = sample * window[i]
                im[i] = 0.0
            }
            val rms = sqrt(sq / windowSize).toFloat()
            energySqSum += sq / windowSize
            fft(re, im, cosines, sines)
            if (frames == rmsData.size) {
                rmsData = rmsData.copyOf(rmsData.size * 2)
                peakData = peakData.copyOf(peakData.size * 2)
                bandData = bandData.copyOf(bandData.size * 2)
            }
            rmsData[frames] = rms
            peakData[frames] = pk
            val base = frames * BAND_COUNT
            for (b in 0 until BAND_COUNT) {
                var sum = 0.0
                val from = filter.start[b]
                val to = filter.end[b]
                val weights = filter.weights[b]
                for (k in from..to) {
                    val mag2 = re[k] * re[k] + im[k] * im[k]
                    sum += weights[k - from] * mag2
                }
                bandData[base + b] = (sqrt(max(0.0, sum)) * norm).toFloat()
            }
            frames++
        }

        fun analyze(): BeatAnalysis {
            val hopMs = hop * 1000.0 / rate
            val windowMs = windowSize * 1000.0 / rate
            val durationMs = totalSamples * 1000.0 / rate
            if (frames < 4) {
                return BeatAnalysis(durationMs, 0.0, 0.0, hopMs, windowMs, FloatArray(0), emptyMap(), FloatArray(0), 0f)
            }
            val rms = rmsData.copyOf(frames)
            var peakRms = 0f
            var peakAmp = 0f
            for (i in 0 until frames) {
                if (rms[i] > peakRms) peakRms = rms[i]
                if (peakData[i] > peakAmp) peakAmp = peakData[i]
            }
            val waveform = buildWaveform(peakData, frames, peakAmp)
            if (peakRms < 1e-5f) {
                return BeatAnalysis(durationMs, 0.0, 0.0, hopMs, windowMs, waveform, emptyMap(), rms, 0f)
            }
            val meanRms = sqrt(energySqSum / frames)
            val logFloor = max(1e-5, meanRms * 0.04)
            val invFloor = 1.0 / logFloor
            val logBands = FloatArray(frames * BAND_COUNT)
            for (idx in 0 until frames * BAND_COUNT) {
                logBands[idx] = ln1p(bandData[idx] * invFloor).toFloat()
            }
            val bass = FloatArray(frames)
            val mid = FloatArray(frames)
            val high = FloatArray(frames)
            val all = FloatArray(frames)
            val bassCount = max(1, filter.bassEnd)
            val midCount = max(1, filter.midEnd - filter.bassEnd)
            val highCount = max(1, BAND_COUNT - filter.midEnd)
            for (n in 1 until frames) {
                val cur = n * BAND_COUNT
                val prev1 = (n - 1) * BAND_COUNT
                val prev2 = max(0, n - 2) * BAND_COUNT
                var bSum = 0.0
                var mSum = 0.0
                var hSum = 0.0
                for (b in 0 until BAND_COUNT) {
                    val l1 = max(0, b - 1)
                    val r1 = min(BAND_COUNT - 1, b + 1)
                    val l2 = max(0, b - 2)
                    val r2 = min(BAND_COUNT - 1, b + 2)
                    var ref = max(logBands[prev1 + b], logBands[prev2 + b])
                    ref = max(ref, max(logBands[prev1 + l1], logBands[prev1 + r1]))
                    ref = max(ref, max(logBands[prev1 + l2], logBands[prev1 + r2]))
                    ref = max(ref, max(logBands[prev2 + l1], logBands[prev2 + r1]))
                    val diff = logBands[cur + b] - ref
                    if (diff > 0f) {
                        when {
                            b < filter.bassEnd -> bSum += diff
                            b < filter.midEnd -> mSum += diff
                            else -> hSum += diff
                        }
                    }
                }
                val bv = (bSum / bassCount).toFloat()
                val mv = (mSum / midCount).toFloat()
                val hv = (hSum / highCount).toFloat()
                bass[n] = bv
                mid[n] = mv
                high[n] = hv
                all[n] = 1.6f * bv + 1.15f * mv + 0.7f * hv + 0.6f * sqrt((bv * (mv + hv)).coerceAtLeast(0f))
            }
            val smoothAll = smooth(all)
            val smoothBass = smooth(bass)
            val smoothMid = smooth(mid)
            val smoothHigh = smooth(high)
            val estimate = estimateTempo(smoothAll, hopMs)
            val bpm = if (estimate.confidence >= 0.14 && estimate.period > 0.0) 60_000.0 / (estimate.period * hopMs) else 0.0
            return BeatAnalysis(
                durationMs = durationMs,
                bpm = bpm,
                periodicity = estimate.confidence,
                hopMs = hopMs,
                windowMs = windowMs,
                waveform = waveform,
                envelopes = mapOf(
                    BeatBand.All to smoothAll,
                    BeatBand.Bass to smoothBass,
                    BeatBand.Mid to smoothMid,
                    BeatBand.High to smoothHigh,
                ),
                frameRms = rms,
                globalPeakRms = peakRms,
            )
        }

        fun beats(
            band: BeatBand = BeatBand.All,
            mode: BeatMode = BeatMode.Beats,
            sensitivity: Float = 0.5f,
        ): List<Double> = analyze().pick(band, mode, sensitivity).map { it.atMs }
    }

    private fun buildWaveform(peaks: FloatArray, frames: Int, maxAmp: Float): FloatArray {
        val bars = min(WAVEFORM_BARS, frames)
        if (bars <= 0) return FloatArray(0)
        val out = FloatArray(bars)
        val inv = if (maxAmp > 1e-6f) 1f / maxAmp else 0f
        for (b in 0 until bars) {
            val from = (b * frames) / bars
            val to = max(from + 1, ((b + 1) * frames) / bars)
            var top = 0f
            for (i in from until min(frames, to)) if (peaks[i] > top) top = peaks[i]
            out[b] = (top * inv).coerceIn(0f, 1f)
        }
        return out
    }

    private fun smooth(src: FloatArray): FloatArray {
        val n = src.size
        if (n < 3) return src.copyOf()
        val out = FloatArray(n)
        out[0] = src[0]
        for (i in 1 until n - 1) out[i] = 0.2f * src[i - 1] + 0.6f * src[i] + 0.2f * src[i + 1]
        out[n - 1] = src[n - 1]
        return out
    }

    private data class RawPeak(val frame: Double, val value: Float, val ratio: Float)

    private data class TempoEstimate(val period: Double, val confidence: Double)

    internal fun pickHits(
        env: FloatArray,
        rms: FloatArray,
        peakRms: Float,
        hopMs: Double,
        windowMs: Double,
        durationMs: Double,
        sensitivity: Float,
    ): List<BeatHit> {
        val minGapMs = 210.0 - 145.0 * sensitivity
        val maxWeight = 0.40f - 0.32f * sensitivity
        val meanWeight = 1.65f - 1.15f * sensitivity
        val floorShare = 0.16f - 0.13f * sensitivity
        val peaks = detectPeaks(env, rms, peakRms, hopMs, minGapMs, maxWeight, meanWeight, floorShare)
        return toHits(peaks, hopMs, windowMs, durationMs)
    }

    internal fun pickBeats(
        env: FloatArray,
        rms: FloatArray,
        peakRms: Float,
        hopMs: Double,
        windowMs: Double,
        durationMs: Double,
        sensitivity: Float,
    ): List<BeatHit> {
        val strongOnsets = detectPeaks(
            env = env,
            rms = rms,
            peakRms = peakRms,
            hopMs = hopMs,
            minGapMs = 115.0,
            maxWeight = 0.24f - 0.12f * sensitivity,
            meanWeight = 1.45f - 0.70f * sensitivity,
            floorShare = 0.24f - 0.10f * sensitivity,
        )
        if (strongOnsets.size < 4 || durationMs < 1500.0) {
            return pickHits(env, rms, peakRms, hopMs, windowMs, durationMs, sensitivity)
        }
        val est = estimateTempo(env, hopMs)
        if (est.confidence < 0.14 || est.period <= 0.0) {
            return pickHits(env, rms, peakRms, hopMs, windowMs, durationMs, sensitivity)
        }
        val allOnsets = detectPeaks(
            env = env,
            rms = rms,
            peakRms = peakRms,
            hopMs = hopMs,
            minGapMs = 70.0,
            maxWeight = 0.08f,
            meanWeight = 0.65f,
            floorShare = 0.04f,
        )
        var targetPeriod = est.period
        val periodMs = targetPeriod * hopMs
        if (sensitivity < 0.28f && periodMs < 650.0) {
            targetPeriod *= 2.0
        } else if (sensitivity > 0.78f && periodMs > 380.0) {
            targetPeriod *= 0.5
        }
        val periods = localPeriods(env, targetPeriod, hopMs)
        val tracked = trackBeats(env, periods)
        if (tracked.isEmpty()) return pickHits(env, rms, peakRms, hopMs, windowMs, durationMs, sensitivity)
        val firstOnset = strongOnsets.first().frame
        val lastOnset = strongOnsets.last().frame
        val edgeMargin = min(targetPeriod * 0.25, 160.0 / hopMs)
        val snapLimit = min(targetPeriod * 0.16, 55.0 / hopMs)
        val silenceFloor = peakRms * 0.005f
        val envGlobalMax = env.maxOrNull()?.coerceAtLeast(1e-6f) ?: 1f
        val result = ArrayList<RawPeak>(tracked.size)
        for (at in tracked) {
            if (at < firstOnset - edgeMargin || at > lastOnset + edgeMargin) continue
            if (!isAudibleAround(rms, at, (periods[at] * 0.6).roundToInt(), silenceFloor)) continue
            val nearest = nearestPeak(allOnsets, at.toDouble(), snapLimit)
            val pos = nearest?.frame ?: at.toDouble()
            val value = nearest?.value ?: localEnvPeak(env, at, 2)
            val ratio = nearest?.ratio ?: (value / envGlobalMax).coerceIn(0.25f, 1f)
            if (result.isEmpty() || pos - result.last().frame >= max(2.0, periods[at] * 0.35)) {
                result.add(RawPeak(pos, value, ratio))
            }
        }
        if (result.size < 2) return pickHits(env, rms, peakRms, hopMs, windowMs, durationMs, sensitivity)
        return toHits(result, hopMs, windowMs, durationMs)
    }

    private fun isAudibleAround(rms: FloatArray, center: Int, halfSpan: Int, floor: Float): Boolean {
        val from = max(0, center - halfSpan)
        val to = min(rms.size - 1, center + halfSpan)
        for (i in from..to) if (rms[i] >= floor) return true
        return false
    }

    private fun localEnvPeak(env: FloatArray, center: Int, radius: Int): Float {
        var top = 0f
        val from = max(0, center - radius)
        val to = min(env.size - 1, center + radius)
        for (i in from..to) if (env[i] > top) top = env[i]
        return top
    }

    private fun nearestPeak(peaks: List<RawPeak>, at: Double, limit: Double): RawPeak? {
        if (peaks.isEmpty()) return null
        var lo = 0
        var hi = peaks.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (peaks[mid].frame < at) lo = mid + 1 else hi = mid
        }
        var best: RawPeak? = null
        var bestDist = limit
        for (idx in max(0, lo - 1)..min(peaks.lastIndex, lo + 1)) {
            val d = abs(peaks[idx].frame - at)
            if (d <= bestDist) {
                bestDist = d
                best = peaks[idx]
            }
        }
        return best
    }

    private fun toHits(peaks: List<RawPeak>, hopMs: Double, windowMs: Double, durationMs: Double): List<BeatHit> {
        if (peaks.isEmpty()) return emptyList()
        var top = 0f
        for (p in peaks) if (p.value > top) top = p.value
        val scale = if (top > 1e-6f) 1f / top else 1f
        val offsetMs = windowMs * ATTACK_OFFSET_RATIO
        val out = ArrayList<BeatHit>(peaks.size)
        for (p in peaks) {
            val ms = (p.frame * hopMs + offsetMs).coerceIn(0.0, durationMs)
            val strength = (0.3f + 0.7f * (p.value * scale).coerceIn(0f, 1f)).coerceIn(0.25f, 1f)
            if (out.isEmpty() || ms - out.last().atMs >= 40.0) {
                out.add(BeatHit(ms, strength))
            }
        }
        return out
    }

    private fun detectPeaks(
        env: FloatArray,
        rms: FloatArray,
        peakRms: Float,
        hopMs: Double,
        minGapMs: Double,
        maxWeight: Float,
        meanWeight: Float,
        floorShare: Float,
    ): List<RawPeak> {
        val n = env.size
        if (n < 3) return emptyList()
        val sorted = env.copyOf()
        sorted.sort()
        val p995 = sorted[((n - 1) * 995L / 1000L).toInt()].coerceAtLeast(sorted.last() * 0.6f)
        if (p995 <= 1e-6f) return emptyList()
        val globalFloor = p995 * floorShare
        val rmsFloor = peakRms * 0.008f
        val radius = (500.0 / hopMs).roundToInt().coerceIn(8, 80)
        val maxRadius = (650.0 / hopMs).roundToInt().coerceIn(10, 100)
        val gap = (minGapMs / hopMs).roundToInt().coerceAtLeast(2)
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + env[i]
        val localMax = slidingMax(env, maxRadius)
        val scratch = FloatArray(2 * radius + 1)
        val chosen = ArrayList<Int>()
        for (i in 1 until n - 1) {
            val v = env[i]
            if (v < globalFloor) continue
            if (v < env[i - 1] || v < env[i + 1] || (v == env[i - 1] && v == env[i + 1])) continue
            if (i >= 2 && v < env[i - 2]) continue
            if (i + 2 < n && v < env[i + 2]) continue
            if (rms[i] < rmsFloor && rms[min(n - 1, i + 1)] < rmsFloor) continue
            val from = max(0, i - radius)
            val to = min(n, i + radius + 1)
            val mean = ((prefix[to] - prefix[from]) / (to - from)).toFloat()
            var count = 0
            for (k in from until to) scratch[count++] = env[k]
            scratch.sort(0, count)
            val median = scratch[count / 2]
            val threshold = median + meanWeight * max(0f, mean - median) + maxWeight * localMax[i]
            if (v < threshold) continue
            val last = chosen.lastOrNull()
            if (last == null || i - last >= gap) {
                chosen.add(i)
            } else if (v > env[last]) {
                chosen[chosen.lastIndex] = i
            }
        }
        return chosen.map { i ->
            val a = env[i - 1].toDouble()
            val b = env[i].toDouble()
            val c = env[i + 1].toDouble()
            val denom = a - 2.0 * b + c
            val delta = if (abs(denom) > 1e-9) (0.5 * (a - c) / denom).coerceIn(-0.5, 0.5) else 0.0
            val lmax = localMax[i].coerceAtLeast(1e-6f)
            RawPeak(i + delta, env[i], (env[i] / lmax).coerceIn(0f, 1f))
        }
    }

    private fun slidingMax(src: FloatArray, radius: Int): FloatArray {
        val n = src.size
        val out = FloatArray(n)
        val deque = IntArray(n)
        var head = 0
        var tail = 0
        var r = 0
        for (i in 0 until n) {
            val end = min(n - 1, i + radius)
            while (r <= end) {
                while (tail > head && src[deque[tail - 1]] <= src[r]) tail--
                deque[tail++] = r
                r++
            }
            val start = max(0, i - radius)
            while (head < tail && deque[head] < start) head++
            out[i] = src[deque[head]]
        }
        return out
    }

    private fun estimateTempo(env: FloatArray, hopMs: Double): TempoEstimate {
        val n = env.size
        val mean = env.average()
        val x = DoubleArray(n) { max(0.0, env[it] - mean) }
        var r0 = 0.0
        for (v in x) r0 += v * v
        if (r0 <= 1e-9) return TempoEstimate(0.0, 0.0)
        val minLag = max(4, (60_000.0 / MAX_BPM / hopMs).roundToInt())
        val maxLag = min(n / 2, (60_000.0 / MIN_BPM / hopMs).roundToInt())
        if (minLag >= maxLag) return TempoEstimate(0.0, 0.0)
        val acf = DoubleArray(min(n, maxLag * 3 + 2))
        for (lag in min(minLag / 2, 2) until acf.size) {
            var sum = 0.0
            val len = n - lag
            if (len <= 0) break
            for (i in 0 until len) sum += x[i] * x[i + lag]
            acf[lag] = sum / len
        }
        val norm0 = r0 / n
        var bestScore = Double.NEGATIVE_INFINITY
        var coarse = minLag
        for (lag in minLag..maxLag) {
            val bpm = 60_000.0 / (lag * hopMs)
            val octaves = ln(bpm / CENTRE_BPM) / ln(2.0)
            val prior = exp(-0.5 * octaves * octaves / 0.81)
            val h1 = acf[lag]
            val h2 = if (lag * 2 < acf.size) acf[lag * 2] else 0.0
            val h3 = if (lag * 3 < acf.size) acf[lag * 3] else 0.0
            val sub = if (lag / 2 >= 2) acf[lag / 2] else 0.0
            val combined = (h1 + 0.5 * h2 + 0.25 * h3 + 0.2 * sub) * prior
            if (combined > bestScore) {
                bestScore = combined
                coarse = lag
            }
        }
        val half = (coarse / 2.0).roundToInt()
        if (half >= minLag && acf[half] >= acf[coarse] * 0.85) {
            coarse = half
        }
        val conf = (acf[coarse] / norm0).coerceIn(0.0, 1.0)
        fun sample(t: Double): Double {
            val i = t.toInt()
            if (i < 0 || i + 1 >= n) return 0.0
            return x[i] + (x[i + 1] - x[i]) * (t - i)
        }
        var refined = coarse.toDouble()
        var topComb = Double.NEGATIVE_INFINITY
        val pMin = max(minLag.toDouble(), coarse * 0.94)
        val pMax = min(maxLag.toDouble(), coarse * 1.06)
        val pStep = max(0.04, coarse * 0.002)
        val fStep = max(0.25, coarse * 0.015)
        var p = pMin
        while (p <= pMax) {
            var f = 0.0
            while (f < p) {
                var sum = 0.0
                var count = 0
                var t = f
                while (t < n) {
                    sum += sample(t)
                    count++
                    t += p
                }
                if (count > 0 && sum / count > topComb) {
                    topComb = sum / count
                    refined = p
                }
                f += fStep
            }
            p += pStep
        }
        return TempoEstimate(refined, conf)
    }

    private fun localPeriods(env: FloatArray, period: Double, hopMs: Double): DoubleArray {
        val n = env.size
        val mean = env.average()
        val x = DoubleArray(n) { max(0.0, env[it] - mean) }
        val half = (4000.0 / hopMs).roundToInt()
        val step = (1000.0 / hopMs).roundToInt().coerceAtLeast(1)
        val shortest = max(4, (period * 0.78).roundToInt())
        val longest = ceil(period * 1.25).toInt()
        val centres = ArrayList<Int>()
        var c = 0
        while (c < n) { centres.add(c); c += step }
        val lags = DoubleArray(centres.size) { idx ->
            val center = centres[idx]
            val from = max(0, center - half)
            val to = min(n, center + half)
            var best = 0.0
            var pick = period
            val upper = min(longest, to - from - 1)
            for (lag in shortest..upper) {
                var sum = 0.0
                for (i in from + lag until to) sum += x[i] * x[i - lag]
                val oct = ln(lag / period) / ln(2.0) / 0.18
                val score = sum * exp(-0.5 * oct * oct)
                if (score > best) { best = score; pick = lag.toDouble() }
            }
            if (abs(pick - period) <= 1.2) period else pick
        }
        val smooth = DoubleArray(lags.size) { i ->
            val from = max(0, i - 2)
            val to = min(lags.size, i + 3)
            val slice = lags.copyOfRange(from, to)
            slice.sort()
            slice[slice.size / 2]
        }
        return DoubleArray(n) { t ->
            val k = t / step
            if (k + 1 >= smooth.size) smooth.last()
            else smooth[k] + (smooth[k + 1] - smooth[k]) * (t - centres[k]).toDouble() / step
        }
    }

    private fun trackBeats(env: FloatArray, periods: DoubleArray): List<Int> {
        val n = env.size
        val mean = env.average()
        var varSum = 0.0
        for (v in env) {
            val d = v - mean
            varSum += d * d
        }
        val std = sqrt(varSum / n).coerceAtLeast(1e-6)
        val score = DoubleArray(n)
        val back = IntArray(n) { -1 }
        val tightness = 55.0
        for (t in 0 until n) {
            val p = periods[t]
            val minStep = max(2, (p * 0.5).roundToInt())
            val maxStep = max(minStep + 1, (p * 1.9).roundToInt())
            val from = max(0, t - maxStep)
            val to = t - minStep
            var best = 0.0
            for (before in from..to) {
                val stretch = ln((t - before) / p)
                val value = score[before] - tightness * stretch * stretch
                if (value > best) {
                    best = value
                    back[t] = before
                }
            }
            score[t] = (env[t] / std) + best
        }
        val path = ArrayList<Int>()
        var at = 0
        for (i in 1 until n) if (score[i] > score[at]) at = i
        while (at >= 0) {
            path.add(at)
            at = back[at]
        }
        path.reverse()
        return path
    }

    private class MelFilter(window: Int, rate: Int, bands: Int, minHz: Double, maxHz: Double) {
        val start = IntArray(bands)
        val end = IntArray(bands)
        val weights = Array(bands) { DoubleArray(0) }
        val bassEnd: Int
        val midEnd: Int

        init {
            val nyquist = rate / 2.0
            val hiHz = min(maxHz, nyquist * 0.98)
            val loHz = min(minHz, hiHz * 0.5)
            val bins = window / 2
            val binHz = rate.toDouble() / window
            val edges = DoubleArray(bands + 2) { i ->
                loHz * exp(ln(hiHz / loHz) * i / (bands + 1))
            }
            var bEnd = 0
            var mEnd = 0
            for (b in 0 until bands) {
                val left = edges[b]
                val center = edges[b + 1]
                val right = edges[b + 2]
                if (center <= BASS_MAX_HZ) bEnd = b + 1
                if (center <= MID_MAX_HZ) mEnd = b + 1
                val kLo = max(1, floor(left / binHz).toInt())
                val kHi = min(bins - 1, ceil(right / binHz).toInt())
                val cBin = (center / binHz).roundToInt().coerceIn(1, bins - 1)
                val s = min(kLo, cBin)
                val e = max(kHi, cBin)
                start[b] = s
                end[b] = e
                val w = DoubleArray(e - s + 1)
                var wSum = 0.0
                for (k in s..e) {
                    val hz = k * binHz
                    val weight = when {
                        hz <= left || hz >= right -> 0.0
                        hz <= center -> (hz - left) / max(1e-6, center - left)
                        else -> (right - hz) / max(1e-6, right - center)
                    }
                    w[k - s] = weight
                    wSum += weight
                }
                if (wSum <= 1e-9) {
                    w[cBin - s] = 1.0
                    wSum = 1.0
                }
                for (j in w.indices) w[j] /= wSum
                weights[b] = w
            }
            bassEnd = bEnd.coerceIn(1, bands - 2)
            midEnd = mEnd.coerceIn(bassEnd + 1, bands - 1)
        }
    }

    private fun fft(re: DoubleArray, im: DoubleArray, cosines: DoubleArray, sines: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val r = re[i]; re[i] = re[j]; re[j] = r
                val m = im[i]; im[i] = im[j]; im[j] = m
            }
        }
        var size = 2
        while (size <= n) {
            val step = n / size
            for (start in 0 until n step size) {
                for (k in 0 until size / 2) {
                    val c = cosines[k * step]
                    val s = sines[k * step]
                    val a = start + k
                    val b = a + size / 2
                    val tr = re[b] * c - im[b] * s
                    val ti = re[b] * s + im[b] * c
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                }
            }
            size = size shl 1
        }
    }
}
