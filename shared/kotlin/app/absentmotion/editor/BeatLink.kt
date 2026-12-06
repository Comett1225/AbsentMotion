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
    minGapMs: Int = 110,
): List<Beat> {
    val windowMs = 5
    val envelope = ArrayList<Float>()
    if (fromMs > 0) decoder.seek(fromMs * 1000L)
    var lpLow = 0f
    var lpHigh = 0f
    var sampleRate = 44100
    fun coefficient(hz: Int): Float = (1 - exp(-2.0 * Math.PI * hz / sampleRate)).toFloat()
    while (true) {
        val chunk = decoder.next() ?: break
        sampleRate = chunk.rate.coerceAtLeast(1)
        val lowA = coefficient(150)
        val highA = coefficient(3000)
        val frames = chunk.frames
        var endMs = ((chunk.ptsUs) / 1000L).toInt()
        for (i in 0 until frames) {
            val left = chunk.pcm[2 * i].toFloat()
            val right = chunk.pcm[2 * i + 1].toFloat()
            val mono = (left + right) / 65536f
            lpLow += lowA * (mono - lpLow)
            lpHigh += highA * (mono - lpHigh)
            val value = when (band) {
                BeatBand.All -> mono
                BeatBand.Bass -> lpLow
                BeatBand.Mid -> lpHigh - lpLow
                BeatBand.High -> mono - lpHigh
            }
            val atMs = ((chunk.ptsUs + i * 1_000_000L / sampleRate) / 1000L).toInt()
            endMs = atMs
            if (atMs < fromMs) continue
            if (atMs > toMs) break
            val index = (atMs - fromMs) / windowMs
            while (envelope.size <= index) envelope.add(0f)
            envelope[index] += value * value
        }
        if (endMs >= toMs || frames <= 0) break
    }
    if (envelope.isEmpty()) return emptyList()
    val perWindow = (windowMs * sampleRate / 1000f).coerceAtLeast(1f)
    val energy = FloatArray(envelope.size) { sqrt(envelope[it] / perWindow) }
    var maxEnergy = 0f
    for (value in energy) if (value > maxEnergy) maxEnergy = value
    if (maxEnergy <= 0f) return emptyList()
    val flux = FloatArray(energy.size)
    val positives = ArrayList<Float>()
    for (i in 1 until energy.size) {
        flux[i] = (energy[i] - energy[i - 1]).coerceAtLeast(0f)
        if (flux[i] > 0f) positives.add(flux[i])
    }
    if (positives.isEmpty()) return emptyList()
    positives.sortDescending()
    val threshold = positives[(positives.size / 4).coerceAtMost(positives.lastIndex)].coerceAtLeast(1e-5f)
    val minimum = maxEnergy * 0.08f
    val beats = ArrayList<Beat>()
    var lastMs: Int? = null
    for (i in 1 until energy.size) {
        if (flux[i] < threshold || energy[i] < minimum) continue
        val atMs = fromMs + i * windowMs
        if (lastMs != null && atMs - lastMs < minGapMs) continue
        beats.add(Beat(atMs, (energy[i] / maxEnergy).coerceIn(0f, 1f)))
        lastMs = atMs
        if (beats.size >= 512) break
    }
    return beats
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
