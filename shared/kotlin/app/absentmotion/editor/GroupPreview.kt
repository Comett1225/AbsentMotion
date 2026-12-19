package app.absentmotion.editor

import app.absentmotion.platform.Matrix
import app.absentmotion.model.XmlNode
import app.absentmotion.model.formatColor
import app.absentmotion.model.Layer
import app.absentmotion.model.nestedCut
import app.absentmotion.model.Scene
import app.absentmotion.model.nestedHostTime
import app.absentmotion.model.nestedTime
import kotlin.math.roundToInt

internal class GroupPreview(val project: Scene, path: List<Long>) {
    private val steps = buildList {
        var host = project
        for (id in path) {
            val layer = requireNotNull(host.layer(id))
            add(host to layer)
            host = requireNotNull(layer.nested)
        }
    }

    private fun toParent(index: Int, ms: Double): Double {
        val (host, group) = steps[index]
        return group.nestedHostTime(ms, host.fps).coerceIn(group.startTime.toDouble(), group.endTime.coerceAtLeast(group.startTime).toDouble())
    }

    val window: IntRange = run {
        val last = steps.last().second
        var from = last.startTime.toDouble()
        var until = last.endTime + 1.0
        for (i in steps.lastIndex - 1 downTo 0) {
            from = toParent(i, from)
            val (host, group) = steps[i]
            until = group.nestedHostTime(until, host.fps).coerceAtMost(group.endTime + 1.0)
        }
        val start = from.roundToInt().coerceIn(0, project.totalTime)
        start..(until.roundToInt() - 1).coerceIn(start, project.totalTime)
    }

    private val focus = steps.last().second.nested!!
    private val plainFreeze = focus.retime == "freeze" && focus.retimeIn == 0 && focus.retimeOut == 0 && steps.last().second.node.child("frame") == null

    val placementFrames: IntRange = run {
        val end = if (plainFreeze) placementTime(window.last) else localTime(window.last)
        val first = focus.frameAt(if (plainFreeze) placementTime(window.first) else localTime(window.first)).coerceAtLeast(0)
        val finalSample = project.frameStart(project.frameAt(window.last)).coerceIn(window)
        val sampled = if (plainFreeze) placementTime(finalSample) else localTime(finalSample)
        val last = maxOf(first, focus.lastShownFrame(end), focus.frameAt(sampled))
        if (focus.retime.startsWith("loop") || steps.last().second.node.child("frame") != null) 0..focus.lastFrame else first..last
    }

    fun playbackSpans(lastFrame: Int): List<PlaybackSpan> = buildList {
        if (placementFrames.first > 0) add(PlaybackSpan(false, 0..minOf(lastFrame, placementFrames.first - 1)))
        if (placementFrames.first <= lastFrame) add(PlaybackSpan(true, project.frameAt(window.first)..project.frameAt(window.last)))
        if (placementFrames.last < lastFrame) add(PlaybackSpan(false, placementFrames.last + 1..lastFrame))
    }

    fun timelineScene(inner: Scene): Scene {
        val layer = steps.last().second
        if (!plainFreeze) return inner
        val end = layer.nestedCut + layer.endTime - layer.startTime
        if (inner.frameAt(end) <= inner.lastFrame) return inner
        val held = inner.frameTime(inner.lastFrame)
        val rows = inner.node.children.map { node ->
            if (node.name !in Scene.LAYER_TAGS || node.name == "audio") return@map node
            val item = Layer(node)
            if (held in item.startTime..item.endTime && item.endTime < end) item.withTimes(item.startTime, end).node else node
        }
        return Scene(inner.node.copy(children = rows).with("totalTime", "$end"))
    }

    fun placementTime(projectMs: Int): Int {
        val layer = steps.last().second
        return localTime(projectMs, steps.lastIndex) - layer.startTime + layer.nestedCut
    }

    fun projectTime(local: Int, entered: List<Int>): Int {
        var ms = local.toDouble()
        for (i in steps.indices.reversed()) {
            val (host, group) = steps[i]
            val at = entered.getOrNull(i)
            val inner = group.nested!!
            ms = if (at != null && inner.frameAt(group.nestedTime(at.toDouble(), host.fps, false).ms.toInt()) == inner.frameAt(ms.toInt())) at.toDouble()
                else toParent(i, ms)
        }
        return ms.roundToInt().coerceIn(window)
    }

    fun localTime(projectMs: Int, depth: Int = steps.size): Int {
        var ms = projectMs.toDouble()
        for (i in 0 until depth) {
            val (host, group) = steps[i]
            ms = if (i == steps.lastIndex && plainFreeze) {
                (ms - group.startTime + group.nestedCut).coerceAtMost(focus.totalTime.toDouble())
            } else group.nestedTime(ms, host.fps, false).ms
        }
        return ms.toInt().coerceAtLeast(0)
    }

    fun placement(projectMs: Int): Matrix {
        val result = Matrix()
        var ms = projectMs.toDouble()
        for ((host, group) in steps) {
            val inner = group.nested!!
            host.worldMatrix(group.id, ms.toInt())?.let { result.preConcat(it) }
            result.preTranslate(-inner.width / 2f, -inner.height / 2f)
            ms = group.nestedTime(ms, host.fps, false).ms
        }
        return result
    }

    fun surroundings(alpha: Float): Scene {
        if (alpha >= 1f) return project
        fun scaled(value: String?) = ((value?.toFloatOrNull() ?: 1f) * alpha).toString()
        fun fade(node: XmlNode): XmlNode {
            val transform = node.child("transform") ?: XmlNode("transform")
            val opacity = transform.child("opacity") ?: XmlNode("opacity")
            val keys = opacity.children.map { if (it.name == "kf") it.with("v", scaled(it["v"])) else it }
            val adjusted = opacity.copy(children = keys).with("value", scaled(opacity["value"]))
            return node.withChild("transform", transform.withChild("opacity", adjusted))
        }
        var child = steps.last().second.nested!!
        for ((host, group) in steps.asReversed()) {
            val nodes = host.node.children.map { node ->
                when {
                    node === group.node -> node.withChild("scene", child.node)
                    node.name !in Scene.LAYER_TAGS || node.name in setOf("camera", "light", "audio", "nullobj") -> node
                    else -> fade(node)
                }
            }
            val color = host.bgColor
            val bg = (color and 0xffffff) or (((color ushr 24) * alpha).roundToInt() shl 24)
            child = Scene(host.node.copy(children = nodes).with("bgcolor", formatColor(bg)))
        }
        return child
    }

    fun groupMix(): Scene {
        var child = steps.last().second.nested!!
        for ((host, group) in steps.asReversed()) {
            val retained = host.node.children.filterNot { it.name in Scene.LAYER_TAGS }
            child = Scene(host.node.copy(children = retained + group.node.withChild("scene", child.node)))
        }
        return child
    }
}

internal data class PlaybackSpan(val project: Boolean, val frames: IntRange) {
    fun contains(localFrame: Int, placement: IntRange) = if (project) localFrame in placement else localFrame in frames
}
