package app.absentmotion.editor

import app.absentmotion.audio.PcmSource
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.RAMP_EASE
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatFloats
import app.absentmotion.model.floats
import app.absentmotion.model.isKeyframed
import app.absentmotion.model.keyframes
import app.absentmotion.model.valueAt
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
    active: () -> Boolean = { true },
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
    while (active()) {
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
        if (beats.size >= 4096) break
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
    return filled.sortedBy { it.atMs }.take(4096)
}

private fun Layer.baseValues(name: String, defaults: FloatArray): FloatArray? {
    val element = element(PropRef(PropRef.Kind.Transform, name)) ?: return defaults
    if (element.isKeyframed) return null
    val text = element["value"] ?: return defaults
    val parts = text.split(',')
    return FloatArray(defaults.size) { index -> parts.getOrNull(index)?.trim()?.toFloatOrNull() ?: defaults[index] }
}

private fun propertyName(property: BeatProperty): String = when (property) {
    BeatProperty.Scale -> "scale"
    BeatProperty.Rotation -> "rotation"
    BeatProperty.Position -> "location"
}

private fun propertyDefaults(property: BeatProperty): FloatArray = when (property) {
    BeatProperty.Scale -> floatArrayOf(1f, 1f)
    BeatProperty.Rotation -> floatArrayOf(0f)
    BeatProperty.Position -> floatArrayOf(0f, 0f, 0f)
}

private fun propertyRef(property: BeatProperty): PropRef = PropRef(PropRef.Kind.Transform, propertyName(property))

internal fun Layer.hasBeatKeys(property: BeatProperty): Boolean = element(propertyRef(property))?.isKeyframed == true

internal fun Layer.beatBase(property: BeatProperty): String? {
    val element = element(propertyRef(property))
    if (element?.isKeyframed == true) return null
    return element?.get("value") ?: formatFloats(propertyDefaults(property))
}

internal data class BeatLinkRecord(
    val targetId: Long,
    val property: BeatProperty,
    val band: BeatBand,
    val strength: Float,
    val markers: Boolean,
    val beats: List<Int>,
    val base: String?,
) {
    fun node(): XmlNode {
        val attrs = linkedMapOf(
            "target" to "$targetId",
            "property" to property.name,
            "band" to band.name,
            "strength" to strength.toString(),
            "beats" to beats.joinToString(","),
        )
        if (markers) attrs["markers"] = "true"
        if (base != null) attrs["base"] = base
        return XmlNode("beatLink", attrs)
    }
}

internal val Layer.beatLinks: List<BeatLinkRecord>
    get() = node.children.filter { it.name == "beatLink" }.mapNotNull { child ->
        val target = child["target"]?.toLongOrNull() ?: return@mapNotNull null
        val property = BeatProperty.entries.firstOrNull { it.name == child["property"] } ?: return@mapNotNull null
        val band = BeatBand.entries.firstOrNull { it.name == child["band"] } ?: BeatBand.All
        BeatLinkRecord(
            target, property, band,
            child["strength"]?.toFloatOrNull() ?: 1f,
            child["markers"] == "true",
            child["beats"].orEmpty().split(',').mapNotNull { it.toIntOrNull() },
            child["base"],
        )
    }

internal fun Layer.withBeatLinkRecord(record: BeatLinkRecord): Layer =
    copy(node = node.copy(children = node.children.filterNot { it.name == "beatLink" && it["target"] == "${record.targetId}" } + record.node()))

internal fun Layer.withoutBeatLinkRecord(targetId: Long): Layer =
    copy(node = node.copy(children = node.children.filterNot { it.name == "beatLink" && it["target"] == "$targetId" }))

private fun Scene.withoutBookmarksAt(times: Set<Int>): Scene =
    if (times.isEmpty()) this
    else Scene(node.copy(children = node.children.filterNot { it.name == "bookmark" && it["t"]?.toIntOrNull()?.let { t -> t in times } == true }))

private fun Layer.beatKeyTimes(beats: List<Int>, holdMs: Int = 90): Set<Long> {
    val length = endTime - startTime
    if (length <= 0) return emptySet()
    val times = HashSet<Long>()
    for (beat in beats) {
        val local = beat - startTime
        if (local <= 16 || local + holdMs >= length) continue
        for (ms in intArrayOf(local - 16, local, local + holdMs)) {
            times.add(Math.round(ms.toFloat() / length * 1_000_000f).toLong())
        }
    }
    return times
}

internal fun beatTag(audioId: Long): String = "beatlink:$audioId"

internal fun Scene.unlinkBeatLink(audioId: Long, record: BeatLinkRecord): Scene {
    var next = this
    val target = layer(record.targetId)
    if (target != null) {
        val ref = propertyRef(record.property)
        val element = target.element(ref)
        if (element != null) {
            val generated = target.beatKeyTimes(record.beats)
            val tag = beatTag(audioId)
            val remaining = element.keyframes.filterNot { it.gen == tag || (it.gen == null && generated.contains(Math.round(it.t * 1_000_000f).toLong())) }
            val cleaned = if (remaining.isEmpty()) {
                element.copy(children = element.children.filterNot { it.name == "kf" })
            } else element.withKeyframes(remaining)
            val restored = if (remaining.isEmpty() && record.base != null) cleaned.with("value", record.base) else cleaned
            next = next.update(record.targetId) { layer -> layer.withElement(ref, restored) }
        }
    }
    if (record.markers) {
        val keep = layers.flatMap { it.beatLinks }.filter { it != record && it.markers }.flatMap { it.beats }.toHashSet()
        next = next.withoutBookmarksAt(record.beats.filterNot { it in keep }.toHashSet())
    }
    return next.update(audioId) { layer -> layer.withoutBeatLinkRecord(record.targetId) }
}

internal fun Layer.withBeatKeys(beats: List<Beat>, property: BeatProperty, strength: Float, holdMs: Int = 90, tag: String? = null): Layer? {
    val length = endTime - startTime
    if (length <= 0 || beats.isEmpty()) return null
    val ref = propertyRef(property)
    val defaults = propertyDefaults(property)
    val element = element(ref)
    val animated = element?.isKeyframed == true
    val staticBase = if (animated) null else baseValues(propertyName(property), defaults) ?: return null
    val existing = if (animated) element.keyframes.map { it.t } else emptyList()
    val keys = mutableListOf<Keyframe>()
    fun add(t: Float, values: FloatArray, ease: String?) {
        val clamped = t.coerceIn(0f, 1f)
        if (animated && existing.any { abs(it - clamped) < 1e-5f }) return
        keys.removeAll { abs(it.t - clamped) < 1e-6f }
        keys.add(Keyframe(clamped, formatFloats(values), ease, tag))
    }
    fun valueAt(u: Float): FloatArray {
        if (!animated) return staticBase!!
        val text = element.valueAt(u) ?: return defaults
        return floats(text, defaults)
    }
    for (beat in beats) {
        val local = beat.atMs - startTime
        if (local <= 16 || local + holdMs >= length) continue
        val before = (local - 16).toFloat() / length
        val at = local.toFloat() / length
        val after = (local + holdMs).toFloat() / length
        val base = valueAt(at)
        val peak = when (property) {
            BeatProperty.Scale -> FloatArray(base.size) { base[it] * (1 + strength * beat.strength) }
            BeatProperty.Rotation -> floatArrayOf(base[0] + 24f * strength * beat.strength)
            BeatProperty.Position -> {
                val random = kotlin.random.Random(beat.atMs.toLong() * 31 + (beat.strength * 1000).toLong())
                FloatArray(3) { axis ->
                    val offset = if (axis < 2) (random.nextFloat() * 2 - 1) * 12f * strength * beat.strength else 0f
                    base[axis] + offset
                }
            }
        }
        add(before, valueAt(before), null)
        add(at, peak, RAMP_EASE)
        add(after, valueAt(after), RAMP_EASE)
    }
    if (keys.isEmpty()) return null
    val target = element ?: XmlNode(propertyName(property), mapOf("value" to formatFloats(defaults)))
    val merged = target.withKeyframes((target.keyframes + keys).sortedBy { it.t })
    return withElement(ref, merged)
}

internal fun Scene.withBeatLink(targetId: Long, beats: List<Beat>, property: BeatProperty, strength: Float, holdMs: Int = 90, tag: String? = null): Scene =
    update(targetId) { layer -> layer.withBeatKeys(beats, property, strength, holdMs, tag) ?: layer }
