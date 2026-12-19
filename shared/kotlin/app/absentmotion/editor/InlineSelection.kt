package app.absentmotion.editor

import app.absentmotion.model.Scene
import app.absentmotion.model.nestedHostTime
import app.absentmotion.model.nestedTime

internal fun Scene.selectionPaths(ids: Set<Long>): Map<Long, List<Long>> {
    if (ids.isEmpty()) return emptyMap()
    val found = mutableMapOf<Long, List<Long>>()
    fun visit(scene: Scene, path: List<Long>) {
        for (layer in scene.layers) {
            if (layer.locked) continue
            if (layer.id in ids) found[layer.id] = path
            if (found.size == ids.size) return
            if (layer.isEditableGroup) layer.nested?.let { visit(it, path + layer.id) }
            if (found.size == ids.size) return
        }
    }
    visit(this, emptyList())
    return found
}

internal fun Scene.childFrame(path: List<Long>, time: Int): Int {
    var current = this
    var ms = time.toDouble()
    for (id in path) {
        val layer = current.layer(id) ?: return 0
        ms = layer.nestedTime(ms, current.fps, false).ms
        current = layer.nested ?: return 0
    }
    return current.frameAt(ms.toInt()).coerceIn(0, current.lastFrame.coerceAtLeast(0))
}

internal fun Scene.hostFrame(path: List<Long>, time: Int): Int {
    var ms = time.toDouble()
    for (i in path.indices.reversed()) {
        val scene = focused(path.take(i)) ?: return 0
        ms = scene.layer(path[i])?.nestedHostTime(ms, scene.fps) ?: return 0
    }
    return frameAt(ms.toInt()).coerceIn(0, lastFrame.coerceAtLeast(0))
}

internal fun Scene.deleteAcrossGroups(paths: Map<Long, List<Long>>, time: Int): Scene {
    var result = this
    for ((path, entries) in paths.entries.groupBy { it.value }) {
        if (path.any { it in paths }) continue
        val scene = result.focused(path) ?: continue
        val ids = entries.mapTo(mutableSetOf()) { it.key }
        val local = scene.frameTime(childFrame(path, time))
        val changed = ids.fold(scene.unparentChildrenOf(ids, local)) { acc, id -> acc.remove(id) }
        result = result.withFocused(path, changed)
    }
    return result
}
