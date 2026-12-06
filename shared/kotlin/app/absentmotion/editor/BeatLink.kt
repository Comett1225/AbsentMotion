package app.absentmotion.editor

import app.absentmotion.audio.PcmSource
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.RAMP_EASE
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.model.isKeyframed
import app.absentmotion.model.keyframes
import app.absentmotion.model.withKeyframes
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

internal enum class BeatBand { All, Bass, Mid, High }

internal enum class BeatProperty { Scale, Rotation, Position }

internal data class Beat(val atMs: Int, val strength: Float)

internal fun analyzeBeats(
    decoder: PcmSource,
    band: BeatBand,
    fromMs: Int = 0,
    toMs: Int = Int.MAX_VALUE,
    minGapMs: Int = 80,
): List<Beat> {
    val windowMs = 5
    val low = ArrayList<Float>()
    val mid = ArrayList<Float>()
    val high = ArrayList<Float>()
    if (fromMs > 0) decoder.seek(fromMs * 1000L)
    var lpLow = 0f
    var lpHigh = 0f
    var sampleRate = 44100
    fun coefficient(hz: Int): Float = (1 - exp(-2.0 * Math.PI * hz / sampleRate)).toFloat()
    fun grow(list: ArrayList<Float>, index: Int) {
        while (list.size <= index) list.add(0f)
    }
    while (true) {
        val chunk = decoder.next() ?: break
        sampleRate = chunk.rate.coerceAtLeast(1)
        val lowA = coefficient(150)
        val highA = coefficient(3000)
        val frames = chunk.frames
        var endMs = (chunk.ptsUs / 1000L).toInt()
        for (i in 0 until frames) {
            val left = chunk.pcm[2 * i].toFloat()
            val right = chunk.pcm[2 * i + 1].toFloat()
            val mono = (left + right) / 65536f
            lpLow += lowA * (mono - lpLow)
            lpHigh += highA * (mono - lpHigh)
            val lowValue = lpLow
            val midValue = lpHigh - lpLow
            val highValue = mono - lpHigh
            val atMs = ((chunk.ptsUs + i * 1_000_000L / sampleRate) / 1000L).toInt()
            endMs = atMs
            if (atMs < fromMs) continue
            if (atMs > toMs) break
            val index = (atMs - fromMs) / windowMs
            grow(low, index)
            low[index] += lowValue * lowValue
            grow(mid, index)
            mid[index] += midValue * midValue
            grow(high, index)
            high[index] += highValue * highValue
        }
        if (endMs >= toMs || frames <= 0) break
    }
    val size = low.size
    if (size < 3) return emptyList()
    val perWindow = (windowMs * sampleRate / 1000f).coerceAtLeast(1f)
    val lowEnergy = FloatArray(size) { sqrt(low[it] / perWindow) }
    val midEnergy = FloatArray(size) { sqrt(mid[it] / perWindow) }
    val highEnergy = FloatArray(size) { sqrt(high[it] / perWindow) }
    fun fluxOf(energy: FloatArray): FloatArray {
        val flux = FloatArray(energy.size)
        for (i in 1 until energy.size) flux[i] = (energy[i] - energy[i - 1]).coerceAtLeast(0f)
        return flux
    }
    val lowFlux = fluxOf(lowEnergy)
    val midFlux = fluxOf(midEnergy)
    val highFlux = fluxOf(highEnergy)
    val combined = FloatArray(size) { i ->
        when (band) {
            BeatBand.All -> lowFlux[i] + 0.8f * midFlux[i] + 0.6f * highFlux[i]
            BeatBand.Bass -> lowFlux[i]
            BeatBand.Mid -> midFlux[i]
            BeatBand.High -> highFlux[i]
        }
    }
    var globalMax = 0f
    for (value in combined) if (value > globalMax) globalMax = value
    if (globalMax <= 1e-5f) return emptyList()
    val radius = 40
    val scratch = FloatArray(2 * radius + 1)
    fun localMedian(center: Int): Float {
        var count = 0
        val from = (center - radius).coerceAtLeast(0)
        val to = (center + radius).coerceAtMost(size - 1)
        for (i in from..to) scratch[count++] = combined[i]
        scratch.sort(0, count)
        return scratch[count / 2]
    }
    fun localMax(center: Int): Float {
        var best = 0f
        val from = (center - radius).coerceAtLeast(0)
        val to = (center + radius).coerceAtMost(size - 1)
        for (i in from..to) if (combined[i] > best) best = combined[i]
        return best
    }
    fun isPeak(center: Int): Boolean {
        val value = combined[center]
        val from = (center - 2).coerceAtLeast(1)
        val to = (center + 2).coerceAtMost(size - 1)
        for (i in from..to) if (i != center && combined[i] >= value) return false
        return true
    }
    val beats = ArrayList<Beat>()
    var lastMs: Int? = null
    for (i in 1 until size) {
        if (combined[i] < globalMax * 0.02f) continue
        if (!isPeak(i)) continue
        val median = localMedian(i)
        val peak = localMax(i)
        if (combined[i] < median * 2.5f + peak * 0.18f) continue
        val atMs = fromMs + i * windowMs
        if (lastMs != null && atMs - lastMs < minGapMs) continue
        val strength = (combined[i] / peak.coerceAtLeast(1e-6f)).coerceIn(0f, 1f)
        beats.add(Beat(atMs, strength))
        lastMs = atMs
        if (beats.size >= 512) break
    }
    if (beats.size < 6) return beats
    val intervals = beats.zipWithNext().map { (a, b) -> b.atMs - a.atMs }
    fun medianOf(from: Int, to: Int): Int? {
        val values = (from..to).filter { it in intervals.indices }.map { intervals[it] }.filter { it in 120..1000 }.sorted()
        return values.getOrNull(values.size / 2)
    }
    val filled = ArrayList<Beat>(beats.size + 8)
    for (index in beats.indices) {
        filled.add(beats[index])
        if (index == beats.lastIndex) break
        val previous = medianOf(index - 3, index - 1)
        val next = medianOf(index + 1, index + 3)
        val period = when {
            previous != null && next != null ->
                if (abs(previous - next) > 0.2 * minOf(previous, next)) continue else (previous + next) / 2
            previous != null -> previous
            next != null -> next
            else -> continue
        }
        if (period <= 0) continue
        val gap = intervals[index]
        val ratio = gap.toFloat() / period
        val multiples = kotlin.math.round(ratio).toInt()
        if (multiples !in 2..4 || abs(ratio - multiples) > 0.25f) continue
        for (k in 1 until multiples) {
            val at = beats[index].atMs + period * k
            filled.add(Beat(at, minOf(beats[index].strength, beats[index + 1].strength) * 0.8f))
        }
    }
    return filled.sortedBy { it.atMs }.take(512)
}

private fun Layer.baseValues(name: String, defaults: FloatArray): FloatArray? {
    val element = element(PropRef(PropRef.Kind.Transform, name)) ?: return defaults
    if (element.isKeyframed) return null
    val text = element["value"] ?: return defaults
    val parts = text.split(',')
    return FloatArray(defaults.size) { index -> parts.getOrNull(index)?.trim()?.toFloatOrNull() ?: defaults[index] }
}

internal fun Layer.withBeatKeys(beats: List<Beat>, property: BeatProperty, strength: Float, holdMs: Int = 90): Layer? {
    val length = endTime - startTime
    if (length <= 0 || beats.isEmpty()) return null
    val name = when (property) {
        BeatProperty.Scale -> "scale"
        BeatProperty.Rotation -> "rotation"
        BeatProperty.Position -> "location"
    }
    val defaults = when (property) {
        BeatProperty.Scale -> floatArrayOf(1f, 1f)
        BeatProperty.Rotation -> floatArrayOf(0f)
        BeatProperty.Position -> floatArrayOf(0f, 0f, 0f)
    }
    val base = baseValues(name, defaults) ?: return null
    val keys = mutableListOf<Keyframe>()
    fun add(t: Float, values: FloatArray, ease: String?) {
        val clamped = t.coerceIn(0f, 1f)
        keys.removeAll { abs(it.t - clamped) < 1e-6f }
        keys.add(Keyframe(clamped, formatFloats(values), ease))
    }
    for (beat in beats) {
        val local = beat.atMs - startTime
        if (local <= 16 || local + holdMs >= length) continue
        val before = (local - 16).toFloat() / length
        val at = local.toFloat() / length
        val after = (local + holdMs).toFloat() / length
        val peak = when (property) {
            BeatProperty.Scale -> FloatArray(base.size) { base[it] * (1 + strength * beat.strength) }
            BeatProperty.Rotation -> floatArrayOf(base[0] + 24f * strength * beat.strength)
            BeatProperty.Position -> {
                val random = java.util.Random(beat.atMs.toLong() * 31 + (beat.strength * 1000).toLong())
                FloatArray(3) { axis ->
                    val offset = if (axis < 2) (random.nextFloat() * 2 - 1) * 12f * strength * beat.strength else 0f
                    base[axis] + offset
                }
            }
        }
        add(before, base, null)
        add(at, peak, RAMP_EASE)
        add(after, base, RAMP_EASE)
    }
    if (keys.isEmpty()) return null
    val ref = PropRef(PropRef.Kind.Transform, name)
    val element = element(ref) ?: XmlNode(name, mapOf("value" to formatFloats(defaults)))
    val merged = element.withKeyframes((element.keyframes + keys).sortedBy { it.t })
    return withElement(ref, merged)
}

internal fun Scene.withBeatLink(targetId: Long, beats: List<Beat>, property: BeatProperty, strength: Float, holdMs: Int = 90): Scene =
    update(targetId) { layer -> layer.withBeatKeys(beats, property, strength, holdMs) ?: layer }
