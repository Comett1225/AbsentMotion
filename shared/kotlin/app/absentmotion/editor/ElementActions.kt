package app.absentmotion.editor

import app.absentmotion.model.finiteFloat
import app.absentmotion.R
import app.absentmotion.i18n.AppText
import app.absentmotion.library.ProjectStore
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.effects
import app.absentmotion.model.formatFloats
import app.absentmotion.model.isKeyframed
import app.absentmotion.model.mediaUris
import app.absentmotion.model.withCopiedLayerIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object ElementNav {
    var open: ((String) -> Unit)? = null
}

internal fun XmlNode.mapTransform(name: String, change: (FloatArray) -> Unit): XmlNode {
    val defaults = if (name == "scale") floatArrayOf(1f, 1f) else floatArrayOf(0f, 0f, 0f)
    fun value(text: String?): String = formatFloats(defaults.copyOf().also { values ->
        val parts = text?.split(',').orEmpty()
        for (i in values.indices) values[i] = parts.getOrNull(i)?.trim()?.finiteFloat() ?: values[i]
        change(values)
    })
    val transform = child("transform") ?: XmlNode("transform")
    val moved = transform.child(name) ?: XmlNode(name)
    val next = (if (moved.isKeyframed) moved else moved.with("value", value(moved["value"])))
        .copy(children = moved.children.map { if (it.name == "kf") it.with("v", value(it["v"])) else it })
    return withChild("transform", transform.withChild(name, next))
}

suspend fun EditorState.saveToMyElements(store: ProjectStore): Boolean {
    val layer = selected ?: return false
    val host = scene
    val group = layer.nested
    val bounds = if (group == null && layer.flatOnScreen()) lifetimeBounds(layer) else null
    val width = bounds?.let { (it[2] - it[0] + 2).toInt() } ?: host.width
    val height = bounds?.let { (it[3] - it[1] + 2).toInt() } ?: host.height
    val nodes = host.elementNodes(layer, bounds)
    val duration = (layer.endTime - layer.startTime).coerceAtLeast(nodes.maxOfOrNull { Layer(it).endTime } ?: 0).coerceAtLeast(1)
    val element = Scene(Scene.create(layer.label.ifBlank { AppText.get(R.string.model_layer_element) }, width, height, host.fps, 0).node.with("totalTime", "$duration").with("type", "element").with("retime", "off"))
    withContext(Dispatchers.IO) {
        store.createElement(nodes.fold(element) { acc, node -> acc.add(Layer(node), node.mediaUris().mapNotNull { host.media(it) }) })
    }
    return true
}

internal val PLAIN_GROUP_ATTRS = setOf("id", "label", "startTime", "endTime", "tag", "parent", "noiseId")
internal val PLACEMENT = setOf("location", "scale", "rotation", "pivot")

internal fun Layer.zeroFrom(name: String, from: Int): Boolean = node.child("transform")?.child(name)?.let { e ->
    (listOf(e["value"]) + e.children.filter { it.name == "kf" }.map { it["v"] }).all { v -> v == null || v.split(',').drop(from).all { (it.trim().toFloatOrNull() ?: 0f) == 0f } }
} ?: true

internal fun Layer.flatOnScreen(): Boolean = kind != "model" && kind != "camera" && kind != "light" && zeroFrom("location", 2) && zeroFrom("tilt", 0)

internal fun Layer.flattensIntoAsset(): Boolean = nested?.let { inner -> (inner.retime == "off" || inner.retime == "freeze" && endTime - startTime <= inner.totalTime + 1) && inner.layers.all { it.endTime <= endTime - startTime && it.flatOnScreen() } } == true &&
    flatOnScreen() && node.attrs.keys.all { it in PLAIN_GROUP_ATTRS } &&
    node.children.all { it.name == "scene" || it.name == "transform" && it.children.all { part -> part.name in PLACEMENT } }

internal fun Scene.elementNodes(layer: Layer, bounds: FloatArray?): List<XmlNode> {
    val group = layer.nested?.takeIf { layer.flattensIntoAsset() }
    if (group == null) {
        val shifted = (flattened(layer) ?: layer).node.with("startTime", "0").with("endTime", "${layer.endTime - layer.startTime}")
        return listOf(if (bounds == null) shifted else shifted.mapTransform("location") { v -> v[0] -= bounds[0]; v[1] -= bounds[1] })
    }
    val box = Layer(layer.node)
    val speed = (box.node.child("speedMap")?.get("value") ?: box.node["speed"])?.toFloatOrNull()?.takeIf { it > 0 && it.isFinite() } ?: 1f
    fun hostMs(innerMs: Int) = (box.startTime + innerMs / speed).roundToInt().coerceIn(box.startTime, box.endTime)
    val outer = chain(box)
    val outerTimes = outer.flatMap { it.keyframeTimes() }.map { ((it - box.startTime) * speed).roundToInt() }
    val placed = HashMap<Int, Place>()
    val even = (outerTimes + 0).all { ms -> placed.getOrPut(hostMs(ms)) { place(box, hostMs(ms)) }.let { abs(it.sx - it.sy) <= 1e-4f * maxOf(abs(it.sx), abs(it.sy), 1f) } }
    val ids = group.layers.mapTo(HashSet()) { it.id }
    fun linked(l: Layer) = even && l.node["parent"]?.toLongOrNull()?.let { it != l.id && it in ids } == true && l.effects.none { it["id"] == "absent.parenthelper" && it["hidden"] != "true" }
    val flat = group.layers.fold(group) { acc, l -> if (l.node["parent"] == null || linked(l)) acc else acc.update(l.id) { acc.flattened(it) ?: it } }
    val moving = outer.any { it.moves() }
    return flat.layers.map { inner ->
        if (linked(inner)) inner.node else (inner.rebaked(moving, outerTimes, group.fps) { own, ms ->
            val g = placed.getOrPut(hostMs(ms)) { place(box, hostMs(ms)) }
            val vx = (own.x - group.width / 2f - g.px) * g.sx
            val vy = (own.y - group.height / 2f - g.py) * g.sy
            val a = Math.toRadians(g.rot.toDouble())
            own.copy(
                x = g.x + (vx * cos(a) - vy * sin(a)).toFloat(), y = g.y + (vx * sin(a) + vy * cos(a)).toFloat(),
                sx = own.sx * g.sx, sy = own.sy * g.sy, rot = own.rot + g.rot,
            )
        } ?: inner).node
    }
}

internal fun boundsSampleTimes(start: Int, end: Int, fps: Int, keys: List<Int>, limit: Int = 240): List<Int> {
    val frameMs = 1000.0 / fps.coerceAtLeast(1)
    val frames = ((end - start) * fps.coerceAtLeast(1) / 1000.0).toInt().coerceAtLeast(1)
    val step = (frames + limit - 1) / limit
    val grid = (0..frames step step).map { start + (it * frameMs).roundToInt() }
    val inside = keys.filter { it in start..end }.distinct().sorted()
    val thinned = inside.filterIndexed { i, _ -> i % ((inside.size + limit - 1) / limit).coerceAtLeast(1) == 0 }
    return (grid + listOf(start, (start + end) / 2, end) + thinned).distinct().sorted()
}

private suspend fun EditorState.lifetimeBounds(layer: Layer): FloatArray? =
    boundsSampleTimes(layer.startTime, layer.endTime, scene.fps, layer.keyframeTimes()).mapNotNull { engine.layerBounds(layer.id, it) }.reduceOrNull { a, b ->
        floatArrayOf(min(a[0], b[0]), min(a[1], b[1]), maxOf(a[2], b[2]), maxOf(a[3], b[3]))
    }

suspend fun EditorState.addElement(store: ProjectStore, id: String, link: Boolean): String? {
    val element = try {
        withContext(Dispatchers.IO) { store.load(id)?.withCopiedLayerIds() } ?: return null
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        app.absentmotion.platform.Log.w("AMElement", "cannot add $id", e)
        return e.message ?: e.toString()
    }
    val start = timeMs
    val total = element.totalTime.takeIf { it > 0 } ?: element.layers.maxOfOrNull { it.endTime }?.coerceAtLeast(1) ?: 1000
    val elementNode = if (element.totalTime > 0) element.node else element.node.with("totalTime", "$total").with("retime", if (element.retime == "freeze") "off" else element.retime)
    val attrs = linkedMapOf(
        "id" to "${Layer.newId()}", "label" to element.title,
        "startTime" to "$start", "endTime" to "${scene.frameEnd(scene.frameAt(start + total))}",
    )
    if (link) attrs["link"] = store.linkOf(id)
    val node = XmlNode("embedScene", attrs, listOf(
        XmlNode("transform", children = listOf(XmlNode("location", mapOf("value" to formatFloats(floatArrayOf(scene.width / 2f, scene.height / 2f, 0f)))))),
        elementNode,
    ))
    var added = Layer(node).id
    edit { it.add(Layer(node), element.media.filter { m -> m.uri in node.mediaUris() }).also { next -> added = next.layers.last().id } }
    selectedId = added
    panel = EditorPanel.Tools
    addOpen = false
    return null
}

fun EditorState.unlinkElement() = editSelected { it.copy(node = it.node.with("link", null)) }

fun EditorState.setElementOption(attr: String, value: String) = edit { Scene(it.node.with(attr, value)) }

fun EditorState.markIntroEnd() = edit { s ->
    Scene(s.node.with("retimeIn", timeMs.takeIf { it != 0 }?.toString()).with("retimeOut", s.retimeOut.takeIf { it != 0 && it >= timeMs }?.toString()))
}

fun EditorState.markOutroStart() = edit { s ->
    val end = scene.frameEnd(frame)
    Scene(s.node.with("retimeOut", "$end").with("retimeIn", s.retimeIn.takeIf { it in 1..end }?.toString()))
}
