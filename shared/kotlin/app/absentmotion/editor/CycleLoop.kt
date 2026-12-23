package app.absentmotion.editor

import app.absentmotion.model.Easing
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.effects
import app.absentmotion.model.isKeyframed
import app.absentmotion.model.keyframes
import app.absentmotion.model.withKeyframes
import kotlin.math.abs

internal enum class CycleMode { Repeat, PingPong }

internal const val MAX_LOOP_KEYS = 20_000

internal data class CycleSettings(
    val mode: CycleMode = CycleMode.Repeat,
    val repeats: Int = 3,
    val pauseMs: Int = 0,
    val elastic: Boolean = false,
    val elasticStrength: Float = 0.5f,
)

internal fun Layer.keyframedRefs(): List<PropRef> {
    val refs = ArrayList<PropRef>()
    node.child("transform")?.children?.forEach { child ->
        if (child.isKeyframed) refs.add(PropRef(PropRef.Kind.Transform, child.name))
    }
    node.children.filter { it.name == "property" }.forEach { child ->
        if (child.isKeyframed) child["name"]?.let { refs.add(PropRef(PropRef.Kind.Property, it)) }
    }
    effects.forEachIndexed { index, effect ->
        effect.children.filter { it.name == "property" }.forEach { child ->
            if (child.isKeyframed) child["name"]?.let { refs.add(PropRef(PropRef.Kind.Effect, it, index)) }
        }
    }
    return refs
}

private fun flipped(e: String?): String? = when {
    e.isNullOrBlank() -> null
    e.startsWith("reverse ") -> e.removePrefix("reverse ").ifBlank { null }
    else -> "reverse $e"
}

internal fun Layer.withRuntimeLoop(ref: PropRef, mode: CycleMode, pauseMs: Int): Layer? {
    val element = element(ref) ?: return null
    val length = endTime - startTime
    if (length <= 0) return null
    val pause = (pauseMs.toFloat() / length).coerceIn(0f, 0.95f)
    return withElement(ref, element.with("loop", if (mode == CycleMode.Repeat) "repeat" else "pingpong").with("loopPause", pause.toString()))
}

internal fun Layer.withoutRuntimeLoop(ref: PropRef): Layer? {
    val element = element(ref) ?: return null
    return withElement(ref, element.with("loop", null).with("loopPause", null))
}

internal fun Layer.withCycleLoop(ref: PropRef, settings: CycleSettings): Layer? {
    val element = element(ref) ?: return null
    val keys = element.keyframes
    if (keys.size < 2) return null
    val length = endTime - startTime
    if (length <= 0) return null
    val first = keys.first().t
    val last = keys.last().t
    var span = last - first
    if (span <= 1e-4f) return null
    val repeats = settings.repeats.coerceIn(1, 20)
    var pause = (settings.pauseMs.toFloat() / length).coerceIn(0f, 0.9f)
    val blocks = if (settings.mode == CycleMode.PingPong) repeats * 2 else repeats
    if (keys.size.toLong() * blocks > MAX_LOOP_KEYS) return null
    val available = (1f - first).coerceAtLeast(0f)
    val required = blocks * span + (blocks - 1) * pause
    val factor = if (required > available && available > 0f) available / required else 1f
    span *= factor
    pause *= factor
    val block = keys.map { it.copy(t = (it.t - first) * factor) }
    val reversed = block.indices.reversed().map { i -> block[i].copy(t = span - block[i].t, e = if (i == block.lastIndex) null else flipped(block[i + 1].e)) }
    val epsilon = 1f / length
    val elastic = Easing("elastic", listOf(0.25f, 1f, 0.5f, settings.elasticStrength.coerceIn(0f, 1f))).toString()
    val step = Easing("step", listOf(1f, 0f)).toString()
    val out = ArrayList<Keyframe>(keys.size * blocks)
    var start = first
    var forward = true
    for (index in 0 until blocks) {
        if (start > 1f) break
        val cycle = if (settings.mode == CycleMode.PingPong && !forward) reversed else block
        for ((keyIndex, original) in cycle.withIndex()) {
            val key = if (index == 0) original else original.copy(gen = null)
            if (keyIndex == 0 && index > 0) {
                if (settings.mode == CycleMode.PingPong) {
                    if (pause > 0f) out.add(key.copy(t = start, e = step))
                } else {
                    val t = start + if (pause > 0f) 0f else epsilon
                    out.add(key.copy(t = t, e = if (pause > 0f) step else key.e))
                }
                continue
            }
            val t = start + key.t
            if (t > 1f + 1e-5f) break
            out.add(key.copy(t = t.coerceAtMost(1f)))
        }
        if (settings.elastic && index > 0) {
            val end = start + span
            val target = out.indexOfLast { abs(it.t - end) < 1e-5f }
            if (target >= 0) out[target] = out[target].copy(e = elastic)
        }
        start += span + pause
        forward = !forward
    }
    if (out.size <= keys.size) return null
    return withElement(ref, element.withKeyframes(out.sortedBy { it.t }))
}
