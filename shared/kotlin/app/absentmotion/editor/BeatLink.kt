package app.absentmotion.editor

import app.absentmotion.audio.BeatBand
import app.absentmotion.audio.BeatMode
import app.absentmotion.audio.Beats
import app.absentmotion.audio.PcmSource
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.RAMP_EASE
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.floats
import app.absentmotion.model.formatFloats
import app.absentmotion.model.isKeyframed
import app.absentmotion.model.keyframes
import app.absentmotion.model.valueAt
import app.absentmotion.model.withKeyframes
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class BeatProperty { Scale, Position, Rotation, Opacity }

internal data class Beat(val atMs: Int, val strength: Float)

internal fun analyzeBeats(
    decoder: PcmSource,
    band: BeatBand = BeatBand.All,
    fromMs: Int = 0,
    toMs: Int = Int.MAX_VALUE,
    mode: BeatMode = BeatMode.Beats,
    sensitivity: Float = 0.5f,
    active: () -> Boolean = { true },
): List<Beat> {
    if (fromMs > 0) decoder.seek(fromMs * 1000L)
    var stream: Beats.Stream? = null
    var sampleRate = 44100
    var mono = FloatArray(4096)
    while (active()) {
        val chunk = decoder.next() ?: break
        val frames = chunk.frames
        if (frames <= 0) break
        sampleRate = chunk.rate.coerceAtLeast(1)
        val s = stream ?: Beats.Stream(sampleRate).also { stream = it }
        var outCount = 0
        if (frames > mono.size) mono = FloatArray(frames)
        var lastMs = (chunk.ptsUs / 1000L).toInt()
        for (i in 0 until frames) {
            val atMs = ((chunk.ptsUs + i * 1_000_000L / sampleRate) / 1000L).toInt()
            lastMs = atMs
            if (atMs < fromMs) continue
            if (atMs > toMs) break
            mono[outCount++] = (chunk.pcm[2 * i] + chunk.pcm[2 * i + 1]) / 65536f
        }
        if (outCount > 0) s.add(mono, outCount)
        if (lastMs >= toMs) break
    }
    val analysis = stream?.analyze() ?: return emptyList()
    return analysis.pick(band, mode, sensitivity).map { Beat(fromMs + it.atMs.roundToInt(), it.strength) }
}

private fun propertyName(property: BeatProperty): String = when (property) {
    BeatProperty.Scale -> "scale"
    BeatProperty.Position -> "location"
    BeatProperty.Rotation -> "rotation"
    BeatProperty.Opacity -> "opacity"
}

private fun propertyDefaults(property: BeatProperty): FloatArray = when (property) {
    BeatProperty.Scale -> floatArrayOf(1f, 1f)
    BeatProperty.Position -> floatArrayOf(0f, 0f, 0f)
    BeatProperty.Rotation -> floatArrayOf(0f)
    BeatProperty.Opacity -> floatArrayOf(1f)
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
    val mode: BeatMode = BeatMode.Beats,
    val sensitivity: Float = 0.5f,
) {
    fun node(): XmlNode {
        val attrs = linkedMapOf(
            "target" to "$targetId",
            "property" to property.name,
            "band" to band.name,
            "mode" to mode.name,
            "sensitivity" to sensitivity.toString(),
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
        val mode = BeatMode.entries.firstOrNull { it.name == child["mode"] } ?: BeatMode.Beats
        val sensitivity = child["sensitivity"]?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.5f
        BeatLinkRecord(
            targetId = target,
            property = property,
            band = band,
            strength = child["strength"]?.toFloatOrNull() ?: 0.6f,
            markers = child["markers"] == "true",
            beats = child["beats"].orEmpty().split(',').mapNotNull { it.toIntOrNull() },
            base = child["base"],
            mode = mode,
            sensitivity = sensitivity,
        )
    }

internal fun Layer.withBeatLinkRecord(record: BeatLinkRecord): Layer =
    copy(
        node = node.copy(
            children = node.children.filterNot {
                it.name == "beatLink" && it["target"] == "${record.targetId}" && it["property"] == record.property.name
            } + record.node(),
        ),
    )

internal fun Layer.withoutBeatLinkRecord(targetId: Long, property: BeatProperty? = null): Layer =
    copy(
        node = node.copy(
            children = node.children.filterNot {
                it.name == "beatLink" && it["target"] == "$targetId" && (property == null || it["property"] == property.name)
            },
        ),
    )

private fun Scene.withoutBookmarksAt(times: Set<Int>): Scene =
    if (times.isEmpty()) this
    else Scene(node.copy(children = node.children.filterNot { it.name == "bookmark" && it["t"]?.toIntOrNull()?.let { t -> t in times } == true }))

internal fun beatTag(sourceId: Long, property: BeatProperty? = null, targetId: Long? = null): String = when {
    property == null -> "beatlink:$sourceId"
    targetId == null -> "beatlink:$sourceId:${property.name}"
    else -> "beatlink:$sourceId:${property.name}:$targetId"
}

private fun Layer.legacyBeatKeyTimes(beats: List<Int>, holdMs: Int = 90): Set<Long> {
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

internal fun Scene.unlinkBeatLink(sourceId: Long, record: BeatLinkRecord): Scene {
    var next = this
    val ref = propertyRef(record.property)
    val specificTag = beatTag(sourceId, record.property, record.targetId)
    val propertyTag = beatTag(sourceId, record.property)
    val legacyTag = beatTag(sourceId)
    val otherTargets = layer(sourceId)?.beatLinks.orEmpty()
        .filter { it.property == record.property && it.targetId != record.targetId }
        .mapTo(HashSet()) { it.targetId }
    for (candidate in layers) {
        val element = candidate.element(ref) ?: continue
        val isTarget = candidate.id == record.targetId
        val ownsOldTags = candidate.id !in otherTargets
        val legacyTimes = if (isTarget) candidate.legacyBeatKeyTimes(record.beats) else emptySet()
        fun owned(kf: Keyframe) = kf.gen == specificTag ||
            (ownsOldTags && (kf.gen == propertyTag || kf.gen == legacyTag)) ||
            (isTarget && kf.gen == null && legacyTimes.contains(Math.round(kf.t * 1_000_000f).toLong()))
        if (element.keyframes.none(::owned)) continue
        val remaining = element.keyframes.filterNot(::owned)
        val cleaned = if (remaining.isEmpty()) {
            element.copy(children = element.children.filterNot { it.name == "kf" })
        } else element.withKeyframes(remaining)
        val restored = if (remaining.isEmpty() && record.base != null) cleaned.with("value", record.base) else cleaned
        next = next.update(candidate.id) { layer -> layer.withElement(ref, restored) }
    }
    if (record.markers) {
        val keep = layers.flatMap { l ->
            l.beatLinks.filter { (l.id != sourceId || it.targetId != record.targetId || it.property != record.property) && it.markers }
        }.flatMap { it.beats }.toHashSet()
        next = next.withoutBookmarksAt(record.beats.filterNot { it in keep }.toHashSet())
    }
    return next.update(sourceId) { layer -> layer.withoutBeatLinkRecord(record.targetId, record.property) }
}

private fun Layer.staticBaseValues(name: String, defaults: FloatArray): FloatArray? {
    val element = element(PropRef(PropRef.Kind.Transform, name)) ?: return defaults
    if (element.isKeyframed) return null
    val text = element["value"] ?: return defaults
    val parts = text.split(',')
    return FloatArray(defaults.size) { index -> parts.getOrNull(index)?.trim()?.toFloatOrNull() ?: defaults[index] }
}

internal fun Layer.withBeatKeys(
    beats: List<Beat>,
    property: BeatProperty,
    strength: Float,
    tag: String? = null,
    canvasExtent: Float = 1080f,
): Layer? {
    val length = endTime - startTime
    if (length <= 0 || beats.isEmpty()) return null
    val activeBeats = beats.filter { it.atMs in startTime..endTime }.sortedBy { it.atMs }
    if (activeBeats.isEmpty()) return null
    val ref = propertyRef(property)
    val defaults = propertyDefaults(property)
    val element = element(ref)
    val animated = element?.isKeyframed == true
    val staticBase = if (animated) null else staticBaseValues(propertyName(property), defaults) ?: return null
    val existing = if (animated) element.keyframes.map { it.t } else emptyList()
    val keys = mutableListOf<Keyframe>()
    fun put(t: Float, values: FloatArray, ease: String?) {
        val clamped = t.coerceIn(0f, 1f)
        if (animated && existing.any { abs(it - clamped) < 1e-5f }) return
        keys.removeAll { abs(it.t - clamped) < 1e-5f }
        keys.add(Keyframe(clamped, formatFloats(values), ease, tag))
    }
    fun valueAt(u: Float): FloatArray {
        if (!animated) return staticBase!!
        val text = element.valueAt(u) ?: return defaults
        return floats(text, defaults)
    }
    val shakeSpan = max(24f, canvasExtent * 0.045f)
    for (idx in activeBeats.indices) {
        val beat = activeBeats[idx]
        val local = beat.atMs - startTime
        val prevGap = if (idx > 0) beat.atMs - activeBeats[idx - 1].atMs else 500
        val nextGap = if (idx + 1 < activeBeats.size) activeBeats[idx + 1].atMs - beat.atMs else 500
        val attackMs = min(32, max(12, prevGap / 5))
        val decayMs = min(240, max(75, (nextGap * 0.55).roundToInt()))
        val beforeMs = max(0, local - attackMs)
        val afterMs = min(length, local + decayMs)
        val beforeT = beforeMs.toFloat() / length
        val atT = local.toFloat() / length
        val afterT = afterMs.toFloat() / length
        val base = valueAt(atT)
        val amt = (strength * beat.strength).coerceAtLeast(0f)
        val peak = when (property) {
            BeatProperty.Scale -> {
                val factor = 1f + 0.35f * amt
                FloatArray(base.size) { base[it] * factor }
            }
            BeatProperty.Rotation -> {
                val sign = if (idx % 2 == 0) 1f else -1f
                floatArrayOf(base[0] + sign * 14f * amt)
            }
            BeatProperty.Position -> {
                val angle = (idx * 2.3999632 + beat.atMs * 0.0017) % (2 * PI)
                val radius = shakeSpan * amt
                floatArrayOf(
                    base[0] + (cos(angle) * radius).toFloat(),
                    base[1] + (sin(angle) * radius).toFloat(),
                    base[2],
                )
            }
            BeatProperty.Opacity -> {
                val b = base[0].coerceIn(0f, 1f)
                val target = if (b < 0.55f) (b + (1f - b) * amt.coerceAtMost(1f)).coerceAtMost(1f)
                else (b * (1f - 0.65f * amt.coerceAtMost(1.35f))).coerceAtLeast(0.05f)
                floatArrayOf(target)
            }
        }
        if (beforeMs < local) put(beforeT, valueAt(beforeT), null)
        put(atT, peak, null)
        if (afterMs > local) put(afterT, valueAt(afterT), RAMP_EASE)
    }
    if (keys.isEmpty()) return null
    val target = element ?: XmlNode(propertyName(property), mapOf("value" to formatFloats(defaults)))
    val merged = target.withKeyframes((target.keyframes + keys).sortedBy { it.t })
    return withElement(ref, merged)
}

internal fun Scene.withBeatLink(
    targetId: Long,
    beats: List<Beat>,
    property: BeatProperty,
    strength: Float,
    tag: String? = null,
): Scene {
    val extent = min(width, height).coerceAtLeast(360).toFloat()
    return update(targetId) { layer -> layer.withBeatKeys(beats, property, strength, tag, extent) ?: layer }
}
