package app.absentmotion.editor

import app.absentmotion.model.Easing
import app.absentmotion.model.Keyframe
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.floats
import app.absentmotion.model.formatFloats
import app.absentmotion.model.keyframes
import app.absentmotion.model.withKeyframes
import kotlin.math.abs

internal fun Scene.withSquashStretch(id: Long, frame: Int, amount: Float = 0.2f): Scene {
    val layer = layer(id) ?: return this
    val length = (layer.endTime + 1 - layer.startTime).toFloat()
    if (length <= 0f) return this
    val element = layer.element(PropRef.Scale)
    val base = floats(element?.get("value") ?: "1,1", floatArrayOf(1f, 1f)).let { if (it.size >= 2) it else floatArrayOf(1f, 1f) }
    val stretch = 1f + amount
    val squash = 1f / stretch
    val ease = Easing("cubicBezier", listOf(0.2f, 0f, 0.1f, 1f))
    val keys = (element?.keyframes ?: emptyList()).toMutableList()
    fun put(at: Int, x: Float, y: Float) {
        val t = ((frameStart(at) - layer.startTime).toFloat() / length).coerceIn(0f, 1f)
        keys.removeAll { abs(it.t - t) < 1e-4f }
        keys += Keyframe(t, formatFloats(floatArrayOf(x, y)), ease.toString())
    }
    put(frame, base[0] * stretch, base[1] * squash)
    put(frame + 1, base[0] * (1f - amount * 0.35f), base[1] * (1f + amount * 0.35f))
    put(frame + 2, base[0] * (1f + amount * 0.15f), base[1] * (1f - amount * 0.15f))
    put(frame + 3, base[0], base[1])
    val node = (element ?: XmlNode("scale")).withKeyframes(keys.sortedBy { it.t })
    return update(id) { it.withElement(PropRef.Scale, node) }
}

fun EditorState.squashStretch() {
    val ids = chosenLayers.map { it.id }
    if (ids.isEmpty()) return
    edit { scene -> ids.fold(scene) { acc, id -> acc.withSquashStretch(id, frame) } }
}
