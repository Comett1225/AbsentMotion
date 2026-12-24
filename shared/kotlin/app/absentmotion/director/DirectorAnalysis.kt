package app.absentmotion.director

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class SegmentScore(val sharpness: Float, val exposure: Float, val stability: Float, val motion: Float) {
    val total: Float get() = (0.40f * sharpness + 0.25f * exposure + 0.20f * stability + 0.15f * motion).coerceIn(0f, 1f)
}

object DirectorAnalysis {
    fun estimateBpm(envelope: FloatArray, frameRateHz: Float, minBpm: Float = 60f, maxBpm: Float = 180f): Float {
        if (envelope.size < 4 || frameRateHz <= 0f) return 120f
        val minLag = max(1, (frameRateHz * 60f / maxBpm).roundToInt())
        val maxLag = min(envelope.size - 1, (frameRateHz * 60f / minBpm).roundToInt())
        if (minLag >= maxLag) return 120f
        var bestLag = minLag
        var bestScore = -1.0
        for (lag in minLag..maxLag) {
            var sum = 0.0
            for (i in 0 until envelope.size - lag) {
                sum += envelope[i] * envelope[i + lag]
            }
            if (sum > bestScore) {
                bestScore = sum
                bestLag = lag
            }
        }
        return (frameRateHz * 60f / bestLag).coerceIn(minBpm, maxBpm)
    }

    fun detectShotBoundaries(histograms: List<FloatArray>, threshold: Float = 0.35f): List<Int> {
        val cuts = ArrayList<Int>()
        for (i in 1 until histograms.size) {
            val prev = histograms[i - 1]
            val cur = histograms[i]
            val n = min(prev.size, cur.size)
            if (n == 0) continue
            var diff = 0f
            for (k in 0 until n) diff += abs(cur[k] - prev[k])
            if (diff * 0.5f >= threshold) cuts.add(i)
        }
        return cuts
    }

    fun scoreSegment(edgeDensity: Float, meanLuma: Float, motionOffset: Float, motionEnergy: Float): SegmentScore {
        val sharpness = edgeDensity.coerceIn(0f, 1f)
        val exposure = (1f - abs(meanLuma.coerceIn(0f, 1f) - 0.5f) * 2f).coerceIn(0f, 1f)
        val stability = (1f - motionOffset.coerceIn(0f, 1f)).coerceIn(0f, 1f)
        val motion = sqrt(motionEnergy.coerceIn(0f, 1f))
        return SegmentScore(sharpness, exposure, stability, motion)
    }
}
