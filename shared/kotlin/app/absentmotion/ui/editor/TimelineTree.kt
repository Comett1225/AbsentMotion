package app.absentmotion.ui.editor

import app.absentmotion.ai.withClip
import app.absentmotion.editor.Place
import app.absentmotion.editor.compose
import app.absentmotion.editor.converted
import app.absentmotion.editor.decompose
import app.absentmotion.editor.focused
import app.absentmotion.editor.isEditableGroup
import app.absentmotion.editor.place
import app.absentmotion.editor.withFocused
import app.absentmotion.model.MotionSlot
import app.absentmotion.model.motion
import app.absentmotion.model.mediaUris
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.leansOnBelow
import app.absentmotion.model.mediaLengthMs
import app.absentmotion.model.nestedCut
import app.absentmotion.model.nestedHostTime
import app.absentmotion.model.nestedTime
import app.absentmotion.model.remapped
import app.absentmotion.model.trimmedTo
import kotlin.math.roundToInt

internal class TimelineGroup(val host: Scene, val layer: Layer) {
    val inner = requireNotNull(layer.nested)
    val linear = !layer.remapped && layer.node.child("frame") == null &&
        (inner.retime == "off" || inner.retime == "freeze" && inner.retimeIn == 0 && inner.retimeOut == 0)
    fun local(ms: Double): Double = if (inner.retime == "freeze" && linear) ms - layer.startTime + layer.nestedCut
        else layer.nestedTime(ms, host.fps, false).ms

    fun editableTimeline(scene: Scene): Scene {
        val end = layer.nestedCut + layer.endTime - layer.startTime
        if (!linear || scene.retime != "freeze" || scene.frameAt(end) <= scene.lastFrame) return scene
        if (scene.layers.any { it.timingLocked || it.nested != null || it.kind == "audio" || it.mediaFill?.video == true }) return scene
        val held = scene.frameTime(scene.lastFrame)
        val nodes = scene.node.children.map { node ->
            if (node.name !in Scene.LAYER_TAGS) return@map node
            val item = Layer(node)
            if (held in item.startTime..item.endTime && item.endTime < end) item.withTimes(item.startTime, end).node else node
        }
        return Scene(scene.node.copy(children = nodes).with("totalTime", "$end"))
    }

    fun project(child: Layer): Layer {
        val start = layer.nestedHostTime(child.startTime.toDouble(), host.fps).roundToInt().coerceAtLeast(0)
        val held = linear && inner.retime == "freeze" && child.kind != "audio" && inner.frameTime(inner.lastFrame) in child.startTime..child.endTime
        val end = if (held) layer.endTime else layer.nestedHostTime(child.endTime + 1.0, host.fps).roundToInt() - 1
        return child.copy(node = child.node.with("startTime", "$start").with("endTime", "${end.coerceAtLeast(start)}"))
    }
}

internal class TimelineItem(val source: Layer, val parents: List<TimelineGroup>) {
    val path = parents.map { it.layer.id }
    val layer = parents.foldRight(source) { parent, child -> parent.project(child) }
    val locked = parents.any { it.layer.locked }
    val fixed = parents.any { !it.linear || it.layer.timingLocked } || source.timingLocked
    fun local(ms: Float) = parents.fold(ms.toDouble()) { t, group -> group.local(t) }.toFloat()

    fun edit(scene: Scene, change: (Scene) -> Scene): Scene {
        if (locked) return scene
        val inner = scene.focused(path) ?: return scene
        val edited = change(inner)
        if (edited == inner) return scene
        val kept = if (path.isEmpty() || edited.totalTime >= inner.totalTime) edited else Scene(edited.node.with("totalTime", "${inner.totalTime}"))
        return scene.withFocused(path, kept)
    }

    fun trim(scene: Scene, base: Scene, start: Boolean, ms: Float): Scene {
        if (fixed || locked) return scene
        val inner = base.focused(path) ?: return scene
        val from = parents.lastOrNull()?.editableTimeline(inner) ?: inner
        val original = from.layer(source.id) ?: return scene
        val edge = TimelineMath.trimmedEdge(from, original, start, local(ms))
        if (edge.time == if (start) original.startTime else original.endTime) return base
        return edit(base) {
            val result = from.withClip(source.id, edge.layer, from)
            if (result.totalTime < from.totalTime) Scene(result.node.with("totalTime", "${from.totalTime}")) else result
        }
    }

    fun move(scene: Scene, ms: Float): Scene {
        if (fixed || locked) return scene
        return edit(scene) {
            val frame = TimelineMath.nearestFrame(local(ms), it.fps).coerceAtLeast(0)
            TimelineMath.movedClips(it, source, emptyList(), frame)
        }
    }
}

internal class TimelineTree(val scene: Scene, expanded: Set<Long>) {
    val items = buildList<TimelineItem> {
        fun append(host: Scene, parents: List<TimelineGroup>) {
            for (layer in host.layers.asReversed()) {
                add(TimelineItem(layer, parents))
                if (layer.id in expanded && layer.isEditableGroup) {
                    val group = TimelineGroup(host, layer)
                    append(group.inner, parents + group)
                }
            }
        }
        append(scene, emptyList())
    }
    val byId = items.associateBy { it.source.id }
    val layers = items.map { it.layer }.asReversed()

    fun drop(id: Long, target: Long, inside: Boolean, ms: Int): Scene {
        val row = byId[id] ?: return scene
        val dest = byId[target] ?: return scene
        if (row.locked || row.source.locked || dest.locked || id == target) return scene
        val into = if (inside && dest.source.isEditableGroup) dest.parents + TimelineGroup(scene.focused(dest.path) ?: return scene, dest.source) else dest.parents
        val path = into.map { it.layer.id }
        if (id in path) return scene
        if (path == row.path) return row.edit(scene) { host ->
            val index = if (inside) host.layers.lastIndex else host.layers.indexOfFirst { it.id == target }
            if (index < 0 || host.layers[index].id == id) host else host.reorder(id, index)
        }
        if (row.fixed || into.any { it.layer.timingLocked || !it.linear }) return scene
        val from = scene.focused(row.path) ?: return scene
        val to = scene.focused(path) ?: return scene
        if (from.boundToSibling(row.source) || to.layer(id) != null) return scene
        val moved = transferred(row, into, ms) ?: return scene
        val index = if (inside) to.layers.size else to.layers.indexOfFirst { it.id == target } + if (items.indexOf(row) > items.indexOf(dest)) 1 else 0
        val stripped = scene.withFocused(row.path, Scene(from.node.copy(children = from.node.children.filterNot {
            it.name in Scene.LAYER_TAGS && Layer(it).id == id
        })))
        val destination = stripped.focused(path) ?: return scene
        val inserted = destination.layers.toMutableList().apply { add(index.coerceIn(0, size), moved) }
        val updated = destination.withLayers(inserted)
        val placed = stripped.withFocused(path, Scene(updated.node.with("totalTime", "${maxOf(to.totalTime, updated.totalTime)}")))
        val needed = moved.node.mediaUris()
        return from.media.filter { it.uri in needed }.fold(placed) { acc, media -> acc.withMedia(media) }
    }

    private fun Scene.boundToSibling(layer: Layer): Boolean {
        val index = layers.indexOfFirst { it.id == layer.id }
        if (MotionSlot.entries.any { layer.motion(it)?.transition == true }) return true
        if (layer.leansOnBelow || layers.getOrNull(index + 1)?.leansOnBelow == true || layer.kind == "camera") return true
        fun XmlNode.references(ids: Set<Long>): Boolean {
            if (name == "scene") return false
            if (name == "valueLink" && this["layer"]?.toLongOrNull() in ids || name == "beatLink" && this["target"]?.toLongOrNull() in ids) return true
            if (name in Scene.LAYER_TAGS && listOf("parent", "pathLayer", "noiseId").any { this[it]?.toLongOrNull() in ids }) return true
            return children.any { it.references(ids) }
        }
        val rest = layers.filterNot { it.id == layer.id }
        return layer.node.references(rest.map { it.id }.toSet()) || rest.any { it.node.references(setOf(layer.id)) }
    }

    private fun transferred(row: TimelineItem, into: List<TimelineGroup>, ms: Int): Layer? {
        val group = into.lastOrNull()
        val start = group?.let { it.local(it.layer.startTime.toDouble()).roundToInt() } ?: row.layer.startTime
        val end = group?.let { it.local(it.layer.endTime + 1.0).roundToInt() - 1 } ?: row.layer.endTime
        if (end < start || start < 0) return null
        val source = row.source
        val local = source.movedTo(start)
        val host = group?.inner ?: scene
        val timed = if (source.kind == "audio" || source.mediaFill?.video == true || source.nested != null)
            local.trimmedTo(start, end, scene.mediaLengthMs(source), scene::mediaLengthMs)
        else local.copy(node = local.node.with("endTime", "$end"))
        if (source.kind == "audio") return timed
        fun placements(chain: List<TimelineGroup>): Pair<List<Place>, Int> {
            var time = ms.toDouble()
            val transforms = chain.map {
                val p = it.host.place(it.layer, time.toInt())
                time = it.layer.nestedTime(time, it.host.fps, false).ms
                p.copy(px = p.px + it.inner.width / 2f, py = p.py + it.inner.height / 2f)
            }
            return transforms to time.toInt()
        }
        val (before, oldMs) = placements(row.parents)
        val (after, newMs) = placements(into)
        val old = (row.parents.lastOrNull()?.inner ?: scene).place(source, oldMs)
        val now = host.place(timed, newMs)
        return timed.converted(now) { value ->
            var p = value.copy(x = value.x + old.x - now.x, y = value.y + old.y - now.y)
            for (parent in before.asReversed()) p = compose(p.copy(x = p.x - parent.px, y = p.y - parent.py), parent)
            for (parent in after) {
                val inner = decompose(p, parent) ?: return@converted null
                p = inner.copy(x = inner.x + parent.px, y = inner.y + parent.py)
            }
            p
        }
    }
}

internal class FoldRows(private val first: Int, val end: Int, private val rowHeight: Float) {
    fun hidden(progress: Float) = (end - first) * rowHeight * (1f - progress)
    fun offset(row: Int, progress: Float) = if (row >= end) hidden(progress) else 0f
    fun height(row: Int, progress: Float) = if (row in first until end)
        ((end - row) * rowHeight - hidden(progress)).coerceIn(0f, rowHeight) else rowHeight

    fun index(y: Float, progress: Float): Int {
        val gap = hidden(progress)
        val position = if (y >= end * rowHeight - gap) y + gap else y
        return kotlin.math.floor(position / rowHeight).toInt()
    }
}
