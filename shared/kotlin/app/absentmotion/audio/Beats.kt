package app.absentmotion.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object Beats {
    private const val WINDOW = 512
    private const val HOP_SECONDS = 0.023
    private const val K = 0.5
    private const val FLOOR = 0.2
    private const val LOW_HZ = 40.0
    private const val BANDS_PER_OCTAVE = 4
    private const val LAMBDA = 10.0
    private const val MEAN_SECONDS = 0.7
    private const val MIN_GAP_SECONDS = 0.07
    private const val MIN_BPM = 60.0
    private const val MAX_BPM = 180.0
    private const val CENTRE_BPM = 120.0

    private const val GRID_TOLERANCE = 0.12
    private const val EDGE_FLOOR = 0.07
    private const val TIGHTNESS = 100.0
    private const val LOCAL_SECONDS = 8.0
    private const val LOCAL_STEP_SECONDS = 1.0
    private const val LOCAL_SPREAD = 0.25

    private const val LEAD = 0.34

    fun detect(pcm: FloatArray, rate: Int): List<Double> = Stream(rate).also { it.add(pcm, pcm.size) }.beats()

    class Stream(private val rate: Int) {
        private val hop = (rate * HOP_SECONDS).roundToInt().coerceAtLeast(1)
        private val window = DoubleArray(WINDOW) { 0.5 - 0.5 * cos(2 * PI * it / WINDOW) }
        private val norm = 2.0 / window.sum()
        private val cosines = DoubleArray(WINDOW / 2) { cos(2 * PI * it / WINDOW) }
        private val sines = DoubleArray(WINDOW / 2) { -sin(2 * PI * it / WINDOW) }
        private val band = IntArray(WINDOW / 2) { k -> if (k * rate.toDouble() / WINDOW < LOW_HZ) -1 else (BANDS_PER_OCTAVE * ln(k * rate.toDouble() / WINDOW / LOW_HZ) / ln(2.0)).toInt() }
        private val bands = band.max() + 1
        private val width = IntArray(bands).also { w -> band.forEach { if (it >= 0) w[it]++ } }
        private val re = DoubleArray(WINDOW)
        private val im = DoubleArray(WINDOW)
        private val pending = FloatArray(WINDOW)
        private var have = 0
        private var skip = 0
        private var before = DoubleArray(bands)
        private var now = DoubleArray(bands)
        private var flux = DoubleArray(1024)
        private var frames = 0

        fun add(pcm: FloatArray, count: Int) {
            var i = 0
            while (i < count) {
                if (skip > 0) {
                    val dropped = min(skip, count - i)
                    skip -= dropped
                    i += dropped
                    continue
                }
                val take = min(WINDOW - have, count - i)
                System.arraycopy(pcm, i, pending, have, take)
                have += take
                i += take
                if (have < WINDOW) continue
                frame()
                if (hop >= WINDOW) {
                    skip = hop - WINDOW
                    have = 0
                } else {
                    System.arraycopy(pending, hop, pending, 0, WINDOW - hop)
                    have = WINDOW - hop
                }
            }
        }

        private fun frame() {
            for (i in 0 until WINDOW) { re[i] = pending[i] * window[i]; im[i] = 0.0 }
            fft(re, im, cosines, sines)
            java.util.Arrays.fill(now, 0.0)
            for (k in 1 until WINDOW / 2) if (band[k] >= 0) now[band[k]] += re[k] * re[k] + im[k] * im[k]
            var sum = 0.0
            for (b in 0 until bands) {
                now[b] = if (width[b] == 0) 0.0 else ln1p(LAMBDA * norm * sqrt(now[b] / width[b]))
                sum += max(0.0, now[b] - before[b])
            }
            if (frames == flux.size) flux = flux.copyOf(flux.size * 2)
            flux[frames] = if (frames == 0) 0.0 else sum
            frames++
            val swap = before; before = now; now = swap
        }

        fun beats(): List<Double> {
            if (frames < 16) return emptyList()
            return pick(flux.copyOf(frames), hop, rate)
        }
    }

    private fun pick(flux: DoubleArray, hop: Int, rate: Int): List<Double> {
        val hopMs = hop * 1000.0 / rate
        val gap = (MIN_GAP_SECONDS * 1000 / hopMs).roundToInt().coerceAtLeast(1)
        val radius = (MEAN_SECONDS * 1000 / hopMs).roundToInt()
        if (pickOnsets(flux, gap, radius, FLOOR).size < 4) return emptyList()
        val period = tempo(flux, hopMs)
        val periods = localPeriods(flux, period, hopMs)
        val onsets = pickOnsets(flux, gap, radius, EDGE_FLOOR)
        val edge = GRID_TOLERANCE * period
        val lead = LEAD * WINDOW / hop
        return track(flux, periods).filter { it >= onsets.first() - edge && it <= onsets.last() + edge }.map { at ->
            val near = onsets.minBy { abs(it - at) }
            if (abs(near - at) <= GRID_TOLERANCE * periods[at]) near else at.toDouble()
        }.map { (it + WINDOW / 2.0 / hop - lead) * hopMs }.filter { it >= 0 }
    }

    private fun localPeriods(flux: DoubleArray, period: Double, hopMs: Double): DoubleArray {
        val mean = flux.average()
        val x = DoubleArray(flux.size) { max(0.0, flux[it] - mean) }
        val half = (LOCAL_SECONDS * 500 / hopMs).toInt()
        val step = (LOCAL_STEP_SECONDS * 1000 / hopMs).toInt().coerceAtLeast(1)
        val shortest = (period * 0.6).toInt()
        val longest = ceil(period * 1.6).toInt()
        val centres = (x.indices step step).toList()
        val lags = centres.map { c ->
            val from = max(0, c - half)
            val to = min(x.size, c + half)
            var best = 0.0
            var pick = period
            for (lag in shortest..min(longest, to - from - 1)) {
                var sum = 0.0
                for (i in from + lag until to) sum += x[i] * x[i - lag]
                val octaves = ln(lag / period) / ln(2.0) / LOCAL_SPREAD
                val score = sum * exp(-0.5 * octaves * octaves)
                if (score > best) { best = score; pick = lag.toDouble() }
            }
            if (abs(pick - period) <= 1) period else pick
        }
        val smooth = lags.indices.map { i -> lags.subList(max(0, i - 2), min(lags.size, i + 3)).sorted().let { it[it.size / 2] } }
        return DoubleArray(x.size) { t ->
            val k = t / step
            if (k + 1 >= smooth.size) smooth.last() else smooth[k] + (smooth[k + 1] - smooth[k]) * (t - centres[k]) / step
        }
    }

    private fun track(flux: DoubleArray, periods: DoubleArray): List<Int> {
        val n = flux.size
        val mean = flux.average()
        val spread = sqrt(flux.sumOf { (it - mean) * (it - mean) } / n)
        val score = DoubleArray(n)
        val back = IntArray(n) { -1 }
        for (t in 0 until n) {
            val p = periods[t]
            var best = 0.0
            for (before in max(0, t - (2 * p).roundToInt())..t - (p / 2).roundToInt()) {
                val stretch = ln((t - before) / p)
                val value = score[before] - TIGHTNESS * stretch * stretch
                if (value > best) { best = value; back[t] = before }
            }
            score[t] = (if (spread > 0) flux[t] / spread else flux[t]) + best
        }
        val path = ArrayList<Int>()
        var at = score.indices.maxBy { score[it] }
        while (at >= 0) { path += at; at = back[at] }
        return path.asReversed()
    }

    private fun tempo(flux: DoubleArray, hopMs: Double): Double {
        val mean = flux.average()
        val x = DoubleArray(flux.size) { max(0.0, flux[it] - mean) }
        val minLag = 60_000 / MAX_BPM / hopMs
        val maxLag = 60_000 / MIN_BPM / hopMs
        fun auto(lag: Int): Double {
            var sum = 0.0
            for (i in lag until x.size) sum += x[i] * x[i - lag]
            return sum
        }
        var lag = minLag.roundToInt()
        var best = Double.NEGATIVE_INFINITY
        var coarse = lag
        while (lag <= maxLag) {
            val octaves = ln(60_000 / (lag * hopMs) / CENTRE_BPM) / ln(2.0)
            val score = auto(lag) * kotlin.math.exp(-0.5 * octaves * octaves / 0.64)
            if (score > best) { best = score; coarse = lag }
            lag++
        }
        fun at(t: Double): Double {
            val i = t.toInt()
            if (i < 0 || i + 1 >= x.size) return 0.0
            return x[i] + (x[i + 1] - x[i]) * (t - i)
        }
        var period = coarse.toDouble()
        var top = Double.NEGATIVE_INFINITY
        var p = coarse * 0.94
        while (p <= coarse * 1.06) {
            var f = 0.0
            while (f < p) {
                var sum = 0.0
                var points = 0
                var t = f
                while (t < x.size) { sum += at(t); points++; t += p }
                if (sum / points > top) { top = sum / points; period = p }
                f += 0.25
            }
            p += 0.05
        }
        return period
    }

    private fun pickOnsets(flux: DoubleArray, gap: Int, radius: Int, share: Double): List<Double> {
        val sums = DoubleArray(flux.size + 1)
        val squares = DoubleArray(flux.size + 1)
        for (i in flux.indices) { sums[i + 1] = sums[i] + flux[i]; squares[i + 1] = squares[i] + flux[i] * flux[i] }
        val peaks = ArrayList<Int>()
        for (i in 1 until flux.size - 1) {
            if (flux[i] < flux[i - 1] || flux[i] <= flux[i + 1]) continue
            val from = max(0, i - radius)
            val to = min(flux.size, i + radius + 1)
            val n = (to - from).toDouble()
            val mean = (sums[to] - sums[from]) / n
            val std = sqrt(max(0.0, (squares[to] - squares[from]) / n - mean * mean))
            if (flux[i] <= mean + K * std || flux[i] < 1e-6) continue
            val last = peaks.lastOrNull()
            if (last == null || i - last >= gap) peaks += i else if (flux[i] > flux[last]) peaks[peaks.lastIndex] = i
        }
        val floor = share * peaks.sumOf { flux[it] } / max(1, peaks.size)
        return peaks.filter { flux[it] >= floor }.map { i ->
            val a = flux[i - 1]
            val b = flux[i]
            val c = flux[i + 1]
            i + 0.5 * (a - c) / (a - 2 * b + c)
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
