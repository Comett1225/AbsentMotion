package app.absentmotion.model

import kotlin.math.floor
import kotlin.math.abs
import kotlin.math.sign

internal data class SceneTime(val ms: Double, val rate: Double = 1.0)

private fun nearest(value: Double) = sign(value) * floor(abs(value) + 0.5)

internal val Layer.nestedCut: Int get() = (node["inTime"]?.toIntOrNull() ?: 0).coerceAtLeast(0)

internal class NestedClock(private val layer: Layer, private val hostFps: Int) {
    private val scene = layer.nested!!
    private val method = scene.node["retime"] ?: "off"
    private val picks = layer.node.child("frame") != null
    val linear: Boolean get() = method == "off" && !picks
    private val speed = (layer.node.child("speedMap")?.valueAt(0f)?.toDoubleOrNull() ?: layer.node["speed"]?.toDoubleOrNull() ?: 1.0).let { if (it > 0 && it.isFinite()) it else 1.0 }
    private fun middle(length: Int, fps: Int) = floor((2 * floor(length.toDouble() * fps / 1000 + 1e-9) + 1) * 500 / fps)
    private val origin = layer.startTime - layer.nestedCut
    private val sceneEnd = middle(scene.totalTime.coerceAtLeast(0), scene.fps)
    private val layerEnd = middle(layer.node["retimeLength"]?.toIntOrNull()?.takeIf { it >= 0 } ?: (layer.endTime - origin), hostFps)
    private val intro = scene.retimeIn.toDouble().coerceIn(0.0, sceneEnd)
    private val outro = if (scene.retimeOut > 0) scene.retimeOut.toDouble().coerceIn(intro, sceneEnd) else sceneEnd
    private val outroStart = layerEnd - (sceneEnd - outro)
    private val room = outroStart - intro
    private val span = outro - intro

    fun hostTime(inner: Double): Double {
        if (method == "off") return origin + inner / speed
        if (picks || method == "blank" || inner < intro) return origin + inner
        if (inner >= outro && outro < sceneEnd) return origin + outroStart + (inner - outro)
        val into = inner - intro
        return origin + intro + when {
            method == "stretch" && room > 0 && span > 0 -> into * room / span
            method == "loop-stretch" && span > 0 && room > 0 -> into * (room / nearest(room / span).coerceAtLeast(1.0)) / span
            else -> into
        }
    }

    fun at(at: Double, quantize: Boolean): SceneTime {
        if (picks) layer.pickedFrame(at, hostFps)?.let { return SceneTime(floor((2 * it + 1) * 500.0 / scene.fps), 0.0) }
        val local = (if (quantize) layer.steppedMs(at) else at) - origin
        if (method == "off") return SceneTime(local * speed, speed)
        if (method == "blank") return if (local < sceneEnd) SceneTime(if (quantize) nearest(local) else local) else SceneTime(-1.0, 0.0)
        val mapped = when {
            local >= outroStart -> SceneTime(outro + local - outroStart)
            local < intro -> SceneTime(local)
            else -> {
                val into = local - intro
                when {
                    method == "stretch" && room > 0 -> SceneTime(intro + into * span / room, span / room)
                    method == "loop" -> SceneTime(intro + if (span > 0) into % span else 0.0, if (span > 0) 1.0 else 0.0)
                    method == "loop-stretch" && span > 0 && room > 0 -> {
                        val each = room / nearest(room / span).coerceAtLeast(1.0)
                        SceneTime(intro + into % each * span / each, span / each)
                    }
                    else -> SceneTime(intro + minOf(into, span), if (into < span) 1.0 else 0.0)
                }
            }
        }
        return if (quantize) mapped.copy(ms = nearest(mapped.ms)) else mapped
    }
}

val FrameRef = PropRef(PropRef.Kind.Child, "frame")

const val HoldEasing = "step 1 0"

internal fun Layer.shownFrame(at: Double, hostFps: Int): Int {
    val inner = nested ?: return 0
    return pickedFrame(at, hostFps) ?: floor(nestedTime(at, hostFps).ms.coerceAtLeast(0.0) * inner.fps / 1000 + 1e-9).toInt().coerceIn(0, inner.frameCount - 1)
}

internal val Scene.frameCount: Int get() = (floor(totalTime.coerceAtLeast(0).toDouble() * fps / 1000 + 1e-9) + 1).toInt()

internal fun Layer.pickedFrame(at: Double, hostFps: Int): Int? {
    val picks = node.child("frame") ?: return null
    val scene = nested ?: return null
    val fps = hostFps.coerceAtLeast(1)
    val read = (4.0 * frameOfMs(floor(steppedMs(at)).toLong(), fps) + 3) * 250 / fps
    val t = if (endTime > startTime) ((read - startTime) / (endTime - startTime)).toFloat() else 0f
    val frame = floor((picks.valueAt(t)?.substringBefore(',')?.finiteFloat() ?: 0f) + 1e-4).toInt()
    return Math.floorMod(frame, scene.frameCount)
}

private fun Layer.nestedClock(hostFps: Int): NestedClock {
    val cache = node.sceneCache()
    cache.clocks?.get(hostFps)?.let { return it }
    val clock = NestedClock(this, hostFps)
    synchronized(cache) {
        val clocks = cache.clocks.orEmpty()
        clocks[hostFps]?.let { return it }
        cache.clocks = clocks + (hostFps to clock)
    }
    return clock
}

internal fun Layer.nestedTime(at: Double, hostFps: Int, quantize: Boolean = true): SceneTime =
    if (nested == null) SceneTime(at) else nestedClock(hostFps).at(at, quantize)

internal fun Layer.nestedHostTime(inner: Double, hostFps: Int): Double =
    if (nested == null) inner else nestedClock(hostFps).hostTime(inner)

internal class LayerTrack(val layer: Layer, val scene: Scene, val parents: List<Pair<Layer, Int>>) {
    private val clocks = parents.map { (parent, fps) -> NestedClock(parent, fps) }
    private val levels = parents.map { it.first } + layer
    private val starts = DoubleArray(levels.size) { levels[it].startTime.toDouble() }
    private val ends = DoubleArray(levels.size) { if (levels[it].hidden) Double.NEGATIVE_INFINITY else levels[it].endTime + 1.0 }
    val startMs: Int get() = parents.firstOrNull()?.first?.startTime ?: layer.startTime
    val endMs: Int get() = (parents.firstOrNull()?.first?.endTime ?: layer.endTime) + 1

    fun linearAudioWindow(): Pair<Double, Double>? {
        if (!clocks.all { it.linear }) return null
        var from = starts.last()
        var until = ends.last()
        for (i in clocks.indices.reversed()) {
            from = maxOf(starts[i], clocks[i].hostTime(from.coerceAtLeast(0.0)))
            until = minOf(ends[i], clocks[i].hostTime(until))
        }
        return from to until
    }

    fun timeAt(rootMs: Double, activeOnly: Boolean, quantize: Boolean = true): SceneTime? {
        var time = SceneTime(rootMs)
        for (i in parents.indices) {
            if (activeOnly && (time.ms < starts[i] || time.ms >= ends[i])) return null
            val next = clocks[i].at(time.ms, quantize)
            if (activeOnly && next.ms < 0) return null
            time = SceneTime(next.ms, time.rate * next.rate)
        }
        if (activeOnly && (time.ms < starts[parents.size] || time.ms >= ends[parents.size])) return null
        return time
    }
}

internal fun Scene.layerTracks(): List<LayerTrack> {
    val cache = node.sceneCache()
    return cache.tracks ?: buildLayerTracks().also { cache.tracks = it }
}

private fun Scene.buildLayerTracks(): List<LayerTrack> = buildList {
    fun walk(scene: Scene, parents: List<Pair<Layer, Int>>) {
        for (layer in scene.layers) {
            if (layer.hidden) continue
            val nested = layer.nested
            if (nested == null) add(LayerTrack(layer, scene, parents)) else walk(nested, parents + (layer to scene.fps))
        }
    }
    walk(this@buildLayerTracks, emptyList())
}

internal fun Scene.fontNames(): List<String> {
    fun walk(scene: Scene): List<String> = scene.layers.flatMap { layer ->
        if (layer.kind == "text") listOf(layer.font) else layer.nested?.let(::walk).orEmpty()
    }
    return walk(this).distinct()
}

internal fun XmlNode.mapTimedLayers(fps: Int, timeMs: Double, change: (Layer, Int, Double) -> XmlNode): XmlNode = copy(children = children.map { node ->
    if (node.name !in Scene.LAYER_TAGS) node
    else {
        val layer = Layer(node)
        val nested = layer.nested
        if (nested == null) change(layer, fps, timeMs)
        else node.withChild("scene", nested.node.mapTimedLayers(nested.fps, layer.nestedTime(timeMs, fps).ms, change))
    }
})
