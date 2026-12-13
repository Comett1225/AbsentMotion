package app.absentmotion.editor

import app.absentmotion.media.boneProperty
import app.absentmotion.model.Keyframe
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.finiteFloat
import app.absentmotion.model.formatFloats
import app.absentmotion.model.floats
import app.absentmotion.model.keyframes
import app.absentmotion.model.valueAt
import app.absentmotion.model.withKeyframes
import kotlin.math.roundToInt

internal data class BoneDynamicsSettings(
    val stiffness: Float = 80f,
    val damping: Float = 8f,
    val delayMs: Int = 80,
)

internal fun Layer.liveBoneDynamicsSettings(): BoneDynamicsSettings? {
    if ((propText("model.dynamics")?.trim()?.finiteFloat() ?: 0f) <= 0.5f) return null
    val stiffness = (propText("model.dynamics.stiffness")?.trim()?.finiteFloat() ?: 80f).coerceIn(5f, 300f)
    val damping = (propText("model.dynamics.damping")?.trim()?.finiteFloat() ?: 8f).coerceIn(1f, 40f)
    val delayMs = (propText("model.dynamics.delay")?.trim()?.finiteFloat() ?: 80f).roundToInt().coerceIn(0, 500)
    return BoneDynamicsSettings(stiffness, damping, delayMs)
}

internal fun Layer.boneBakeRefs(node: Int, active: PropRef): List<PropRef> {
    if (keyframes(active).size >= 2) return listOf(active)
    return (0..2).map { PropRef.shape(boneProperty(node, it)) }.filter { keyframes(it).size >= 2 }
}

internal fun Layer.withLiveBoneDynamics(settings: BoneDynamicsSettings): Layer =
    withProp("model.dynamics", "float", "1")
        .withProp("model.dynamics.stiffness", "float", settings.stiffness.coerceIn(5f, 300f).toString())
        .withProp("model.dynamics.damping", "float", settings.damping.coerceIn(1f, 40f).toString())
        .withProp("model.dynamics.delay", "float", settings.delayMs.coerceIn(0, 500).toString())

internal fun Layer.withoutLiveBoneDynamics(): Layer = withProp("model.dynamics", "float", "0")

internal fun Layer.withBoneDynamics(ref: PropRef, settings: BoneDynamicsSettings): Layer? {
    val element = element(ref) ?: return null
    val keys = element.keyframes
    if (keys.size < 2) return null
    val length = endTime - startTime
    if (length <= 0) return null
    val seconds = length / 1000f
    if (seconds <= 0f) return null
    val steps = (seconds / 0.033f).roundToInt().coerceIn(2, 4000)
    val step = seconds / steps
    val parts = if (step <= 0.034f) 1 else kotlin.math.ceil(step / 0.033f).toInt()
    val small = step / parts
    val delay = settings.delayMs.coerceIn(0, 500) / 1000f
    val stiffness = settings.stiffness.coerceIn(5f, 300f)
    val damping = settings.damping.coerceIn(1f, 40f)
    var value: Float? = null
    var velocity = 0f
    val output = ArrayList<Keyframe>(steps + 1)
    for (index in 0..steps) {
        val time = index * step
        val t = (time / seconds).coerceIn(0f, 1f)
        val before = ((time - delay).coerceAtLeast(0f) / seconds).coerceIn(0f, 1f)
        val sample = if (index == steps) 1f else before
        val text = element.valueAt(sample) ?: element["value"] ?: return null
        val target = floats(text, floatArrayOf(0f))[0]
        val current = value
        if (current == null) {
            value = target
            output.add(Keyframe(t, formatFloats(floatArrayOf(target))))
            continue
        }
        var moved: Float = current
        repeat(parts) {
            velocity += (stiffness * (target - moved) - damping * velocity) * small
            moved += velocity * small
        }
        val next = if (index == steps) target else moved
        value = next
        output.add(Keyframe(t, formatFloats(floatArrayOf(next))))
    }
    return withElement(ref, element.withKeyframes(output))
}
